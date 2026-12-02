"""Explicit Git SHA values must survive Helm YAML parsing unchanged."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_chart import container, render


def environment(objects):
    return {entry["name"]: entry["value"] for entry in container(objects, "api")["env"]}


class GitShaTest(unittest.TestCase):
    def test_unquoted_numeric_and_boolean_git_sha_values_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "git-sha.yaml"
            for sha in ("1234567", "0123456", "1234e56", "0", "false"):
                with self.subTest(sha=sha):
                    path.write_text(f'api:\n  image:\n    tag: "v1.0"\n  gitSha: {sha}\n')
                    with self.assertRaises(subprocess.CalledProcessError) as caught:
                        render(values_files=[path])
                    self.assertIn("api.gitSha must be a quoted string", caught.exception.stderr)

    def test_quoted_git_sha_values_are_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "git-sha.yaml"
            for sha in ("abcdef1234567", "1234567", "0123456", "1234e56"):
                with self.subTest(sha=sha):
                    path.write_text(f'api:\n  image:\n    tag: "v1.0"\n  gitSha: "{sha}"\n')
                    self.assertEqual(environment(render(values_files=[path])), {"APP_VERSION": "v1.0", "GIT_SHA": sha})

    def test_empty_and_null_git_sha_use_image_tag(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "git-sha.yaml"
            for value in ('""', "null"):
                with self.subTest(value=value):
                    path.write_text(f'api:\n  image:\n    tag: "abcdef1"\n  gitSha: {value}\n')
                    self.assertEqual(environment(render(values_files=[path]))["GIT_SHA"], "abcdef1")


if __name__ == "__main__":
    unittest.main()
