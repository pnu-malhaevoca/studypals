"""main 파이프라인(Tekton, `team1` 네임스페이스) 진행 상태: 읽기 전용.

파이프라인은 dev 네임스페이스 밖에 있어서 차트로 권한을 줄 수 없다. `k8s/admin-pipeline-viewer.yaml`로
`team1`의 PipelineRun · TaskRun 조회 권한만 손으로 준다. 권한이 없으면 화면에 이유만 보여 준다.
"""
from typing import Any

import httpx

from kube import KubeClient

PIPELINE_LABEL = "tekton.dev/pipeline"
PIPELINE_RUN_LABEL = "tekton.dev/pipelineRun"
PIPELINE_TASK_LABEL = "tekton.dev/pipelineTask"
SHA_ANNOTATION = "pipelinesascode.tekton.dev/sha"
TITLE_ANNOTATION = "pipelinesascode.tekton.dev/sha-title"
TITLE_MAX_LENGTH = 80
CANCELLED_REASONS = {"Cancelled", "CancelledRunFinally", "StoppedRunFinally", "PipelineRunCancelled"}


def run_state(status: dict[str, Any]) -> str:
    conditions = status.get("conditions") or []
    if not conditions:
        return "pending"
    condition = conditions[0]
    reason = condition.get("reason", "")
    if condition.get("status") == "True":
        return "succeeded"
    if condition.get("status") == "False":
        return "cancelled" if reason in CANCELLED_REASONS else "failed"
    return "pending" if reason in ("PipelineRunPending", "Pending") else "running"


def summarize_pipelinerun(run: dict[str, Any], task_states: dict[str, str] | None = None) -> dict[str, Any]:
    metadata = run.get("metadata", {})
    labels = metadata.get("labels", {})
    annotations = metadata.get("annotations", {})
    status = run.get("status", {})
    sha = annotations.get(SHA_ANNOTATION) or labels.get(SHA_ANNOTATION) or ""
    title = (annotations.get(TITLE_ANNOTATION) or "").splitlines()[0] if annotations.get(TITLE_ANNOTATION) else ""
    summary: dict[str, Any] = {
        "name": metadata.get("name"),
        "sha": sha[:7] or None,
        "title": title[:TITLE_MAX_LENGTH],
        "state": run_state(status),
        "startedAt": status.get("startTime") or metadata.get("creationTimestamp"),
        "completedAt": status.get("completionTime"),
    }
    if task_states is not None:
        order = [ref.get("pipelineTaskName") for ref in status.get("childReferences") or []]
        names = [name for name in order if name] + sorted(set(task_states) - set(order))
        summary["tasks"] = [{"name": name, "state": task_states.get(name, "pending")} for name in names]
    return summary


class PipelineWatcher:
    def __init__(self, kube: KubeClient | None, namespace: str, pipeline_name: str, limit: int = 3) -> None:
        self.kube = kube
        self.namespace = namespace
        self.pipeline_name = pipeline_name
        self.limit = limit

    def _path(self, resource: str) -> str:
        return f"/apis/tekton.dev/v1/namespaces/{self.namespace}/{resource}"

    async def recent(self) -> dict[str, Any]:
        if self.kube is None:
            return {"available": False, "reason": "클러스터 밖에서는 파이프라인을 볼 수 없어요"}
        try:
            data = await self.kube.get(
                self._path("pipelineruns"), params={"labelSelector": f"{PIPELINE_LABEL}={self.pipeline_name}"}
            )
            runs = sorted(
                data.get("items", []),
                key=lambda run: run.get("metadata", {}).get("creationTimestamp") or "",
                reverse=True,
            )[: self.limit]
            summaries = []
            for index, run in enumerate(runs):
                # 단계별 상태는 가장 최근 실행만 본다 (요청 수를 줄인다).
                task_states = await self._task_states(run["metadata"]["name"]) if index == 0 else None
                summaries.append(summarize_pipelinerun(run, task_states))
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code in (401, 403):
                return {
                    "available": False,
                    "reason": f"{self.namespace}의 PipelineRun을 볼 권한이 없어요 (k8s/admin-pipeline-viewer.yaml 적용 필요)",
                }
            raise
        return {"available": True, "namespace": self.namespace, "pipeline": self.pipeline_name, "runs": summaries}

    async def _task_states(self, run_name: str) -> dict[str, str]:
        data = await self.kube.get(self._path("taskruns"), params={"labelSelector": f"{PIPELINE_RUN_LABEL}={run_name}"})
        states = {}
        for task in data.get("items", []):
            name = task.get("metadata", {}).get("labels", {}).get(PIPELINE_TASK_LABEL)
            if name:
                states[name] = run_state(task.get("status", {}))
        return states
