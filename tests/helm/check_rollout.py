"""Read-only HTTPS checks; run in parallel with a dev Helm upgrade."""
import argparse
import json
from pathlib import Path
import subprocess
import time
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--namespace", default="team1-dev")
    parser.add_argument("--duration", type=float, default=80)
    parser.add_argument("--interval", type=float, default=0.5)
    parser.add_argument("--timeout", type=float, default=5)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if min(args.duration, args.interval, args.timeout) <= 0:
        parser.error("duration, interval and timeout must be positive")

    host = subprocess.check_output([
        "oc", "get", "route", "studyroom", "-n", args.namespace,
        "-o", "jsonpath={.spec.host}",
    ], text=True).strip()
    if not host:
        parser.error("studyroom Route has no host")
    counts = {
        path: {"requests": 0, "failures": 0, "max_latency_ms": 0}
        for path in ("/", "/api/healthz")
    }
    errors = []
    started = time.monotonic()
    while time.monotonic() - started < args.duration:
        for path, count in counts.items():
            count["requests"] += 1
            request_started = time.monotonic()
            stage = "connect"
            try:
                with urllib.request.urlopen("https://" + host + path, timeout=args.timeout) as response:
                    stage = "read"
                    body = response.read()
                    assert response.status == 200, response.status
                    if path.endswith("healthz"):
                        assert json.loads(body)["ok"] is True
            except Exception as exc:
                count["failures"] += 1
                errors.append({
                    "path": path, "stage": stage, "error": type(exc).__name__,
                    "elapsed_seconds": round(time.monotonic() - started, 3),
                })
            finally:
                latency = round((time.monotonic() - request_started) * 1000, 1)
                count["max_latency_ms"] = max(count["max_latency_ms"], latency)
        time.sleep(args.interval)
    result = {
        "namespace": args.namespace,
        "duration_seconds": round(time.monotonic() - started, 3),
        "counts": counts,
        "errors": errors,
    }
    report = json.dumps(result, indent=2)
    if args.output:
        args.output.write_text(report + "\n")
    print(report)
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
