// 방장 전용 모달 (<dialog> — Esc로 닫힘): 방 수정 · 방 삭제. 공부방 목록에서 쓴다.
import { h } from './ui.js';

const MAX_OPTIONS = [4, 6, 8];

/** 모달을 만들어 host에 붙이고 연다. 닫히면 스스로 지워진다. */
function openDialog(host, labelId, build) {
  const dialog = h('dialog', { class: 'card room-dialog', 'aria-labelledby': labelId });
  dialog.addEventListener('close', () => dialog.remove());
  build(dialog);
  host.append(dialog);
  dialog.showModal();
  return dialog;
}

/** 저장 중에는 버튼을 막고, 실패하면 모달을 열어 둔 채 다시 고치게 한다 (실패 안내는 action이 이미 띄운다). */
async function runAction(form, dialog, action) {
  const button = form.querySelector('[type="submit"]');
  button.disabled = true;
  try {
    await action();
    dialog.close();
  } catch {
    button.disabled = false;
  }
}

/**
 * 방 수정. room: 목록의 방(id·name·max·count), onSubmit({ name, max }): 저장 요청.
 * 지금 앉아 있는 인원(count)보다 적은 자리 수는 고를 수 없다. 서버도 같은 규칙으로 막으므로
 * (목록은 몇 초 늦을 수 있다) 여기는 안내용이다.
 */
export function openEditDialog(host, room, onSubmit) {
  const options = { max: room.max };
  openDialog(host, 'room-edit-title', (dialog) => {
    function draw() {
      const name = dialog.querySelector('input')?.value ?? room.name;
      const seg = (n) => {
        const tooSmall = n < room.count;
        return h('button', {
          type: 'button', class: `seg${options.max === n ? ' on' : ''}`, 'aria-pressed': String(options.max === n),
          disabled: tooSmall, title: tooSmall ? `지금 ${room.count}명이 있어요` : null,
          onClick: () => { options.max = n; draw(); },
        }, `${n}명`);
      };
      dialog.replaceChildren(h('form', {
        class: 'stack',
        onSubmit: (e) => {
          e.preventDefault();
          runAction(e.target, dialog, () => onSubmit({ name: new FormData(e.target).get('name').trim(), max: options.max }));
        },
      },
      h('h2', { id: 'room-edit-title' }, '방 수정'),
      h('label', { class: 'field' }, h('span', {}, '방 이름'),
        h('input', { name: 'name', maxLength: 20, required: true, value: name })),
      h('div', { class: 'field' }, h('span', {}, '자리 수'),
        h('div', { class: 'row' }, MAX_OPTIONS.map(seg)),
        h('small', {}, room.count > 0
          ? `지금 ${room.count}명이 공부 중이라 ${room.count}명보다 적게는 줄일 수 없어요. 늘리거나 이름을 바꾸면 모두에게 바로 적용돼요.`
          : '자리 수는 4, 6, 8명 중에서 골라요')),
      h('div', { class: 'row end' },
        h('button', { type: 'button', class: 'btn ghost', onClick: () => dialog.close() }, '취소'),
        h('button', { type: 'submit', class: 'btn primary' }, '저장'))));
    }
    draw();
    queueMicrotask(() => dialog.querySelector('input').focus());
  });
}

/** 방 삭제 확인. 사람이 있으면 몇 명이 나가게 되는지 먼저 알려 준다. */
export function openDeleteDialog(host, room, onConfirm) {
  openDialog(host, 'room-delete-title', (dialog) => {
    dialog.replaceChildren(h('form', {
      class: 'stack',
      onSubmit: (e) => {
        e.preventDefault();
        runAction(e.target, dialog, onConfirm);
      },
    },
    h('h2', { id: 'room-delete-title' }, '방 삭제'),
    h('p', { class: 'dialog-description' }, `'${room.name}' 방을 삭제할까요? 삭제한 방은 되돌릴 수 없어요.`),
    room.count > 0 && h('p', { class: 'dialog-warning', role: 'alert' },
      `지금 ${room.count}명이 공부 중이에요. 삭제하면 모두 바로 목록으로 나가게 돼요.`),
    h('div', { class: 'row end' },
      h('button', { type: 'button', class: 'btn ghost', onClick: () => dialog.close() }, '취소'),
      h('button', { type: 'submit', class: 'btn danger' }, '삭제'))));
    queueMicrotask(() => dialog.querySelector('.btn.ghost').focus());   // 실수로 바로 지우지 않게 취소에 둔다
  });
}
