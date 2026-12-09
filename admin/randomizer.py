"""[무작위]: 정해진 시간 동안 [배포] · [방 죽이기]를 무작위 순서 · 간격으로 실행한다 (#59).

부하([접속 폭증])는 따로 켜 둔다. 한 번에 하나만 돌고, 언제든 멈출 수 있다.
admin 파드 안의 작업이라 파드가 다시 뜨면 멈춘다 (다시 시작하지 않는다).
"""
import asyncio
import logging
import random
from datetime import datetime, timedelta, timezone
from typing import Any, Awaitable, Callable

from actions import ActionError, ActionRunner

logger = logging.getLogger("admin.random")

RANDOM_ACTIONS = {"restart": "배포", "kill-pod": "방 죽이기"}
MAX_DURATION_SECONDS = 900
MIN_INTERVAL_SECONDS = 20
MAX_INTERVAL_SECONDS = 300

# (kind, label, detail, ok, by) → 이벤트 기록. 그때의 지표는 기록하는 쪽이 붙인다.
Recorder = Callable[..., Awaitable[Any]]


class RandomError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.message = message
        self.status_code = status_code


def _iso(moment: datetime) -> str:
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


class RandomRunner:
    def __init__(
        self,
        actions: ActionRunner,
        record: Recorder,
        rng: random.Random | None = None,
        sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
    ) -> None:
        self.actions = actions
        self.record = record
        self.rng = rng or random.SystemRandom()
        self.sleep = sleep
        self._task: asyncio.Task | None = None
        self._settings: dict[str, Any] = {}
        self._steps = 0

    @property
    def running(self) -> bool:
        return self._task is not None and not self._task.done()

    def status(self) -> dict[str, Any]:
        return {"running": self.running, "steps": self._steps, **self._settings}

    async def start(
        self,
        *,
        duration_seconds: int,
        min_interval_seconds: int,
        max_interval_seconds: int,
        actions: list[str],
        requested_by: str,
    ) -> dict[str, Any]:
        if not 30 <= duration_seconds <= MAX_DURATION_SECONDS:
            raise RandomError(f"실행 시간은 30~{MAX_DURATION_SECONDS}초로 정해 주세요")
        if not MIN_INTERVAL_SECONDS <= min_interval_seconds <= max_interval_seconds <= MAX_INTERVAL_SECONDS:
            raise RandomError(
                f"간격은 {MIN_INTERVAL_SECONDS}~{MAX_INTERVAL_SECONDS}초 사이에서, 최소가 최대보다 크지 않게 정해 주세요"
            )
        chosen = list(dict.fromkeys(actions))
        if not chosen or any(action not in RANDOM_ACTIONS for action in chosen):
            raise RandomError(f"동작은 {', '.join(RANDOM_ACTIONS)} 중에서 골라 주세요")
        if self.running:
            raise RandomError("[무작위]가 이미 실행 중이에요", status_code=409)

        started = datetime.now(timezone.utc)
        self._steps = 0
        self._settings = {
            "startedAt": _iso(started),
            "endsAt": _iso(started + timedelta(seconds=duration_seconds)),
            "durationSeconds": duration_seconds,
            "minIntervalSeconds": min_interval_seconds,
            "maxIntervalSeconds": max_interval_seconds,
            "actions": chosen,
            "requestedBy": requested_by,
        }
        labels = ", ".join(RANDOM_ACTIONS[action] for action in chosen)
        await self.record(
            "random", "무작위 시작",
            f"{duration_seconds}초 동안 {min_interval_seconds}~{max_interval_seconds}초 간격, {labels}",
            by=requested_by,
        )
        self._task = asyncio.create_task(
            self._run(duration_seconds, min_interval_seconds, max_interval_seconds, chosen, requested_by)
        )
        return self.status()

    async def stop(self, *, requested_by: str) -> dict[str, Any]:
        if not self.running:
            raise RandomError("실행 중인 [무작위]가 없어요", status_code=404)
        self._task.cancel()
        try:
            await self._task
        except asyncio.CancelledError:
            pass
        await self.record("random", "무작위 멈춤", f"{self._steps}번 실행 후 멈춤", by=requested_by)
        return self.status()

    async def aclose(self) -> None:
        if self.running:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass

    async def _run(self, duration: int, low: int, high: int, actions: list[str], by: str) -> None:
        loop = asyncio.get_running_loop()
        deadline = loop.time() + duration
        while True:
            delay = self.rng.uniform(low, high)
            if loop.time() + delay > deadline:
                break
            await self.sleep(delay)
            action = self.rng.choice(actions)
            self._steps += 1
            await self._step(action, by)
        await self.record("random", "무작위 끝", f"{self._steps}번 실행", by=by)

    async def _step(self, action: str, by: str) -> None:
        label = f"무작위 · {RANDOM_ACTIONS[action]}"
        try:
            if action == "restart":
                result = await self.actions.restart(None, requested_by=by)
                detail = f"{', '.join(result['targets'])} 롤링 재시작"
            else:
                result = await self.actions.kill_pod(requested_by=by)
                detail = f"{result['pod']} 삭제, 남은 준비 파드 {result['remainingReady']}개"
            await self.record(action, label, detail, by=by)
        except ActionError as exc:
            # 이미 배포 중 · 파드 부족 같은 거절은 건너뛰고 계속한다.
            await self.record(action, label, f"건너뜀: {exc.message}", ok=False, by=by)
        except Exception as exc:  # noqa: BLE001 - 한 번 실패로 전체 실행을 멈추지 않는다
            logger.warning("무작위 동작 실패: %s %s", action, type(exc).__name__)
            await self.record(action, label, f"실패: {type(exc).__name__}", ok=False, by=by)
