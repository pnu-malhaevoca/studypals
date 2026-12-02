"""Offline chart contracts. Run: python -m unittest discover -s tests/helm -v."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[2]
CHART = ROOT / "charts/studypals"
HELM = os.environ.get("HELM_BIN", "helm")


def render(environment="dev", *overrides, values_files=()):
    command = [
        HELM, "template", f"studypals-{environment}", str(CHART),
        "--namespace", f"team1-{environment}",
        "--values", str(CHART / f"values-{environment}.yaml"),
    ]
    for values_file in values_files:
        command.extend(["--values", str(values_file)])
    for value in overrides:
        key, content = value.split("=", 1)
        # CLI --set produces integers; YAML float coercion is tested via files.
        typed = key.endswith((".enabled", ".replicas")) or content.isdecimal()
        flag = "--set" if typed else "--set-string"
        command.extend([flag, value])
    result = subprocess.run(command, check=True, text=True, capture_output=True)
    return {
        (item["kind"], item["metadata"]["name"]): item
        for item in yaml.safe_load_all(result.stdout) if item
    }


def container(objects, name):
    return objects[("Deployment", f"studyroom-{name}")]["spec"]["template"]["spec"]["containers"][0]


class ChartTest(unittest.TestCase):
    def test_environment_resources_and_external_ownership(self):
        for environment in ("dev", "prod"):
            with self.subTest(environment=environment):
                objects = render(environment)
                expected = {
                    (kind, f"studyroom-{name}")
                    for kind in ("Deployment", "Service")
                    for name in ("web", "api", "vision", "postgres", "redis")
                } | {
                    ("ConfigMap", "studyroom-config"), ("Route", "studyroom"),
                    ("PersistentVolumeClaim", "studyroom-postgres-data"),
                    ("PersistentVolumeClaim", "studyroom-redis-data"),
                    ("HorizontalPodAutoscaler", "studyroom-vision"),
                    ("PodDisruptionBudget", "studyroom-api"),
                }
                self.assertEqual(set(objects), expected)
                # Namespace comes from Helm/ArgoCD's destination, never hardcoded.
                self.assertTrue(all("namespace" not in item["metadata"] for item in objects.values()))

    def test_image_tags_drive_api_version_and_sha(self):
        for tag in ("abcdef1", "1234567"):
            with self.subTest(tag=tag):
                objects = render("dev", f"api.image.tag={tag}")
                api = container(objects, "api")
                self.assertEqual(api["image"], f"image-registry.openshift-image-registry.svc:5000/team1/studypals-api:{tag}")
                env = {entry["name"]: entry["value"] for entry in api["env"]}
                self.assertEqual(env, {"APP_VERSION": tag, "GIT_SHA": tag})
                self.assertTrue(all(isinstance(value, str) for value in env.values()))
        objects = render("prod", "api.image.tag=v1.0", "api.gitSha=abcdef1234567")
        env = {entry["name"]: entry["value"] for entry in container(objects, "api")["env"]}
        self.assertEqual(env, {"APP_VERSION": "v1.0", "GIT_SHA": "abcdef1234567"})
        config = objects[("ConfigMap", "studyroom-config")]["data"]
        self.assertNotIn("APP_VERSION", config)
        self.assertNotIn("GIT_SHA", config)

    def test_latest_does_not_claim_a_commit_sha(self):
        env = {entry["name"]: entry["value"] for entry in container(render("dev", "api.image.tag=latest"), "api")["env"]}
        self.assertEqual(env, {"APP_VERSION": "latest", "GIT_SHA": "unknown"})

    def test_unquoted_numeric_tags_in_values_fail(self):
        cases = [("api", tag) for tag in ("1234567", "1234e56", "0123456")]
        cases += [(component, "1234567") for component in ("web", "vision", "postgres", "redis")]
        with tempfile.TemporaryDirectory() as directory:
            values_file = Path(directory) / "numeric-tag.yaml"
            for component, tag in cases:
                with self.subTest(component=component, tag=tag):
                    values_file.write_text(f"{component}:\n  image:\n    tag: {tag}\n")
                    with self.assertRaises(subprocess.CalledProcessError) as caught:
                        render(values_files=[values_file])
                    self.assertIn("image.tag must be a quoted string", caught.exception.stderr)

    def test_quoted_numeric_tags_in_values_are_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            values_file = Path(directory) / "quoted-tag.yaml"
            for tag in ("1234567", "1234e56", "0123456"):
                with self.subTest(tag=tag):
                    values_file.write_text(f'api:\n  image:\n    tag: "{tag}"\n')
                    api = container(render(values_files=[values_file]), "api")
                    self.assertTrue(api["image"].endswith(":" + tag))
                    env = {entry["name"]: entry["value"] for entry in api["env"]}
                    self.assertEqual(env, {"APP_VERSION": tag, "GIT_SHA": tag})

    def test_config_changes_roll_api_pods(self):
        def checksum(objects):
            return objects[("Deployment", "studyroom-api")]["spec"]["template"]["metadata"]["annotations"]["checksum/config"]

        original = checksum(render())
        self.assertRegex(original, r"^[0-9a-f]{64}$")
        for override in ("config.COOKIE_SECURE=false", "config.DB_HOST=another-postgres"):
            with self.subTest(override=override):
                self.assertNotEqual(original, checksum(render("dev", override)))
        self.assertEqual(original, checksum(render("dev", "web.image.tag=abcdef1")))

    def test_prod_uses_pinned_image_tags(self):
        objects = render("prod")
        for component in ("web", "api", "vision"):
            with self.subTest(component=component):
                self.assertRegex(container(objects, component)["image"], r":[0-9a-f]{7,40}$")

    def test_pdb_rejects_settings_that_block_all_disruptions(self):
        for overrides in (("api.replicas=1",), ("api.pdb.minAvailable=2",)):
            with self.subTest(overrides=overrides):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", *overrides)
                self.assertIn("api.pdb.minAvailable must be less than api.replicas", caught.exception.stderr)
        for value in ("-1", "50%"):
            with self.subTest(minAvailable=value):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", f"api.pdb.minAvailable={value}")
                self.assertIn("api.pdb.minAvailable must be a non-negative integer", caught.exception.stderr)
        objects = render("dev", "api.replicas=1", "api.pdb.minAvailable=0")
        self.assertEqual(objects[("PodDisruptionBudget", "studyroom-api")]["spec"]["minAvailable"], 0)
        objects = render("dev", "api.replicas=1", "api.pdb.enabled=false")
        self.assertNotIn(("PodDisruptionBudget", "studyroom-api"), objects)

    def test_redis_probe_does_not_put_password_in_cli_arguments(self):
        command = container(render(), "redis")["readinessProbe"]["exec"]["command"]
        self.assertIn('REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli ping', command[-1])
        self.assertNotIn("redis-cli -a", command[-1])

    def test_service_selectors_and_named_ports(self):
        objects = render()
        for name in ("web", "api", "vision", "postgres", "redis"):
            with self.subTest(component=name):
                deployment = objects[("Deployment", f"studyroom-{name}")]
                service = objects[("Service", f"studyroom-{name}")]
                labels = deployment["spec"]["template"]["metadata"]["labels"]
                for key, value in service["spec"]["selector"].items():
                    self.assertEqual(labels[key], value)
                ports = {port["name"] for port in container(objects, name)["ports"]}
                self.assertTrue(all(port["targetPort"] in ports for port in service["spec"]["ports"]))
        config = objects[("ConfigMap", "studyroom-config")]["data"]
        self.assertEqual(config["DB_HOST"], "studyroom-postgres")
        self.assertEqual(config["REDIS_HOST"], "studyroom-redis")
        route = objects[("Route", "studyroom")]
        self.assertEqual(route["spec"]["to"]["name"], "studyroom-web")

    def test_external_secret_and_persistence_references(self):
        objects = render("dev", "existingSecret=custom-secret")
        for name in ("api", "vision", "postgres", "redis"):
            spec = container(objects, name)
            references = [entry["valueFrom"]["secretKeyRef"]["name"] for entry in spec.get("env", []) if "valueFrom" in entry]
            references += [entry["secretRef"]["name"] for entry in spec.get("envFrom", []) if "secretRef" in entry]
            self.assertTrue(references)
            self.assertEqual(set(references), {"custom-secret"})
        for name in ("postgres", "redis"):
            spec = objects[("Deployment", f"studyroom-{name}")]["spec"]
            self.assertEqual(spec["strategy"]["type"], "Recreate")
            claim = spec["template"]["spec"]["volumes"][0]["persistentVolumeClaim"]["claimName"]
            pvc = objects[("PersistentVolumeClaim", claim)]
            self.assertEqual(pvc["metadata"]["annotations"]["helm.sh/resource-policy"], "keep")
            self.assertNotIn("storageClassName", pvc["spec"])
        objects = render("dev", "postgres.persistence.storageClass=gp3", "redis.persistence.storageClass=")
        self.assertEqual(objects[("PersistentVolumeClaim", "studyroom-postgres-data")]["spec"]["storageClassName"], "gp3")
        self.assertEqual(objects[("PersistentVolumeClaim", "studyroom-redis-data")]["spec"]["storageClassName"], "")

    def test_availability_and_openshift_security(self):
        objects = render()
        for name in ("web", "api", "vision"):
            self.assertEqual(objects[("Deployment", f"studyroom-{name}")]["spec"]["strategy"]["rollingUpdate"]["maxUnavailable"], 0)
        self.assertEqual(objects[("Deployment", "studyroom-web")]["spec"]["replicas"], 2)
        web_pod = objects[("Deployment", "studyroom-web")]["spec"]["template"]["spec"]
        self.assertEqual(web_pod["terminationGracePeriodSeconds"], 60)
        self.assertEqual(container(objects, "web")["lifecycle"]["preStop"]["exec"]["command"], ["sh", "-c", "sleep 10; nginx -s quit"])
        self.assertEqual(container(objects, "vision")["lifecycle"]["preStop"]["exec"]["command"], ["sh", "-c", "sleep 5"])
        self.assertEqual(objects[("PodDisruptionBudget", "studyroom-api")]["spec"]["minAvailable"], 1)
        for name in ("web", "api", "vision", "postgres", "redis"):
            spec = container(objects, name)
            self.assertTrue(spec["resources"]["requests"])
            self.assertTrue(spec["resources"]["limits"])
            security = spec["securityContext"]
            self.assertTrue(security["runAsNonRoot"])
            self.assertFalse(security["allowPrivilegeEscalation"])
            self.assertEqual(security["capabilities"]["drop"], ["ALL"])
            self.assertEqual(security["seccompProfile"]["type"], "RuntimeDefault")
            self.assertNotIn("runAsUser", security)

    def test_autoscaling_controls_replica_ownership(self):
        objects = render()
        self.assertNotIn("replicas", objects[("Deployment", "studyroom-vision")]["spec"])
        hpa = objects[("HorizontalPodAutoscaler", "studyroom-vision")]["spec"]
        self.assertEqual(hpa["scaleTargetRef"]["name"], "studyroom-vision")
        self.assertEqual((hpa["minReplicas"], hpa["maxReplicas"]), (1, 4))
        objects = render("dev", "vision.autoscaling.enabled=false", "vision.replicas=2", "route.enabled=false", "api.pdb.enabled=false")
        self.assertNotIn(("HorizontalPodAutoscaler", "studyroom-vision"), objects)
        self.assertNotIn(("Route", "studyroom"), objects)
        self.assertNotIn(("PodDisruptionBudget", "studyroom-api"), objects)
        self.assertEqual(objects[("Deployment", "studyroom-vision")]["spec"]["replicas"], 2)

    def test_environment_overrides(self):
        objects = render("prod", "route.host=studypals.example.com", "web.image.tag=abcdef1", "api.resources.requests.cpu=500m")
        self.assertEqual(objects[("Route", "studyroom")]["spec"]["host"], "studypals.example.com")
        self.assertTrue(container(objects, "web")["image"].endswith(":abcdef1"))
        self.assertEqual(container(objects, "api")["resources"]["requests"]["cpu"], "500m")


if __name__ == "__main__":
    unittest.main()
