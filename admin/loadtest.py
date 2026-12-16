"""[접속 폭증] · [비전 폭증] · [채팅 폭증]: k6 Job을 만들고, 목록을 보고, 멈춘다.

- 대상은 공용 Router를 거치지 않는 `studyroom-web` Service (다른 팀 트래픽에 영향을 주지 않게).
- 학생 수 · 시간에 상한을 두고, Job에도 `activeDeadlineSeconds`를 걸어 관리자 대시보드가 죽어도 끝나게 한다.
- 부하 Job은 한 번에 하나만 돈다 (두 버튼을 겹쳐 누르면 측정값을 해석할 수 없다).
"""
import secrets
import string
from dataclasses import dataclass
from typing import Any

import httpx

from kube import KubeClient

LOADTEST_LABEL = "studypals.io/loadtest"
KIND_LABEL = "studypals.io/loadtest-kind"
# Job이 끝나도 결과(파드 로그)를 볼 수 있게 30분 남겼다가 지운다.
FINISHED_TTL_SECONDS = 1800
# 가입 · 방 만들기(setup)와 마무리에 쓰는 여유 시간
DEADLINE_MARGIN_SECONDS = 180
# k6 결과 요약이 40줄 남짓이라 넉넉히
RESULT_TAIL_LINES = 80
# 채팅 폭증에서 학생 한 명이 채팅을 보내는 평균 간격. 서버가 방 + 회원 기준 10초에 5건까지만 받으므로(RoomChatCommandService)
# 2초보다 짧게 하면 부하가 아니라 거절만 늘어난다.
CHAT_INTERVAL_DEFAULT_SECONDS = 10
CHAT_INTERVAL_MIN_SECONDS = 2
CHAT_INTERVAL_MAX_SECONDS = 60


class LoadTestError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.message = message
        self.status_code = status_code


@dataclass(frozen=True)
class LoadKind:
    name: str  # Job 이름 · 라벨에 쓰는 값
    label: str  # 화면에 보이는 이름
    script: str  # ConfigMap 안의 파일 이름
    count_env: str  # k6 스크립트가 읽는 인원 환경변수
    default_count: int
    max_count: int
    default_ramp_seconds: int
    default_hold_seconds: int
    max_hold_seconds: int
    cpu_limit: str
    memory_limit: str
    uses_chat_interval: bool = False  # 채팅 간격(CHAT_INTERVAL_SECONDS)을 받는 부하인지


KINDS: dict[str, LoadKind] = {
    "surge": LoadKind(
        name="surge",
        label="접속 폭증",
        script="students.js",
        count_env="STUDENTS",
        default_count=100,
        max_count=700,  # B2(원본 처리 한계) 약 325명의 2배(M5)를 잴 수 있게
        default_ramp_seconds=60,
        default_hold_seconds=240,
        max_hold_seconds=900,
        cpu_limit="1",
        memory_limit="1Gi",
    ),
    "vision": LoadKind(
        name="vision",
        label="비전 폭증",
        script="vision.js",
        count_env="CLIENTS",
        default_count=20,
        max_count=60,
        default_ramp_seconds=30,
        default_hold_seconds=180,
        max_hold_seconds=600,
        cpu_limit="500m",
        memory_limit="512Mi",
    ),
    "chat": LoadKind(
        name="chat",
        label="채팅 폭증",
        script="chat.js",
        count_env="STUDENTS",
        default_count=40,
        # 웹소켓은 연결을 오래 잡으므로 접속 폭증(700명)보다 낮게 둔다. 로컬에서 300명(웹소켓)이 k6 메모리 약 200MiB · CPU 약 12%였다.
        max_count=300,
        default_ramp_seconds=30,
        default_hold_seconds=180,
        max_hold_seconds=600,
        cpu_limit="1",
        memory_limit="512Mi",
        uses_chat_interval=True,
    ),
}


@dataclass(frozen=True)
class LoadTestConfig:
    k6_image: str
    scripts_configmap: str
    target: str


def _bounded(value: int | None, default: int, low: int, high: int, field: str) -> int:
    if value is None:
        return default
    if not low <= value <= high:
        raise LoadTestError(f"{field}은(는) {low}~{high} 사이여야 해요")
    return value


