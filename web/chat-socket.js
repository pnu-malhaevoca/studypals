// 방 채팅 웹소켓. 서버가 전환 스위치를 websocket으로 두었을 때만 쓰고, 연결이 끊기면 스스로 다시 붙는다.
// 끊겨 있는 동안은 하트비트가 폴링으로 채팅을 받아 오므로(wsConnected=false) 채팅이 끊기지 않는다.
//
// 서버 메시지: ready(등록 완료) · chats(연결 직후 놓친 채팅) · chat(실시간) · ack(내 채팅이 저장됨) · pong · error
// 보내는 메시지: {type:'chat', text} · {type:'ping'}

const PING_MS = 25_000;          // 서버는 90초 동안 아무 메시지가 없으면 연결을 닫는다
const BASE_DELAY_MS = 1_000;
const MAX_DELAY_MS = 30_000;
const ACK_TIMEOUT_MS = 10_000;     // 서버 확인(ack)을 이 시간 안에 못 받으면 전송 실패로 보고 글을 돌려준다
// 방이 지워져 서버가 연결을 닫을 때 쓰는 종료 코드 (api RoomWebSocketMetrics.ROOM_DELETED). 방이 없으니 다시 붙지 않는다.
export const ROOM_DELETED_CODE = 4404;

/**
 * roomId: 방 id
 * getAfter(): 마지막으로 받은 채팅 id (재연결 때 놓친 채팅을 이어받는 기준)
 * onChats(list): 받은 채팅 (실시간 · 이어받은 것 모두)
 * onError(message): 서버가 채팅을 거절했을 때 (입장 안 함 · 속도 제한 등)
 * open(url): 소켓을 만드는 함수. 기본은 브라우저 WebSocket이고 테스트에서 바꿔 끼운다.
 */
export function createChatSocket({ roomId, getAfter, onChats, onError, open = (url) => new WebSocket(url) }) {
  let socket = null;
  let ready = false;        // 서버가 연결을 방에 등록했다고 알려 준 뒤에만 true
  let wanted = true;        // close()를 부르기 전까지는 끊기면 다시 붙는다
  let attempt = 0;
  let pingTimer = null;
  let retryTimer = null;
  // 서버 확인을 기다리는 전송. 서버는 한 연결의 메시지를 순서대로 처리해 ack · error를 같은 순서로 보내므로 FIFO로 짝지을 수 있다.
  const pending = [];

  const urlFor = () => {
    const scheme = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const after = getAfter();
    return `${scheme}//${location.host}/api/ws/chat?roomId=${roomId}${after ? `&after=${encodeURIComponent(after)}` : ''}`;
  };

  // 지수 백오프 + 무작위 지연: 서버 하나가 내려가 연결이 한꺼번에 끊겼을 때 재접속이 몰리지 않게 한다.
  const nextDelay = () => {
    const base = Math.min(MAX_DELAY_MS, BASE_DELAY_MS * 2 ** attempt);
    return base * (0.5 + Math.random() * 0.5);
  };

  function connect() {
    if (!wanted || socket) return;
    let ws;
    try {
      ws = open(urlFor());
    } catch {
      scheduleRetry();
      return;
    }
    socket = ws;
    ws.onopen = () => {
      attempt = 0;
      pingTimer = setInterval(() => ws.readyState === 1 && ws.send(JSON.stringify({ type: 'ping' })), PING_MS);
    };
    ws.onmessage = (event) => {
      let msg;
      try { msg = JSON.parse(event.data); } catch { return; }
      if (msg.type === 'ready') ready = true;
      else if (msg.type === 'chat' && msg.message) onChats([msg.message]);
      else if (msg.type === 'chats' && Array.isArray(msg.chats)) onChats(msg.chats);
      else if (msg.type === 'ack') settle(true);
      else if (msg.type === 'error') { settle(false); onError?.(msg.message); }
    };
    ws.onclose = (event) => {
      clearInterval(pingTimer);
      pingTimer = null;
      ready = false;
      if (socket === ws) socket = null;
      while (pending.length) settle(false);   // 확인을 못 받은 채팅은 실패로 돌려 글이 사라지지 않게 한다
      if (event?.code === ROOM_DELETED_CODE) {
        // 지워진 방에 다시 붙으면 핸드셰이크가 404로 거절될 뿐이다. 남은 일(목록으로 돌아가기)은 하트비트 404가 한다.
        wanted = false;
        clearTimeout(retryTimer);
        retryTimer = null;
        return;
      }
      scheduleRetry();
    };
    ws.onerror = () => { /* 닫힘(onclose)에서 한 번에 처리한다 */ };
  }

  // 가장 오래 기다린 전송의 결과를 알린다. 시간 초과로 이미 실패 처리된 것은 자리만 지키고(나중에 온 ack와 어긋나지 않게) 넘어간다.
  function settle(ok) {
    const entry = pending.shift();
    if (entry && !entry.done) {
      entry.done = true;
      clearTimeout(entry.timer);
      entry.resolve(ok);
    }
  }

  function scheduleRetry() {
    if (!wanted || retryTimer) return;
    retryTimer = setTimeout(() => {
      retryTimer = null;
      attempt += 1;
      connect();
    }, nextDelay());
  }

  return {
    connect,
    /** 하트비트에 실을 값: 지금 웹소켓으로 채팅을 듣고 있는지 */
    isConnected: () => ready && socket?.readyState === 1,
    /**
     * 웹소켓으로 채팅을 보내고, 서버가 저장했다고 확인하면 true, 거절 · 연결 끊김 · 시간 초과면 false로 끝나는 Promise.
     * 호출하기 전에 isConnected()로 연결을 확인한다 (연결이 없으면 HTTP로 보낸다).
     */
    send(text) {
      if (!ready || socket?.readyState !== 1) return Promise.resolve(false);
      return new Promise((resolve) => {
        const entry = { resolve, done: false, timer: null };
        entry.timer = setTimeout(() => {
          if (!entry.done) { entry.done = true; resolve(false); }
        }, ACK_TIMEOUT_MS);
        pending.push(entry);
        socket.send(JSON.stringify({ type: 'chat', text }));
      });
    },
    close() {
      wanted = false;
      clearTimeout(retryTimer);
      retryTimer = null;
      clearInterval(pingTimer);
      socket?.close();
      socket = null;
      ready = false;
      while (pending.length) settle(false);
    },
  };
}
