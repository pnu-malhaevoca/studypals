"""detector.py 단위 테스트."""
from pathlib import Path
from unittest.mock import MagicMock

import numpy as np
import pytest

from detector import InvalidImageError, YuNetFaceDetector, crop_center_square, decode_jpeg_bytes


def test_decode_jpeg_bytes_empty_raises() -> None:
    with pytest.raises(InvalidImageError):
        decode_jpeg_bytes(b"")


def test_decode_jpeg_bytes_invalid_raises() -> None:
    with pytest.raises(InvalidImageError):
        decode_jpeg_bytes(b"not-a-jpeg")


def test_decode_jpeg_bytes_non_jpeg_header_raises() -> None:
    with pytest.raises(InvalidImageError):
        decode_jpeg_bytes(b"\x89PNG\r\n\x1a\nfake-png")


def test_crop_center_square_dimensions() -> None:
    image = np.zeros((240, 320, 3), dtype=np.uint8)
    cropped = crop_center_square(image)
    assert cropped.shape == (240, 240, 3)


def test_detect_image_center_hit_skips_full_frame() -> None:
    detector = YuNetFaceDetector(model_path=Path("unused.onnx"), min_score=0.6)
    mock_yunet = MagicMock()
    mock_yunet.detect.return_value = (1, np.array([[0, 0, 10, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.85]]))
    detector._detector = mock_yunet

    image = np.zeros((240, 320, 3), dtype=np.uint8)
    result = detector.detect_image(image)

    assert result.detected is True
    assert result.score == 0.85
    assert mock_yunet.detect.call_count == 1


def test_detect_image_center_miss_falls_back_to_full_frame() -> None:
    detector = YuNetFaceDetector(model_path=Path("unused.onnx"), min_score=0.6)
    mock_yunet = MagicMock()
    mock_yunet.detect.side_effect = [
        (0, None),
        (1, np.array([[0, 0, 10, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.72]])),
    ]
    detector._detector = mock_yunet

    image = np.zeros((240, 320, 3), dtype=np.uint8)
    result = detector.detect_image(image)

    assert result.detected is True
    assert result.score == 0.72
    assert mock_yunet.detect.call_count == 2
