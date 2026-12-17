#!/usr/bin/env python3
"""채팅 비교 측정(chat-run.sh)의 시간대별 서버 지표를 team1 Prometheus에서 읽는다 (Grafana가 읽는 같은 값).

usage: chat-prom.py --date 2026-12-16 chat-poll chat-ws chat-switch
  각 태그의 `<태그>-timeline.tsv` 첫 줄 · 마지막 줄 UTC 시각을 측정 구간으로 쓴다 (OUT_DIR 기본 docs/measurements/after).
  Prometheus 주소는 PROM_URL (기본 http://localhost:19090). 로컬에서는 이렇게 연결한다:
    oc -n team1 port-forward svc/studypals-prometheus 19090:9090
  결과는 표준 출력에 JSON으로 낸다.

주의
  - 카운터는 `increase()`라서, 구간 중간에 새로 뜬 api 파드(HPA)의 첫 증가분은 조금 빠질 수 있다 (근사값).
  - 정상 상태 값은 구간 시작 후 STEADY_FROM ~ STEADY_TO초 사이다 (늘리는 시간 60초가 지나 학생이 모두 들어온 뒤).
  - 이 도구는 읽기 전용이다.
"""
import argparse
import datetime
import json
import os
import statistics
import sys
import urllib.parse
import urllib.request

PROM = os.environ.get("PROM_URL", "http://localhost:19090")
OUT_DIR = os.environ.get("OUT_DIR", "docs/measurements/after")
NS = os.environ.get("K8S_NAMESPACE", "team1-dev")
STEADY_FROM, STEADY_TO = 100, 240  # 시작 후 초
STEP = 15
API = f'job="studyroom-api",namespace="{NS}"'
HEARTBEAT = "/api/rooms/{rid}/heartbeat"
CHAT = "/api/rooms/{rid}/chat"


def get(path, **params):
    url = f"{PROM}{path}?{urllib.parse.urlencode(params)}"
    with urllib.request.urlopen(url, timeout=30) as res:
        body = json.load(res)
    if body.get("status") != "success":
        raise RuntimeError(body)
    return body["data"]["result"]


def instant(expr, at):
    result = get("/api/v1/query", query=expr, time=at)
    return {tuple(sorted((k, v) for k, v in r["metric"].items())): float(r["value"][1]) for r in result}


def scalar(expr, at):
    values = [v for v in instant(expr, at).values() if v == v]  # NaN(데이터 없음)은 뺀다
    return values[0] if values else None


def series(expr, start, end):
    result = get("/api/v1/query_range", query=expr, start=start, end=end, step=STEP)
    if not result:
        return []
    return [(float(t), float(v)) for t, v in result[0]["values"] if v != "NaN"]


def stats(points, t0, lo=None, hi=None):
    values = [v for t, v in points if lo is None or (t0 + lo <= t <= t0 + hi)]
    if not values:
        return None
    return {"max": max(values), "mean": statistics.fmean(values)}


def window(tag, date):
    rows = [line.rstrip("\n").split("\t") for line in open(f"{OUT_DIR}/{tag}-timeline.tsv", encoding="utf-8")][1:]

    def epoch(hms):
        return datetime.datetime.fromisoformat(f"{date}T{hms}+00:00").timestamp()

    start, end = epoch(rows[0][1]), epoch(rows[-1][1])
    if end < start:  # 자정을 넘긴 경우
        end += 86400
    return start, end


