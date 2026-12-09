"""[배포](롤링 재시작) · [방 죽이기](api 파드 1개 삭제): 자기 네임스페이스의 Deployment · 파드만 다룬다.

새 버전 배포는 main 머지 → Tekton → Argo CD가 한다. [배포] 버튼은 부하 중에 롤링 업데이트가
끊김 없이 지나가는지 바로 보여 주려고 `oc rollout restart`와 같은 일을 한다.
"""
import random
from datetime import datetime, timezone
from typing import Any

import httpx

from kube import KubeClient
from status import summarize_deployment

RESTART_TARGETS = ("api", "web", "vision")
DEFAULT_RESTART_TARGETS = ("api", "web")
KILL_COMPONENT = "api"
# 준비된 api 파드가 이보다 적으면 지우지 않는다 (마지막 1개를 지우면 서비스가 멈춘다).
MIN_READY_TO_KILL = 2
RESTARTED_AT_ANNOTATION = "kubectl.kubernetes.io/restartedAt"
STRATEGIC_MERGE_PATCH = "application/strategic-merge-patch+json"


class ActionError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.message = message
        self.status_code = status_code


def is_ready(pod: dict[str, Any]) -> bool:
    if pod.get("metadata", {}).get("deletionTimestamp"):
        return False
    status = pod.get("status", {})
    if status.get("phase") != "Running":
        return False
    return any(c.get("type") == "Ready" and c.get("status") == "True" for c in status.get("conditions", []))


def restart_patch(restarted_at: str) -> dict[str, Any]:
    """`oc rollout restart`와 같은 패치: 파드 템플릿 주석이 바뀌면 Deployment가 롤링 업데이트를 한다.

    Argo CD는 last-applied 기준으로 비교하므로 차트에 없는 이 주석은 차이로 보지 않는다.
    """
    return {"spec": {"template": {"metadata": {"annotations": {RESTARTED_AT_ANNOTATION: restarted_at}}}}}


class ActionRunner:
    def __init__(self, kube: KubeClient | None, rng: random.Random | None = None) -> None:
        self.kube = kube
        self.rng = rng or random.SystemRandom()

    def _require_kube(self) -> KubeClient:
        if self.kube is None:
            raise ActionError("클러스터 밖에서는 쓸 수 없어요", status_code=503)
        return self.kube

    async def restart(self, targets: list[str] | None, *, requested_by: str) -> dict[str, Any]:
        kube = self._require_kube()
        chosen = list(dict.fromkeys(targets or DEFAULT_RESTART_TARGETS))
        unknown = [t for t in chosen if t not in RESTART_TARGETS]
        if not chosen or unknown:
            raise ActionError(f"배포할 서비스는 {', '.join(RESTART_TARGETS)} 중에서 골라 주세요")

        deployments = {
            item.get("metadata", {}).get("labels", {}).get("component"): item for item in await kube.deployments()
        }
        missing = [t for t in chosen if t not in deployments]
        if missing:
            raise ActionError(f"Deployment가 없어요 ({', '.join(missing)})", status_code=404)
        busy = [t for t in chosen if summarize_deployment(deployments[t])["rollingOut"]]
        if busy:
            raise ActionError(f"이미 배포 중이에요 ({', '.join(busy)}). 끝난 뒤 다시 눌러 주세요", status_code=409)

        restarted_at = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        for target in chosen:
            name = deployments[target]["metadata"]["name"]
            await kube.request(
                "PATCH",
                f"/apis/apps/v1/namespaces/{kube.namespace}/deployments/{name}",
                json=restart_patch(restarted_at),
                content_type=STRATEGIC_MERGE_PATCH,
            )
        return {"targets": chosen, "restartedAt": restarted_at, "requestedBy": requested_by}

    async def kill_pod(self, *, requested_by: str) -> dict[str, Any]:
        kube = self._require_kube()
        pods = await kube.get(
            f"/api/v1/namespaces/{kube.namespace}/pods",
            params={"labelSelector": f"app=studyroom,component={KILL_COMPONENT}"},
        )
        ready = [pod for pod in pods.get("items", []) if is_ready(pod)]
        if len(ready) < MIN_READY_TO_KILL:
            raise ActionError(
                f"준비된 {KILL_COMPONENT} 파드가 {len(ready)}개뿐이라 지우면 서비스가 멈춰요 "
                f"({MIN_READY_TO_KILL}개 이상일 때만 지워요)",
                status_code=409,
            )
        victim = self.rng.choice(ready)["metadata"]["name"]
        try:
            # 기본 유예 시간으로 지운다 (B4 측정과 같은 조건). PDB는 축출(eviction)에만 적용된다.
            await kube.request("DELETE", f"/api/v1/namespaces/{kube.namespace}/pods/{victim}")
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code == 404:
                raise ActionError("그 파드는 이미 지워졌어요. 다시 눌러 주세요", status_code=409) from exc
            raise
        return {"pod": victim, "remainingReady": len(ready) - 1, "requestedBy": requested_by}