def _run_id() -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(6))


def build_job(
    kind: LoadKind,
    config: LoadTestConfig,
    *,
    count: int | None = None,
    ramp_seconds: int | None = None,
    hold_seconds: int | None = None,
    chat_interval_seconds: int | None = None,
    requested_by: str,
    run_id: str | None = None,
) -> dict[str, Any]:
    count = _bounded(count, kind.default_count, 1, kind.max_count, "인원")
    ramp = _bounded(ramp_seconds, kind.default_ramp_seconds, 0, 300, "늘리는 시간(초)")
    hold = _bounded(hold_seconds, kind.default_hold_seconds, 10, kind.max_hold_seconds, "유지 시간(초)")
    if not kind.uses_chat_interval and chat_interval_seconds is not None:
        raise LoadTestError(f"{kind.label}은(는) 채팅 간격을 쓰지 않아요")
    run_id = run_id or _run_id()
    labels = {"app": "studyroom-loadtest", LOADTEST_LABEL: "true", KIND_LABEL: kind.name}
    env = {
        "TARGET": config.target,
        kind.count_env: str(count),
        "RAMP_SECONDS": str(ramp),
        "HOLD_SECONDS": str(hold),
        "RUN_ID": run_id,
        # 가상 학생 계정은 실행마다 새로 만들고 비밀번호도 실행마다 다르다 (다른 사람이 로그인할 수 없게).
        "STUDENT_PASSWORD": secrets.token_urlsafe(18),
        "K6_NO_USAGE_REPORT": "true",
    }
    annotations = {
        "studypals.io/requested-by": requested_by,
        "studypals.io/count": str(count),
        "studypals.io/ramp-seconds": str(ramp),
        "studypals.io/hold-seconds": str(hold),
    }
    if kind.uses_chat_interval:
        interval = _bounded(
            chat_interval_seconds,
            CHAT_INTERVAL_DEFAULT_SECONDS,
            CHAT_INTERVAL_MIN_SECONDS,
            CHAT_INTERVAL_MAX_SECONDS,
            "채팅 간격(초)",
        )
        env["CHAT_INTERVAL_SECONDS"] = str(interval)
        annotations["studypals.io/chat-interval-seconds"] = str(interval)
    return {
        "apiVersion": "batch/v1",
        "kind": "Job",
        "metadata": {
            "name": f"studyroom-loadtest-{kind.name}-{run_id}",
            "labels": labels,
            "annotations": annotations,
        },
        "spec": {
            "backoffLimit": 0,
            "activeDeadlineSeconds": ramp + hold + DEADLINE_MARGIN_SECONDS,
            "ttlSecondsAfterFinished": FINISHED_TTL_SECONDS,
            "template": {
                "metadata": {"labels": labels},
                "spec": {
                    "restartPolicy": "Never",
                    "automountServiceAccountToken": False,
                    "containers": [
                        {
                            "name": "k6",
                            "image": config.k6_image,
                            "args": ["run", "--quiet", f"/scripts/{kind.script}"],
                            "env": [{"name": key, "value": value} for key, value in env.items()],
                            "volumeMounts": [{"name": "scripts", "mountPath": "/scripts", "readOnly": True}],
                            "resources": {
                                "requests": {"cpu": "100m", "memory": "128Mi"},
                                "limits": {"cpu": kind.cpu_limit, "memory": kind.memory_limit},
                            },
                            "securityContext": {
                                "allowPrivilegeEscalation": False,
                                "runAsNonRoot": True,
                                "capabilities": {"drop": ["ALL"]},
                                "seccompProfile": {"type": "RuntimeDefault"},
                            },
                        }
                    ],
                    "volumes": [{"name": "scripts", "configMap": {"name": config.scripts_configmap}}],
                },
            },
        },
    }


