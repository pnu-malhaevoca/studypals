// [채팅 폭증] 가상 학생: 회원가입 → 방 입장 → 3초마다 하트비트 + 채팅 주고받기 (웹 클라이언트와 같은 방식).
// students.js와 달리 채팅을 쓴다. 서버의 채팅 전달 방식 스위치(config:chat:transport)를 하트비트 응답의 chatTransport로 따라간다.
//   polling    채팅을 POST /api/rooms/{id}/chat 으로 보내고, 받는 채팅은 하트비트 응답(chats)에 실려 온다.
//   websocket  /api/ws/chat 에 연결해 채팅을 보내고(ack) 받는다 (연결이 없거나 끊겨 있으면 HTTP 전송 · 하트비트 수신으로 대신한다).
// 부하를 거는 중에 스위치를 바꿔도 따라간다 (웹소켓을 맺거나 닫는다). 스위치는 관리자 대시보드나 Redis 키로 바꾼다.
//
// 환경변수
//   TARGET                 기본 http://studyroom-web:8080 (웹소켓은 http → ws로 바꿔 같은 주소로 연결한다)
//   STUDENTS               가상 학생 수 (관리자 대시보드가 상한을 건다)
//   RAMP_SECONDS           0명에서 STUDENTS명까지 늘리는 시간
//   HOLD_SECONDS           STUDENTS명을 유지하는 시간
//   CHAT_INTERVAL_SECONDS  학생 한 명이 채팅을 보내는 평균 간격 (기본 10초, 실제로는 0.5~1.5배 무작위)
//   RUN_ID                 실행마다 다른 영문 소문자 · 숫자 (계정 · 방 이름이 겹치지 않게)
//   STUDENT_PASSWORD       이번 실행의 가상 학생 비밀번호 (실행마다 새로 만든다)
//
// 서버 제약: 채팅은 방 + 회원 기준 10초에 5건까지다(초과하면 429 · CHAT_RATE_LIMITED). 간격을 2초보다 짧게 하면 부하가 아니라
// 거절만 늘어난다. 방은 8명이라 채팅 한 건이 8명에게 전달된다.
//
// 결과 지표
//   chat_delivery_websocket_ms   보낸 시각 → 웹소켓으로 받은 시각 (실시간으로 받은 채팅만)
//   chat_delivery_polling_ms     보낸 시각 → 하트비트로 받은 시각 (채팅을 하트비트로 받는 동안만)
//   chat_sent                    보낸 채팅 수 (웹소켓 + HTTP)
//   chat_rate_limited · chat_errors   서버가 속도 제한으로 거절한 횟수(HTTP 429 · 웹소켓 error) · 그 밖의 실패
//                                (429는 http_req_failed에서 뺀다. 에러율은 속도 제한과 무관하게 읽는다)
//   ws_unexpected_close          우리가 닫지 않았는데 끊긴 웹소켓 수 (서버 쪽 비정상 끊김과 짝을 이룬다)
//   heartbeat_gap_over_15s       15초 넘게 하트비트가 끊긴 횟수 (M4: 공부시간 끊김, 목표 0)
//   http_req_failed · http_req_duration{name:heartbeat}  에러율(M3) · 하트비트 p95(M5)
//   ws_sessions · ws_msgs_sent · ws_msgs_received         k6 기본 웹소켓 지표 (연결 수 · 메시지 수)
import http from "k6/http";
import { check, sleep } from "k6";
import exec from "k6/execution";
import { Counter, Trend } from "k6/metrics";
import { WebSocket } from "k6/websockets";

