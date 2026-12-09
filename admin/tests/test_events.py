"""events.py 테스트."""
from events import EventLog


def test_record_keeps_metrics_and_lists_newest_first() -> None:
    log = EventLog()
    log.record("restart", "배포", "api, web", by="admin", metrics={"errorRate": 0.01, "heartbeatP95Seconds": 0.02})
    log.record("kill-pod", "방 죽이기", "거절", ok=False)

    items = log.list()
    assert [e["label"] for e in items] == ["방 죽이기", "배포"]
    assert items[1]["errorRate"] == 0.01 and items[1]["heartbeatP95Seconds"] == 0.02
    assert items[1]["by"] == "admin" and items[1]["at"].endswith("Z")
    assert items[0]["ok"] is False and items[0]["errorRate"] is None


def test_keeps_only_recent_events() -> None:
    log = EventLog(max_events=3)
    for i in range(5):
        log.record("random", str(i), "")
    assert [e["label"] for e in log.list()] == ["4", "3", "2"]
