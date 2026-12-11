"""이벤트 기록: 누른 버튼, 시각, 결과, 그때의 에러율 · 하트비트 p95 (#59).

admin은 파드 1개이고 DB가 없어서 메모리에 최근 기록만 둔다. 파드가 다시 뜨면 비워진다.
시연 중 흐름을 보는 용도이고, 측정 기록은 k6 결과와 Prometheus에 남는다.
"""
from collections import deque
from datetime import datetime, timezone
from typing import Any

MAX_EVENTS = 200


class EventLog:
    def __init__(self, max_events: int = MAX_EVENTS) -> None:
        self._events: deque[dict[str, Any]] = deque(maxlen=max_events)

    def record(
        self,
        kind: str,
        label: str,
        detail: str,
        *,
        ok: bool = True,
        by: str | None = None,
        metrics: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        metrics = metrics or {}
        event = {
            "at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "kind": kind,
            "label": label,
            "detail": detail,
            "ok": ok,
            "by": by,
            "errorRate": metrics.get("errorRate"),
            "heartbeatP95Seconds": metrics.get("heartbeatP95Seconds"),
        }
        self._events.append(event)
        return event

    def list(self) -> list[dict[str, Any]]:
        """최근 기록이 먼저."""
        return list(reversed(self._events))
