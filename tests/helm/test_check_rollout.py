"""Failure reporting contracts for the read-only rollout monitor."""
from contextlib import redirect_stdout
import io
import itertools
import json
import sys
import unittest
from unittest.mock import MagicMock, patch
import urllib.error

import check_rollout


def response(body=b'{"ok": true}', status=200):
    result = MagicMock()
    result.__enter__.return_value = result
    result.status = status
    result.read.return_value = body
    return result


class RolloutCheckTest(unittest.TestCase):
    def test_http_error_records_response_status_and_message(self):
        for status in (502, 503):
            with self.subTest(status=status):
                error = urllib.error.HTTPError("https://example.test/", status, "upstream unavailable", {}, None)
                with patch("check_rollout.urllib.request.urlopen", side_effect=error):
                    failure = check_rollout.check_request("example.test", "/", 5)
                self.assertEqual(failure["stage"], "response")
                self.assertEqual(failure["status_code"], status)
                self.assertEqual(failure["error"], "HTTPError")
                self.assertIn("upstream unavailable", failure["message"])

    def test_request_error_preserves_message(self):
        with patch("check_rollout.urllib.request.urlopen", side_effect=urllib.error.URLError("DNS lookup failed")):
            failure = check_rollout.check_request("example.test", "/", 5)
        self.assertEqual(failure["stage"], "request")
        self.assertIn("DNS lookup failed", failure["message"])
        self.assertNotIn("status_code", failure)

    def test_body_timeout_keeps_response_status(self):
        result = response()
        result.read.side_effect = TimeoutError("body read timed out")
        with patch("check_rollout.urllib.request.urlopen", return_value=result):
            failure = check_rollout.check_request("example.test", "/", 5)
        self.assertEqual(failure["stage"], "read")
        self.assertEqual(failure["status_code"], 200)
        self.assertIn("body read timed out", failure["message"])

    def test_valid_root_and_health_responses_pass(self):
        for path, body in (("/", b"<html>OK</html>"), ("/api/healthz", b'{"ok": true}')):
            with self.subTest(path=path):
                with patch("check_rollout.urllib.request.urlopen", return_value=response(body)):
                    self.assertIsNone(check_rollout.check_request("example.test", path, 5))

    def test_invalid_health_payloads_fail_even_with_http_200(self):
        for body in (b'{"ok": false}', b"{}", b'{"ok": "true"}', b"[]", b"not json"):
            with self.subTest(body=body):
                with patch("check_rollout.urllib.request.urlopen", return_value=response(body)):
                    failure = check_rollout.check_request("example.test", "/api/healthz", 5)
                self.assertEqual(failure["stage"], "validate")
                self.assertEqual(failure["status_code"], 200)
                self.assertTrue(failure["message"])

    def test_unexpected_success_status_fails_explicitly(self):
        with patch("check_rollout.urllib.request.urlopen", return_value=response(status=204)):
            failure = check_rollout.check_request("example.test", "/", 5)
        self.assertEqual(failure["stage"], "response")
        self.assertEqual(failure["status_code"], 204)
        self.assertIn("expected HTTP 200", failure["message"])

    def test_main_counts_failures_and_returns_nonzero(self):
        output = io.StringIO()
        clock = itertools.count(step=0.1)
        failure = {"stage": "response", "error": "HTTPError", "status_code": 502, "message": "Bad Gateway"}
        with (
            patch.object(sys, "argv", ["check_rollout.py", "--duration", "1"]),
            patch("check_rollout.subprocess.check_output", return_value="example.test"),
            patch("check_rollout.time.monotonic", side_effect=lambda: next(clock)),
            patch("check_rollout.time.sleep"),
            patch("check_rollout.check_request", side_effect=lambda host, path, timeout: failure if path == "/" else None),
            redirect_stdout(output),
        ):
            self.assertEqual(check_rollout.main(), 1)
        report = json.loads(output.getvalue())
        self.assertGreater(report["counts"]["/"]["requests"], 0)
        self.assertEqual(report["counts"]["/"]["requests"], report["counts"]["/"]["failures"])
        self.assertEqual(report["counts"]["/api/healthz"]["failures"], 0)
        self.assertTrue(all(item["status_code"] == 502 for item in report["errors"]))


if __name__ == "__main__":
    unittest.main()
