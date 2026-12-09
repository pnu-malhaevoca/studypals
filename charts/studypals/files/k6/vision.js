// [비전 폭증] 여러 학생이 동시에 캠 판정(/vision/detect)을 보낸다. 대상은 studyroom-web Service (nginx 속도 제한 포함).
// 실제 클라이언트처럼 학생마다 로그인 쿠키를 갖고, 320×240 JPEG를 1초에 한 번 보낸다 (nginx 제한: 쿠키당 초당 2회).
//
// 환경변수
//   TARGET            기본 http://studyroom-web:8080
//   CLIENTS           동시 클라이언트 수
//   RAMP_SECONDS · HOLD_SECONDS · RUN_ID · STUDENT_PASSWORD  students.js와 같음
import http from "k6/http";
import { check, sleep } from "k6";
import exec from "k6/execution";
import { Counter } from "k6/metrics";

const TARGET = __ENV.TARGET || "http://studyroom-web:8080";
const CLIENTS = parseInt(__ENV.CLIENTS || "10", 10);
const RAMP_SECONDS = parseInt(__ENV.RAMP_SECONDS || "30", 10);
const HOLD_SECONDS = parseInt(__ENV.HOLD_SECONDS || "120", 10);
const RUN_ID = (__ENV.RUN_ID || "local").toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 8);
const PASSWORD = __ENV.STUDENT_PASSWORD || "loadtest-password";
const INTERVAL_SECONDS = 1;

const FRAME = open("./frame.jpg", "b");
const rateLimited = new Counter("vision_rate_limited");

export const options = {
  scenarios: {
    vision: {
      executor: "ramping-vus",
      startVUs: 0,
      stages: [
        { duration: `${RAMP_SECONDS}s`, target: CLIENTS },
        { duration: `${HOLD_SECONDS}s`, target: CLIENTS },
      ],
      gracefulRampDown: "5s",
      gracefulStop: "5s",
    },
  },
  summaryTrendStats: ["avg", "p(50)", "p(95)", "max"],
};

let sid = null;

function signUp(username, name) {
  const headers = { "Content-Type": "application/json" };
  const body = JSON.stringify({ username, password: PASSWORD, name });
  const res = http.post(`${TARGET}/api/auth/signup`, body, { headers, tags: { name: "signup" } });
  if (res.status === 200 && res.cookies.sid && res.cookies.sid.length > 0) {
    return res.cookies.sid[0].value;
  }
  const login = http.post(`${TARGET}/api/auth/login`, JSON.stringify({ username, password: PASSWORD }), { headers, tags: { name: "login" } });
  check(login, { "가입 또는 로그인 성공": (r) => r.status === 200 });
  return login.status === 200 && login.cookies.sid ? login.cookies.sid[0].value : null;
}

export default function () {
  const vu = exec.vu.idInTest;
  if (!sid) {
    sid = signUp(`lt${RUN_ID}c${vu}`, `비전학생${vu}`);
    if (!sid) {
      sleep(INTERVAL_SECONDS);
      return;
    }
  }
  const started = Date.now();
  const res = http.post(`${TARGET}/vision/detect`, FRAME, {
    headers: { "Content-Type": "image/jpeg", Cookie: `sid=${sid}` },
    tags: { name: "detect" },
    // 429(속도 제한)는 의도한 보호 동작이라 실패로 세지 않는다.
    responseCallback: http.expectedStatuses(200, 429),
  });
  if (res.status === 429) rateLimited.add(1);
  check(res, { "판정 200": (r) => r.status === 200 });
  const elapsed = (Date.now() - started) / 1000;
  sleep(Math.max(0, INTERVAL_SECONDS - elapsed));
}
