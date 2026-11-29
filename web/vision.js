// 서버(vision 서비스)로 320x240 JPEG 프레임을 보내 얼굴 유무를 판정한다.
// 전송된 프레임은 서버 메모리에서 판정한 뒤 즉시 폐기하며 저장하거나 로그로 남기지 않는다.

const FIRST_MS = 1000;      // 카메라를 켠 직후 프레임은 어두워서 1초 뒤에 첫 감지
const INTERVAL_MS = 60_000; // 얼굴이 보이면 1분마다 한 번 감지
const RECHECK_MS = 10_000;  // 얼굴이 안 보이거나 보류되면 10초 뒤에 다시 확인
const TIMEOUT_MS = 3000;    // 3초 안에 응답이 없으면 판정 보류
const FRAME_WIDTH = 320;
const FRAME_HEIGHT = 240;
const AWAY_AFTER = 2;       // 연속 2번 안 보이면 자리 비움 (오류·타임아웃은 미감지에 포함하지 않음)

function captureJpegBlob(video, canvas, ctx) {
  const vw = video.videoWidth || FRAME_WIDTH;
  const vh = video.videoHeight || FRAME_HEIGHT;
  const targetRatio = FRAME_WIDTH / FRAME_HEIGHT;
  const sourceRatio = vw / vh;

  let sx = 0;
  let sy = 0;
  let sw = vw;
  let sh = vh;
  if (sourceRatio > targetRatio) {
    sw = Math.round(vh * targetRatio);
    sx = Math.round((vw - sw) / 2);
  } else if (sourceRatio < targetRatio) {
    sh = Math.round(vw / targetRatio);
    sy = Math.round((vh - sh) / 2);
  }

  ctx.drawImage(video, sx, sy, sw, sh, 0, 0, FRAME_WIDTH, FRAME_HEIGHT);
  return new Promise((resolve, reject) => {
    canvas.toBlob(
      (blob) => (blob ? resolve(blob) : reject(new Error('프레임 변환 실패'))),
      'image/jpeg',
      0.8,
    );
  });
}

async function detectOnServer(blob) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  try {
    const res = await fetch('/vision/detect', {
      method: 'POST',
      headers: { 'Content-Type': 'image/jpeg' },
      body: blob,
      signal: controller.signal,
    });
    if (!res.ok) {
      throw new Error(`서버 오류 (${res.status})`);
    }
    const data = await res.json();
    return { detected: Boolean(data.detected), score: Number(data.score ?? 0), pending: false };
  } catch (err) {
    const message = err.name === 'AbortError' ? '응답 시간 초과' : (err.message ?? String(err));
    return { detected: false, score: 0, pending: true, error: message };
  } finally {
    clearTimeout(timer);
  }
}

/**
 * @param onChange(present: boolean)  상태가 바뀔 때만 호출
 * @param onSample({ detected, score, pending, error }) 매 감지마다 호출
 */
export async function startPresence({ onChange, onSample }) {
  const stream = await navigator.mediaDevices.getUserMedia({
    video: { width: FRAME_WIDTH, height: FRAME_HEIGHT },
    audio: false,
  });
  const video = Object.assign(document.createElement('video'), {
    srcObject: stream,
    muted: true,
    playsInline: true,
  });
  await video.play();

  const canvas = Object.assign(document.createElement('canvas'), {
    width: FRAME_WIDTH,
    height: FRAME_HEIGHT,
  });
  const ctx = canvas.getContext('2d');

  let misses = 0;
  let present = true;
  let timer = null;
  let stopped = false;

  const next = (ms) => {
    if (!stopped) {
      timer = setTimeout(sample, ms);
    }
  };

  async function sample() {
    if (stopped) return;
    if (video.readyState < 2) {
      return next(FIRST_MS);
    }
    let result;
    try {
      const blob = await captureJpegBlob(video, canvas, ctx);
      result = await detectOnServer(blob);
    } catch (err) {
      result = { detected: false, score: 0, pending: true, error: err.message ?? String(err) };
    }
    if (stopped) return;

    onSample?.(result);

    // 오류·타임아웃은 '판정 보류'로 처리해 미감지 횟수에 넣지 않는다
    if (result.pending) {
      return next(RECHECK_MS);
    }

    next(result.detected ? INTERVAL_MS : RECHECK_MS);
    misses = result.detected ? 0 : misses + 1;
    const nowPresent = result.detected ? true : misses >= AWAY_AFTER ? false : present;
    if (nowPresent !== present) {
      present = nowPresent;
      onChange(present);
    }
  }

  next(FIRST_MS);

  return {
    video,
    stop() {
      stopped = true;
      clearTimeout(timer);
      stream.getTracks().forEach((t) => t.stop());
    },
  };
}
