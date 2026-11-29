"""app.py FastAPI 엔드포인트 테스트."""
import time
from pathlib import Path

import jwt
from fastapi.testclient import TestClient

from app import create_app
from auth import decode_jwt_secret
from config import VisionSettings
from detector import DetectionResult, InvalidImageError, YuNetFaceDetector

TEST_SECRET = "c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc="


class StubDetector(YuNetFaceDetector):
    def __init__(self, ready: bool = True, result: DetectionResult | None = None) -> None:
        super().__init__(model_path=Path("stub.onnx"), min_score=0.6)
        self._ready = ready
        self._result = result or DetectionResult(detected=True, score=0.91)

    def load(self) -> None:
        self._ready = True

    def is_ready(self) -> bool:
        return self._ready

    def detect_bytes(self, image_bytes: bytes) -> DetectionResult:
        if image_bytes == b"bad":
            raise InvalidImageError("유효한 JPEG 이미지가 아니에요")
        return self._result


def make_cookie() -> str:
    return jwt.encode(
        {"sub": "1", "exp": int(time.time()) + 3600},
        decode_jwt_secret(TEST_SECRET),
        algorithm="HS256",
    )


def make_settings() -> VisionSettings:
    return VisionSettings(
        jwt_secret=TEST_SECRET,
        cookie_name="sid",
        model_path=Path("stub.onnx"),
        min_score=0.6,
        max_image_bytes=64 * 1024,
        raw_score_threshold=0.1,
        nms_threshold=0.3,
        top_k=5,
    )


def test_healthz_ready() -> None:
    client = TestClient(create_app(make_settings(), StubDetector(ready=True)))
    res = client.get("/vision/healthz")
    assert res.status_code == 200
    assert res.json() == {"ok": True}


def test_healthz_not_ready() -> None:
    client = TestClient(create_app(make_settings(), StubDetector(ready=False)))
    res = client.get("/vision/healthz")
    assert res.status_code == 503
    assert res.json() == {"ok": False}


def test_detect_not_ready() -> None:
    client = TestClient(create_app(make_settings(), StubDetector(ready=False)))
    res = client.post(
        "/vision/detect",
        cookies={"sid": make_cookie()},
        content=b"valid-jpeg-bytes",
    )
    assert res.status_code == 503


def test_detect_requires_cookie() -> None:
    client = TestClient(create_app(make_settings(), StubDetector()))
    res = client.post("/vision/detect", content=b"jpeg")
    assert res.status_code == 401
    assert "error" in res.json()


def test_detect_rejects_oversized_payload() -> None:
    client = TestClient(create_app(make_settings(), StubDetector()))
    res = client.post(
        "/vision/detect",
        cookies={"sid": make_cookie()},
        content=b"x" * (64 * 1024 + 1),
    )
    assert res.status_code == 413


def test_detect_rejects_invalid_image() -> None:
    client = TestClient(create_app(make_settings(), StubDetector()))
    res = client.post(
        "/vision/detect",
        cookies={"sid": make_cookie()},
        content=b"bad",
    )
    assert res.status_code == 400


def test_detect_success_and_metrics() -> None:
    client = TestClient(create_app(make_settings(), StubDetector(result=DetectionResult(True, 0.88))))
    res = client.post(
        "/vision/detect",
        cookies={"sid": make_cookie()},
        content=b"valid-jpeg-bytes",
    )
    assert res.status_code == 200
    assert res.json() == {"detected": True, "score": 0.88}

    metrics_res = client.get("/metrics")
    assert metrics_res.status_code == 200
    assert "vision_detect_requests_total" in metrics_res.text
