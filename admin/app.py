"""HTTP 계층: 관리자 로그인 · 세션, 정적 화면, 부하 · 장애 버튼 활성화 플래그.

경로는 모두 `/admin` 아래에 둔다. web(nginx)이 `/admin/`을 경로 그대로 이 서비스에 넘긴다.
"""
import asyncio
import logging
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

import httpx

from fastapi import Depends, FastAPI, Request, Response
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from auth import SESSION_COOKIE_NAME, AuthError, credentials_match, issue_session_token, verify_session_token
from config import AdminSettings, load_settings
from kube import kube_from_environment
from prometheus import PrometheusClient
from request_log import AccessLogMiddleware
from status import StatusCollector

STATIC_DIR = Path(__file__).resolve().parent / "static"
COOKIE_PATH = "/admin"
# 비밀번호 대입을 느리게 한다. 계정이 하나뿐이라 IP별 잠금 대신 실패마다 지연만 둔다.
LOGIN_FAILURE_DELAY_SECONDS = 1.0
UNSAFE_METHODS = frozenset({"POST", "PUT", "PATCH", "DELETE"})

logger = logging.getLogger("admin")


class ActionsDisabledError(Exception):
    def __init__(self, message: str = "부하 · 장애 버튼이 꺼져 있어요 (ADMIN_ACTIONS_ENABLED)") -> None:
        super().__init__(message)
        self.message = message


class LoginRequest(BaseModel):
    username: str = Field(max_length=128)
    password: str = Field(max_length=256)


class SecurityHeadersMiddleware:
    """관리자 화면은 다른 사이트에 끼워 넣을 수 없게 하고, 자기 출처의 스크립트만 실행한다."""

    HEADERS = (
        (b"x-frame-options", b"DENY"),
        (b"x-content-type-options", b"nosniff"),
        (b"referrer-policy", b"no-referrer"),
        (
            b"content-security-policy",
            b"default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
            b"connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
        ),
    )

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        async def send_with_headers(message: Message) -> None:
            if message["type"] == "http.response.start":
                message.setdefault("headers", [])
                message["headers"] = list(message["headers"]) + list(self.HEADERS)
            await send(message)

        await self.app(scope, receive, send_with_headers)


def build_status_collector(cfg: AdminSettings) -> StatusCollector:
    http = httpx.AsyncClient(timeout=cfg.request_timeout_seconds)
    return StatusCollector(
        app_env=cfg.app_env,
        namespace=cfg.namespace,
        http=http,
        version_url=cfg.version_url,
        prometheus=PrometheusClient(cfg.prometheus_url, http) if cfg.prometheus_url else None,
        kube=kube_from_environment(cfg.namespace, cfg.request_timeout_seconds),
    )


def create_app(settings: AdminSettings | None = None, collector: StatusCollector | None = None) -> FastAPI:
    cfg = settings or load_settings()
    status_collector = collector or build_status_collector(cfg)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        yield
        await status_collector.aclose()

    application = FastAPI(
        title="studypals-admin", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan
    )
    application.add_middleware(SecurityHeadersMiddleware)
    application.add_middleware(AccessLogMiddleware)

    @application.middleware("http")
    async def require_json_for_unsafe_api(request: Request, call_next):
        # 다른 사이트의 form 전송은 application/json을 보낼 수 없다 (SameSite=Strict 쿠키와 함께 CSRF 방어).
        if request.method in UNSAFE_METHODS and request.url.path.startswith("/admin/api/"):
            content_type = request.headers.get("content-type", "")
            if content_type.split(";")[0].strip().lower() != "application/json":
                return JSONResponse(status_code=415, content={"error": "JSON 요청만 받아요"})
        return await call_next(request)

    @application.exception_handler(AuthError)
    async def handle_auth_error(_request: Request, exc: AuthError) -> JSONResponse:
        return JSONResponse(status_code=401, content={"error": exc.message})

    @application.exception_handler(ActionsDisabledError)
    async def handle_actions_disabled(_request: Request, exc: ActionsDisabledError) -> JSONResponse:
        return JSONResponse(status_code=403, content={"error": exc.message})

    def require_admin(request: Request) -> str:
        return verify_session_token(request.cookies.get(SESSION_COOKIE_NAME), cfg.session_secret, cfg.username)

    def require_actions_enabled(username: str = Depends(require_admin)) -> str:
        """부하 · 장애 버튼 API에 붙인다. 로그인했더라도 플래그가 꺼져 있으면 거절한다."""
        if not cfg.actions_enabled:
            raise ActionsDisabledError()
        return username

    application.state.require_admin = require_admin
    application.state.require_actions_enabled = require_actions_enabled

    @application.get("/admin/healthz")
    async def healthz() -> dict[str, bool]:
        return {"ok": True}

    @application.post("/admin/api/login")
    async def login(body: LoginRequest, response: Response) -> dict[str, str]:
        if not credentials_match(body.username, body.password, cfg.username, cfg.password):
            logger.warning("관리자 로그인 실패")
            await asyncio.sleep(LOGIN_FAILURE_DELAY_SECONDS)
            raise AuthError("아이디 또는 비밀번호가 틀렸어요")
        token = issue_session_token(cfg.username, cfg.session_secret, cfg.session_ttl_seconds)
        response.set_cookie(
            SESSION_COOKIE_NAME,
            token,
            max_age=cfg.session_ttl_seconds,
            path=COOKIE_PATH,
            secure=cfg.cookie_secure,
            httponly=True,
            samesite="strict",
        )
        logger.info("관리자 로그인")
        return {"username": cfg.username}

    @application.post("/admin/api/logout")
    async def logout(response: Response) -> dict[str, bool]:
        response.delete_cookie(
            SESSION_COOKIE_NAME, path=COOKIE_PATH, secure=cfg.cookie_secure, httponly=True, samesite="strict"
        )
        return {"ok": True}

    @application.get("/admin/api/session")
    async def session(username: str = Depends(require_admin)) -> dict[str, object]:
        return {"username": username, "env": cfg.app_env, "actionsEnabled": cfg.actions_enabled}

    @application.get("/admin/api/status")
    async def status(_username: str = Depends(require_admin)) -> dict[str, Any]:
        return await status_collector.snapshot()

    @application.get("/admin", include_in_schema=False)
    async def admin_root() -> RedirectResponse:
        return RedirectResponse(url="/admin/", status_code=308)

    @application.get("/admin/", include_in_schema=False)
    async def index() -> FileResponse:
        # 화면 자체는 공개하고, 데이터 API가 로그인 여부를 확인한다. 배포마다 새 화면을 받도록 캐시하지 않는다.
        return FileResponse(STATIC_DIR / "index.html", headers={"Cache-Control": "no-store"})

    application.mount("/admin/static", StaticFiles(directory=STATIC_DIR), name="static")
    return application


def build_app() -> FastAPI:
    """uvicorn 진입점 (`uvicorn app:build_app --factory`). import만으로는 환경변수를 읽지 않는다."""
    return create_app()
