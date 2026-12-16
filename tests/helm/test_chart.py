"""Offline chart contracts. Run: python -m unittest discover -s tests/helm -v."""
import base64
import math
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[2]
CHART = ROOT / "charts/studypals"
HELM = os.environ.get("HELM_BIN", "helm")
SECRET_KEYS = {"POSTGRESQL_USER", "POSTGRESQL_PASSWORD", "POSTGRESQL_DATABASE", "REDIS_PASSWORD", "JWT_SECRET"}
# May be absent: api turns its internal API off without it (#59).
OPTIONAL_SECRET_KEYS = {"INTERNAL_API_TOKEN"}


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


def plain_env(spec):
    """Literal env values only; Secret references have no value."""
    return {entry["name"]: entry["value"] for entry in spec.get("env", []) if "value" in entry}


def render_sealed(encrypted_data, environment="dev", **values):
    """Render with sealedSecret enabled and exactly these ciphertexts (opaque strings to the chart)."""
    environment_values = yaml.safe_load((CHART / f"values-{environment}.yaml").read_text(encoding="utf-8"))
    inherited = (environment_values.get("sealedSecret") or {}).get("encryptedData") or {}
    # Helm merges maps, so null out the environment's own ciphertexts.
    encrypted_data = {key: None for key in inherited} | encrypted_data
    with tempfile.TemporaryDirectory() as directory:
        values_file = Path(directory) / "sealed.yaml"
        values["sealedSecret"] = {"enabled": True, "encryptedData": encrypted_data}
        values_file.write_text(yaml.safe_dump(values), encoding="utf-8")
        return render(environment, values_files=[values_file])


def secret_checksum(objects, name):
    annotations = objects[("Deployment", f"studyroom-{name}")]["spec"]["template"]["metadata"].get("annotations", {})
    return annotations.get("checksum/secret")


# Pods of the team1 MonitoringStack Prometheus (k8s/monitoring/monitoringstack.yaml).
PROMETHEUS_LABELS = {"app.kubernetes.io/name": "prometheus", "app.kubernetes.io/instance": "studypals"}


def peer_name(peer):
    """Name a NetworkPolicy peer. Any peer the chart is not meant to allow fails the test."""
    namespace = peer.get("namespaceSelector")
    pods = peer.get("podSelector")
    if namespace is None:
        labels = pods["matchLabels"]
        if labels == {"app": "studyroom-loadtest"}:
            return "k6"
        assert set(labels) == {"app", "component"} and labels["app"] == "studyroom", peer
        return labels["component"]
    if namespace == {"matchLabels": {"policy-group.network.openshift.io/ingress": ""}} and pods is None:
        return "router"
    assert namespace == {"matchLabels": {"kubernetes.io/metadata.name": "team1"}}, peer
    if pods == {"matchLabels": PROMETHEUS_LABELS}:
        return "prometheus"
    assert pods == {"matchExpressions": [{"key": "tekton.dev/pipelineRun", "operator": "Exists"}]}, peer
    return "tekton"


def network_paths(objects):
    """(receiving component, container port, sender) for every path the NetworkPolicies open."""
    paths = set()
    for (kind, name), policy in objects.items():
        if kind != "NetworkPolicy" or name == "studyroom-default-deny":
            continue
        component = policy["spec"]["podSelector"]["matchLabels"]["component"]
        ports = {port["name"]: port["containerPort"] for port in container(objects, component)["ports"]}
        for rule in policy["spec"]["ingress"]:
            for port in rule["ports"]:
                for peer in rule["from"]:
                    paths.add((component, ports[port["port"]], peer_name(peer)))
    return paths


