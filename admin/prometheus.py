"""앱 지표 조회: team1 Prometheus(COO MonitoringStack)에 PromQL 즉시 질의를 보낸다.

쿼리는 Grafana "studypals 서비스 현황" · "채팅 · 웹소켓" 대시보드와 같게 둔다
(k8s/monitoring/dashboards/). 대시보드 쿼리를 바꾸면 여기도 맞춘다.
"""
import math

import httpx

HEARTBEAT_URI = "/api/rooms/{rid}/heartbeat"


class PrometheusClient:
    def __init__(self, base_url: str, client: httpx.AsyncClient) -> None:
        self.base_url = base_url.rstrip("/")
        self.client = client

    async def scalar(self, expr: str) -> float | None:
        """결과 시리즈의 첫 값. 데이터가 없거나 NaN(요청 0건의 분위수 등)이면 None."""
        response = await self.client.get(f"{self.base_url}/api/v1/query", params={"query": expr})
        response.raise_for_status()
        body = response.json()
        if body.get("status") != "success":
            raise ValueError(f"Prometheus 응답 상태 {body.get('status')}")
        result = body["data"]["result"]
        if not result:
            return None
        value = float(result[0]["value"][1])
        return None if math.isnan(value) or math.isinf(value) else value


def app_queries(namespace: str) -> dict[str, str]:
    """화면 지표 이름 → PromQL. 네임스페이스로 dev · prod를 가른다."""
    api = f'job="studyroom-api",namespace="{namespace}"'
    return {
        # 하트비트가 3초 간격이라 초당 성공 하트비트 × 3 ≈ 동시 접속자
        "activeUsers": (
            f'sum(rate(http_server_requests_seconds_count{{{api},uri="{HEARTBEAT_URI}",status="200"}}[1m])) * 3'
            " or vector(0)"
        ),
        "rps": f"sum(rate(http_server_requests_seconds_count{{{api}}}[1m])) or vector(0)",
        "heartbeatP95Seconds": (
            "histogram_quantile(0.95, sum by (le) "
            f'(rate(http_server_requests_seconds_bucket{{{api},uri="{HEARTBEAT_URI}"}}[1m])))'
        ),
        "errorRate": (
            f'(sum(rate(http_server_requests_seconds_count{{{api},status=~"5.."}}[1m])) or vector(0))'
            f" / (sum(rate(http_server_requests_seconds_count{{{api}}}[1m])) > 0) or vector(0)"
        ),
        "wsConnections": f"sum(studypals_room_chat_ws_connections{{{api}}}) or vector(0)",
        "wsAbnormalPerMin": (
            f'sum(rate(studypals_room_chat_ws_closed_total{{{api},reason=~"abnormal|slow_consumer|error"}}[5m]))'
            " * 60 or vector(0)"
        ),
    }
