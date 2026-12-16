"""app.py 엔드포인트 테스트."""
from dataclasses import replace

import pytest
from fastapi import Depends
from fastapi.testclient import TestClient

import app as admin_app
from app import create_app
from auth import SESSION_COOKIE_NAME
from config import AdminSettings
from actions import ActionError
from chat_switch import ChatSwitchError
from loadtest import LoadTestError

SETTINGS = AdminSettings(
    username="admin",
    password="correct-password",
    session_secret="test-only-admin-session-secret-0123456789",
    session_ttl_seconds=3600,
    cookie_secure=False,
    actions_enabled=False,
    app_env="dev",
)


@pytest.fixture(autouse=True)
def no_login_delay(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(admin_app, "LOGIN_FAILURE_DELAY_SECONDS", 0)


class StubCollector:
    def __init__(self) -> None:
        self.closed = False

    async def snapshot(self) -> dict[str, object]:
        return {"env": "dev", "metrics": {"rps": 1.0}, "errors": []}

    async def aclose(self) -> None:
        self.closed = True


class StubLoadTests:
    def __init__(self) -> None:
        self.started: list[tuple[str, str, dict]] = []
        self.stopped: list[str] = []

    async def list(self) -> list[dict[str, object]]:
        return [{"name": "studyroom-loadtest-surge-a", "state": "running"}]

    async def start(self, kind: str, *, requested_by: str, **params) -> dict[str, object]:
        if kind == "chaos":
            raise LoadTestError("알 수 없는 부하 종류예요", status_code=404)
        self.started.append((kind, requested_by, params))
        return {
            "name": f"studyroom-loadtest-{kind}-x",
            "label": kind,
            "count": params.get("count"),
            "chatIntervalSeconds": params.get("chat_interval_seconds"),
            "state": "running",
        }

    async def stop(self, name: str) -> None:
        self.stopped.append(name)


class StubActions:
    def __init__(self, error: ActionError | None = None) -> None:
        self.error = error
        self.calls: list[tuple] = []

    async def restart(self, targets, *, requested_by: str) -> dict[str, object]:
        if self.error:
            raise self.error
        self.calls.append(("restart", targets, requested_by))
        return {"targets": targets or ["api", "web"], "restartedAt": "2026-12-09T07:00:00Z"}

    async def kill_pod(self, *, requested_by: str) -> dict[str, object]:
        if self.error:
            raise self.error
        self.calls.append(("kill_pod", requested_by))
        return {"pod": "studyroom-api-x", "remainingReady": 1}


class StubPipeline:
    async def recent(self) -> dict[str, object]:
        return {"available": True, "namespace": "team1", "runs": []}


class StubChatSwitch:
    def __init__(self) -> None:
        self.transport = "polling"

    async def current(self) -> str:
        return self.transport

    async def change(self, transport: str) -> str:
        if transport not in ("websocket", "polling"):
            raise ChatSwitchError("전송 방식은 websocket, polling 중 하나예요")
        self.transport = transport
        return transport


def make_client(
    settings: AdminSettings = SETTINGS,
    loadtests: StubLoadTests | None = None,
    actions: StubActions | None = None,
    chat: StubChatSwitch | None = None,
) -> TestClient:
    return TestClient(
        create_app(
            settings,
            StubCollector(),
            loadtests or StubLoadTests(),
            actions or StubActions(),
            StubPipeline(),
            chat or StubChatSwitch(),
        )
    )


def login(client: TestClient, password: str = "correct-password"):
    return client.post("/admin/api/login", json={"username": "admin", "password": password})


def test_healthz() -> None:
    res = make_client().get("/admin/healthz")
    assert res.status_code == 200
    assert res.json() == {"ok": True}


def test_index_is_served_with_security_headers() -> None:
    res = make_client().get("/admin/")
    assert res.status_code == 200
    assert "StudyPals 관리자" in res.text
    assert res.headers["x-frame-options"] == "DENY"
    assert "frame-ancestors 'none'" in res.headers["content-security-policy"]
    assert res.headers["cache-control"] == "no-store"


def test_admin_without_slash_redirects() -> None:
    res = make_client().get("/admin", follow_redirects=False)
    assert res.status_code == 308
    assert res.headers["location"] == "/admin/"


def test_static_files_are_served() -> None:
    client = make_client()
    assert client.get("/admin/static/admin.js").status_code == 200
    assert client.get("/admin/static/admin.css").status_code == 200


def test_session_requires_login() -> None:
    res = make_client().get("/admin/api/session")
    assert res.status_code == 401


def test_login_sets_strict_http_only_cookie_and_opens_session() -> None:
    client = make_client()
    res = login(client)
    assert res.status_code == 200
    cookie = res.headers["set-cookie"]
    assert cookie.startswith(f"{SESSION_COOKIE_NAME}=")
    assert "HttpOnly" in cookie
    assert "SameSite=strict" in cookie
    assert "Path=/admin" in cookie

    session = client.get("/admin/api/session")
    assert session.status_code == 200
    assert session.json() == {"username": "admin", "env": "dev", "actionsEnabled": False}


def test_secure_cookie_when_enabled() -> None:
    res = login(make_client(replace(SETTINGS, cookie_secure=True)))
    assert "Secure" in res.headers["set-cookie"]


def test_wrong_password_is_rejected() -> None:
    client = make_client()
    res = login(client, password="wrong")
    assert res.status_code == 401
    assert "set-cookie" not in res.headers
    assert client.get("/admin/api/session").status_code == 401


def test_user_service_cookie_is_not_accepted() -> None:
    client = make_client()
    client.cookies.set("sid", "anything")
    client.cookies.set(SESSION_COOKIE_NAME, "not-a-token")
    assert client.get("/admin/api/session").status_code == 401


def test_logout_clears_cookie() -> None:
    client = make_client()
    login(client)
    res = client.post("/admin/api/logout", json={})
    assert res.status_code == 200
    assert client.get("/admin/api/session").status_code == 401


def test_unsafe_api_requires_json_content_type() -> None:
    client = make_client()
    res = client.post(
        "/admin/api/login",
        content="username=admin&password=correct-password",
        headers={"Content-Type": "application/x-www-form-urlencoded"},
    )
    assert res.status_code == 415


def test_status_requires_login() -> None:
    assert make_client().get("/admin/api/status").status_code == 401


def test_status_returns_snapshot() -> None:
    client = make_client()
    login(client)
    res = client.get("/admin/api/status")
    assert res.status_code == 200
    assert res.json()["metrics"] == {"rps": 1.0}


def test_collector_is_closed_on_shutdown() -> None:
    collector = StubCollector()
    with TestClient(create_app(SETTINGS, collector, StubLoadTests())):
        pass
    assert collector.closed


def make_action_client(settings: AdminSettings) -> TestClient:
    application = create_app(settings, StubCollector(), StubLoadTests())

    @application.post("/admin/api/test-action")
    async def test_action(username: str = Depends(application.state.require_actions_enabled)) -> dict[str, str]:
        return {"by": username}

    return TestClient(application)


def test_action_requires_login() -> None:
    client = make_action_client(replace(SETTINGS, actions_enabled=True))
    assert client.post("/admin/api/test-action", json={}).status_code == 401


def test_action_rejected_when_flag_off() -> None:
    client = make_action_client(SETTINGS)
    login(client)
    res = client.post("/admin/api/test-action", json={})
    assert res.status_code == 403
    assert "ADMIN_ACTIONS_ENABLED" in res.json()["error"]


def test_action_allowed_when_flag_on() -> None:
    client = make_action_client(replace(SETTINGS, actions_enabled=True))
    login(client)
    res = client.post("/admin/api/test-action", json={})
    assert res.status_code == 200
    assert res.json() == {"by": "admin"}


def test_start_loadtest_requires_actions_flag() -> None:
    loadtests = StubLoadTests()
    client = make_client(loadtests=loadtests)
    login(client)
    res = client.post("/admin/api/loadtests/surge", json={"count": 50})
    assert res.status_code == 403
    assert loadtests.started == []


def test_start_loadtest_when_enabled() -> None:
    loadtests = StubLoadTests()
    client = make_client(replace(SETTINGS, actions_enabled=True), loadtests)
    login(client)
    res = client.post("/admin/api/loadtests/surge", json={"count": 50, "holdSeconds": 120})
    assert res.status_code == 200
    assert loadtests.started == [
        ("surge", "admin", {"count": 50, "ramp_seconds": None, "hold_seconds": 120, "chat_interval_seconds": None})
    ]


def test_start_chat_loadtest_passes_interval_and_records_it() -> None:
    loadtests = StubLoadTests()
    client = make_client(replace(SETTINGS, actions_enabled=True), loadtests)
    login(client)

    res = client.post("/admin/api/loadtests/chat", json={"count": 40, "holdSeconds": 90, "chatIntervalSeconds": 5})

    assert res.status_code == 200
    assert loadtests.started == [
        ("chat", "admin", {"count": 40, "ramp_seconds": None, "hold_seconds": 90, "chat_interval_seconds": 5})
    ]
    event = client.get("/admin/api/events").json()["items"][0]
    assert event["label"] == "chat"
    assert event["detail"] == "40명, 채팅 5초 간격, studyroom-loadtest-chat-x"
    assert event["ok"] is True


def test_loadtest_errors_keep_status_code() -> None:
    client = make_client(replace(SETTINGS, actions_enabled=True))
    login(client)
    res = client.post("/admin/api/loadtests/chaos", json={})
    assert res.status_code == 404
    assert res.json() == {"error": "알 수 없는 부하 종류예요"}


def test_stop_loadtest_allowed_even_when_flag_off() -> None:
    loadtests = StubLoadTests()
    client = make_client(loadtests=loadtests)
    login(client)
    res = client.delete("/admin/api/loadtests/studyroom-loadtest-surge-a", headers={"Content-Type": "application/json"})
    assert res.status_code == 200
    assert loadtests.stopped == ["studyroom-loadtest-surge-a"]


def test_list_loadtests_requires_login() -> None:
    client = make_client()
    assert client.get("/admin/api/loadtests").status_code == 401
    login(client)
    assert client.get("/admin/api/loadtests").json()["items"][0]["state"] == "running"


@pytest.mark.parametrize(("path", "body"), [("/admin/api/actions/restart", {"targets": ["api"]}), ("/admin/api/actions/kill-pod", {})])
def test_demo_actions_require_actions_flag(path: str, body: dict) -> None:
    actions = StubActions()
    client = make_client(actions=actions)
    assert client.post(path, json=body).status_code == 401
    login(client)
    assert client.post(path, json=body).status_code == 403
    assert actions.calls == []


def test_restart_when_enabled() -> None:
    actions = StubActions()
    client = make_client(replace(SETTINGS, actions_enabled=True), actions=actions)
    login(client)
    res = client.post("/admin/api/actions/restart", json={"targets": ["api", "web"]})
    assert res.status_code == 200
    assert actions.calls == [("restart", ["api", "web"], "admin")]


def test_restart_rejects_too_many_targets() -> None:
    client = make_client(replace(SETTINGS, actions_enabled=True))
    login(client)
    res = client.post("/admin/api/actions/restart", json={"targets": ["api", "web", "vision", "admin"]})
    assert res.status_code == 422


def test_kill_pod_when_enabled() -> None:
    actions = StubActions()
    client = make_client(replace(SETTINGS, actions_enabled=True), actions=actions)
    login(client)
    res = client.post("/admin/api/actions/kill-pod", json={})
    assert res.status_code == 200
    assert res.json()["pod"] == "studyroom-api-x"
    assert actions.calls == [("kill_pod", "admin")]


def test_action_errors_keep_status_code() -> None:
    actions = StubActions(ActionError("준비된 api 파드가 1개뿐이라 지우면 서비스가 멈춰요", status_code=409))
    client = make_client(replace(SETTINGS, actions_enabled=True), actions=actions)
    login(client)
    res = client.post("/admin/api/actions/kill-pod", json={})
    assert res.status_code == 409
    assert "1개뿐" in res.json()["error"]


def test_pipeline_requires_login() -> None:
    client = make_client()
    assert client.get("/admin/api/pipeline").status_code == 401
    login(client)
    res = client.get("/admin/api/pipeline")
    assert res.status_code == 200
    assert res.json()["available"] is True


def test_button_presses_are_recorded_with_metrics() -> None:
    actions = StubActions()
    client = make_client(replace(SETTINGS, actions_enabled=True), actions=actions)
    login(client)
    client.post("/admin/api/actions/restart", json={})
    client.post("/admin/api/loadtests/surge", json={"count": 30})

    items = client.get("/admin/api/events").json()["items"]
    assert [e["label"] for e in items] == ["surge", "배포"]
    assert items[1]["detail"] == "api, web 롤링 재시작"
    assert items[1]["by"] == "admin" and items[1]["ok"] is True
    # StubCollector 지표에는 errorRate가 없어 None으로 남는다
    assert "errorRate" in items[1] and items[1]["errorRate"] is None


def test_rejected_action_is_recorded_as_failure() -> None:
    actions = StubActions(ActionError("준비된 api 파드가 2개 미만이에요", status_code=409))
    client = make_client(replace(SETTINGS, actions_enabled=True), actions=actions)
    login(client)
    assert client.post("/admin/api/actions/kill-pod", json={}).status_code == 409
    event = client.get("/admin/api/events").json()["items"][0]
    assert event["ok"] is False and event["detail"].startswith("거절:")


def test_events_require_login() -> None:
    assert make_client().get("/admin/api/events").status_code == 401


def test_random_requires_actions_flag_but_status_does_not() -> None:
    client = make_client()
    login(client)
    assert client.get("/admin/api/random").json()["running"] is False
    assert client.post("/admin/api/random", json={}).status_code == 403


def test_random_rejects_bad_settings() -> None:
    client = make_client(replace(SETTINGS, actions_enabled=True))
    login(client)
    res = client.post("/admin/api/random", json={"durationSeconds": 5})
    assert res.status_code == 400
    assert client.delete("/admin/api/random", headers={"content-type": "application/json"}).status_code == 404


def test_chat_transport_switch() -> None:
    chat = StubChatSwitch()
    client = make_client(replace(SETTINGS, actions_enabled=True), chat=chat)
    login(client)
    assert client.get("/admin/api/chat-transport").json() == {"transport": "polling"}
    res = client.put("/admin/api/chat-transport", json={"transport": "websocket"})
    assert res.status_code == 200 and chat.transport == "websocket"
    assert client.put("/admin/api/chat-transport", json={"transport": "sse"}).status_code == 400
    assert client.get("/admin/api/events").json()["items"][0]["label"] == "채팅 전송 방식"


def test_chat_transport_change_requires_actions_flag() -> None:
    chat = StubChatSwitch()
    client = make_client(chat=chat)
    login(client)
    assert client.get("/admin/api/chat-transport").status_code == 200
    assert client.put("/admin/api/chat-transport", json={"transport": "websocket"}).status_code == 403
    assert chat.transport == "polling"


def test_static_files_are_revalidated_every_time() -> None:
    client = make_client()
    res = client.get("/admin/static/admin.js")
    assert res.status_code == 200
    assert res.headers["cache-control"] == "no-cache"
    # 바뀌지 않았으면 본문 없이 304 (매번 확인해도 부담이 적다)
    again = client.get("/admin/static/admin.js", headers={"if-none-match": res.headers["etag"]})
    assert again.status_code == 304
    assert again.headers["cache-control"] == "no-cache"
    assert make_client().get("/admin/").headers["cache-control"] == "no-store"
