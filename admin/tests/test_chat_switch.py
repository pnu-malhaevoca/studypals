"""chat_switch.py 테스트: api 내부 API를 MockTransport로 흉내 낸다."""
import json

import httpx
import pytest

from async_util import run_async

from chat_switch import ChatSwitchError, ChatTransportClient

URL = "http://studyroom-api:8080/api/internal/chat-transport"
TOKEN = "test-only-internal-token"


def client_with(handler, token: str = TOKEN) -> ChatTransportClient:
    return ChatTransportClient(httpx.AsyncClient(transport=httpx.MockTransport(handler)), URL, token)


@run_async
async def test_get_and_change_send_token() -> None:
    seen: list[httpx.Request] = []
    state = {"transport": "polling"}

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.method == "PUT":
            state["transport"] = json.loads(request.content)["transport"]
        return httpx.Response(200, json=state)

    chat = client_with(handler)
    assert await chat.current() == "polling"
    assert await chat.change("websocket") == "websocket"
    assert all(r.headers["X-Internal-Token"] == TOKEN for r in seen)
    assert [r.method for r in seen] == ["GET", "PUT"]


@run_async
async def test_unknown_transport_is_rejected_without_calling_api() -> None:
    def handler(_request: httpx.Request) -> httpx.Response:  # pragma: no cover - 불리면 안 된다
        raise AssertionError("api를 부르면 안 돼요")

    with pytest.raises(ChatSwitchError) as exc:
        await client_with(handler).change("sse")
    assert exc.value.status_code == 400


@run_async
async def test_missing_token_is_503() -> None:
    with pytest.raises(ChatSwitchError) as exc:
        await client_with(lambda r: httpx.Response(200, json={"transport": "polling"}), token="").current()
    assert exc.value.status_code == 503


@pytest.mark.parametrize("status", [401, 404])
@run_async
async def test_token_mismatch_or_disabled_api_is_502(status: int) -> None:
    with pytest.raises(ChatSwitchError) as exc:
        await client_with(lambda r: httpx.Response(status)).current()
    assert exc.value.status_code == 502
    assert "INTERNAL_API_TOKEN" in exc.value.message