def summarize(tag, date):
    t0, t1 = window(tag, date)
    span = int(t1 - t0) + STEP  # 끝 시각까지 + 마지막 확인 간격
    at = t1 + STEP
    rng = f"{span}s"
    out = {"tag": tag, "startUtc": datetime.datetime.fromtimestamp(t0, datetime.timezone.utc).isoformat(), "seconds": int(t1 - t0)}
    # 카운터 증가분 (구간 전체)
    out["wsBytes"] = {
        d: scalar(f'sum(increase(studypals_room_chat_ws_bytes_total{{{API},direction="{d}"}}[{rng}]))', at)
        for d in ("in", "out")
    }
    out["wsMessages"] = {
        d: scalar(f'sum(increase(studypals_room_chat_ws_messages_total{{{API},direction="{d}"}}[{rng}]))', at)
        for d in ("in", "out")
    }
    out["delivered"] = {
        dict(k).get("transport"): v
        for k, v in instant(f"sum by (transport) (increase(studypals_room_chat_delivered_total{{{API}}}[{rng}]))", at).items()
    }
    out["chatSent"] = scalar(f"sum(increase(studypals_room_chat_sent_total{{{API}}}[{rng}]))", at)
    out["httpRequests"] = {
        dict(k).get("uri"): v
        for k, v in instant(
            f'sum by (uri) (increase(http_server_requests_seconds_count{{{API},uri=~"{HEARTBEAT.replace("{", ".").replace("}", ".")}|{CHAT.replace("{", ".").replace("}", ".")}|/api/ws/chat"}}[{rng}]))', at
        ).items()
    }
    # 구간 전체 서버 응답 시간 p95 (1분 창이 아니라 구간 누적 분포)
    for name, uri in (("heartbeatP95Ms", HEARTBEAT), ("chatPostP95Ms", CHAT)):
        q = (
            f'histogram_quantile(0.95, sum by (le) (increase(http_server_requests_seconds_bucket{{{API},uri="{uri}"}}[{rng}])))'
        )
        v = scalar(q, at)
        out[name] = round(v * 1000, 1) if v is not None else None
    out["handshakeRejected"] = {
        dict(k).get("reason"): v
        for k, v in instant(
            f"sum by (reason) (increase(studypals_room_chat_ws_handshake_rejected_total{{{API}}}[{rng}]))", at
        ).items()
        if v
    }
    out["wsClosed"] = {
        dict(k).get("reason"): v
        for k, v in instant(f"sum by (reason) (increase(studypals_room_chat_ws_closed_total{{{API}}}[{rng}]))", at).items()
        if v
    }
    # 시간 흐름 지표: 구간 최댓값과 정상 상태 평균
    heap = series(f'max(sum by (pod) (jvm_memory_used_bytes{{{API},area="heap"}}))', t0, t1)
    cpu = series(f"sum(rate(process_cpu_time_ns_total{{{API}}}[1m])) / 1e9", t0, t1)
    pods = series(f"count(up{{{API}}})", t0, t1)
    cpu_per_pod = series(f"avg(rate(process_cpu_time_ns_total{{{API}}}[1m])) / 1e9", t0, t1)
    threads = series(f"max(jvm_threads_live_threads{{{API}}})", t0, t1)
    out["heapMaxPodMiB"] = {k: round(v / 1048576, 1) for k, v in (stats(heap, t0, STEADY_FROM, STEADY_TO) or {}).items()}
    out["cpuCoresTotal"] = {k: round(v, 2) for k, v in (stats(cpu, t0, STEADY_FROM, STEADY_TO) or {}).items()}
    out["cpuCoresPerPod"] = {k: round(v, 3) for k, v in (stats(cpu_per_pod, t0, STEADY_FROM, STEADY_TO) or {}).items()}
    out["threadsMaxPod"] = {k: round(v, 0) for k, v in (stats(threads, t0, STEADY_FROM, STEADY_TO) or {}).items()}
    out["apiPods"] = {"start": pods[0][1] if pods else None, "max": max(v for _, v in pods) if pods else None}
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--date", required=True, help="측정 날짜(UTC) YYYY-MM-DD")
    parser.add_argument("tags", nargs="+")
    args = parser.parse_args()
    print(json.dumps([summarize(tag, args.date) for tag in args.tags], ensure_ascii=False, indent=2))


if __name__ == "__main__":
    sys.exit(main())
