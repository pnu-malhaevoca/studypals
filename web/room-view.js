// 공부방: 내 공부 상태를 정하고 3초마다 하트비트로 서버와 동기화한다.
//
// 상태 결정 규칙
//   자리 없음 / 시작 안 함 → IDLE,  휴식 → BREAK,
//   자리 감지 모드에서 얼굴이 안 보임 → AWAY,  그 외 → STUDYING
import { post } from './api.js';
import { createChatSocket } from './chat-socket.js';
import { createLofi } from './lofi.js';
import { createPlanner } from './planner-view.js';
import { createHud } from './room-hud.js';
import { createScene } from './scene.js';
import { toast } from './ui.js';
import { startPresence } from './vision.js';

const HEARTBEAT_MS = 3000;
const KICK_OUT = [401, 403, 404, 409];

export function mountRoom(root, ctx, roomId) {
  const state = { seat: null, running: false, onBreak: false, mode: 'manual', present: true, taskId: null };
  let me = { totalSec: 0 };
  let syncedAt = 0;
  let scene = null;
  let sceneSeats = 0;
  let vision = null;
  let inflight = false;
  let pending = false;
  let closed = false;
  let chatAfter = null;
  let chatSocket = null;   // 서버가 채팅 전달 방식을 websocket으로 두었을 때만 만든다
  const seenChatIds = new Set();
  const lofi = createLofi();

  const status = () => {
    if (state.seat == null || !state.running) return 'IDLE';
    if (state.onBreak) return 'BREAK';
    if (state.mode === 'camera' && !state.present) return 'AWAY';
    return 'STUDYING';
  };

  const hud = createHud({
    leave: () => ctx.go('#/rooms'),
    start: () => change({ running: true, onBreak: false }),
    stop: () => change({ running: false, onBreak: false }),
    toggleBreak: () => change({ onBreak: !state.onBreak }),
    mode: setMode,
    music: async () => {
      lofi.playing ? lofi.pause() : await lofi.play();
      hud.setMusic(lofi.playing);
    },
    volume: (v) => lofi.setVolume(v),
    copyCode: (code) => navigator.clipboard?.writeText(code).then(() => toast(`방 코드 ${code} 복사됨`)),
    sendChat,
  });
  root.append(hud.el);

  const planner = createPlanner(hud.plannerBox, {
    compact: true,
    onChange: () => beat(),   // 책상 위 책 더미(남은 할 일) 갱신
    onPick: (taskId) => change({ taskId }),   // 지금 하는 일 → 이름표·공부시간 과목
  });
  planner.load();

  function change(patch) {
    Object.assign(state, patch);
    hud.renderControls(state, status());
    beat();
  }

  function compareStreamId(a, b) {
    if (!a || !b) return a ? 1 : -1;
    const [aMs, aSeq = '0'] = String(a).split('-');
    const [bMs, bSeq = '0'] = String(b).split('-');
    const diffMs = Number(aMs) - Number(bMs);
    return diffMs !== 0 ? diffMs : Number(aSeq) - Number(bSeq);
  }

  function rememberChatId(id) {
    seenChatIds.add(id);
    if (seenChatIds.size > 200) {
      const oldest = seenChatIds.values().next().value;
      seenChatIds.delete(oldest);
    }
  }

  function receiveChats(chats) {
    if (!Array.isArray(chats) || chats.length === 0) return;
    const fresh = [];
    for (const msg of chats) {
      if (!seenChatIds.has(msg.id)) {
        rememberChatId(msg.id);
        fresh.push(msg);
      }
      if (!chatAfter || compareStreamId(msg.id, chatAfter) > 0) {
        chatAfter = msg.id;
      }
    }
    if (fresh.length > 0) {
      hud.appendChats(fresh, ctx.user.id);
    }
  }

  // 서버가 알려 준 채팅 전달 방식(하트비트 응답의 chatTransport)을 따라 웹소켓을 맺거나 닫는다.
  // 웹소켓이 끊겨 있는 동안은 하트비트가 채팅을 폴링으로 보내 주므로 채팅은 끊기지 않는다.
  function followChatTransport(transport) {
    if (transport === 'websocket' && !chatSocket) {
      chatSocket = createChatSocket({
        roomId,
        getAfter: () => chatAfter,
        onChats: receiveChats,
        onError: (message) => toast(message),
      });
      chatSocket.connect();
    } else if (transport !== 'websocket' && chatSocket) {
      chatSocket.close();
      chatSocket = null;
    }
  }

  async function sendChat(text) {
    // 웹소켓이 연결돼 있으면 그쪽으로 보내고, 서버가 저장했다고 확인해야 성공으로 본다(입력창이 비워진다).
    // 내 채팅은 서버가 방 전체에 보내 주는 것으로 화면에 나타난다. 연결이 없으면 기존 HTTP 전송으로 되돌아간다.
    if (chatSocket?.isConnected()) return chatSocket.send(text);
    try {
      const msg = await post(`/rooms/${roomId}/chat`, { text });
      if (!seenChatIds.has(msg.id)) {
        rememberChatId(msg.id);
        hud.appendChats([msg], ctx.user.id);
      }
      beat();
      return true;
    } catch (err) {
      toast(err.message);
      return false;
    }
  }

  async function setMode(mode) {
    if (mode === state.mode) return;
    if (mode === 'camera') {
      hud.setCamera(null, '카메라를 불러오는 중…');
      try {
        vision = await startPresence({
          onChange: (present) => change({ present }),
          onSample: (result) => hud.setDetected(result),
        });
        if (closed) return vision.stop();
        hud.setCamera(vision.video);
      } catch (err) {
        console.warn(err);
        hud.setCamera(null);
        toast('카메라를 사용할 수 없어 수동 모드로 계속해요');
        return;
      }
    } else {
      vision?.stop();
      vision = null;
      hud.setCamera(null);
    }
    change({ mode, present: true });
  }

  // ---------- 서버 동기화 ----------

  async function beat() {
    if (closed) return;
    if (inflight) {
      pending = true;
      return;
    }
    inflight = true;
    try {
      const res = await post(`/rooms/${roomId}/heartbeat`, {
        seat: state.seat,
        status: status(),
        taskId: state.taskId,
        chatAfter,
        wsConnected: chatSocket?.isConnected() ?? false,
      });
      if (closed) return;
      if (res.seatTaken) {
        state.seat = null;
        toast('이미 누가 앉은 자리예요');
      }
      me = res.me;
      syncedAt = performance.now();
      // 방장이 자리 수를 바꾸면 의자 배치가 달라지므로 장면을 새로 만든다.
      if (scene && sceneSeats !== res.room.max) {
        scene.destroy();
        scene = null;
      }
      if (!scene) {
        sceneSeats = res.room.max;
        scene = createScene(hud.stage, {
          seatCount: res.room.max,
          onSeatClick: (seat) => change({ seat }),
        });
      }
      const members = res.members.map((m) => ({ ...m, owner: m.id === res.room.ownerId }));
      scene.update(members, ctx.user.id, true);
      hud.setRoom(res.room);
      hud.renderMembers(res.members, ctx.user.id);
      hud.renderControls(state, status());
      planner.setStudy(res.me);
      receiveChats(res.chats);
      followChatTransport(res.chatTransport);
    } catch (err) {
      if (KICK_OUT.includes(err.status)) {
        // 방장이 방을 지우면 남은 사람의 하트비트는 404를 받는다.
        toast(err.status === 404 ? '방이 없어졌어요. 목록으로 돌아가요' : err.message);
        ctx.go('#/rooms');
      } else {
        // 잠깐의 네트워크 오류는 다음 하트비트에서 다시 시도한다. 화면 갱신 중 오류가 조용히 묻히지 않게 남긴다.
        console.error('[room] 하트비트 처리 실패', err);
      }
    } finally {
      inflight = false;
      if (pending) {
        pending = false;
        beat();
      }
    }
  }

  function renderTimer() {
    const sinceSync = status() === 'STUDYING' && syncedAt ? (performance.now() - syncedAt) / 1000 : 0;
    hud.renderTimer(me.totalSec + sinceSync);
    planner.checkNow();
  }

  const leaveBeacon = () => navigator.sendBeacon(`/api/rooms/${roomId}/leave`);
  addEventListener('pagehide', leaveBeacon);
  hud.renderControls(state, status());
  renderTimer();
  beat();
  const timers = [setInterval(beat, HEARTBEAT_MS), setInterval(renderTimer, 1000)];

  return () => {
    closed = true;
    timers.forEach(clearInterval);
    removeEventListener('pagehide', leaveBeacon);
    post(`/rooms/${roomId}/leave`).catch(() => {});
    chatSocket?.close();
    vision?.stop();
    lofi.close();
    scene?.destroy();
  };
}
