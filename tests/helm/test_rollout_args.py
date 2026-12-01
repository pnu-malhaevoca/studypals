"""Reject invalid timing arguments and never pass an unmeasured service."""
from contextlib import redirect_stderr, redirect_stdout
import io
import itertools
import json
import sys
import unittest
from unittest.mock import patch

import check_rollout


class RolloutArgumentsTest(unittest.TestCase):
    def test_nonfinite_and_nonpositive_arguments_fail_before_cluster_access(self):
        for option in ("duration", "interval", "timeout"):
            for value in ("nan", "inf", "-inf", "0", "-1"):
                with self.subTest(option=option, value=value):
                    error_output = io.StringIO()
                    with (
                        patch.object(sys, "argv", ["check_rollout.py", f"--{option}={value}"]),
                        patch("check_rollout.subprocess.check_output") as get_route,
                        patch("check_rollout.urllib.request.urlopen") as get_url,
                        redirect_stderr(error_output),
                    ):
                        with self.assertRaises(SystemExit) as caught:
                            check_rollout.main()
                    self.assertEqual(caught.exception.code, 2)
                    self.assertIn("finite and positive", error_output.getvalue())
                    get_route.assert_not_called()
                    get_url.assert_not_called()

    def test_short_duration_measures_both_endpoints(self):
        output = io.StringIO()
        clock = itertools.count(step=1)
        with (
            patch.object(sys, "argv", ["check_rollout.py", "--duration=0.000001"]),
            patch("check_rollout.subprocess.check_output", return_value="example.test"),
            patch("check_rollout.time.monotonic", side_effect=lambda: next(clock)),
            patch("check_rollout.time.sleep"),
            patch("check_rollout.check_request", return_value=None) as probe,
            redirect_stdout(output),
        ):
            self.assertEqual(check_rollout.main(), 0)
        report = json.loads(output.getvalue())
        self.assertEqual(probe.call_count, 2)
        self.assertTrue(all(item["requests"] == 1 for item in report["counts"].values()))
        self.assertEqual(report["errors"], [])


if __name__ == "__main__":
    unittest.main()
