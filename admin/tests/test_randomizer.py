"""randomizer.py 테스트: 실제로 기다리지 않도록 sleep을 바꿔 끼운다."""
import asyncio
import random

import pytest

from async_util import run_async

from actions import ActionError
from randomizer import RandomError, RandomRunner


class FakeActions:
    def __init__(self, kill_error: ActionError | None = None) -> None:
        self.calls: list[str] = []
        self.kill_error = kill_error

    async def restart(self, targets, *, requested_by: str):
        self.calls.append("restart")
        return {"targets": ["api", "web"]}

    async def kill_pod(self, *, requested_by: str):
        self.calls.append("kill-pod")
        if self.kill_error:
            raise self.kill_error
        return {"pod": "studyroom-api-x", "remainingReady": 2}


class Recorder:
    def __init__(self) -> None:
        self.events: list[tuple[str, str, str, bool]] = []

    async def __call__(self, kind, label, detail, *, ok=True, by=None):
        self.events.append((kind, label, detail, ok))


def fast_clock(monkeypatch: pytest.MonkeyPatch):
    """가짜 sleep이 이벤트 루프 시계를 앞으로 돌린다."""
    now = [0.0]
    loop = asyncio.get_running_loop()
    monkeypatch.setattr(loop, "time", lambda: now[0])

    async def sleep(seconds: float) -> None:
        now[0] += seconds
        await asyncio.sleep(0)

    return sleep


async def run_to_end(runner: RandomRunner) -> None:
    while runner.running:
        await asyncio.sleep(0)


START = dict(duration_seconds=100, min_interval_seconds=20, max_interval_seconds=20, requested_by="admin")


@run_async
async def test_runs_actions_until_duration_ends(monkeypatch: pytest.MonkeyPatch) -> None:
    actions, rec = FakeActions(), Recorder()
    runner = RandomRunner(actions, rec, rng=random.Random(1), sleep=fast_clock(monkeypatch))

    status = await runner.start(actions=["restart", "kill-pod"], **START)
    assert status["running"] is True and status["actions"] == ["restart", "kill-pod"]
    await run_to_end(runner)

    # 100초 동안 20초 간격 → 5번
    assert len(actions.calls) == 5
    assert set(actions.calls) <= {"restart", "kill-pod"}
    assert rec.events[0][1] == "무작위 시작" and rec.events[-1][1] == "무작위 끝"
    assert runner.status()["steps"] == 5


@run_async
async def test_rejected_action_is_recorded_and_run_continues(monkeypatch: pytest.MonkeyPatch) -> None:
    actions = FakeActions(kill_error=ActionError("준비된 api 파드가 2개 미만이에요", 409))
    rec = Recorder()
    runner = RandomRunner(actions, rec, rng=random.Random(1), sleep=fast_clock(monkeypatch))

    await runner.start(actions=["kill-pod"], **START)
    await run_to_end(runner)

    skipped = [e for e in rec.events if e[0] == "kill-pod"]
    assert len(skipped) == 5 and all(not e[3] and "건너뜀" in e[2] for e in skipped)


@run_async
async def test_stop_cancels_run() -> None:
    gate = asyncio.Event()

    async def blocked_sleep(_seconds: float) -> None:
        await gate.wait()

    actions, rec = FakeActions(), Recorder()
    runner = RandomRunner(actions, rec, sleep=blocked_sleep)
    await runner.start(actions=["restart"], **START)
    await asyncio.sleep(0)

    with pytest.raises(RandomError) as exc:
        await runner.start(actions=["restart"], **START)
    assert exc.value.status_code == 409

    status = await runner.stop(requested_by="admin")
    assert status["running"] is False and actions.calls == []
    assert rec.events[-1][1] == "무작위 멈춤"
    with pytest.raises(RandomError) as exc:
        await runner.stop(requested_by="admin")
    assert exc.value.status_code == 404


@pytest.mark.parametrize(
    "overrides",
    [
        {"duration_seconds": 10},
        {"duration_seconds": 901},
        {"min_interval_seconds": 5},
        {"min_interval_seconds": 60, "max_interval_seconds": 30},
        {"max_interval_seconds": 301},
        {"actions": []},
        {"actions": ["scale-down"]},
    ],
)
@run_async
async def test_rejects_bad_settings(overrides: dict) -> None:
    runner = RandomRunner(FakeActions(), Recorder())
    params = {**START, "actions": ["restart"], **overrides}
    with pytest.raises(RandomError) as exc:
        await runner.start(**params)
    assert exc.value.status_code == 400
    assert runner.running is False