const TARGET = __ENV.TARGET || "http://studyroom-web:8080";
const STUDENTS = parseInt(__ENV.STUDENTS || "10", 10);
const RAMP_SECONDS = parseInt(__ENV.RAMP_SECONDS || "60", 10);
const HOLD_SECONDS = parseInt(__ENV.HOLD_SECONDS || "120", 10);
const CHAT_INTERVAL_SECONDS = parseFloat(__ENV.CHAT_INTERVAL_SECONDS || "10");
const RUN_ID = (__ENV.RUN_ID || "local").toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 8);
const PASSWORD = __ENV.STUDENT_PASSWORD || "loadtest-password";
const ROOM_SIZE = 8; // 방 최대 인원 (4 · 6 · 8 중 가장 큰 값)
const HEARTBEAT_MS = 3000;
const GAP_LIMIT_MS = 15000;
const PING_MS = 25000; // 서버는 90초 동안 아무 메시지가 없으면 연결을 닫는다 (웹 클라이언트와 같은 주기)
const RECONNECT_BASE_MS = 1000;
const RECONNECT_MAX_MS = 30000;
const SEEN_LIMIT = 500; // 이미 센 채팅 id를 기억하는 개수 (같은 채팅을 하트비트와 웹소켓으로 두 번 받는 경우를 거른다)
const WS_URL = `${TARGET.replace(/^http/, "ws")}/api/ws/chat`;

const heartbeatGap = new Trend("heartbeat_gap_ms", true);
const gapOver15s = new Counter("heartbeat_gap_over_15s");
const deliveryWebsocket = new Trend("chat_delivery_websocket_ms", true);
const deliveryPolling = new Trend("chat_delivery_polling_ms", true);
const chatSent = new Counter("chat_sent");
const chatRateLimited = new Counter("chat_rate_limited");
const chatErrors = new Counter("chat_errors");
const wsUnexpectedClose = new Counter("ws_unexpected_close");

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
      gracefulStop: "10s",
    },
  },
  setupTimeout: "120s",
  summaryTrendStats: ["avg", "p(50)", "p(95)", "max"],
};

const JSON_HEADERS = { "Content-Type": "application/json" };

function post(path, body, sid, name, extra = {}) {
  const headers = sid ? { ...JSON_HEADERS, Cookie: `sid=${sid}` } : JSON_HEADERS;
  return http.post(`${TARGET}${path}`, JSON.stringify(body), { headers, tags: { name }, ...extra });
}

// 타이머 안에서는 동기 요청(http.post)을 쓰지 않는다. 응답을 기다리는 동안 VU의 이벤트 루프가 멈춰 도착한 웹소켓 프레임의
// 수신 시각이 늦게 찍히고, 서버가 느릴수록 웹소켓 지연이 부풀려지기 때문이다 (폴링과 비교하려는 값이 서버 부하에 따라 틀어진다).
function postAsync(path, body, sid, name, extra = {}) {
  const headers = { ...JSON_HEADERS, Cookie: `sid=${sid}` };
  return http.asyncRequest("POST", `${TARGET}${path}`, JSON.stringify(body), { headers, tags: { name }, ...extra });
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
  wsUnexpectedClose.add(0);
  chatRateLimited.add(0);
  chatErrors.add(0);
  const sid = signUp(`lt${RUN_ID}host`, "부하 방장");
  if (!sid) {
    exec.test.abort("방장 계정을 만들지 못했습니다");
  }
  const rooms = [];
  const count = Math.ceil(STUDENTS / ROOM_SIZE);
  for (let i = 1; i <= count; i += 1) {
    const res = post("/api/rooms", { name: `채팅부하 ${RUN_ID} ${i}`, max: ROOM_SIZE, private: false }, sid, "create_room");
    if (res.status !== 200) {
      exec.test.abort(`방을 만들지 못했습니다 (HTTP ${res.status})`);
    }
    rooms.push(res.json("room.id"));
  }
  console.log(
    `가상 학생 ${STUDENTS}명, 방 ${rooms.length}개, 늘리기 ${RAMP_SECONDS}초, 유지 ${HOLD_SECONDS}초, ` +
      `채팅 평균 ${CHAT_INTERVAL_SECONDS}초 간격, 대상 ${TARGET}`,
  );
  return { rooms };
}

// Redis Stream id("밀리초-순번")를 비교한다. 문자열 비교로는 자릿수가 달라질 때 틀린다.
function streamIdAfter(a, b) {
  const [aMs, aSeq] = a.split("-").map(Number);
  const [bMs, bSeq] = b.split("-").map(Number);
  return aMs !== bMs ? aMs > bMs : aSeq > bSeq;
}

