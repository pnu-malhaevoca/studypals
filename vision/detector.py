"""얼굴 감지 책임: OpenCV YuNet 모델 로딩, 이미지 디코딩, 가운데 정사각형·전체 화면 판정."""
import threading
from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np


class InvalidImageError(Exception):
    def __init__(self, message: str = "유효한 JPEG 이미지가 아니에요") -> None:
        super().__init__(message)
        self.message = message


@dataclass(frozen=True)
class DetectionResult:
    detected: bool
    score: float


def decode_jpeg_bytes(image_bytes: bytes) -> np.ndarray:
    """바이트 배열이 JPEG인지 확인한 뒤 메모리에서 OpenCV BGR 이미지로 디코딩한다."""
    if not image_bytes:
        raise InvalidImageError("이미지 본문이 비어 있어요")
    if not image_bytes.startswith(b"\xff\xd8\xff"):
        raise InvalidImageError("유효한 JPEG 이미지가 아니에요")
    buffer = np.frombuffer(image_bytes, dtype=np.uint8)
    image = cv2.imdecode(buffer, cv2.IMREAD_COLOR)
    if image is None or image.size == 0:
        raise InvalidImageError("유효한 JPEG 이미지가 아니에요")
    return image


def crop_center_square(image: np.ndarray) -> np.ndarray:
    """세로·가로 중 짧은 변 기준으로 가운데 정사각형을 잘라 반환한다."""
    height, width = image.shape[:2]
    side = min(height, width)
    top = (height - side) // 2
    left = (width - side) // 2
    return image[top : top + side, left : left + side]


class YuNetFaceDetector:
    """YuNet 모델 래퍼: 스레드 안전하게 단일 이미지의 최고 얼굴 점수를 계산한다."""

    def __init__(
        self,
        model_path: Path,
        min_score: float,
        raw_score_threshold: float = 0.1,
        nms_threshold: float = 0.3,
        top_k: int = 5,
    ) -> None:
        self._model_path = model_path
        self._min_score = min_score
        self._raw_score_threshold = raw_score_threshold
        self._nms_threshold = nms_threshold
        self._top_k = top_k
        self._lock = threading.Lock()
        self._detector = None

    def load(self) -> None:
        cv2.setNumThreads(1)
        if not self._model_path.exists():
            raise FileNotFoundError(f"YuNet 모델 파일이 없습니다: {self._model_path}")
        self._detector = cv2.FaceDetectorYN.create(
            str(self._model_path),
            "",
            (320, 240),
            self._raw_score_threshold,
            self._nms_threshold,
            self._top_k,
        )

    def is_ready(self) -> bool:
        return self._detector is not None

    def detect_bytes(self, image_bytes: bytes) -> DetectionResult:
        if not self.is_ready():
            raise RuntimeError("YuNet 모델이 아직 로드되지 않았습니다")
        image = decode_jpeg_bytes(image_bytes)
        return self.detect_image(image)

    def detect_image(self, image: np.ndarray) -> DetectionResult:
        """가운데 정사각형에서 먼저 찾고, 임계값 미만이면 전체 화면에서 한 번 더 찾는다."""
        center_score = self._best_score(crop_center_square(image))
        if center_score >= self._min_score:
            return DetectionResult(detected=True, score=round(center_score, 4))

        full_score = self._best_score(image)
        best = max(center_score, full_score)
        return DetectionResult(detected=best >= self._min_score, score=round(best, 4))

    def _best_score(self, image: np.ndarray) -> float:
        height, width = image.shape[:2]
        with self._lock:
            self._detector.setInputSize((width, height))
            _, faces = self._detector.detect(image)
        if faces is None or len(faces) == 0:
            return 0.0
        return float(np.max(faces[:, -1]))
