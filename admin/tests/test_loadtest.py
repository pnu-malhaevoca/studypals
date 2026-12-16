"""loadtest.py 테스트: Job 매니페스트 · 상한 · 동시 실행 막기 · 멈추기 (Kubernetes API는 MockTransport)."""
import asyncio
import json
from pathlib import Path

import httpx
import pytest

from kube import KubeClient
from loadtest import KINDS, LoadTestConfig, LoadTestError, LoadTestRunner, build_job, summarize_job

CONFIG = LoadTestConfig(
    k6_image="image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0",
    scripts_configmap="studyroom-k6-scripts",
    target="http://studyroom-web:8080",
)
NAMESPACE = "team1-dev"


def env_of(job: dict) -> dict[str, str]:
    return {e["name"]: e["value"] for e in job["spec"]["template"]["spec"]["containers"][0]["env"]}


def test_surge_job_defaults_and_safety() -> None:
    job = build_job(KINDS["surge"], CONFIG, requested_by="admin", run_id="abc123")
    assert job["metadata"]["name"] == "studyroom-loadtest-surge-abc123"
    spec = job["spec"]
    assert spec["backoffLimit"] == 0
    assert spec["activeDeadlineSeconds"] == 60 + 240 + 180
    assert spec["ttlSecondsAfterFinished"] == 1800
    pod = spec["template"]["spec"]
    assert pod["restartPolicy"] == "Never"
    assert pod["automountServiceAccountToken"] is False
    container = pod["containers"][0]
    assert container["image"] == CONFIG.k6_image
    assert container["args"] == ["run", "--quiet", "/scripts/students.js"]
    assert container["resources"]["limits"] == {"cpu": "1", "memory": "1Gi"}
    security = container["securityContext"]
    assert security["runAsNonRoot"] is True
    assert security["allowPrivilegeEscalation"] is False
    assert security["capabilities"] == {"drop": ["ALL"]}
    assert "runAsUser" not in security
    env = env_of(job)
    assert env["TARGET"] == "http://studyroom-web:8080"
    assert env["STUDENTS"] == "100"
    assert env["RUN_ID"] == "abc123"
    assert len(env["STUDENT_PASSWORD"]) >= 20
    assert pod["volumes"] == [{"name": "scripts", "configMap": {"name": "studyroom-k6-scripts"}}]
    # Service 셀렉터(app=studyroom, component=...)에 잡히지 않는 라벨
    assert job["spec"]["template"]["metadata"]["labels"]["app"] == "studyroom-loadtest"


def test_each_run_gets_a_new_password_and_id() -> None:
    first = env_of(build_job(KINDS["surge"], CONFIG, requested_by="admin"))
    second = env_of(build_job(KINDS["surge"], CONFIG, requested_by="admin"))
    assert first["RUN_ID"] != second["RUN_ID"]
    assert first["STUDENT_PASSWORD"] != second["STUDENT_PASSWORD"]


def test_vision_job_uses_vision_script_and_clients() -> None:
    job = build_job(KINDS["vision"], CONFIG, requested_by="admin", count=30, ramp_seconds=10, hold_seconds=60)
    env = env_of(job)
    assert env["CLIENTS"] == "30"
    assert "STUDENTS" not in env
    assert job["spec"]["template"]["spec"]["containers"][0]["args"][-1] == "/scripts/vision.js"
    assert job["spec"]["activeDeadlineSeconds"] == 10 + 60 + 180


def test_chat_job_uses_chat_script_interval_and_lower_limits() -> None:
    job = build_job(KINDS["chat"], CONFIG, requested_by="admin", run_id="c1")
    assert job["metadata"]["name"] == "studyroom-loadtest-chat-c1"
    assert job["metadata"]["labels"]["studypals.io/loadtest-kind"] == "chat"
    assert job["spec"]["activeDeadlineSeconds"] == 30 + 180 + 180
    container = job["spec"]["template"]["spec"]["containers"][0]
    assert container["args"] == ["run", "--quiet", "/scripts/chat.js"]
    assert container["resources"]["limits"] == {"cpu": "1", "memory": "512Mi"}
    env = env_of(job)
    assert env["STUDENTS"] == "40"
    assert env["CHAT_INTERVAL_SECONDS"] == "10"
    assert env["TARGET"] == "http://studyroom-web:8080"
    assert job["metadata"]["annotations"]["studypals.io/chat-interval-seconds"] == "10"


def test_chat_interval_can_be_changed() -> None:
    job = build_job(KINDS["chat"], CONFIG, requested_by="admin", count=100, chat_interval_seconds=3)
    assert env_of(job)["CHAT_INTERVAL_SECONDS"] == "3"
    assert env_of(job)["STUDENTS"] == "100"
    assert job["metadata"]["annotations"]["studypals.io/chat-interval-seconds"] == "3"