// 채팅 본문에 실행 id · 보낸 학생 · 보낸 시각을 넣어, 받는 쪽이 전달 지연을 잴 수 있게 한다 (200자 제한 안).
const MARK = /^k6\|([a-z0-9]+)\|(\d+)\|(\d+)/;
function chatText(vu) {
  return `k6|${RUN_ID}|${vu}|${Date.now()} 공부 중이에요`;
}

// 학생 한 명. 웹소켓 메시지를 받으려면 이벤트 루프가 돌아야 하므로 sleep 대신 타이머로 짠다.
// 한 번의 반복이 끝까지(테스트 종료 시각) 이어지고, 끝나면 타이머와 연결을 모두 정리한다.
class Student {
  constructor(vu, roomId, seat, sid, endsAt) {
    this.vu = vu;
    this.roomId = roomId;
    this.seat = seat;
    this.sid = sid;
    this.endsAt = endsAt;
    this.joinedAt = Date.now();
    this.transport = "polling"; // 하트비트 응답의 chatTransport를 따라 바뀐다
    this.chatAfter = null; // 마지막으로 받은 채팅 id (하트비트 · 웹소켓 재연결에 싣는다)
    this.seen = new Set(); // 같은 채팅을 하트비트와 웹소켓으로 두 번 받아도 한 번만 잰다
    this.lastHeartbeatOk = 0;
    this.heartbeatInFlight = false;
    this.stopped = false; // 종료한 뒤에는 늦게 온 응답이 웹소켓을 새로 열거나 채팅을 보내지 않게 한다
    this.ws = null;
    this.wsReady = false;
    this.closingByUs = false;
    this.pendingAcks = 0; // 웹소켓으로 보내고 아직 ack · error를 못 받은 채팅 수
    this.attempt = 0; // 비정상 끊김 연속 횟수 (재연결 대기 시간을 늘린다)
    this.nextConnectAt = 0;
    this.timers = []; // 반복 타이머(하트비트 · ping)와 종료 타이머
    this.chatTimer = null; // 다음 채팅 보내기 타이머 (보낼 때마다 새로 걸므로 하나만 둔다)
  }

  run() {
    this.heartbeat();
    this.timers.push(setInterval(() => this.heartbeat(), HEARTBEAT_MS));
    this.timers.push(setInterval(() => this.ping(), PING_MS));
    this.scheduleChat();
    this.timers.push(setTimeout(() => this.stop(), Math.max(0, this.endsAt - Date.now())));
  }

  stop() {
    this.stopped = true;
    for (const timer of this.timers) {
      clearInterval(timer);
      clearTimeout(timer);
    }
    this.timers = [];
    clearTimeout(this.chatTimer);
    this.chatTimer = null;
    this.closeSocket();
  }

  // ---------- 하트비트 (3초 주기) ----------

  async heartbeat() {
    if (this.heartbeatInFlight) return; // 응답이 3초보다 늦으면 겹쳐 보내지 않는다
    this.heartbeatInFlight = true;
    let res;
    try {
      res = await postAsync(
        `/api/rooms/${this.roomId}/heartbeat`,
        { seat: this.seat, status: "STUDYING", taskId: null, chatAfter: this.chatAfter, wsConnected: this.wsReady },
        this.sid,
        "heartbeat",
      );
    } finally {
      this.heartbeatInFlight = false;
    }
    if (this.stopped) return; // 종료 뒤에 도착한 응답은 버린다 (간격 표본도 넣지 않는다)
    const ok = check(res, { "하트비트 200": (r) => r.status === 200 });
    if (!ok) return;
    const now = Date.now();
    if (this.lastHeartbeatOk > 0) {
      const gap = now - this.lastHeartbeatOk;
      heartbeatGap.add(gap);
      if (gap > GAP_LIMIT_MS) gapOver15s.add(1);
    }
    this.lastHeartbeatOk = now;

    let body;
    try {
      body = res.json();
    } catch (e) {
      return;
    }
    this.followTransport(body.chatTransport);
    // 폴링이면 모든 채팅이, 웹소켓 연결 중이면 아주 늦은 것만 이 응답에 실려 온다.
    // 지연은 폴링으로 받는 동안(웹소켓이 연결돼 있지 않은 동안)만 폴링 지표에 잰다.
    this.receive(body.chats, this.wsReady ? null : deliveryPolling);
  }

