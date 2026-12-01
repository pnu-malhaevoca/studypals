"""Read-only HTTPS checks; run in parallel with a dev Helm upgrade."""
import argparse
import json
import math
from pathlib import Path
import subprocess
import time
import urllib.error
import urllib.request


def check_request(host, path, timeout):
    # urlopen includes connection setup and response headers, not just connect().
    stage = "request"
    status_code = None
    try:
        with urllib.request.urlopen("https://" + host + path, timeout=timeout) as response:
            stage = "response"
            status_code = response.status
            if status_code != 200:
                raise ValueError(f"expected HTTP 200, received {status_code}")
            stage = "read"
            body = response.read()
            if path.endswith("healthz"):
                stage = "validate"
                payload = json.loads(body)
                if not isinstance(payload, dict) or payload.get("ok") is not True:
                    raise ValueError("health response must contain ok: true")
    except urllib.error.HTTPError as exc:
        failure = {
            "stage": "response", "error": type(exc).__name__,
            "status_code": exc.code, "message": str(exc),
        }
        exc.close()
        return failure
    except Exception as exc:
        failure = {"stage": stage, "error": type(exc).__name__, "message": str(exc)}
        if status_code is not None:
            failure["status_code"] = status_code
        return failure
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--namespace", default="team1-dev")
    parser.add_argument("--duration", type=float, default=80)
    parser.add_argument("--interval", type=float, default=0.5)
    parser.add_argument("--timeout", type=float, default=5)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if any(not math.isfinite(value) or value <= 0 for value in (args.duration, args.interval, args.timeout)):
        parser.error("duration, interval and timeout must be finite and positive")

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
    # A valid short duration must still produce a measurement for each endpoint.
    first_pass = True
    while first_pass or time.monotonic() - started < args.duration:
        first_pass = False
        for path, count in counts.items():
            count["requests"] += 1
            request_started = time.monotonic()
            try:
                failure = check_request(host, path, args.timeout)
                if failure is not None:
                    count["failures"] += 1
                    errors.append({
                        "path": path, **failure,
                        "elapsed_seconds": round(time.monotonic() - started, 3),
                    })
            finally:
                latency = round((time.monotonic() - request_started) * 1000, 1)
                count["max_latency_ms"] = max(count["max_latency_ms"], latency)
        remaining = args.duration - (time.monotonic() - started)
        if remaining > 0:
            time.sleep(min(args.interval, remaining))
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