@pytest.mark.parametrize(
    "params",
    [
        {"count": 0},
        {"count": 301},
        {"hold_seconds": 601},
        {"chat_interval_seconds": 1},  # 서버 속도 제한(10초에 5건)보다 빠르면 거절만 늘어난다
        {"chat_interval_seconds": 61},
    ],
)
def test_chat_limits(params) -> None:
    with pytest.raises(LoadTestError) as caught:
        build_job(KINDS["chat"], CONFIG, requested_by="admin", **params)
    assert caught.value.status_code == 400


@pytest.mark.parametrize("kind", ["surge", "vision"])
def test_other_loads_reject_chat_interval(kind: str) -> None:
    with pytest.raises(LoadTestError) as caught:
        build_job(KINDS[kind], CONFIG, requested_by="admin", chat_interval_seconds=10)
    assert caught.value.status_code == 400
    assert "채팅 간격" in caught.value.message


def test_other_loads_do_not_get_chat_env() -> None:
    for kind in ("surge", "vision"):
        job = build_job(KINDS[kind], CONFIG, requested_by="admin")
        assert "CHAT_INTERVAL_SECONDS" not in env_of(job)
        assert "studypals.io/chat-interval-seconds" not in job["metadata"]["annotations"]


@pytest.mark.parametrize(
    "params",
    [
        {"count": 0},
        {"count": 701},
        {"ramp_seconds": -1},
        {"ramp_seconds": 301},
        {"hold_seconds": 5},
        {"hold_seconds": 901},
    ],
)
def test_surge_limits(params) -> None:
    with pytest.raises(LoadTestError) as caught:
        build_job(KINDS["surge"], CONFIG, requested_by="admin", **params)
    assert caught.value.status_code == 400


def test_vision_has_lower_limit() -> None:
    with pytest.raises(LoadTestError):
        build_job(KINDS["vision"], CONFIG, requested_by="admin", count=61)


def job_item(name: str, kind: str, conditions=None, created="2026-12-09T01:00:00Z", deleting=False) -> dict:
    metadata = {
        "name": name,
        "creationTimestamp": created,
        "labels": {"studypals.io/loadtest": "true", "studypals.io/loadtest-kind": kind},
        "annotations": {"studypals.io/count": "50", "studypals.io/ramp-seconds": "60", "studypals.io/hold-seconds": "120"},
    }
    if deleting:
        metadata["deletionTimestamp"] = "2026-12-09T01:05:00Z"
    return {"metadata": metadata, "status": {"conditions": conditions or []}}


@pytest.mark.parametrize(
    "conditions, deleting, state",
    [
        ([], False, "running"),
        ([], True, "stopping"),
        ([{"type": "Complete", "status": "True"}], False, "succeeded"),
        ([{"type": "Failed", "status": "True", "reason": "BackoffLimitExceeded"}], False, "failed"),
        ([{"type": "Failed", "status": "True", "reason": "DeadlineExceeded"}], False, "stopped"),
    ],
)
def test_summarize_job_states(conditions, deleting, state) -> None:
    summary = summarize_job(job_item("studyroom-loadtest-surge-a", "surge", conditions, deleting=deleting))
    assert summary["state"] == state
    assert summary["label"] == "접속 폭증"
    assert summary["count"] == 50
    assert summary["chatIntervalSeconds"] is None


def test_summarize_chat_job_shows_interval() -> None:
    item = job_item("studyroom-loadtest-chat-a", "chat")
    item["metadata"]["annotations"]["studypals.io/chat-interval-seconds"] = "5"
    summary = summarize_job(item)
    assert summary["label"] == "채팅 폭증"
    assert summary["chatIntervalSeconds"] == 5


class FakeKube:
    """Kubernetes Job API 흉내: 받은 요청을 기록하고 정해 둔 Job 목록을 돌려준다."""

    def __init__(self, items=None, delete_status=200) -> None:
        self.items = items or []
        self.delete_status = delete_status
        self.requests: list[tuple[str, str, dict]] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        self.requests.append((request.method, request.url.path, body))
        jobs_path = f"/apis/batch/v1/namespaces/{NAMESPACE}/jobs"
        if request.method == "GET" and request.url.path == jobs_path:
            assert request.url.params["labelSelector"] == "studypals.io/loadtest=true"
            return httpx.Response(200, json={"items": self.items})
        if request.method == "POST" and request.url.path == jobs_path:
            created = dict(body)
            created["metadata"] = {**body["metadata"], "creationTimestamp": "2026-12-09T02:00:00Z"}
            return httpx.Response(201, json=created)
        if request.method == "DELETE" and request.url.path.startswith(jobs_path + "/"):
            return httpx.Response(self.delete_status, json={"kind": "Status"})
        return httpx.Response(404)


def make_runner(tmp_path: Path, fake: FakeKube) -> LoadTestRunner:
    token = tmp_path / "token"
    token.write_text("t", encoding="utf-8")
    kube = KubeClient("https://kube", NAMESPACE, token, httpx.AsyncClient(transport=httpx.MockTransport(fake.handler)))
    return LoadTestRunner(kube, CONFIG)