  // 서버가 알려 준 채팅 전달 방식을 따라 웹소켓을 맺거나 닫는다 (웹 클라이언트 followChatTransport와 같다).
  followTransport(transport) {
    if (this.stopped) return;
    if (transport === "websocket") {
      this.transport = "websocket";
      if (!this.ws && Date.now() >= this.nextConnectAt) this.connect();
    } else {
      this.transport = "polling";
      if (this.ws) this.closeSocket();
    }
  }

  // ---------- 웹소켓 ----------

  connect() {
    const after = this.chatAfter ? `&after=${encodeURIComponent(this.chatAfter)}` : "";
    const ws = new WebSocket(`${WS_URL}?roomId=${this.roomId}${after}`, null, {
      headers: { Cookie: `sid=${this.sid}` },
      tags: { name: "chat_ws" },
    });
    this.ws = ws;
    this.closingByUs = false;
    ws.onmessage = (event) => this.onMessage(event.data);
    ws.onclose = () => this.onClose(ws);
    ws.onerror = () => {}; // 닫힘(onclose)에서 한 번에 처리한다
  }

  onMessage(data) {
    let msg;
    try {
      msg = JSON.parse(data);
    } catch (e) {
      return;
    }
    if (msg.type === "ready") {
      this.wsReady = true;
      this.attempt = 0;
    } else if (msg.type === "chat" && msg.message) {
      this.receive([msg.message], deliveryWebsocket); // 실시간으로 온 채팅만 웹소켓 지연으로 잰다
    } else if (msg.type === "chats" && Array.isArray(msg.chats)) {
      this.receive(msg.chats, null); // 연결 직후 놓친 채팅을 이어받는 것은 지연 지표에서 뺀다
    } else if (msg.type === "ack") {
      if (this.pendingAcks > 0) this.pendingAcks -= 1;
    } else if (msg.type === "error") {
      if (this.pendingAcks > 0) this.pendingAcks -= 1;
      this.countFailure(msg.code === "CHAT_RATE_LIMITED");
    }
  }

  onClose(ws) {
    if (this.ws !== ws) return;
    this.ws = null;
    this.wsReady = false;
    // 응답을 못 받고 끊긴 채팅은 사라졌을 수 있다. 웹 클라이언트도 이런 전송은 실패로 돌려준다.
    if (this.pendingAcks > 0) chatErrors.add(this.pendingAcks);
    this.pendingAcks = 0;
    if (this.closingByUs) return;
    // 지수 백오프 + 무작위 지연 (웹 클라이언트 chat-socket.js와 같다). 다음 하트비트가 이 시각 뒤에 다시 붙인다.
    wsUnexpectedClose.add(1);
    const base = Math.min(RECONNECT_MAX_MS, RECONNECT_BASE_MS * 2 ** this.attempt);
    this.nextConnectAt = Date.now() + base * (0.5 + Math.random() * 0.5);
    this.attempt += 1;
  }

  closeSocket() {
    const ws = this.ws;
    if (!ws) return;
    this.closingByUs = true;
    this.ws = null;
    this.wsReady = false;
    // 우리가 닫을 때 ack를 아직 못 받은 채팅은 센다 (onClose는 this.ws가 비어 있어 그냥 지나간다)
    if (this.pendingAcks > 0) chatErrors.add(this.pendingAcks);
    this.pendingAcks = 0;
    ws.close();
  }

  ping() {
    if (this.ws && this.wsReady) this.ws.send(JSON.stringify({ type: "ping" }));
  }

  // ---------- 채팅 보내기 ----------

  scheduleChat() {
    // 0.5~1.5배 무작위 간격. 처음 한 번은 학생마다 어긋나게 해서 한꺼번에 보내지 않는다.
    const delay = CHAT_INTERVAL_SECONDS * 1000 * (0.5 + Math.random());
    this.chatTimer = setTimeout(() => {
      this.sendChat();
      this.scheduleChat();
    }, delay);
  }

