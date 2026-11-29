"""vision 서비스 설정: 환경변수에서 설정값을 읽는다."""
import os
from dataclasses import dataclass
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent


@dataclass(frozen=True)
class VisionSettings:
    jwt_secret: str
    cookie_name: str
    model_path: Path
    min_score: float
    max_image_bytes: int
    raw_score_threshold: float
    nms_threshold: float
    top_k: int


def load_settings() -> VisionSettings:
    return VisionSettings(
        jwt_secret=os.environ["JWT_SECRET"],
        cookie_name=os.environ.get("SESSION_COOKIE_NAME", "sid"),
        model_path=Path(
            os.environ.get(
                "YUNET_MODEL_PATH",
                str(BASE_DIR / "models" / "face_detection_yunet_2023mar.onnx"),
            )
        ),
        min_score=float(os.environ.get("VISION_MIN_SCORE", "0.6")),
        max_image_bytes=int(os.environ.get("VISION_MAX_IMAGE_BYTES", str(64 * 1024))),
        raw_score_threshold=0.1,
        nms_threshold=0.3,
        top_k=5,
    )
