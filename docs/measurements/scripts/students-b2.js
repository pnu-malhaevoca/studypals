// [접속 폭증] 가상 학생: 회원가입 → 방 입장 → 3초마다 하트비트 (웹 클라이언트와 같은 주기 · 본문).
// 관리자 대시보드가 k6 Job으로 실행한다. 대상은 공용 Router를 거치지 않는 studyroom-web Service.
//
// 환경변수
//   TARGET            기본 http://studyroom-web:8080
//   STUDENTS          가상 학생 수 (관리자 대시보드가 상한을 건다)
//   RAMP_SECONDS      0명에서 STUDENTS명까지 늘리는 시간
//   HOLD_SECONDS      STUDENTS명을 유지하는 시간
//   RUN_ID            실행마다 다른 영문 소문자 · 숫자 (계정 · 방 이름이 겹치지 않게)
//   STUDENT_PASSWORD  이번 실행의 가상 학생 비밀번호 (실행마다 새로 만든다)
//
// 결과 지표
//   heartbeat_gap_ms          같은 학생의 성공한 하트비트 사이 간격
//   heartbeat_gap_over_15s    15초 넘게 하트비트가 끊긴 횟수 (M4: 공부시간 끊김, 목표 0)
//   http_req_failed · http_req_duration{name:heartbeat}  에러율(M3) · p95(M5)
import http from "k6/http";
import { check, sleep } from "k6";
import exec from "k6/execution";
import { Counter, Trend } from "k6/metrics";

const TARGET = __ENV.TARGET || "http://studyroom-web:8080";
const STUDENTS = parseInt(__ENV.STUDENTS || "10", 10);
const RAMP_SECONDS = parseInt(__ENV.RAMP_SECONDS || "60", 10);
const HOLD_SECONDS = parseInt(__ENV.HOLD_SECONDS || "120", 10);
const RUN_ID = (__ENV.RUN_ID || "local").toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 8);
const PASSWORD = __ENV.STUDENT_PASSWORD || "loadtest-password";
const ROOM_SIZE = 8; // 방 최대 인원 (4 · 6 · 8 중 가장 큰 값)
const HEARTBEAT_SECONDS = 3;
const GAP_LIMIT_MS = 15000;

const heartbeatGap = new Trend("heartbeat_gap_ms", true);
const gapOver15s = new Counter("heartbeat_gap_over_15s");

export const options = {
  scenarios: {
    students: {
      executor: "ramping-vus",
      startVUs: 0,
      stages: [
        { duration: `${RAMP_SECONDS}s`, target: STUDENTS },
        { duration: `${HOLD_SECONDS}s`, target: STUDENTS },
      ],
      gracefulRampDown: "5s",
      gracefulStop: "5s",
    },
  },
  setupTimeout: "120s",
  summaryTrendStats: ["avg", "p(50)", "p(95)", "max"],
  thresholds: {
    "http_req_duration{name:heartbeat}": ["p(95)<1000"],
    "http_req_duration{name:heartbeat,phase:hold}": ["p(95)<1000"],
    "http_req_failed{name:heartbeat,phase:hold}": ["rate<0.01"],
    "http_req_duration{name:signup}": ["p(95)<1000"],
    "http_req_failed{name:heartbeat}": ["rate<0.01"],
    http_req_failed: ["rate<0.01"],
  },
};

const JSON_HEADERS = { "Content-Type": "application/json" };

function post(path, body, sid, name) {
  const headers = sid ? { ...JSON_HEADERS, Cookie: `sid=${sid}` } : JSON_HEADERS;
  return http.post(`${TARGET}${path}`, JSON.stringify(body), { headers, tags: { name, phase: exec.instance.currentTestRunDuration > (RAMP_SECONDS + 10) * 1000 ? "hold" : "ramp" } });
}

// 클러스터 안 http로 요청하므로 Secure 쿠키는 k6 쿠키 저장소가 다시 보내지 않는다. 세션 쿠키를 직접 꺼내 쓴다.
function signUp(username, name) {
  const res = post("/api/auth/signup", { username, password: PASSWORD, name }, null, "signup");
  if (res.status === 200 && res.cookies.sid && res.cookies.sid.length > 0) {
    return res.cookies.sid[0].value;
  }
  const login = post("/api/auth/login", { username, password: PASSWORD }, null, "login");
  check(login, { "가입 또는 로그인 성공": (r) => r.status === 200 });
  return login.status === 200 && login.cookies.sid ? login.cookies.sid[0].value : null;
}

export function setup() {
  // 끊김이 한 번도 없어도 결과 요약에 0으로 나오게 한다 (M4 목표는 0회).
  gapOver15s.add(0);
  const sid = signUp(`lt${RUN_ID}host`, "부하 방장");
  if (!sid) {
    exec.test.abort("방장 계정을 만들지 못했습니다");
  }
  const rooms = [];
  const count = Math.ceil(STUDENTS / ROOM_SIZE);
  for (let i = 1; i <= count; i += 1) {
    const res = post("/api/rooms", { name: `부하 ${RUN_ID} ${i}`, max: ROOM_SIZE, private: false }, sid, "create_room");
    if (res.status !== 200) {
      exec.test.abort(`방을 만들지 못했습니다 (HTTP ${res.status})`);
    }
    rooms.push(res.json("room.id"));
  }
  console.log(`가상 학생 ${STUDENTS}명, 방 ${rooms.length}개, 늘리기 ${RAMP_SECONDS}초, 유지 ${HOLD_SECONDS}초, 대상 ${TARGET}`);
  return { rooms };
}

// VU마다 따로 도는 상태 (k6는 VU마다 이 모듈을 따로 실행한다)
let sid = null;
let lastOk = 0;

export default function (data) {
  const vu = exec.vu.idInTest; // 1부터
  const roomId = data.rooms[Math.floor((vu - 1) / ROOM_SIZE) % data.rooms.length];
  const seat = (vu - 1) % ROOM_SIZE;

  if (!sid) {
    sid = signUp(`lt${RUN_ID}v${vu}`, `가상학생${vu}`);
    if (!sid) {
      sleep(HEARTBEAT_SECONDS);
      return;
    }
  }

  const started = Date.now();
  const res = post(
    `/api/rooms/${roomId}/heartbeat`,
    { seat, status: "STUDYING", taskId: null, chatAfter: null, wsConnected: false },
    sid,
    "heartbeat",
  );
  const ok = check(res, { "하트비트 200": (r) => r.status === 200 });
  if (ok) {
    const now = Date.now();
    if (lastOk > 0) {
      const gap = now - lastOk;
      heartbeatGap.add(gap);
      if (gap > GAP_LIMIT_MS) gapOver15s.add(1);
    }
    lastOk = now;
  }
  // 응답 시간과 관계없이 3초 주기를 맞춘다 (웹 클라이언트의 setInterval과 같음).
  const elapsed = (Date.now() - started) / 1000;
  sleep(Math.max(0, HEARTBEAT_SECONDS - elapsed));
}
