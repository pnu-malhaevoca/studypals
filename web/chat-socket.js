// 방 채팅 웹소켓. 서버가 전환 스위치를 websocket으로 두었을 때만 쓰고, 연결이 끊기면 스스로 다시 붙는다.
// 끊겨 있는 동안은 하트비트가 폴링으로 채팅을 받아 오므로(wsConnected=false) 채팅이 끊기지 않는다.
//
// 서버 메시지: ready(등록 완료) · chats(연결 직후 놓친 채팅) · chat(실시간) · pong · error
// 보내는 메시지: {type:'chat', text} · {type:'ping'}

const PING_MS = 25_000;          // 서버는 90초 동안 아무 메시지가 없으면 연결을 닫는다
const BASE_DELAY_MS = 1_000;
const MAX_DELAY_MS = 30_000;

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
      else if (msg.type === 'error') onError?.(msg.message);
    };
    ws.onclose = () => {
      clearInterval(pingTimer);
      pingTimer = null;
      ready = false;
      if (socket === ws) socket = null;
      scheduleRetry();
    };
    ws.onerror = () => { /* 닫힘(onclose)에서 한 번에 처리한다 */ };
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
    /** 연결돼 있으면 웹소켓으로 보내고 true, 아니면 false (호출한 쪽이 HTTP로 보낸다) */
    send(text) {
      if (!ready || socket?.readyState !== 1) return false;
      socket.send(JSON.stringify({ type: 'chat', text }));
      return true;
    },
    close() {
      wanted = false;
      clearTimeout(retryTimer);
      retryTimer = null;
      clearInterval(pingTimer);
      socket?.close();
      socket = null;
      ready = false;
    },
  };
}