def test_start_creates_job(tmp_path: Path) -> None:
    fake = FakeKube(items=[job_item("studyroom-loadtest-surge-old", "surge", [{"type": "Complete", "status": "True"}])])
    result = asyncio.run(make_runner(tmp_path, fake).start("surge", requested_by="admin", count=40))
    assert result["state"] == "running"
    assert result["count"] == 40
    method, path, body = fake.requests[-1]
    assert (method, path) == ("POST", f"/apis/batch/v1/namespaces/{NAMESPACE}/jobs")
    assert body["metadata"]["annotations"]["studypals.io/requested-by"] == "admin"


def test_start_creates_chat_job(tmp_path: Path) -> None:
    fake = FakeKube()
    result = asyncio.run(
        make_runner(tmp_path, fake).start("chat", requested_by="admin", count=20, chat_interval_seconds=4)
    )
    assert result["label"] == "채팅 폭증"
    assert result["chatIntervalSeconds"] == 4
    _, _, body = fake.requests[-1]
    assert env_of(body)["CHAT_INTERVAL_SECONDS"] == "4"


@pytest.mark.parametrize("deleting", [False, True])
def test_start_refuses_while_another_runs(tmp_path: Path, deleting: bool) -> None:
    fake = FakeKube(items=[job_item("studyroom-loadtest-vision-x", "vision", deleting=deleting)])
    with pytest.raises(LoadTestError) as caught:
        asyncio.run(make_runner(tmp_path, fake).start("surge", requested_by="admin"))
    assert caught.value.status_code == 409
    assert all(method != "POST" for method, _, _ in fake.requests)


def test_start_unknown_kind(tmp_path: Path) -> None:
    with pytest.raises(LoadTestError) as caught:
        asyncio.run(make_runner(tmp_path, FakeKube()).start("chaos", requested_by="admin"))
    assert caught.value.status_code == 404


def test_list_newest_first(tmp_path: Path) -> None:
    fake = FakeKube(items=[
        job_item("studyroom-loadtest-surge-a", "surge", created="2026-12-09T01:00:00Z"),
        job_item("studyroom-loadtest-vision-b", "vision", created="2026-12-09T03:00:00Z"),
    ])
    items = asyncio.run(make_runner(tmp_path, fake).list())
    assert [item["name"] for item in items] == ["studyroom-loadtest-vision-b", "studyroom-loadtest-surge-a"]


def test_stop_deletes_job_and_pods(tmp_path: Path) -> None:
    fake = FakeKube()
    asyncio.run(make_runner(tmp_path, fake).stop("studyroom-loadtest-surge-abc123"))
    method, path, body = fake.requests[-1]
    assert method == "DELETE"
    assert path.endswith("/jobs/studyroom-loadtest-surge-abc123")
    assert body == {"propagationPolicy": "Background"}


def test_stop_only_loadtest_jobs(tmp_path: Path) -> None:
    fake = FakeKube()
    with pytest.raises(LoadTestError):
        asyncio.run(make_runner(tmp_path, fake).stop("studyroom-api"))
    assert fake.requests == []


def test_stop_missing_job(tmp_path: Path) -> None:
    with pytest.raises(LoadTestError) as caught:
        asyncio.run(make_runner(tmp_path, FakeKube(delete_status=404)).stop("studyroom-loadtest-surge-gone"))
    assert caught.value.status_code == 404


def test_outside_cluster() -> None:
    runner = LoadTestRunner(None, CONFIG)
    with pytest.raises(LoadTestError) as caught:
        asyncio.run(runner.list())
    assert caught.value.status_code == 503


def test_result_reads_k6_log_of_latest_pod(tmp_path: Path) -> None:
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request.url)
        if request.url.path == f"/api/v1/namespaces/{NAMESPACE}/pods":
            assert request.url.params["labelSelector"] == "job-name=studyroom-loadtest-surge-a"
            return httpx.Response(200, json={"items": [
                {"metadata": {"name": "old", "creationTimestamp": "2026-12-09T01:00:00Z"}},
                {"metadata": {"name": "new", "creationTimestamp": "2026-12-09T02:00:00Z"}},
            ]})
        if request.url.path == f"/api/v1/namespaces/{NAMESPACE}/pods/new/log":
            assert request.url.params["container"] == "k6"
            assert request.url.params["tailLines"] == "80"
            return httpx.Response(200, text="heartbeat_gap_over_15s: 0")
        return httpx.Response(404)

    token = tmp_path / "token"
    token.write_text("t", encoding="utf-8")
    kube = KubeClient("https://kube", NAMESPACE, token, httpx.AsyncClient(transport=httpx.MockTransport(handler)))
    log = asyncio.run(LoadTestRunner(kube, CONFIG).result("studyroom-loadtest-surge-a"))
    assert log == "heartbeat_gap_over_15s: 0"


def test_result_without_pod(tmp_path: Path) -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"items": []})

    token = tmp_path / "token"
    token.write_text("t", encoding="utf-8")
    kube = KubeClient("https://kube", NAMESPACE, token, httpx.AsyncClient(transport=httpx.MockTransport(handler)))
    with pytest.raises(LoadTestError) as caught:
        asyncio.run(LoadTestRunner(kube, CONFIG).result("studyroom-loadtest-surge-a"))
    assert caught.value.status_code == 404
