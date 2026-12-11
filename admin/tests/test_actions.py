"""actions.py 테스트: [배포](롤링 재시작) · [방 죽이기] (Kubernetes API는 MockTransport)."""
import asyncio
import json
import random
from pathlib import Path

import httpx
import pytest

from actions import RESTARTED_AT_ANNOTATION, STRATEGIC_MERGE_PATCH, ActionError, ActionRunner, is_ready
from kube import KubeClient

NAMESPACE = "team1-dev"


def deployment(component: str, *, rolling: bool = False) -> dict:
    replicas = 2
    return {
        "metadata": {"name": f"studyroom-{component}", "labels": {"app": "studyroom", "component": component}, "generation": 3},
        "spec": {"replicas": replicas, "template": {"spec": {"containers": [{"image": f"x/{component}:abc1234"}]}}},
        "status": {
            "observedGeneration": 3,
            "replicas": replicas,
            "updatedReplicas": 1 if rolling else replicas,
            "readyReplicas": replicas,
            "availableReplicas": replicas,
        },
    }


def pod(name: str, *, ready: bool = True, deleting: bool = False, phase: str = "Running") -> dict:
    metadata = {"name": name}
    if deleting:
        metadata["deletionTimestamp"] = "2026-12-09T07:00:00Z"
    return {
        "metadata": metadata,
        "status": {"phase": phase, "conditions": [{"type": "Ready", "status": "True" if ready else "False"}]},
    }


class FakeKube:
    def __init__(self, deployments=None, pods=None, delete_status=200) -> None:
        self.deployments = deployments or []
        self.pods = pods or []
        self.delete_status = delete_status
        self.requests: list[tuple[str, str, dict | None, str | None]] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content) if request.content else None
        self.requests.append((request.method, request.url.path, body, request.headers.get("content-type")))
        deployments_path = f"/apis/apps/v1/namespaces/{NAMESPACE}/deployments"
        pods_path = f"/api/v1/namespaces/{NAMESPACE}/pods"
        if request.method == "GET" and request.url.path == deployments_path:
            return httpx.Response(200, json={"items": self.deployments})
        if request.method == "PATCH" and request.url.path.startswith(deployments_path + "/"):
            return httpx.Response(200, json={})
        if request.method == "GET" and request.url.path == pods_path:
            assert request.url.params["labelSelector"] == "app=studyroom,component=api"
            return httpx.Response(200, json={"items": self.pods})
        if request.method == "DELETE" and request.url.path.startswith(pods_path + "/"):
            return httpx.Response(self.delete_status, json={"kind": "Status"})
        return httpx.Response(404)

    def calls(self, method: str) -> list[tuple[str, dict | None, str | None]]:
        return [(path, body, ctype) for m, path, body, ctype in self.requests if m == method]


def make_runner(tmp_path: Path, fake: FakeKube) -> ActionRunner:
    token = tmp_path / "token"
    token.write_text("t", encoding="utf-8")
    kube = KubeClient("https://kube", NAMESPACE, token, httpx.AsyncClient(transport=httpx.MockTransport(fake.handler)))
    return ActionRunner(kube, rng=random.Random(0))


ALL = [deployment("api"), deployment("web"), deployment("vision"), deployment("admin")]


def test_restart_defaults_to_api_and_web_with_rollout_restart_patch(tmp_path: Path) -> None:
    fake = FakeKube(deployments=ALL)
    result = asyncio.run(make_runner(tmp_path, fake).restart(None, requested_by="admin"))
    assert result["targets"] == ["api", "web"]
    patches = fake.calls("PATCH")
    assert [path for path, _, _ in patches] == [
        f"/apis/apps/v1/namespaces/{NAMESPACE}/deployments/studyroom-api",
        f"/apis/apps/v1/namespaces/{NAMESPACE}/deployments/studyroom-web",
    ]
    for _, body, content_type in patches:
        assert content_type == STRATEGIC_MERGE_PATCH
        annotations = body["spec"]["template"]["metadata"]["annotations"]
        assert annotations == {RESTARTED_AT_ANNOTATION: result["restartedAt"]}


