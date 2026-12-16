// chat-socket.js 재연결 동작 확인. 실행: node --test tests/web/
// 브라우저 WebSocket 대신 가짜 소켓을 넣고(open 인자), 타이머는 node:test 가짜 타이머로 앞당긴다.
import assert from 'node:assert/strict';
import { afterEach, beforeEach, mock, test } from 'node:test';
import { createChatSocket, ROOM_DELETED_CODE } from '../../web/chat-socket.js';

globalThis.location = { protocol: 'http:', host: 'localhost' };

class FakeSocket {
  constructor(url) { this.url = url; this.readyState = 0; this.sent = []; }
  send(data) { this.sent.push(data); }
  close() { this.readyState = 3; }
  // 서버 쪽에서 일어나는 일을 흉내 낸다
  serverOpen() { this.readyState = 1; this.onopen?.(); }
  serverSay(message) { this.onmessage?.({ data: JSON.stringify(message) }); }
  serverClose(code) { this.readyState = 3; this.onclose?.({ code }); }
}

let sockets;
const open = (url) => { const s = new FakeSocket(url); sockets.push(s); return s; };
const newSocket = () => createChatSocket({ roomId: 10, getAfter: () => null, onChats() {}, onError() {}, open });

beforeEach(() => {
  sockets = [];
  mock.timers.enable({ apis: ['setTimeout', 'setInterval'] });
});
afterEach(() => mock.timers.reset());

test('방이 지워져 4404로 닫히면 다시 붙지 않는다', () => {
  const chat = newSocket();
  chat.connect();
  sockets[0].serverOpen();
  sockets[0].serverSay({ type: 'ready' });

  sockets[0].serverClose(ROOM_DELETED_CODE);
  mock.timers.tick(120_000);   // 재연결 대기(최대 30초)보다 충분히 길게

  assert.equal(sockets.length, 1);
  assert.equal(chat.isConnected(), false);
});

test('4404가 아닌 코드로 끊기면 기존처럼 다시 붙는다 (4403 · 1006 · 1012)', () => {
  for (const code of [4403, 1006, 1012]) {
    sockets = [];
    const chat = newSocket();
    chat.connect();
    sockets[0].serverOpen();

    sockets[0].serverClose(code);
    mock.timers.tick(60_000);

    assert.equal(sockets.length, 2, `코드 ${code}`);
    chat.close();
  }
});

test('4404로 닫힐 때 확인을 기다리던 전송은 실패로 돌려준다 (글이 사라지지 않는다)', async () => {
  const chat = newSocket();
  chat.connect();
  sockets[0].serverOpen();
  sockets[0].serverSay({ type: 'ready' });
  const sending = chat.send('안녕');

  sockets[0].serverClose(ROOM_DELETED_CODE);

  assert.equal(await sending, false);
});

test('끊겼다 다시 붙은 소켓이 4404를 받아도 그때 멈춘다', () => {
  const chat = newSocket();
  chat.connect();
  sockets[0].serverOpen();
  sockets[0].serverClose(1006);          // 비정상 끊김 → 재연결 예약
  mock.timers.tick(60_000);
  assert.equal(sockets.length, 2);       // 새 소켓이 붙었다

  sockets[1].serverOpen();
  sockets[1].serverClose(ROOM_DELETED_CODE);
  mock.timers.tick(120_000);

  assert.equal(sockets.length, 2);       // 4404 뒤에는 더 붙지 않는다
});
