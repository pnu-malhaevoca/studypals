"""HTTP 계층: FastAPI 라우팅, 인증 의존성, 예외 응답, Prometheus 메트릭."""
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import JSONResponse
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Histogram, generate_latest

from auth import AuthError, authenticate_request
from config import VisionSettings, load_settings
from detector import InvalidImageError, YuNetFaceDetector
from request_log import AccessLogMiddleware

DETECT_REQUESTS = Counter(
    "vision_detect_requests_total",
    "Total face detection requests",
    ["outcome"],
)
DETECT_LATENCY = Histogram(
    "vision_detect_duration_seconds",
    "Face detection latency in seconds",
)


class PayloadTooLargeError(Exception):
    def __init__(self, message: str = "요청이 너무 커요") -> None:
        super().__init__(message)
        self.message = message


def validate_content_length(request: Request, max_bytes: int) -> None:
    raw_len = request.headers.get("content-length")
    if raw_len and raw_len.isdigit() and int(raw_len) > max_bytes:
        raise PayloadTooLargeError()


def create_app(
    settings: VisionSettings | None = None,
    detector: YuNetFaceDetector | None = None,
) -> FastAPI:
    cfg = settings or load_settings()
    face_detector = detector or YuNetFaceDetector(
        model_path=cfg.model_path,
        min_score=cfg.min_score,
        raw_score_threshold=cfg.raw_score_threshold,
        nms_threshold=cfg.nms_threshold,
        top_k=cfg.top_k,
    )

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        if not face_detector.is_ready():
            face_detector.load()
        yield

    application = FastAPI(title="studypals-vision", lifespan=lifespan)
    # 예외 핸들러(401 · 400 · 413)가 만든 응답의 상태 코드까지 보도록 ExceptionMiddleware 바깥에 붙는다.
    application.add_middleware(AccessLogMiddleware)

    @application.exception_handler(AuthError)
    async def handle_auth_error(_request: Request, exc: AuthError) -> JSONResponse:
        DETECT_REQUESTS.labels(outcome="unauthorized").inc()
        return JSONResponse(status_code=401, content={"error": exc.message})

    @application.exception_handler(InvalidImageError)
    async def handle_invalid_image(_request: Request, exc: InvalidImageError) -> JSONResponse:
        DETECT_REQUESTS.labels(outcome="invalid_image").inc()
        return JSONResponse(status_code=400, content={"error": exc.message})

    @application.exception_handler(PayloadTooLargeError)
    async def handle_payload_too_large(_request: Request, exc: PayloadTooLargeError) -> JSONResponse:
        DETECT_REQUESTS.labels(outcome="payload_too_large").inc()
        return JSONResponse(status_code=413, content={"error": exc.message})

    def require_member_id(request: Request) -> int:
        return authenticate_request(request, cfg.cookie_name, cfg.jwt_secret)

    @application.post("/vision/detect")
    async def detect(
        request: Request,
        _member_id: int = Depends(require_member_id),
    ) -> JSONResponse:
        validate_content_length(request, cfg.max_image_bytes)
        body = await request.body()
        if len(body) > cfg.max_image_bytes:
            raise PayloadTooLargeError()
        if not face_detector.is_ready():
            DETECT_REQUESTS.labels(outcome="not_ready").inc()
            return JSONResponse(status_code=503, content={"error": "모델이 준비되지 않았어요"})

        with DETECT_LATENCY.time():
            result = await run_in_threadpool(face_detector.detect_bytes, body)

        outcome = "detected" if result.detected else "missed"
        DETECT_REQUESTS.labels(outcome=outcome).inc()
        return JSONResponse(
            status_code=200,
            content={"detected": result.detected, "score": result.score},
        )

    @application.get("/vision/healthz")
    def healthz() -> JSONResponse:
        if face_detector.is_ready():
            return JSONResponse(status_code=200, content={"ok": True})
        return JSONResponse(status_code=503, content={"ok": False})

    @application.get("/metrics")
    def metrics() -> Response:
        return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)

    return application


app = create_app()
