"""pipeline.py 테스트: main 파이프라인 진행 상태 (읽기 전용, team1)."""
import asyncio
from pathlib import Path

import httpx
import pytest

from kube import KubeClient
from pipeline import PipelineWatcher, run_state, summarize_pipelinerun


def condition(status: str, reason: str) -> dict:
    return {"conditions": [{"type": "Succeeded", "status": status, "reason": reason}]}


@pytest.mark.parametrize(
    ("status", "expected"),
    [
        ({}, "pending"),
        (condition("Unknown", "Running"), "running"),
        (condition("Unknown", "PipelineRunPending"), "pending"),
        (condition("True", "Succeeded"), "succeeded"),
        (condition("False", "Failed"), "failed"),
        (condition("False", "Cancelled"), "cancelled"),
    ],
)
def test_run_state(status: dict, expected: str) -> None:
    assert run_state(status) == expected


def pipelinerun(name: str, created: str, status: dict | None = None) -> dict:
    return {
        "metadata": {
            "name": name,
            "creationTimestamp": created,
            "labels": {"tekton.dev/pipeline": "studypals-main"},
            "annotations": {
                "pipelinesascode.tekton.dev/sha": "11e8cb4792984268b1cb60ad7964dd6d30622175",
                "pipelinesascode.tekton.dev/sha-title": "Merge pull request #67\n\nbody",
            },
        },
        "status": {
            **(status or condition("Unknown", "Running")),
            "startTime": created,
            "childReferences": [
                {"pipelineTaskName": "fetch-repository"},
                {"pipelineTaskName": "api-build"},
                {"pipelineTaskName": "update-dev-values"},
            ],
        },
    }


def test_summarize_pipelinerun_orders_tasks_and_trims_title() -> None:
    summary = summarize_pipelinerun(
        pipelinerun("studypals-main-a", "2026-12-09T06:02:20Z"),
        {"api-build": "running", "fetch-repository": "succeeded"},
    )
    assert summary["sha"] == "11e8cb4"
    assert summary["title"] == "Merge pull request #67"
    assert summary["state"] == "running"
    assert summary["tasks"] == [
        {"name": "fetch-repository", "state": "succeeded"},
        {"name": "api-build", "state": "running"},
        {"name": "update-dev-values", "state": "pending"},
    ]


class FakeTekton:
    def __init__(self, status_code: int = 200) -> None:
        self.status_code = status_code
        self.paths: list[str] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        self.paths.append(request.url.path)
        if self.status_code != 200:
            return httpx.Response(self.status_code, json={"kind": "Status"})
        if request.url.path == "/apis/tekton.dev/v1/namespaces/team1/pipelineruns":
            assert request.url.params["labelSelector"] == "tekton.dev/pipeline=studypals-main"
            return httpx.Response(200, json={"items": [
                pipelinerun("old", "2026-12-08T01:00:00Z", condition("True", "Succeeded")),
                pipelinerun("new", "2026-12-09T06:00:00Z"),
                pipelinerun("older", "2026-12-07T01:00:00Z", condition("False", "Failed")),
                pipelinerun("oldest", "2026-12-06T01:00:00Z", condition("False", "Cancelled")),
            ]})
        if request.url.path == "/apis/tekton.dev/v1/namespaces/team1/taskruns":
            assert request.url.params["labelSelector"] == "tekton.dev/pipelineRun=new"
            return httpx.Response(200, json={"items": [
                {"metadata": {"labels": {"tekton.dev/pipelineTask": "fetch-repository"}}, "status": condition("True", "Succeeded")},
            ]})
        return httpx.Response(404)


def make_watcher(tmp_path: Path, fake: FakeTekton) -> PipelineWatcher:
    token = tmp_path / "token"
    token.write_text("t", encoding="utf-8")
    kube = KubeClient("https://kube", "team1-dev", token, httpx.AsyncClient(transport=httpx.MockTransport(fake.handler)))
    return PipelineWatcher(kube, "team1", "studypals-main", limit=3)


def test_recent_runs_newest_first_with_tasks_for_latest(tmp_path: Path) -> None:
    result = asyncio.run(make_watcher(tmp_path, FakeTekton()).recent())
    assert result["available"] is True
    assert [run["name"] for run in result["runs"]] == ["new", "old", "older"]
    assert result["runs"][0]["tasks"][0] == {"name": "fetch-repository", "state": "succeeded"}
    assert "tasks" not in result["runs"][1]


@pytest.mark.parametrize("status_code", [401, 403])
def test_without_permission_shows_reason(tmp_path: Path, status_code: int) -> None:
    result = asyncio.run(make_watcher(tmp_path, FakeTekton(status_code)).recent())
    assert result["available"] is False
    assert "admin-pipeline-viewer" in result["reason"]


def test_other_errors_raise(tmp_path: Path) -> None:
    with pytest.raises(httpx.HTTPStatusError):
        asyncio.run(make_watcher(tmp_path, FakeTekton(500)).recent())


def test_outside_cluster() -> None:
    result = asyncio.run(PipelineWatcher(None, "team1", "studypals-main").recent())
    assert result["available"] is False