def test_restart_selected_targets_deduplicated(tmp_path: Path) -> None:
    fake = FakeKube(deployments=ALL)
    result = asyncio.run(make_runner(tmp_path, fake).restart(["vision", "vision"], requested_by="admin"))
    assert result["targets"] == ["vision"]
    assert len(fake.calls("PATCH")) == 1


@pytest.mark.parametrize("targets", [["admin"], ["postgres"], ["api", "redis"]])
def test_restart_rejects_unknown_targets(tmp_path: Path, targets: list[str]) -> None:
    fake = FakeKube(deployments=ALL)
    with pytest.raises(ActionError) as caught:
        asyncio.run(make_runner(tmp_path, fake).restart(targets, requested_by="admin"))
    assert caught.value.status_code == 400
    assert fake.calls("PATCH") == []


def test_restart_refuses_while_rolling_out(tmp_path: Path) -> None:
    fake = FakeKube(deployments=[deployment("api", rolling=True), deployment("web")])
    with pytest.raises(ActionError) as caught:
        asyncio.run(make_runner(tmp_path, fake).restart(["api", "web"], requested_by="admin"))
    assert caught.value.status_code == 409
    assert "api" in caught.value.message
    # 하나라도 진행 중이면 아무것도 바꾸지 않는다
    assert fake.calls("PATCH") == []


def test_restart_missing_deployment(tmp_path: Path) -> None:
    fake = FakeKube(deployments=[deployment("api")])
    with pytest.raises(ActionError) as caught:
        asyncio.run(make_runner(tmp_path, fake).restart(["web"], requested_by="admin"))
    assert caught.value.status_code == 404


def test_kill_pod_deletes_one_ready_api_pod(tmp_path: Path) -> None:
    fake = FakeKube(pods=[pod("api-a"), pod("api-b"), pod("api-c", ready=False)])
    result = asyncio.run(make_runner(tmp_path, fake).kill_pod(requested_by="admin"))
    assert result["pod"] in ("api-a", "api-b")
    assert result["remainingReady"] == 1
    deletes = fake.calls("DELETE")
    assert [path for path, _, _ in deletes] == [f"/api/v1/namespaces/{NAMESPACE}/pods/{result['pod']}"]


@pytest.mark.parametrize(
    "pods",
    [
        [pod("api-a")],
        [pod("api-a"), pod("api-b", ready=False)],
        [pod("api-a"), pod("api-b", deleting=True)],
        [pod("api-a"), pod("api-b", phase="Pending")],
        [],
    ],
)
def test_kill_pod_refuses_when_last_ready_pod(tmp_path: Path, pods: list[dict]) -> None:
    fake = FakeKube(pods=pods)
    with pytest.raises(ActionError) as caught:
        asyncio.run(make_runner(tmp_path, fake).kill_pod(requested_by="admin"))
    assert caught.value.status_code == 409
    assert fake.calls("DELETE") == []


def test_kill_pod_already_gone(tmp_path: Path) -> None:
    fake = FakeKube(pods=[pod("api-a"), pod("api-b")], delete_status=404)
    with pytest.raises(ActionError) as caught:
        asyncio.run(make_runner(tmp_path, fake).kill_pod(requested_by="admin"))
    assert caught.value.status_code == 409


def test_actions_need_cluster() -> None:
    runner = ActionRunner(None)
    with pytest.raises(ActionError) as caught:
        asyncio.run(runner.kill_pod(requested_by="admin"))
    assert caught.value.status_code == 503


def test_is_ready() -> None:
    assert is_ready(pod("a"))
    assert not is_ready(pod("a", ready=False))
    assert not is_ready(pod("a", deleting=True))
    assert not is_ready({"metadata": {}, "status": {}})