def summarize_job(job: dict[str, Any]) -> dict[str, Any]:
    metadata = job.get("metadata", {})
    labels = metadata.get("labels", {})
    annotations = metadata.get("annotations", {})
    status = job.get("status", {})
    conditions = {c.get("type"): c for c in status.get("conditions") or [] if c.get("status") == "True"}
    if "Complete" in conditions:
        state = "succeeded"
    elif "Failed" in conditions:
        reason = conditions["Failed"].get("reason")
        state = "stopped" if reason == "DeadlineExceeded" else "failed"
    elif metadata.get("deletionTimestamp"):
        state = "stopping"
    else:
        state = "running"
    kind = KINDS.get(labels.get(KIND_LABEL, ""))

    def number(key: str) -> int | None:
        value = annotations.get(key)
        return int(value) if value and value.isdigit() else None

    return {
        "name": metadata.get("name"),
        "kind": labels.get(KIND_LABEL),
        "label": kind.label if kind else labels.get(KIND_LABEL),
        "state": state,
        "count": number("studypals.io/count"),
        "rampSeconds": number("studypals.io/ramp-seconds"),
        "holdSeconds": number("studypals.io/hold-seconds"),
        "chatIntervalSeconds": number("studypals.io/chat-interval-seconds"),
        "createdAt": metadata.get("creationTimestamp"),
        "completedAt": status.get("completionTime"),
    }


class LoadTestRunner:
    def __init__(self, kube: KubeClient | None, config: LoadTestConfig) -> None:
        self.kube = kube
        self.config = config

    def _require_kube(self) -> KubeClient:
        if self.kube is None:
            raise LoadTestError("클러스터 밖에서는 부하 Job을 만들 수 없어요", status_code=503)
        return self.kube

    def _jobs_path(self, kube: KubeClient) -> str:
        return f"/apis/batch/v1/namespaces/{kube.namespace}/jobs"

    async def list(self) -> list[dict[str, Any]]:
        kube = self._require_kube()
        data = await kube.get(self._jobs_path(kube), params={"labelSelector": f"{LOADTEST_LABEL}=true"})
        jobs = [summarize_job(item) for item in data.get("items", [])]
        return sorted(jobs, key=lambda job: job.get("createdAt") or "", reverse=True)

    async def start(self, kind_name: str, *, requested_by: str, **params: int | None) -> dict[str, Any]:
        kind = KINDS.get(kind_name)
        if kind is None:
            raise LoadTestError("알 수 없는 부하 종류예요", status_code=404)
        kube = self._require_kube()
        job = build_job(kind, self.config, requested_by=requested_by, **params)
        running = [item for item in await self.list() if item["state"] in ("running", "stopping")]
        if running:
            raise LoadTestError(f"이미 실행 중인 부하가 있어요 ({running[0]['label']})", status_code=409)
        created = await kube.request("POST", self._jobs_path(kube), json=job)
        return summarize_job(created)

    async def result(self, name: str) -> str:
        """Job 파드 로그의 끝부분 (k6 결과 요약). 아직 실행 중이면 진행 로그가 나온다."""
        kube = self._require_kube()
        if not name.startswith("studyroom-loadtest-"):
            raise LoadTestError("부하 Job이 아니에요", status_code=404)
        pods = await kube.get(
            f"/api/v1/namespaces/{kube.namespace}/pods", params={"labelSelector": f"job-name={name}"}
        )
        items = sorted(
            pods.get("items", []), key=lambda pod: pod.get("metadata", {}).get("creationTimestamp") or ""
        )
        if not items:
            raise LoadTestError("결과를 볼 파드가 없어요 (끝난 지 30분이 지나면 지워져요)", status_code=404)
        pod_name = items[-1]["metadata"]["name"]
        try:
            return await kube.get_text(
                f"/api/v1/namespaces/{kube.namespace}/pods/{pod_name}/log",
                params={"container": "k6", "tailLines": str(RESULT_TAIL_LINES)},
            )
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code == 400:
                # 컨테이너가 아직 시작하지 않았다 (이미지 받는 중 등)
                return ""
            raise

    async def stop(self, name: str) -> None:
        kube = self._require_kube()
        if not name.startswith("studyroom-loadtest-"):
            raise LoadTestError("부하 Job이 아니에요", status_code=404)
        # 파드까지 함께 지운다 (Background: Job을 먼저 지우고 파드는 가비지 컬렉터가 정리).
        try:
            await kube.request(
                "DELETE", f"{self._jobs_path(kube)}/{name}", json={"propagationPolicy": "Background"}
            )
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code == 404:
                raise LoadTestError("이미 끝났거나 없는 부하예요", status_code=404) from exc
            raise