class ChartTest(unittest.TestCase):
    def test_environment_resources_and_external_ownership(self):
        # Both environments' Secrets are sealed in Git (docs/SECRETS.md).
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
                    ("HorizontalPodAutoscaler", "studyroom-api"),
                    ("PodDisruptionBudget", "studyroom-api"),
                    # nginx proxies /admin/ to this Service, so it exists even when admin is disabled.
                    ("Service", "studyroom-admin"),
                    ("SealedSecret", "studyroom-secret"),
                }
                # NetworkPolicy (#98) and backups (#100) were verified in dev, then turned on in prod.
                expected |= {
                    ("NetworkPolicy", f"studyroom-{name}")
                    for name in ("default-deny", "web", "api", "vision", "postgres", "redis")
                } | {("CronJob", "studyroom-backup"), ("PersistentVolumeClaim", "studyroom-backup")}
                if environment == "dev":
                    expected |= {
                        (kind, "studyroom-admin")
                        for kind in ("Deployment", "ServiceAccount", "Role", "RoleBinding")
                    } | {("ConfigMap", "studyroom-k6-scripts"), ("NetworkPolicy", "studyroom-admin")}
                self.assertEqual(set(objects), expected)
                # Namespace comes from Helm/ArgoCD's destination, never hardcoded.
                self.assertTrue(all("namespace" not in item["metadata"] for item in objects.values()))

    def test_image_tags_drive_api_version_and_sha(self):
        for tag in ("abcdef1", "1234567"):
            with self.subTest(tag=tag):
                objects = render("dev", f"api.image.tag={tag}")
                api = container(objects, "api")
                self.assertEqual(api["image"], f"image-registry.openshift-image-registry.svc:5000/team1/studypals-api:{tag}")
                env = plain_env(api)
                self.assertEqual(env, {"APP_VERSION": tag, "GIT_SHA": tag})
                self.assertTrue(all(isinstance(value, str) for value in env.values()))
        objects = render("prod", "api.image.tag=v1.0", "api.gitSha=abcdef1234567")
        env = plain_env(container(objects, "api"))
        self.assertEqual(env, {"APP_VERSION": "v1.0", "GIT_SHA": "abcdef1234567"})
        config = objects[("ConfigMap", "studyroom-config")]["data"]
        self.assertNotIn("APP_VERSION", config)
        self.assertNotIn("GIT_SHA", config)

    def test_latest_does_not_claim_a_commit_sha(self):
        env = plain_env(container(render("dev", "api.image.tag=latest"), "api"))
        self.assertEqual(env, {"APP_VERSION": "latest", "GIT_SHA": "unknown"})

    def test_unquoted_numeric_tags_in_values_fail(self):
        cases = [("api", tag) for tag in ("1234567", "1234e56", "0123456")]
        cases += [(component, "1234567") for component in ("web", "vision", "admin", "postgres", "redis")]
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
                    env = plain_env(api)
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
        with_hpa = "api.pdb.minAvailable must be less than api.autoscaling.minReplicas"
        without_hpa = "api.pdb.minAvailable must be less than api.replicas"
        cases = (
            (("api.autoscaling.minReplicas=1",), with_hpa),
            (("api.pdb.minAvailable=2",), with_hpa),
            (("api.autoscaling.enabled=false", "api.replicas=1"), without_hpa),
            (("api.autoscaling.enabled=false", "api.pdb.minAvailable=2"), without_hpa),
        )
        for overrides, message in cases:
            with self.subTest(overrides=overrides):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", *overrides)
                self.assertIn(message, caught.exception.stderr)
        # While the HPA owns the replica count, api.replicas is not used.
        self.assertIn(("PodDisruptionBudget", "studyroom-api"), render("dev", "api.replicas=1"))
        for value in ("-1", "50%"):
            with self.subTest(minAvailable=value):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", f"api.pdb.minAvailable={value}")
                self.assertIn("api.pdb.minAvailable must be a non-negative integer", caught.exception.stderr)
        objects = render("dev", "api.autoscaling.enabled=false", "api.replicas=1", "api.pdb.minAvailable=0")
        self.assertEqual(objects[("PodDisruptionBudget", "studyroom-api")]["spec"]["minAvailable"], 0)
        objects = render("dev", "api.autoscaling.minReplicas=1", "api.pdb.enabled=false")
        self.assertNotIn(("PodDisruptionBudget", "studyroom-api"), objects)

    def test_redis_probe_does_not_put_password_in_cli_arguments(self):
        command = container(render(), "redis")["readinessProbe"]["exec"]["command"]
        self.assertIn('REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli ping', command[-1])
        self.assertNotIn("redis-cli -a", command[-1])

    def test_service_selectors_and_named_ports(self):
        objects = render()
        for name in ("web", "api", "vision", "admin", "postgres", "redis"):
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
        # Hand-made mode: sealed ciphertexts only decrypt under the name they were sealed for.
        objects = render("dev", "existingSecret=custom-secret", "sealedSecret.enabled=false")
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

    def test_api_reads_each_secret_key_explicitly(self):
        # envFrom secretRef would start api on application.yml defaults when a key is missing.
        api = container(render(), "api")
        references = {entry["name"]: entry["valueFrom"]["secretKeyRef"] for entry in api["env"] if "valueFrom" in entry}
        # Without envFrom, a key the chart does not list never reaches api (INTERNAL_API_TOKEN, #59).
        self.assertEqual(set(references), SECRET_KEYS | OPTIONAL_SECRET_KEYS)
        for name, reference in references.items():
            with self.subTest(key=name):
                self.assertEqual(reference["key"], name)
                self.assertEqual(reference.get("optional", False), name in OPTIONAL_SECRET_KEYS)
        self.assertEqual(api["envFrom"], [{"configMapRef": {"name": "studyroom-config"}}])

    def test_hand_made_secret_mode_renders_no_sealed_secret(self):
        objects = render("dev", "sealedSecret.enabled=false")
        self.assertNotIn("SealedSecret", {kind for kind, _ in objects})
        for name in ("api", "vision", "admin"):
            with self.subTest(component=name):
                self.assertIsNone(secret_checksum(objects, name))

    def test_sealed_secret_owns_existing_secret(self):
        encrypted = {key: f"AgB{key}" for key in SECRET_KEYS}
        objects = render_sealed(encrypted, existingSecret="custom-secret")
        sealed = objects[("SealedSecret", "custom-secret")]
        self.assertEqual(sealed["apiVersion"], "bitnami.com/v1alpha1")
        self.assertNotIn("namespace", sealed["metadata"])
        self.assertEqual(sealed["spec"]["encryptedData"], encrypted)
        self.assertEqual(sealed["spec"]["template"]["metadata"]["name"], "custom-secret")
        annotations = sealed["metadata"]["annotations"]
        # The Secret must be updated before the pods that read it roll.
        self.assertEqual(annotations["argocd.argoproj.io/sync-wave"], "-1")
        # Pruning the SealedSecret would delete the Secret through its owner reference.
        self.assertEqual(annotations["argocd.argoproj.io/sync-options"], "Prune=false")
        for name in ("api", "vision", "postgres", "redis"):
            with self.subTest(component=name):
                spec = container(objects, name)
                references = {entry["valueFrom"]["secretKeyRef"]["name"] for entry in spec["env"] if "valueFrom" in entry}
                self.assertEqual(references, {"custom-secret"})

    def test_environment_sealed_values_are_kubeseal_ciphertext(self):
        # A pasted plaintext value would be published in this public repository.
        for values_file in ("values.yaml", "values-dev.yaml", "values-prod.yaml"):
            values = yaml.safe_load((CHART / values_file).read_text(encoding="utf-8")) or {}
            # "encryptedData:" with nothing under it parses as None.
            encrypted = (values.get("sealedSecret") or {}).get("encryptedData") or {}
            for key, value in encrypted.items():
                with self.subTest(values_file=values_file, key=key):
                    self.assertIn(key, SECRET_KEYS | OPTIONAL_SECRET_KEYS)
                    # kubeseal output: version-prefixed base64 holding a 4096-bit RSA-wrapped session key.
                    self.assertRegex(value, r"^Ag[A-Za-z0-9+/]{600,}={0,2}$")

    def test_sealed_secret_requires_every_key(self):
        for missing in sorted(SECRET_KEYS):
            with self.subTest(missing=missing):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render_sealed({key: "AgB" for key in SECRET_KEYS - {missing}})
                self.assertIn(f"sealedSecret.encryptedData.{missing} is required", caught.exception.stderr)

    def test_sealed_secret_rejects_empty_and_unknown_keys(self):
        encrypted = {key: f"AgB{key}" for key in SECRET_KEYS}
        # Helm drops a key overridden with null, so it is reported as missing, never rendered empty.
        for value in ("", None):
            with self.subTest(value=value):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render_sealed({**encrypted, "REDIS_PASSWORD": value})
                self.assertIn("sealedSecret.encryptedData.REDIS_PASSWORD is required", caught.exception.stderr)
        # A misspelled key would otherwise become an extra key in the Secret.
        with self.assertRaises(subprocess.CalledProcessError) as caught:
            render_sealed({**encrypted, "JWT_SECRT": "AgBtypo"})
        self.assertIn("sealedSecret.encryptedData.JWT_SECRT is not a key of studyroom-secret", caught.exception.stderr)

    def test_sealed_secret_keeps_optional_internal_token(self):
        encrypted = {key: f"AgB{key}" for key in SECRET_KEYS}
        without = render_sealed(encrypted)[("SealedSecret", "studyroom-secret")]["spec"]["encryptedData"]
        self.assertNotIn("INTERNAL_API_TOKEN", without)
        with_token = render_sealed({**encrypted, "INTERNAL_API_TOKEN": "AgBtoken"})
        self.assertEqual(with_token[("SealedSecret", "studyroom-secret")]["spec"]["encryptedData"]["INTERNAL_API_TOKEN"], "AgBtoken")

    def test_sealed_key_changes_roll_only_the_pods_that_read_them(self):
        # Pods sharing a key roll together: api and vision verify the same JWT, admin calls api's
        # internal API with the same token. postgres and redis apply a new password only on their
        # own restart, so rolling api first would start pods with credentials they do not accept yet.
        rolls = {"JWT_SECRET": {"api", "vision"}, "INTERNAL_API_TOKEN": {"api", "admin"}}
        encrypted = {key: f"AgB{key}" for key in SECRET_KEYS | OPTIONAL_SECRET_KEYS}
        original = render_sealed(encrypted)
        for name in ("api", "vision", "admin"):
            with self.subTest(component=name):
                self.assertRegex(secret_checksum(original, name), r"^[0-9a-f]{64}$")
                self.assertEqual(secret_checksum(original, name), secret_checksum(render_sealed(encrypted), name))
        for key in sorted(SECRET_KEYS | OPTIONAL_SECRET_KEYS):
            changed = render_sealed({**encrypted, key: "AgBchanged"})
            for name in ("api", "vision", "admin"):
                with self.subTest(changed=key, component=name):
                    if name in rolls.get(key, set()):
                        self.assertNotEqual(secret_checksum(original, name), secret_checksum(changed, name))
                    else:
                        self.assertEqual(secret_checksum(original, name), secret_checksum(changed, name))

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
        for name in ("web", "api", "vision", "admin", "postgres", "redis"):
            spec = container(objects, name)
            self.assertTrue(spec["resources"]["requests"])
            self.assertTrue(spec["resources"]["limits"])
            security = spec["securityContext"]
            self.assertTrue(security["runAsNonRoot"])
            self.assertFalse(security["allowPrivilegeEscalation"])
            self.assertEqual(security["capabilities"]["drop"], ["ALL"])
            self.assertEqual(security["seccompProfile"]["type"], "RuntimeDefault")
            self.assertNotIn("runAsUser", security)

    def test_network_policy_opens_only_the_paths_the_app_uses(self):
        objects = render("dev")
        policies = {name: item for (kind, name), item in objects.items() if kind == "NetworkPolicy"}
        # NetworkPolicies add up, so everything is denied first and each path is opened on the receiving side.
        self.assertEqual(policies.pop("studyroom-default-deny")["spec"], {"podSelector": {}, "policyTypes": ["Ingress"]})
        for name, policy in policies.items():
            with self.subTest(policy=name):
                # Egress stays open: DNS, and admin's calls to the Kubernetes API and Prometheus.
                self.assertEqual(policy["spec"]["policyTypes"], ["Ingress"])
                labels = objects[("Deployment", name)]["spec"]["template"]["metadata"]["labels"]
                self.assertEqual(policy["spec"]["podSelector"], {"matchLabels": labels})
        self.assertEqual(network_paths(objects), {
            ("web", 8080, "router"), ("web", 8080, "k6"),
            # admin and the smoke test call /api/version in the cluster because the Route hides it.
            ("api", 8080, "web"), ("api", 8080, "admin"), ("api", 8080, "tekton"), ("api", 8081, "prometheus"),
            ("vision", 8000, "web"), ("vision", 8000, "prometheus"),
            ("admin", 8000, "web"),
            # The backup CronJob (#100) reads both databases over the network.
            ("postgres", 5432, "api"), ("postgres", 5432, "backup"),
            ("redis", 6379, "api"), ("redis", 6379, "backup"),
        })
        # The k6 peer is the label admin puts on its load test pods.
        self.assertIn('"app": "studyroom-loadtest"', (ROOT / "admin/loadtest.py").read_text(encoding="utf-8"))

    def test_network_policy_follows_admin_and_smoke_test_settings(self):
        # prod runs no admin, so neither admin nor its k6 Jobs get a path.
        # Tekton keeps its path in prod: CI checks /api/version there for M1 (docs/PRD.md).
        objects = render("prod")
        self.assertNotIn(("NetworkPolicy", "studyroom-admin"), objects)
        self.assertEqual(
            {sender for _, _, sender in network_paths(objects)},
            {"router", "web", "api", "tekton", "prometheus", "backup"},
        )
        no_smoke_test = render("dev", "networkPolicy.pipelineNamespace=")
        self.assertNotIn("tekton", {sender for _, _, sender in network_paths(no_smoke_test)})
        with tempfile.TemporaryDirectory() as directory:
            no_prometheus = Path(directory) / "no-prometheus.yaml"
            no_prometheus.write_text("networkPolicy:\n  prometheus: null\n")
            for case in ({"overrides": ["networkPolicy.prometheus.namespace="]}, {"values_files": [no_prometheus]}):
                with self.subTest(case=case), self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", *case.get("overrides", []), values_files=case.get("values_files", ()))
                self.assertIn("networkPolicy.prometheus.namespace is required", caught.exception.stderr)

    def test_network_policy_lets_prometheus_scrape_every_service_monitor(self):
        stack = yaml.safe_load((ROOT / "k8s/monitoring/monitoringstack.yaml").read_text(encoding="utf-8"))
        self.assertEqual(stack["metadata"]["namespace"], "team1")
        self.assertEqual(PROMETHEUS_LABELS["app.kubernetes.io/instance"], stack["metadata"]["name"])
        objects = render("dev")
        scraped = set()
        monitors = (ROOT / "k8s/monitoring/servicemonitors.yaml").read_text(encoding="utf-8")
        for monitor in yaml.safe_load_all(monitors):
            component = monitor["spec"]["selector"]["matchLabels"]["component"]
            service_ports = {port["name"]: port["targetPort"] for port in objects[("Service", f"studyroom-{component}")]["spec"]["ports"]}
            container_ports = {port["name"]: port["containerPort"] for port in container(objects, component)["ports"]}
            for endpoint in monitor["spec"]["endpoints"]:
                scraped.add((component, container_ports[service_ports[endpoint["port"]]]))
        opened = {(component, port) for component, port, sender in network_paths(objects) if sender == "prometheus"}
        self.assertEqual(opened, scraped)

    def test_backup_dumps_both_databases_with_the_server_images(self):
        objects = render("dev")
        cronjob = objects[("CronJob", "studyroom-backup")]["spec"]
        self.assertEqual((cronjob["schedule"], cronjob["timeZone"]), ("0 4 * * *", "Asia/Seoul"))
        # A slow backup never overlaps the next one on the single-node (EBS) volume.
        self.assertEqual(cronjob["concurrencyPolicy"], "Forbid")
        pod = cronjob["jobTemplate"]["spec"]["template"]
        # The NetworkPolicies of postgres and redis let exactly these labels in.
        self.assertEqual(pod["metadata"]["labels"], {"app": "studyroom", "component": "backup"})
        self.assertEqual(pod["spec"]["restartPolicy"], "Never")
        self.assertEqual(pod["spec"]["volumes"], [{"name": "backup", "persistentVolumeClaim": {"claimName": "studyroom-backup"}}])
        annotations = objects[("PersistentVolumeClaim", "studyroom-backup")]["metadata"]["annotations"]
        # Argo CD ignores Helm's keep policy: Prune=false keeps the backups when backup.enabled is turned off.
        self.assertEqual(annotations["argocd.argoproj.io/sync-options"], "Prune=false")
        config = objects[("ConfigMap", "studyroom-config")]["data"]
        expected_env = {
            "postgres": {"PGHOST": config["DB_HOST"], "PGPORT": config["DB_PORT"], "BACKUP_KEEP": "7"},
            "redis": {"REDIS_HOST": config["REDIS_HOST"], "REDIS_PORT": config["REDIS_PORT"], "BACKUP_KEEP": "7"},
        }
        expected_secret_keys = {
            "postgres": {"PGUSER": "POSTGRESQL_USER", "PGPASSWORD": "POSTGRESQL_PASSWORD", "PGDATABASE": "POSTGRESQL_DATABASE"},
            "redis": {"REDISCLI_AUTH": "REDIS_PASSWORD"},
        }
        # The chart does not run the Redis restore script, so nothing else would catch a syntax error in it.
        subprocess.run(["bash", "-n", str(CHART / "files/backup/redis-restore.sh")], check=True)
        containers = {item["name"]: item for item in pod["spec"]["containers"]}
        self.assertEqual(set(containers), {"postgres", "redis"})
        for name, backup in containers.items():
            with self.subTest(container=name):
                # The server's own image, so pg_dump and redis-cli match the server version.
                self.assertEqual(backup["image"], container(objects, name)["image"])
                script = CHART / f"files/backup/{name}.sh"
                subprocess.run(["bash", "-n", str(script)], check=True)
                self.assertEqual(backup["command"], ["/bin/bash", "-c"])
                self.assertEqual([arg.strip() for arg in backup["args"]], [script.read_text(encoding="utf-8").strip()])
                self.assertEqual(plain_env(backup), expected_env[name])
                references = {entry["name"]: entry["valueFrom"]["secretKeyRef"] for entry in backup["env"] if "valueFrom" in entry}
                self.assertEqual({env: ref["key"] for env, ref in references.items()}, expected_secret_keys[name])
                self.assertEqual({ref["name"] for ref in references.values()}, {"studyroom-secret"})
                self.assertEqual(backup["volumeMounts"], [{"name": "backup", "mountPath": "/backup"}])
                self.assertTrue(backup["resources"]["requests"])
                self.assertTrue(backup["resources"]["limits"])
                security = backup["securityContext"]
                self.assertTrue(security["runAsNonRoot"])
                self.assertFalse(security["allowPrivilegeEscalation"])
                self.assertEqual(security["capabilities"]["drop"], ["ALL"])
                self.assertEqual(security["seccompProfile"]["type"], "RuntimeDefault")
                self.assertNotIn("runAsUser", security)

    def test_backup_is_opt_in_and_validates_settings(self):
        # Off unless an environment turns it on (dev and prod do, #100).
        defaults = yaml.safe_load((CHART / "values.yaml").read_text(encoding="utf-8"))
        self.assertIs(defaults["backup"]["enabled"], False)
        no_backup = render("dev", "backup.enabled=false")
        self.assertFalse({key for key in no_backup if key[1] == "studyroom-backup"})
        self.assertNotIn("backup", {sender for _, _, sender in network_paths(no_backup)})
        objects = render("dev", "backup.keep=14", "backup.timeZone=", "backup.persistence.storageClass=gp3")
        cronjob = objects[("CronJob", "studyroom-backup")]["spec"]
        self.assertNotIn("timeZone", cronjob)
        for backup in cronjob["jobTemplate"]["spec"]["template"]["spec"]["containers"]:
            self.assertEqual(plain_env(backup)["BACKUP_KEEP"], "14")
        self.assertEqual(objects[("PersistentVolumeClaim", "studyroom-backup")]["spec"]["storageClassName"], "gp3")
        for value in ("0", "-1", "2.5", "abc"):
            with self.subTest(keep=value), self.assertRaises(subprocess.CalledProcessError) as caught:
                render("dev", f"backup.keep={value}")
            self.assertIn("backup.keep must be a positive integer", caught.exception.stderr)

    def test_admin_uses_its_own_secret_and_safe_defaults(self):
        objects = render("dev", "existingSecret=custom-secret")
        admin = container(objects, "admin")
        env = {entry["name"]: entry for entry in admin["env"]}
        for key in ("ADMIN_USERNAME", "ADMIN_PASSWORD", "ADMIN_SESSION_SECRET"):
            with self.subTest(key=key):
                reference = env[key]["valueFrom"]["secretKeyRef"]
                # The app secret (JWT_SECRET, DB/Redis passwords) is never exposed to the admin pod.
                self.assertEqual(reference, {"name": "studyroom-admin-secret", "key": key})
        self.assertEqual(env["APP_ENV"]["value"], "dev")
        self.assertEqual(env["ADMIN_ACTIONS_ENABLED"]["value"], "true")  # dev는 부하 버튼을 켠다
        self.assertNotIn("JWT_SECRET", env)
        # 앱 Secret에서는 내부 API 토큰 한 키만 받고, 없어도 파드는 뜬다 (#59)
        app_refs = [e["name"] for e in admin["env"] if e.get("valueFrom", {}).get("secretKeyRef", {}).get("name") == "custom-secret"]
        self.assertEqual(app_refs, ["INTERNAL_API_TOKEN"])
        self.assertEqual(
            env["INTERNAL_API_TOKEN"]["valueFrom"]["secretKeyRef"],
            {"name": "custom-secret", "key": "INTERNAL_API_TOKEN", "optional": True},
        )
        self.assertNotIn("envFrom", admin)
        self.assertRegex(admin["image"], r"/team1/studypals-admin:[0-9a-f]{7,40}$")
        disabled = {entry["name"]: entry.get("value") for entry in container(render("dev", "admin.actionsEnabled=false"), "admin")["env"]}
        self.assertEqual(disabled["ADMIN_ACTIONS_ENABLED"], "false")
        pod = objects[("Deployment", "studyroom-admin")]["spec"]
        self.assertEqual(pod["replicas"], 1)
        self.assertEqual(pod["template"]["spec"]["serviceAccountName"], "studyroom-admin")
        self.assertEqual(admin["readinessProbe"]["httpGet"]["path"], "/admin/healthz")

    def test_admin_role_is_least_privilege(self):
        objects = render("dev")
        rules = objects[("Role", "studyroom-admin")]["rules"]
        granted = {
            (group, resource, verb)
            for rule in rules
            for group in rule["apiGroups"]
            for resource in rule["resources"]
            for verb in rule["verbs"]
        }
        expected = {("", "pods", verb) for verb in ("get", "list", "watch", "delete")}
        expected |= {("", "pods/log", "get")}
        expected |= {("batch", "jobs", verb) for verb in ("get", "list", "watch", "create", "delete")}
        expected |= {("apps", "deployments", verb) for verb in ("get", "list", "watch", "patch")}
        expected |= {("autoscaling", "horizontalpodautoscalers", verb) for verb in ("get", "list", "watch")}
        self.assertEqual(granted, expected)
        binding = objects[("RoleBinding", "studyroom-admin")]
        self.assertEqual(binding["roleRef"], {"apiGroup": "rbac.authorization.k8s.io", "kind": "Role", "name": "studyroom-admin"})
        self.assertEqual(binding["subjects"], [{"kind": "ServiceAccount", "name": "studyroom-admin"}])

    def test_admin_load_buttons_use_mirrored_k6_and_chart_scripts(self):
        objects = render("dev")
        env = {entry["name"]: entry.get("value") for entry in container(objects, "admin")["env"]}
        self.assertEqual(env["K6_IMAGE"], "image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0")
        self.assertEqual(env["K6_SCRIPTS_CONFIGMAP"], "studyroom-k6-scripts")
        # Load goes straight to the web Service, not through the shared Router.
        self.assertEqual(env["LOADTEST_TARGET"], "http://studyroom-web:8080")
        scripts = objects[("ConfigMap", "studyroom-k6-scripts")]
        files = CHART / "files/k6"
        for name in ("students.js", "vision.js", "chat.js"):
            with self.subTest(script=name):
                expected = (files / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                self.assertEqual(scripts["data"][name].strip(), expected.strip())
        frame = base64.b64decode(scripts["binaryData"]["frame.jpg"])
        self.assertEqual(frame, (files / "frame.jpg").read_bytes())
        # vision rejects bodies over 64KB (VISION_MAX_IMAGE_BYTES).
        self.assertLess(len(frame), 64 * 1024)
        self.assertEqual(frame[:2], b"\xff\xd8")

    def test_admin_requires_environment_when_enabled(self):
        with self.assertRaises(subprocess.CalledProcessError) as caught:
            render("prod", "admin.enabled=true", "admin.environment=")
        self.assertIn("admin.environment is required", caught.exception.stderr)

    def test_dev_values_hold_four_app_image_tags_for_ci(self):
        # .tekton/push-main.yaml rewrites every 4-space "tag:" line and expects exactly four (web, api, vision, admin).
        lines = (CHART / "values-dev.yaml").read_text(encoding="utf-8").splitlines()
        tags = [line for line in lines if line.startswith("    tag: ")]
        self.assertEqual(len(tags), 4)
        self.assertEqual(len(set(tags)), 1)

    def test_autoscaling_controls_replica_ownership(self):
        for environment in ("dev", "prod"):
            objects = render(environment)
            for name, bounds in (("vision", (1, 4)), ("api", (2, 8))):
                with self.subTest(environment=environment, component=name):
                    # Without spec.replicas, Argo CD sync does not undo the HPA's scaling.
                    self.assertNotIn("replicas", objects[("Deployment", f"studyroom-{name}")]["spec"])
                    hpa = objects[("HorizontalPodAutoscaler", f"studyroom-{name}")]["spec"]
                    self.assertEqual(hpa["scaleTargetRef"]["name"], f"studyroom-{name}")
                    self.assertEqual((hpa["minReplicas"], hpa["maxReplicas"]), bounds)
                    self.assertEqual(hpa["metrics"][0]["resource"]["name"], "cpu")
                    self.assertEqual(hpa["metrics"][0]["resource"]["target"]["averageUtilization"], 70)
        objects = render(
            "dev", "vision.autoscaling.enabled=false", "vision.replicas=2",
            "api.autoscaling.enabled=false", "api.replicas=3", "route.enabled=false", "api.pdb.enabled=false",
        )
        for name, replicas in (("vision", 2), ("api", 3)):
            with self.subTest(component=name, autoscaling=False):
                self.assertNotIn(("HorizontalPodAutoscaler", f"studyroom-{name}"), objects)
                self.assertEqual(objects[("Deployment", f"studyroom-{name}")]["spec"]["replicas"], replicas)
        self.assertNotIn(("Route", "studyroom"), objects)
        self.assertNotIn(("PodDisruptionBudget", "studyroom-api"), objects)

    def test_api_autoscaling_rejects_invalid_bounds(self):
        not_integer = "api.autoscaling.minReplicas and api.autoscaling.maxReplicas must be integers"
        out_of_order = "api.autoscaling requires 1 <= minReplicas <= maxReplicas"
        cases = (
            ("api.autoscaling.minReplicas=abc", not_integer),
            ("api.autoscaling.maxReplicas=2.5", not_integer),
            ("api.autoscaling.minReplicas=0", out_of_order),
            ("api.autoscaling.minReplicas=9", out_of_order),
        )
        for override, message in cases:
            with self.subTest(override=override):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    # PDB off so its minReplicas check cannot fail first.
                    render("dev", "api.pdb.enabled=false", override)
                self.assertIn(message, caught.exception.stderr)
        hpa = render("dev", "api.autoscaling.minReplicas=3", "api.autoscaling.maxReplicas=3")[("HorizontalPodAutoscaler", "studyroom-api")]
        self.assertEqual((hpa["spec"]["minReplicas"], hpa["spec"]["maxReplicas"]), (3, 3))

    def test_api_autoscaling_fits_postgres_connection_budget(self):
        # Each API pod opens up to maximum-pool-size connections. At maxReplicas a rolling update
        # adds maxSurge more pods. PostgreSQL keeps 3 of max_connections (sclorg image default 100)
        # for superusers (superuser_reserved_connections). Terminating pods are not counted: in dev a
        # terminating pod released its pool in ~6s, before the next surge pod opened one (~12s) (#36).
        config = yaml.safe_load((ROOT / "api/src/main/resources/application.yml").read_text(encoding="utf-8"))
        pool = config["spring"]["datasource"]["hikari"]["maximum-pool-size"]
        for environment in ("dev", "prod"):
            with self.subTest(environment=environment):
                objects = render(environment)
                postgres_env = {entry["name"]: entry.get("value") for entry in container(objects, "postgres")["env"]}
                max_connections = int(postgres_env.get("POSTGRESQL_MAX_CONNECTIONS", 100))
                max_replicas = objects[("HorizontalPodAutoscaler", "studyroom-api")]["spec"]["maxReplicas"]
                surge = objects[("Deployment", "studyroom-api")]["spec"]["strategy"]["rollingUpdate"]["maxSurge"]
                if isinstance(surge, str) and surge.endswith("%"):
                    # Kubernetes rounds a percentage maxSurge up.
                    surge = math.ceil(max_replicas * int(surge[:-1]) / 100)
                self.assertLessEqual((max_replicas + surge) * pool, max_connections - 3)

    def test_environment_overrides(self):
        objects = render("prod", "route.host=studypals.example.com", "web.image.tag=abcdef1", "api.resources.requests.cpu=500m")
        self.assertEqual(objects[("Route", "studyroom")]["spec"]["host"], "studypals.example.com")
        self.assertTrue(container(objects, "web")["image"].endswith(":abcdef1"))
        self.assertEqual(container(objects, "api")["resources"]["requests"]["cpu"], "500m")


if __name__ == "__main__":
    unittest.main()
