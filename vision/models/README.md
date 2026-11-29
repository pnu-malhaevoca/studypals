# YuNet ONNX 모델

`detector.py`는 기본적으로 `models/face_detection_yunet_2023mar.onnx` 파일을 읽습니다.
런타임 시작 시 네트워크로 다운로드하지 않고, 이 폴더의 파일을 이미지에 그대로 넣습니다 (`Containerfile`의 `COPY models/`).

| 항목 | 값 |
|---|---|
| 파일 | `face_detection_yunet_2023mar.onnx` (232,589 바이트) |
| SHA-256 | `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4` |
| 출처 | OpenCV Zoo `models/face_detection_yunet` |
| 라이선스 | MIT (Copyright (c) 2020 Shiqi Yu) |

다시 받을 때:

```bash
curl -fL -o models/face_detection_yunet_2023mar.onnx \
  https://github.com/opencv/opencv_zoo/raw/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx
shasum -a 256 models/face_detection_yunet_2023mar.onnx   # 위 SHA-256과 같아야 한다
```
