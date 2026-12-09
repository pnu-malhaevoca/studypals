"""status.py · prometheus.py · kube.py 테스트 (외부 호출은 httpx.MockTransport로 대신한다)."""
import asyncio
import json
from pathlib import Path

import httpx
import pytest

from kube import KubeClient
from prometheus import PrometheusClient, app_queries
from status import StatusCollector, summarize_deployment, summarize_hpa

NAMESPACE = "team1-dev"


def deployment(name: str, *, desired=2, ready=2, updated=2, available=2, replicas=None, generation=3, observed=3, tag="abc1234"):
    return {
        "metadata": {"name": f"studyroom-{name}", "generation": generation},
        "spec": {
            "replicas": desired,
            "template": {"spec": {"containers": [{"image": f"image-registry.openshift-image-registry.svc:5000/team1/studypals-{name}:{tag}"}]}},
        },
        "status": {
            "observedGeneration": observed,
            "replicas": desired if replicas is None else replicas,
            "updatedReplicas": updated,
            "readyReplicas": ready,
            "availableReplicas": available,
            "conditions": [
                {"type": "Available", "reason": "MinimumReplicasAvailable", "lastUpdateTime": "2026-12-08T01:00:00Z"},
                {"type": "Progressing", "reason": "NewReplicaSetAvailable", "lastUpdateTime": f"2026-12-08T0{len(name)}:00:00Z"},
            ],
        },
    }


def hpa(target: str, *, current=3, desired=4, cpu=85):
    return {
        "spec": {
            "scaleTargetRef": {"kind": "Deployment", "name": f"studyroom-{target}"},
            "minReplicas": 2,
            "maxReplicas": 8,
            "metrics": [{"type": "Resource", "resource": {"name": "cpu", "target": {"type": "Utilization", "averageUtilization": 70}}}],
        },
        "status": {
            "currentReplicas": current,
            "desiredReplicas": desired,
            "currentMetrics": [{"type": "Resource", "resource": {"name": "cpu", "current": {"averageUtilization": cpu}}}],
        },
    }


def test_summarize_finished_deployment() -> None:
    summary = summarize_deployment(deployment("api"))
    assert summary == {
        "desired": 2, "ready": 2, "updated": 2, "available": 2,
        "rollingOut": False, "image": "abc1234", "lastRolloutAt": "2026-12-08T03:00:00Z",
    }


@pytest.mark.parametrize(
    "overrides",
    [
        {"observed": 2},  # 컨트롤러가 새 스펙을 아직 안 봤다
        {"updated": 1},  # 새 버전 파드가 덜 떴다
        {"replicas": 3},  # 옛 파드가 남아 있다
        {"available": 1},  # 새 파드가 아직 준비 안 됐다
    ],
)
def test_summarize_rolling_deployment(overrides) -> None:
    assert summarize_deployment(deployment("api", **overrides))["rollingOut"] is True


def test_summarize_hpa() -> None:
    assert summarize_hpa(hpa("api")) == {"min": 2, "max": 8, "current": 3, "desired": 4, "cpuCurrent": 85, "cpuTarget": 70}


def test_summarize_hpa_without_metrics_yet() -> None:
    item = hpa("api")
    item["status"] = {"currentReplicas": 2, "desiredReplicas": 2}
    assert summarize_hpa(item)["cpuCurrent"] is None


def test_app_queries_filter_by_namespace_and_job() -> None:
    queries = app_queries(NAMESPACE)
    assert set(queries) == {"activeUsers", "rps", "heartbeatP95Seconds", "errorRate", "wsConnections", "wsAbnormalPerMin"}
    for expr in queries.values():
        assert f'namespace="{NAMESPACE}"' in expr
        assert 'job="studyroom-api"' in expr


