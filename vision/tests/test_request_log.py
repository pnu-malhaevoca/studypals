"""request_log.py JSON 한 줄 로그 · 접근 로그 테스트."""
import json
import logging
import subprocess
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app import create_app
from request_log import ACCESS_LOGGER_NAME, JsonFormatter, resolve_trace_id
from test_app import StubDetector, make_cookie, make_settings

VISION_DIR = Path(__file__).resolve().parent.parent
HEX_32 = set("0123456789abcdef")


class JsonLineHandler(logging.Handler):
    """운영의 StreamHandler처럼 로그를 남기는 순간(요청 처리 중) JSON으로 포맷해 모은다."""

    def __init__(self) -> None:
        super().__init__()
        self.setFormatter(JsonFormatter())
        self.lines: list[str] = []

    def emit(self, record: logging.LogRecord) -> None:
        self.lines.append(self.format(record))

    def access_logs(self) -> list[dict]:
        entries = [json.loads(line) for line in self.lines]
        return [entry for entry in entries if entry["logger_name"] == ACCESS_LOGGER_NAME]

    def server_lines(self) -> list[str]:
        # TestClient 쪽 HTTP 클라이언트(httpx) 로그는 운영 서버에서 나오지 않으므로 뺀다.
        return [line for line in self.lines if not json.loads(line)["logger_name"].startswith("httpx")]


class BrokenDetector(StubDetector):
    def detect_bytes(self, image_bytes: bytes):
        raise RuntimeError("boom")


@pytest.fixture
def json_logs():
    handler = JsonLineHandler()
    root = logging.getLogger()
    previous_level = root.level
    root.addHandler(handler)
    root.setLevel(logging.INFO)
    yield handler
    root.removeHandler(handler)
    root.setLevel(previous_level)


def is_trace_id(value: str) -> bool:
    return len(value) == 32 and set(value) <= HEX_32


def test_detect_request_is_one_json_line_with_request_fields(json_logs: JsonLineHandler) -> None:
    client = TestClient(create_app(make_settings(), StubDetector()), cookies={"sid": make_cookie()})
    res = client.post("/vision/detect", content=b"valid-jpeg-bytes")
    assert res.status_code == 200

    [entry] = json_logs.access_logs()
    assert entry["level"] == "INFO"
    assert entry["timestamp"]
    assert entry["method"] == "POST"
    assert entry["path"] == "/vision/detect"
    assert entry["status"] == 200
    assert isinstance(entry["latency_ms"], int) and entry["latency_ms"] >= 0
    assert is_trace_id(entry["trace_id"])


def test_body_image_bytes_cookie_and_query_are_not_logged(json_logs: JsonLineHandler) -> None:
    cookie = make_cookie()
    client = TestClient(create_app(make_settings(), StubDetector()), cookies={"sid": cookie})
    res = client.post("/vision/detect?debug=query-secret", content=b"\xff\xd8image-bytes-secret")
    assert res.status_code == 200

    [entry] = json_logs.access_logs()
    assert entry["path"] == "/vision/detect"
    output = "\n".join(json_logs.server_lines())
    assert output
    assert "image-bytes-secret" not in output
    assert "query-secret" not in output
    assert cookie not in output


def test_status_from_exception_handlers_is_logged(json_logs: JsonLineHandler) -> None:
    client = TestClient(create_app(make_settings(), StubDetector()))
    assert client.post("/vision/detect", content=b"valid-jpeg-bytes").status_code == 401
    client.cookies.set("sid", make_cookie())
    assert client.post("/vision/detect", content=b"bad").status_code == 400

    assert [entry["status"] for entry in json_logs.access_logs()] == [401, 400]


def test_unhandled_exception_is_logged_as_500(json_logs: JsonLineHandler) -> None:
    client = TestClient(
        create_app(make_settings(), BrokenDetector()),
        raise_server_exceptions=False,
        cookies={"sid": make_cookie()},
    )
    res = client.post("/vision/detect", content=b"valid-jpeg-bytes")
    assert res.status_code == 500

    [entry] = json_logs.access_logs()
    assert entry["status"] == 500
    assert is_trace_id(entry["trace_id"])


