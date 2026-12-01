"""API listener and Kubernetes named-port consistency."""
import subprocess
import unittest

from test_chart import container, render


class ApiPortTest(unittest.TestCase):
    def test_listener_and_service_target_follow_config_port(self):
        objects = render("dev", "config.PORT=9090")
        self.assertEqual(objects[("ConfigMap", "studyroom-config")]["data"]["PORT"], "9090")
        ports = {entry["name"]: entry["containerPort"] for entry in container(objects, "api")["ports"]}
        self.assertEqual(ports, {"http": 9090, "actuator": 8081})
        service = objects[("Service", "studyroom-api")]
        http = next(entry for entry in service["spec"]["ports"] if entry["name"] == "http")
        self.assertEqual(http["port"], 8080)  # nginx keeps its stable Service port.
        self.assertEqual(http["targetPort"], "http")
        self.assertEqual(ports[http["targetPort"]], 9090)

    def test_invalid_and_actuator_conflicting_ports_fail(self):
        for port in ("0", "-1", "65536", "8081", "not-a-port", "9090.5"):
            with self.subTest(port=port):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    render("dev", f"config.PORT={port}")
                self.assertIn("config.PORT must be an integer from 1 to 65535", caught.exception.stderr)


if __name__ == "__main__":
    unittest.main()
