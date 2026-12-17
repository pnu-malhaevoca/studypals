#!/usr/bin/env python3
"""[비전 폭증] 측정(vision-run.sh)의 판정 처리량 · 지연 · 파드별 트래픽을 team1 Prometheus에서 읽는다 (S3-7).

usage: vision-prom.py --date 2026-12-17 vision
  `<태그>-timeline.tsv` 첫 줄 · 마지막 줄 UTC 시각을 구간으로 쓴다 (OUT_DIR 기본 docs/measurements/after).
  Prometheus 주소는 PROM_URL (기본 http://localhost:19090). 로컬에서는 이렇게 연결한다:
    oc -n team1 port-forward svc/studypals-prometheus 19090:9090
  결과는 표준 출력에 TSV로 낸다: UTC, 판정 처리량(초당), 판정 p95(ms), vision 파드 중 가장 큰 메모리(RSS, MiB),
  결과별 처리량, 파드별 처리량.

주의
  - 값은 모두 1분 창(`rate[1m]`)이라 실제 변화보다 최대 1분 늦게 따라온다.
  - 판정 지연은 vision 서버 안에서 잰 값이다(`vision_detect_duration_seconds`). nginx · 네트워크 시간은 k6 로그를 본다.
    히스토그램 구간이 기본값(…0.1 · 0.25 · 0.5 · 0.75초…)이라 p95는 구간 안을 직선으로 나눈 근삿값이다.
  - 이 도구는 읽기 전용이다.
"""
import argparse
import datetime
import json
import os
import urllib.parse
import urllib.request

PROM = os.environ.get("PROM_URL", "http://localhost:19090")
OUT_DIR = os.environ.get("OUT_DIR", "docs/measurements/after")
NS = os.environ.get("K8S_NAMESPACE", "team1-dev")
STEP = 15
SEL = f'namespace="{NS}"'


def query_range(expr, start, end):
    params = {"query": expr, "start": start, "end": end, "step": STEP}
    url = f"{PROM}/api/v1/query_range?{urllib.parse.urlencode(params)}"
    with urllib.request.urlopen(url, timeout=30) as res:
        body = json.load(res)
    if body.get("status") != "success":
        raise RuntimeError(body)
    return body["data"]["result"]


def series(expr, start, end, label=None):
    """{라벨 값: {시각: 값}}. label이 없으면 키는 ''."""
    out = {}
    for item in query_range(expr, start, end):
        key = item["metric"].get(label, "") if label else ""
        out[key] = {int(float(t)): float(v) for t, v in item["values"]}
    return out


def window(date, tag):
    with open(os.path.join(OUT_DIR, f"{tag}-timeline.tsv"), encoding="utf-8") as f:
        rows = [line.split("\t") for line in f.read().splitlines()[1:] if line.strip()]
    first, last = rows[0][1], rows[-1][1]
    to_ts = lambda hms: int(datetime.datetime.fromisoformat(f"{date}T{hms}+00:00").timestamp())
    start, end = to_ts(first), to_ts(last)
    if end < start:  # 자정(UTC)을 넘긴 경우
        end += 86400
    # query_range 결과 시각은 start부터 STEP 간격이라, 표의 시각과 맞도록 STEP 배수로 맞춘다
    return start - start % STEP, end


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--date", required=True, help="측정 시작 날짜 (UTC, YYYY-MM-DD)")
    parser.add_argument("tag")
    args = parser.parse_args()
    start, end = window(args.date, args.tag)

    total = series(f"sum(rate(vision_detect_requests_total{{{SEL}}}[1m]))", start, end).get("", {})
    p95 = series(
        f"histogram_quantile(0.95, sum by (le) (rate(vision_detect_duration_seconds_bucket{{{SEL}}}[1m])))",
        start, end,
    ).get("", {})
    rss = series(
        f'max(process_resident_memory_bytes{{{SEL},pod=~"studyroom-vision-.*"}}) / 1048576', start, end
    ).get("", {})
    by_outcome = series(f"sum by (outcome) (rate(vision_detect_requests_total{{{SEL}}}[1m]))", start, end, "outcome")
    by_pod = series(f"sum by (pod) (rate(vision_detect_requests_total{{{SEL}}}[1m]))", start, end, "pod")

    outcomes = sorted(by_outcome)
    pods = sorted(by_pod, key=lambda p: min((t for t, v in by_pod[p].items() if v > 0), default=end))
    print("\t".join(["utc", "rps", "p95ms", "rss_mib_max"] + [f"rps_{o}" for o in outcomes] + [f"rps_pod_{p.rsplit('-', 1)[-1]}" for p in pods]))
    for ts in range(start, end + 1, STEP):
        if ts not in total and ts not in p95:
            continue
        utc = datetime.datetime.fromtimestamp(ts, datetime.timezone.utc).strftime("%H:%M:%S")
        fmt = lambda v, k=1: "-" if v is None else str(round(v, k))
        p = p95.get(ts)
        row = [utc, fmt(total.get(ts)), "-" if p is None or p != p else str(round(p * 1000)), fmt(rss.get(ts), 0)]
        row += [fmt(by_outcome[o].get(ts)) for o in outcomes]
        row += [fmt(by_pod[pd].get(ts)) for pd in pods]
        print("\t".join(row))


if __name__ == "__main__":
    main()