  async sendChat() {
    if (this.stopped) return;
    const text = chatText(this.vu);
    chatSent.add(1);
    if (this.ws && this.wsReady) {
      // 웹소켓: 서버가 저장하면 ack, 거절하면 error를 보낸다. 응답 없이 연결이 끊기면 onClose에서 실패로 센다.
      this.pendingAcks += 1;
      this.ws.send(JSON.stringify({ type: "chat", text }));
      return;
    }
    // 웹소켓이 없거나 아직 연결 중이면 HTTP로 보낸다 (웹 클라이언트의 폴백과 같다)
    // 속도 제한(429)은 서버가 정한 정상 응답이라 chat_rate_limited로 따로 세고, 에러율(http_req_failed, M3)에는 넣지 않는다.
    try {
      const res = await postAsync(`/api/rooms/${this.roomId}/chat`, { text }, this.sid, "chat_http", {
        responseCallback: http.expectedStatuses(200, 429),
      });
      if (res.status === 429) this.countFailure(true);
      else if (res.status !== 200) this.countFailure(false);
    } catch (e) {
      this.countFailure(false); // 요청 자체가 실패해도 부하를 멈추지 않는다
    }
  }

  countFailure(rateLimited) {
    if (rateLimited) chatRateLimited.add(1);
    else chatErrors.add(1);
  }

  // ---------- 채팅 받기 ----------

  // chats: 서버가 보낸 채팅 목록, trend: 이 경로로 받은 지연을 기록할 지표 (null이면 재지 않는다)
  receive(chats, trend) {
    if (!Array.isArray(chats)) return;
    const now = Date.now();
    for (const chat of chats) {
      if (!chat || !chat.id || this.seen.has(chat.id)) continue;
      this.seen.add(chat.id);
      // 오래 돌려도 커지지 않게 한다. 같은 채팅이 다시 오는 것은 최근 것뿐이라 오래된 id는 버려도 된다.
      if (this.seen.size > SEEN_LIMIT) this.seen.delete(this.seen.values().next().value);
      if (!this.chatAfter || streamIdAfter(chat.id, this.chatAfter)) this.chatAfter = chat.id;
      const mark = MARK.exec(chat.text || "");
      // 이 실행에서 같은 방의 다른 학생이 보냈고, 내가 방에 들어온 뒤에 보낸 채팅만 잰다.
      // 내가 보낸 채팅이 되돌아온 것은 다른 학생에게 전달되는 지연이 아니고(폴링에서는 하트비트 시점에 달렸다), 들어오기 전 채팅은 지연이 부풀려진다.
      // 그래서 방에 학생이 한 명뿐이면(STUDENTS=1) 지연 표본이 없다.
      if (trend && mark && mark[1] === RUN_ID && Number(mark[2]) !== this.vu && Number(mark[3]) >= this.joinedAt) {
        trend.add(now - Number(mark[3]));
      }
    }
  }
}

// VU마다 따로 도는 상태 (k6는 VU마다 이 모듈을 따로 실행한다)
let sid = null;

export default function (data) {
  const vu = exec.vu.idInTest; // 1부터
  const roomId = data.rooms[Math.floor((vu - 1) / ROOM_SIZE) % data.rooms.length];
  const seat = (vu - 1) % ROOM_SIZE;

  if (!sid) {
    sid = signUp(`lt${RUN_ID}v${vu}`, `가상학생${vu}`);
    if (!sid) {
      sleep(HEARTBEAT_MS / 1000);
      return;
    }
  }

  // 한 번의 반복이 테스트가 끝날 때까지 이어진다. 끝난 뒤에 다시 도는 반복은 바로 끝낸다.
  const endsAt = exec.scenario.startTime + (RAMP_SECONDS + HOLD_SECONDS) * 1000;
  if (Date.now() >= endsAt) {
    sleep(1);
    return;
  }
  new Student(vu, roomId, seat, sid, endsAt).run();
}
