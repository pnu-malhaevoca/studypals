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

from actions import ActionError, ActionRunner
from auth import SESSION_COOKIE_NAME, AuthError, credentials_match, issue_session_token, verify_session_token
from config import AdminSettings, load_settings
from kube import KubeClient, kube_from_environment
from loadtest import LoadTestConfig, LoadTestError, LoadTestRunner
from pipeline import PipelineWatcher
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


class LoadTestRequest(BaseModel):
    # 범위 검사는 loadtest.build_job이 종류별 상한으로 한다.
    count: int | None = None
    rampSeconds: int | None = None
    holdSeconds: int | None = None


class RestartRequest(BaseModel):
    # 비우면 api · web. 허용 목록 검사는 actions.restart가 한다.
    targets: list[str] | None = Field(default=None, max_length=3)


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


def build_status_collector(cfg: AdminSettings, kube: KubeClient | None) -> StatusCollector:
    http = httpx.AsyncClient(timeout=cfg.request_timeout_seconds)
    return StatusCollector(
        app_env=cfg.app_env,
        namespace=cfg.namespace,
        http=http,
        version_url=cfg.version_url,
        prometheus=PrometheusClient(cfg.prometheus_url, http) if cfg.prometheus_url else None,
        kube=kube,
    )


def build_loadtest_runner(cfg: AdminSettings, kube: KubeClient | None) -> LoadTestRunner:
    return LoadTestRunner(
        kube,
        LoadTestConfig(k6_image=cfg.k6_image, scripts_configmap=cfg.k6_scripts_configmap, target=cfg.loadtest_target),
    )


def create_app(
    settings: AdminSettings | None = None,
    collector: StatusCollector | None = None,
    loadtests: LoadTestRunner | None = None,
    actions: ActionRunner | None = None,
    pipeline: PipelineWatcher | None = None,
) -> FastAPI:
    cfg = settings or load_settings()
    # 상태 조회 · 부하 Job · 시연 버튼 · 파이프라인 표시가 같은 Kubernetes 클라이언트를 쓴다 (닫는 것은 collector가 한다).
    needs_kube = None in (collector, loadtests, actions, pipeline)
    kube = kube_from_environment(cfg.namespace, cfg.request_timeout_seconds) if needs_kube else None
    status_collector = collector or build_status_collector(cfg, kube)
    loadtest_runner = loadtests or build_loadtest_runner(cfg, kube)
    action_runner = actions or ActionRunner(kube)
    pipeline_watcher = pipeline or PipelineWatcher(kube, cfg.pipeline_namespace, cfg.pipeline_name)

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

    @application.exception_handler(LoadTestError)
    async def handle_loadtest_error(_request: Request, exc: LoadTestError) -> JSONResponse:
        return JSONResponse(status_code=exc.status_code, content={"error": exc.message})

    @application.exception_handler(ActionError)
    async def handle_action_error(_request: Request, exc: ActionError) -> JSONResponse:
        return JSONResponse(status_code=exc.status_code, content={"error": exc.message})

    @application.exception_handler(httpx.HTTPError)
    async def handle_upstream_error(_request: Request, exc: httpx.HTTPError) -> JSONResponse:
        # Kubernetes API 응답 본문은 화면에 내보내지 않는다 (상태 코드만 남긴다).
        status = exc.response.status_code if isinstance(exc, httpx.HTTPStatusError) else None
        logger.warning("Kubernetes API 요청 실패: %s %s", type(exc).__name__, status or "")
        return JSONResponse(status_code=502, content={"error": f"Kubernetes API 요청이 실패했어요 ({status or type(exc).__name__})"})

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

    @application.get("/admin/api/loadtests")
    async def list_loadtests(_username: str = Depends(require_admin)) -> dict[str, Any]:
        return {"items": await loadtest_runner.list()}

    @application.post("/admin/api/loadtests/{kind}")
    async def start_loadtest(
        kind: str, body: LoadTestRequest, username: str = Depends(require_actions_enabled)
    ) -> dict[str, Any]:
        job = await loadtest_runner.start(
            kind,
            requested_by=username,
            count=body.count,
            ramp_seconds=body.rampSeconds,
            hold_seconds=body.holdSeconds,
        )
        logger.info("부하 시작: %s (%s명)", job["label"], job["count"])
        return job

    @application.get("/admin/api/loadtests/{name}/result")
    async def loadtest_result(name: str, _username: str = Depends(require_admin)) -> dict[str, str]:
        return {"log": await loadtest_runner.result(name)}

    # 멈추기는 플래그가 꺼져 있어도 허용한다 (시연 중 플래그를 끈 뒤에도 돌고 있는 부하를 멈출 수 있게).
    @application.delete("/admin/api/loadtests/{name}")
    async def stop_loadtest(name: str, _username: str = Depends(require_admin)) -> dict[str, bool]:
        await loadtest_runner.stop(name)
        logger.info("부하 중지: %s", name)
        return {"ok": True}

    @application.post("/admin/api/actions/restart")
    async def restart(body: RestartRequest, username: str = Depends(require_actions_enabled)) -> dict[str, Any]:
        result = await action_runner.restart(body.targets, requested_by=username)
        logger.info("배포(롤링 재시작): %s", ", ".join(result["targets"]))
        return result

    @application.post("/admin/api/actions/kill-pod")
    async def kill_pod(username: str = Depends(require_actions_enabled)) -> dict[str, Any]:
        result = await action_runner.kill_pod(requested_by=username)
        logger.info("방 죽이기: %s 삭제 (남은 준비 파드 %s개)", result["pod"], result["remainingReady"])
        return result

    @application.get("/admin/api/pipeline")
    async def pipeline_runs(_username: str = Depends(require_admin)) -> dict[str, Any]:
        return await pipeline_watcher.recent()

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
