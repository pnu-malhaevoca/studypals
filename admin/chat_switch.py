"""채팅 전송 방식 스위치 (#59): api 내부 API를 거쳐 Redis `config:chat:transport`를 보고 바꾼다.

admin은 Redis 비밀번호를 모르게 해 두었다. api의 `/api/internal/chat-transport`를 클러스터 안에서
`studyroom-api:8080`으로 직접 부르고, 두 서비스만 아는 토큰(`INTERNAL_API_TOKEN`)을 헤더로 보낸다.
"""
from typing import Any

import httpx

TRANSPORTS = {"websocket": "웹소켓", "polling": "폴링 (하트비트)"}
TOKEN_HEADER = "X-Internal-Token"


class ChatSwitchError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.message = message
        self.status_code = status_code


class ChatTransportClient:
    def __init__(self, http: httpx.AsyncClient, url: str, token: str) -> None:
        self.http = http
        self.url = url
        self.token = token

    def _headers(self) -> dict[str, str]:
        if not self.token:
            raise ChatSwitchError("INTERNAL_API_TOKEN이 설정되지 않아 채팅 전송 방식을 볼 수 없어요", status_code=503)
        return {TOKEN_HEADER: self.token}

    async def _call(self, method: str, json: Any = None) -> str:
        response = await self.http.request(method, self.url, headers=self._headers(), json=json)
        if response.status_code in (401, 404):
            # 404: api에 토큰이 설정되지 않음(내부 API 꺼짐), 401: 두 Secret의 토큰이 다름
            raise ChatSwitchError(
                "api가 내부 토큰을 받지 않아요 (두 Secret의 INTERNAL_API_TOKEN 확인)", status_code=502
            )
        response.raise_for_status()
        return response.json()["transport"]

    async def current(self) -> str:
        return await self._call("GET")

    async def change(self, transport: str) -> str:
        if transport not in TRANSPORTS:
            raise ChatSwitchError(f"전송 방식은 {', '.join(TRANSPORTS)} 중 하나예요")
        return await self._call("PUT", {"transport": transport})
