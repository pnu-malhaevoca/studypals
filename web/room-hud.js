// 공부방 화면의 HUD(상단 바·접는 패널·하단 도크). 상태는 room-view.js가 갖고, 여기서는 그리기만 한다.
// 3D 장면이 잘 보이도록 플래너·참가자·채팅 패널은 닫아 두고 상단 버튼으로 연다.
import { STATUS, characterOf, fmtClock, fmtShort, h } from './ui.js';

function formatChatTime(ts) {
  const d = new Date(ts);
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

export function createHud(on) {
  const roomName = h('strong', {});
  const codeBox = h('span', {});
  let ownerId = null;
  const members = h('ul', { class: 'members' });
  const memberCount = h('span', {}, '0');
  const chatList = h('ul', { class: 'chat-list' });
  const chatInput = h('input', {
    type: 'text',
    maxlength: 200,
    placeholder: '자리에 앉아 메시지를 입력하세요…',
    'aria-label': '채팅 메시지',
  });
  const chatSendBtn = h('button', { type: 'submit', class: 'btn primary small' }, '전송');
  const chatForm = h('form', {
    class: 'chat-form',
    onSubmit: async (e) => {
      e.preventDefault();
      const text = chatInput.value.trim();
      if (!text) return;
      chatSendBtn.disabled = true;
      try {
        const sent = await on.sendChat(text);
        if (sent) chatInput.value = '';
      } finally {
        chatSendBtn.disabled = chatInput.disabled;
        if (!chatInput.disabled) chatInput.focus();
      }
    },
  }, chatInput, chatSendBtn);

  const timer = h('div', { class: 'timer' }, '00:00:00');
  const clock = h('div', { class: 'timer' }, '00:00');
  const statusPill = h('span', { class: 'status-pill' });
  const seatHint = h('div', { class: 'seat-hint' }, '빈 자리를 클릭해 앉으세요');
  const controls = h('div', { class: 'controls' });
  const cameraBox = h('div', { class: 'camera' });
  const cameraNote = h('small', { class: 'camera-note' });
  const cameraPrivacy = h('small', { class: 'camera-privacy' }, '프레임은 판정 후 바로 삭제돼요');
  const musicBtn = h('button', { class: 'btn ghost small', onClick: on.music }, '🎵 lo-fi');
  const volume = h('input', { type: 'range', min: 0, max: 1, step: 0.05, value: 0.6, 'aria-label': '음량', hidden: true,
    onInput: (e) => on.volume(Number(e.target.value)) });
  const plannerBox = h('div', { class: 'planner compact' });
  const plannerPanel = h('aside', { class: 'panel left card hidden' }, plannerBox);
  const membersPanel = h('aside', { class: 'panel right card hidden' }, h('h3', {}, '함께 공부 중'), members);
  const chatPanel = h('aside', { class: 'panel right card chat-panel hidden' },
    h('h3', {}, '방 채팅'),
    chatList,
    chatForm);

  const rightPanels = [membersPanel, chatPanel];
  const toggleButtons = new Map();

  const panelToggle = (panel, ...label) => {
    const btn = h('button', {
      class: 'btn ghost small',
      'aria-pressed': 'false',
      onClick: () => {
        const willOpen = panel.classList.contains('hidden');
        if (willOpen && rightPanels.includes(panel)) {
          rightPanels.forEach((p) => {
            if (p !== panel) {
              p.classList.add('hidden');
              toggleButtons.get(p)?.setAttribute('aria-pressed', 'false');
            }
          });
        }
        panel.classList.toggle('hidden', !willOpen);
        btn.setAttribute('aria-pressed', String(willOpen));
        if (willOpen && panel === chatPanel) {
          chatList.scrollTop = chatList.scrollHeight;
        }
      },
    }, ...label);
    toggleButtons.set(panel, btn);
    return btn;
  };

  const el = h('div', { class: 'room-screen' },
    h('div', { class: 'stage' }),
    h('header', { class: 'room-top' },
      h('div', { class: 'room-title' },
        h('button', { class: 'btn ghost small', title: '공부방 목록', 'aria-label': '공부방 목록', onClick: on.leave }, '←'),
        roomName, codeBox),
      h('div', { class: 'row room-tools' },
        panelToggle(plannerPanel, '📒 플래너'),
        panelToggle(membersPanel, '👥 ', memberCount),
        panelToggle(chatPanel, '💬 채팅'),
        musicBtn, volume)),
    seatHint,
    plannerPanel,
    membersPanel,
    chatPanel,
    h('div', { class: 'room-bottom' },
      h('div', { class: 'session' },
        h('div', {}, h('div', { class: 'session-label' }, '지금 시간'), clock),
        h('div', {}, h('div', { class: 'session-label' }, '오늘의 공부', statusPill), timer)),
      h('footer', { class: 'dock card' },
        controls,
        cameraBox)));

  return {
    el,
    stage: el.querySelector('.stage'),
    plannerBox,

    setRoom(room) {
      roomName.textContent = room.name;
      codeBox.replaceChildren(room.code
        ? h('button', { class: 'badge private', title: '코드 복사', onClick: () => on.copyCode(room.code) }, `🔒 ${room.code}`)
        : h('span', { class: 'badge' }, '공개방'));
      ownerId = room.ownerId;
    },

    renderMembers(list, myId) {
      const sorted = [...list].sort((a, b) => (a.seat ?? 99) - (b.seat ?? 99));
      memberCount.textContent = String(list.length);
      members.replaceChildren(...sorted.map((m) => h('li', { class: m.id === myId ? 'me' : '' },
        h('span', { class: 'avatar', style: `--c:${characterOf(m.character).color}` }, characterOf(m.character).emoji),
        h('div', {}, h('strong', {}, m.id === ownerId && '👑 ', m.name, m.id === myId && ' (나)'),
          h('small', {}, m.seat == null ? '자리 고르는 중' : `${STATUS[m.status].label} · 오늘 ${fmtShort(m.todaySec)}`)),
        h('span', { class: `dot-status ${m.status}` }))));
    },

    appendChats(messages, myId) {
      if (!messages?.length) return;
      for (const msg of messages) {
        const item = h('li', { class: `chat-item${msg.memberId === myId ? ' me' : ''}` },
          h('div', { class: 'chat-meta' },
            h('strong', {}, msg.memberId === ownerId && '👑 ', msg.name),
            h('small', {}, formatChatTime(msg.sentAt))),
          h('p', { class: 'chat-text' }, msg.text));
        chatList.append(item);
      }
      chatList.scrollTop = chatList.scrollHeight;
    },

    renderControls(state, status) {
      seatHint.hidden = state.seat != null;
      statusPill.hidden = state.seat == null;
      statusPill.className = `status-pill ${status}`;
      statusPill.textContent = `${STATUS[status].emoji} ${STATUS[status].label}`;
      chatInput.disabled = state.seat == null;
      chatSendBtn.disabled = state.seat == null;
      const btn = (label, onClick, cls = '') => h('button', { class: `btn ${cls}`, onClick, disabled: state.seat == null }, label);
      const seg = (mode, label) => h('button', { class: `seg${state.mode === mode ? ' on' : ''}`, onClick: () => on.mode(mode) }, label);
      controls.replaceChildren(
        h('div', { class: 'mode' }, seg('manual', '✋ 수동'), seg('camera', '📷 자리 감지')),
        state.running
          ? h('div', { class: 'actions' },
            btn(state.onBreak ? '▶ 다시 공부' : '☕ 휴식', on.toggleBreak),
            btn('■ 그만하기', on.stop, 'ghost'))
          : btn('▶ 공부 시작', on.start, 'primary'));
    },

    renderTimer(sec) {
      timer.textContent = fmtClock(Math.floor(sec));
      const now = new Date();
      clock.textContent = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
    },

    setCamera(video, message) {
      cameraBox.classList.remove('detected', 'pending');
      cameraNote.textContent = video ? '얼굴을 찾는 중…' : '';
      cameraBox.replaceChildren(...(video
        ? [video, h('i', { class: 'led' }), cameraNote, cameraPrivacy]
        : message ? [h('small', {}, message)] : []));
    },

    setDetected({ detected, score, pending, error }) {
      if (pending) {
        cameraBox.classList.remove('detected');
        cameraBox.classList.add('pending');
        cameraNote.textContent = `판정 보류 (${error ?? '연결 지연'})`;
        return;
      }
      cameraBox.classList.remove('pending');
      cameraBox.classList.toggle('detected', detected);
      cameraNote.textContent = `${detected ? '얼굴 인식됨' : '얼굴이 안 보여요'} · ${Math.round(score * 100)}%`;
    },

    setMusic(playing) {
      musicBtn.textContent = playing ? '🎵 끄기' : '🎵 lo-fi';
      volume.hidden = !playing;
    },
  };
}
