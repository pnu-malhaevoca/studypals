"""JSON 한 줄 로그: api(Spring Boot logstash 포맷)와 같은 필드 이름으로 LokiStack에서 함께 필터한다.

- JsonFormatter: 모든 로그 레코드를 JSON 한 줄로 만든다. uvicorn 로그도 log_config.json으로 이 포매터를 쓴다.
- AccessLogMiddleware: 요청마다 method, path, status, latency_ms, trace_id를 한 줄 남긴다.

요청 본문 · 이미지 바이트 · 헤더 · 쿠키 · 쿼리 문자열은 남기지 않는다. 포매터도 정해 둔 필드만 출력한다.
"""
import json
import logging
import re
import secrets
import time
from contextvars import ContextVar
from datetime import datetime, timezone

from starlette.types import ASGIApp, Message, Receive, Scope, Send

ACCESS_LOGGER_NAME = "vision.access"
# 프로브(10초 · 20초 주기)와 Prometheus 수집 요청은 로그를 덮어 버리므로 남기지 않는다.
DEFAULT_SKIP_PATHS = frozenset({"/vision/healthz", "/metrics"})

# 요청을 처리하는 동안 남는 모든 로그(uvicorn의 예외 로그 포함)에 같은 trace_id를 붙인다.
trace_id_var: ContextVar[str | None] = ContextVar("trace_id", default=None)

_TRACEPARENT = re.compile(r"^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$")
_INVALID_TRACE_ID = "0" * 32
# Java(Logback)와 같은 레벨 이름을 써서 level 필터 하나로 두 서비스를 함께 거른다.
_LEVEL_NAMES = {"WARNING": "WARN", "CRITICAL": "ERROR"}
_REQUEST_FIELDS = ("method", "path", "status", "latency_ms")

access_logger = logging.getLogger(ACCESS_LOGGER_NAME)


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        entry: dict[str, object] = {
            "timestamp": datetime.fromtimestamp(record.created, tz=timezone.utc).isoformat(
                timespec="milliseconds"
            ),
            "level": _LEVEL_NAMES.get(record.levelname, record.levelname),
            "logger_name": record.name,
            "message": record.getMessage(),
        }
        trace_id = trace_id_var.get()
        if trace_id:
            entry["trace_id"] = trace_id
        for field in _REQUEST_FIELDS:
            value = record.__dict__.get(field)
            if value is not None:
                entry[field] = value
        if record.exc_info:
            entry["stack_trace"] = self.formatException(record.exc_info)
        elif record.exc_text:
            entry["stack_trace"] = record.exc_text
        return json.dumps(entry, ensure_ascii=False)


def resolve_trace_id(traceparent: str | None) -> str:
    """W3C traceparent가 오면 그 trace id를 이어받고, 없거나 잘못되면 새로 만든다."""
    if traceparent:
        match = _TRACEPARENT.match(traceparent.strip().lower())
        if match and match.group(1) != _INVALID_TRACE_ID:
            return match.group(1)
    return secrets.token_hex(16)


def _header(scope: Scope, name: bytes) -> str | None:
    for key, value in scope.get("headers", []):
        if key == name:
            return value.decode("latin-1")
    return None


class AccessLogMiddleware:
    def __init__(self, app: ASGIApp, skip_paths: frozenset[str] = DEFAULT_SKIP_PATHS) -> None:
        self.app = app
        self.skip_paths = skip_paths

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        # uvicorn은 요청마다 새 task(새 context 복사본)에서 앱을 실행하므로 reset하지 않아도 다른 요청에 새지 않는다.
        # reset하지 않아야 처리되지 않은 예외가 미들웨어 밖으로 나간 뒤 uvicorn이 남기는 예외 로그에도 trace_id가 붙는다.
        trace_id_var.set(resolve_trace_id(_header(scope, b"traceparent")))

        path = scope["path"]
        if path in self.skip_paths:
            await self.app(scope, receive, send)
            return

        method = scope["method"]
        # 응답을 시작하기 전에 예외가 나면 ServerErrorMiddleware가 500으로 응답한다.
        status = 500
        start = time.perf_counter()

        async def send_with_status(message: Message) -> None:
            nonlocal status
            if message["type"] == "http.response.start":
                status = message["status"]
            await send(message)

        try:
            await self.app(scope, receive, send_with_status)
        finally:
            latency_ms = int((time.perf_counter() - start) * 1000)
            access_logger.info(
                "%s %s %d %dms",
                method,
                path,
                status,
                latency_ms,
                extra={"method": method, "path": path, "status": status, "latency_ms": latency_ms},
            )