def prometheus_handler(values: dict[str, str]):
    """쿼리에 들어 있는 지표 이름으로 응답을 고른다. 값이 None이면 빈 결과."""

    def handle(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/v1/query"
        expr = request.url.params["query"]
        for needle, value in values.items():
            if needle in expr:
                result = [] if value is None else [{"metric": {}, "value": [1765155600, value]}]
                return httpx.Response(200, json={"status": "success", "data": {"resultType": "vector", "result": result}})
        return httpx.Response(200, json={"status": "success", "data": {"resultType": "vector", "result": [{"metric": {}, "value": [0, "0"]}]}})

    return handle


def run(coro):
    return asyncio.run(coro)


def test_prometheus_scalar_values() -> None:
    async def scenario():
        client = httpx.AsyncClient(transport=httpx.MockTransport(prometheus_handler({"a_metric": "1.5", "nan_metric": "NaN", "empty": None})))
        prom = PrometheusClient("http://prom:9090/", client)
        try:
            return await prom.scalar("a_metric"), await prom.scalar("nan_metric"), await prom.scalar("empty")
        finally:
            await client.aclose()

    assert run(scenario()) == (1.5, None, None)


def make_kube(tmp_path: Path, handler) -> KubeClient:
    token = tmp_path / "token"
    token.write_text("sa-token\n", encoding="utf-8")
    return KubeClient("https://kube:443", NAMESPACE, token, httpx.AsyncClient(transport=httpx.MockTransport(handler)))


def kube_handler(request: httpx.Request) -> httpx.Response:
    assert request.headers["authorization"] == "Bearer sa-token"
    assert request.url.params["labelSelector"] == "app=studyroom"
    if request.url.path == f"/apis/apps/v1/namespaces/{NAMESPACE}/deployments":
        items = [deployment("web"), deployment("api", updated=1), deployment("vision", desired=1, ready=1, updated=1, available=1), deployment("postgres", desired=1)]
        return httpx.Response(200, json={"items": items})
    if request.url.path == f"/apis/autoscaling/v2/namespaces/{NAMESPACE}/horizontalpodautoscalers":
        return httpx.Response(200, json={"items": [hpa("api")]})
    return httpx.Response(404)


def version_handler(request: httpx.Request) -> httpx.Response:
    if request.url.host == "studyroom-api":
        return httpx.Response(200, json={"appVersion": "abc1234", "gitSha": "abc1234"})
    return prometheus_handler({
        'status="200"': "40",  # activeUsers 쿼리(하트비트 200)를 먼저 고른다
        "histogram_quantile": "0.12",
        'status=~"5.."': "0.004",
        "ws_connections": "17",
        "ws_closed_total": "0.5",
        "http_server_requests_seconds_count": "52.5",
    })(request)


def make_collector(tmp_path: Path, kube_handler_fn=kube_handler, http_handler=version_handler) -> StatusCollector:
    http = httpx.AsyncClient(transport=httpx.MockTransport(http_handler))
    return StatusCollector(
        app_env="dev",
        namespace=NAMESPACE,
        http=http,
        version_url="http://studyroom-api:8080/api/version",
        prometheus=PrometheusClient("http://prom:9090", http),
        kube=make_kube(tmp_path, kube_handler_fn) if kube_handler_fn else None,
    )


def test_collector_combines_all_sources(tmp_path: Path) -> None:
    async def scenario():
        collector = make_collector(tmp_path)
        try:
            return await collector.snapshot()
        finally:
            await collector.aclose()

    status = run(scenario())
    assert status["env"] == "dev"
    assert status["namespace"] == NAMESPACE
    assert status["version"] == {"appVersion": "abc1234", "gitSha": "abc1234"}
    assert list(status["components"]) == ["web", "api", "vision"]  # postgres 등은 빼고 순서 고정
    assert status["components"]["api"]["hpa"]["cpuCurrent"] == 85
    assert status["components"]["web"]["hpa"] is None
    assert status["rollingOut"] is True  # api가 롤링 업데이트 중
    assert status["lastRolloutAt"] == "2026-12-08T06:00:00Z"  # vision(6글자)이 가장 늦게 끝남
    assert status["metrics"] == {
        "activeUsers": 40.0,
        "rps": 52.5,
        "heartbeatP95Seconds": 0.12,
        "errorRate": 0.004,
        "wsConnections": 17.0,
        "wsAbnormalPerMin": 0.5,
    }
    assert status["errors"] == []


def test_collector_keeps_other_sources_when_one_fails(tmp_path: Path) -> None:
    def broken_http(request: httpx.Request) -> httpx.Response:
        if request.url.host == "studyroom-api":
            raise httpx.ConnectError("refused", request=request)
        return httpx.Response(503, text="down")

    async def scenario():
        collector = make_collector(tmp_path, http_handler=broken_http)
        try:
            return await collector.snapshot()
        finally:
            await collector.aclose()

    status = run(scenario())
    assert status["version"] is None
    assert status["metrics"] is None
    assert list(status["components"]) == ["web", "api", "vision"]
    assert status["errors"] == ["api 버전 조회 실패 (ConnectError)", "Prometheus 조회 실패 (HTTPStatusError)"]


def test_collector_outside_cluster_reports_missing_kube(tmp_path: Path) -> None:
    async def scenario():
        collector = make_collector(tmp_path, kube_handler_fn=None)
        try:
            return await collector.snapshot()
        finally:
            await collector.aclose()

    status = run(scenario())
    assert status["components"] == {}
    assert status["rollingOut"] is False
    assert any("클러스터 밖" in error for error in status["errors"])


def test_collector_caches_briefly(tmp_path: Path) -> None:
    calls = {"count": 0}

    def counting(request: httpx.Request) -> httpx.Response:
        calls["count"] += 1
        return version_handler(request)

    async def scenario():
        collector = make_collector(tmp_path, kube_handler_fn=None, http_handler=counting)
        try:
            await asyncio.gather(collector.snapshot(), collector.snapshot(), collector.snapshot())
            return calls["count"]
        finally:
            await collector.aclose()

    # 버전 1 + 지표 6 = 7번. 동시에 세 번 불러도 한 번만 모은다.
    assert run(scenario()) == 7


def test_error_messages_do_not_leak_response_bodies(tmp_path: Path) -> None:
    def leaky(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, text="secret-internal-detail")

    async def scenario():
        collector = make_collector(tmp_path, kube_handler_fn=None, http_handler=leaky)
        try:
            return await collector.snapshot()
        finally:
            await collector.aclose()

    assert "secret-internal-detail" not in json.dumps(run(scenario()), ensure_ascii=False)