def test_probe_and_metrics_requests_are_not_logged(json_logs: JsonLineHandler) -> None:
    client = TestClient(create_app(make_settings(), StubDetector()))
    assert client.get("/vision/healthz").status_code == 200
    assert client.get("/metrics").status_code == 200

    assert json_logs.access_logs() == []


def test_each_request_gets_new_trace_id_unless_traceparent_is_given(json_logs: JsonLineHandler) -> None:
    trace_id = "0af7651916cd43dd8448eb211c80319c"
    client = TestClient(create_app(make_settings(), StubDetector()))
    client.post("/vision/detect", content=b"x")
    client.post("/vision/detect", content=b"x")
    client.post("/vision/detect", content=b"x", headers={"traceparent": f"00-{trace_id}-b7ad6b7169203331-01"})

    first, second, third = (entry["trace_id"] for entry in json_logs.access_logs())
    assert first != second
    assert third == trace_id


@pytest.mark.parametrize(
    "traceparent",
    [
        None,
        "",
        "not-a-traceparent",
        "00-00000000000000000000000000000000-b7ad6b7169203331-01",
        "00-0af7651916cd43dd8448eb211c80319c-short-01",
    ],
)
def test_resolve_trace_id_creates_new_id_for_missing_or_invalid_traceparent(traceparent: str | None) -> None:
    trace_id = resolve_trace_id(traceparent)
    assert is_trace_id(trace_id)
    assert trace_id != "0" * 32


def test_formatter_writes_one_line_with_java_level_names_and_stack_trace() -> None:
    logger = logging.getLogger("vision.test")
    try:
        raise RuntimeError("boom")
    except RuntimeError:
        record = logger.makeRecord("vision.test", logging.WARNING, __file__, 1, "경고 %s", ("메시지",), sys.exc_info())

    line = JsonFormatter().format(record)

    assert "\n" not in line
    entry = json.loads(line)
    assert entry["level"] == "WARN"
    assert entry["message"] == "경고 메시지"
    assert "RuntimeError: boom" in entry["stack_trace"]


def test_formatter_only_writes_known_fields() -> None:
    record = logging.getLogger("vision.test").makeRecord(
        "vision.test", logging.INFO, __file__, 1, "hello", (), None,
        extra={"body": "body-secret", "status": 200},
    )

    entry = json.loads(JsonFormatter().format(record))

    assert entry["status"] == 200
    assert "body" not in entry
    assert set(entry) == {"timestamp", "level", "logger_name", "message", "status"}


def test_log_config_formats_uvicorn_logs_as_json_lines() -> None:
    # dictConfig는 전역 로깅 설정(pytest 핸들러 포함)을 바꾸므로 별도 프로세스에서 확인한다.
    code = "\n".join([
        "import json, logging, logging.config",
        "with open('log_config.json') as f:",
        "    logging.config.dictConfig(json.load(f))",
        "logging.getLogger('uvicorn.error').info('Started server process [%d]', 1)",
        "logging.getLogger('uvicorn.access').info('uvicorn access log')",
        "try:",
        "    raise RuntimeError('boom')",
        "except RuntimeError:",
        "    logging.getLogger('uvicorn.error').exception('Exception in ASGI application')",
    ])
    result = subprocess.run(
        [sys.executable, "-c", code], cwd=VISION_DIR, capture_output=True, text=True, check=True
    )

    started, failed = (json.loads(line) for line in result.stdout.splitlines())
    assert started["logger_name"] == "uvicorn.error"
    assert started["level"] == "INFO"
    assert started["message"] == "Started server process [1]"
    assert failed["level"] == "ERROR"
    assert "RuntimeError: boom" in failed["stack_trace"]
    assert result.stderr == ""
