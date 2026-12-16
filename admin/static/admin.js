"use strict";

const REFRESH_MS = 5000;
// M5(p95 500ms 이하) · M3(에러율 1% 미만) 목표를 넘으면 빨갛게 표시한다.
const P95_LIMIT_SECONDS = 0.5;
const ERROR_RATE_LIMIT = 0.01;

const loginView = document.getElementById("login-view");
const dashboardView = document.getElementById("dashboard-view");
const loginForm = document.getElementById("login-form");
const loginError = document.getElementById("login-error");

let refreshTimer = null;
let actionsEnabled = false;
let lastComponents = {};

// [방 죽이기]는 준비된 api 파드가 이 수 이상일 때만 누를 수 있다 (서버도 409로 막는다).
const MIN_READY_TO_KILL = 2;
const RESTART_TARGETS = ["api", "web", "vision"];

const PIPELINE_STATES = {
  pending: "대기",
  running: "진행 중",
  succeeded: "성공",
  failed: "실패",
  cancelled: "취소됨",
};
const TASK_MARKS = { succeeded: "✓", running: "…", failed: "✗", cancelled: "–", pending: "·" };

const LOAD_STATES = {
  running: "실행 중",
  stopping: "멈추는 중",
  succeeded: "끝남",
  stopped: "시간 초과로 멈춤",
  failed: "실패",
};

async function postJson(path, body, method = "POST") {
  return fetch(path, {
    method,
    headers: { "Content-Type": "application/json" },
    credentials: "same-origin",
    body: JSON.stringify(body),
  });
}

async function errorMessage(res, fallback) {
  const data = await res.json().catch(() => ({}));
  return data.error || fallback;
}

function setText(id, text) {
  document.getElementById(id).textContent = text;
}

function formatNumber(value, digits = 0) {
  if (value === null || value === undefined) return "-";
  return value.toLocaleString("ko-KR", { maximumFractionDigits: digits, minimumFractionDigits: digits });
}

function formatTime(iso) {
  if (!iso) return "-";
  const date = new Date(iso);
  return date.toLocaleString("ko-KR", { month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

const METRIC_FORMATS = {
  activeUsers: (v) => formatNumber(v),
  rps: (v) => formatNumber(v, 1),
  heartbeatP95Seconds: (v) => (v === null || v === undefined ? "-" : `${formatNumber(v * 1000)}ms`),
  errorRate: (v) => (v === null || v === undefined ? "-" : `${formatNumber(v * 100, 2)}%`),
  wsConnections: (v) => formatNumber(v),
  wsAbnormalPerMin: (v) => formatNumber(v, 1),
};

const METRIC_ALERTS = {
  heartbeatP95Seconds: (v) => v !== null && v > P95_LIMIT_SECONDS,
  errorRate: (v) => v !== null && v >= ERROR_RATE_LIMIT,
};

function renderMetrics(metrics) {
  for (const tile of document.querySelectorAll(".tile[data-metric]")) {
    const key = tile.dataset.metric;
    const value = metrics ? metrics[key] ?? null : null;
    tile.querySelector(".value").textContent = METRIC_FORMATS[key](value);
    tile.classList.toggle("alert", Boolean(metrics && METRIC_ALERTS[key]?.(value)));
  }
}

function cell(text, className) {
  const td = document.createElement("td");
  td.textContent = text;
  if (className) td.className = className;
  return td;
}

function renderComponents(components) {
  const body = document.getElementById("components");
  body.replaceChildren();
  const names = Object.keys(components || {});
  if (names.length === 0) {
    const row = document.createElement("tr");
    const td = cell("파드 정보가 없어요", "empty");
    td.colSpan = 6;
    row.append(td);
    body.append(row);
    return;
  }
  for (const name of names) {
    const c = components[name];
    const hpa = c.hpa;
    const row = document.createElement("tr");
    row.append(
      cell(name),
      cell(`${c.ready} / ${c.desired}`, c.ready < c.desired ? "warn" : ""),
      cell(hpa ? `${hpa.current ?? "-"} · ${hpa.min}~${hpa.max}` : "없음"),
      cell(hpa && hpa.cpuTarget ? `${hpa.cpuCurrent ?? "-"}% / ${hpa.cpuTarget}%` : "-"),
      cell(c.image ?? "-", "mono"),
      cell(c.rollingOut ? `진행 중 (${c.updated}/${c.desired})` : "완료", c.rollingOut ? "warn" : ""),
    );
    body.append(row);
  }
}

function renderStatus(status) {
  setText("env", `${status.env} (${status.namespace || "-"})`);
  const version = document.getElementById("version");
  if (status.version) {
    version.textContent = status.version.appVersion;
    version.title = `git ${status.version.gitSha}`;
  } else {
    version.textContent = "-";
    version.title = "";
  }
  setText("last-rollout", formatTime(status.lastRolloutAt));
  const rollout = document.getElementById("rollout-state");
  rollout.textContent = Object.keys(status.components || {}).length === 0 ? "-" : status.rollingOut ? "롤링 업데이트 중" : "안정";
  rollout.classList.toggle("warn", Boolean(status.rollingOut));
  setText("updated-at", `${formatTime(status.generatedAt)} 기준`);

  renderMetrics(status.metrics);
  renderComponents(status.components);
  lastComponents = status.components || {};
  updateActionButtons();

  const errors = document.getElementById("status-errors");
  errors.replaceChildren(...status.errors.map((message) => {
    const li = document.createElement("li");
    li.textContent = message;
    return li;
  }));
  errors.hidden = status.errors.length === 0;
}

function renderLoadtests(items) {
  const body = document.getElementById("loadtests");
  body.replaceChildren();
  if (items.length === 0) {
    const row = document.createElement("tr");
    const td = cell("아직 실행한 부하가 없어요", "empty");
    td.colSpan = 6;
    row.append(td);
    body.append(row);
  }
  for (const job of items) {
    const row = document.createElement("tr");
    const running = job.state === "running";
    const buttons = document.createElement("td");
    const result = document.createElement("button");
    result.type = "button";
    result.className = "secondary small";
    result.textContent = "결과";
    result.addEventListener("click", () => showResult(job.name));
    buttons.append(result);
    if (running) {
      const stop = document.createElement("button");
      stop.type = "button";
      stop.className = "danger small";
      stop.textContent = "멈추기";
      stop.addEventListener("click", () => stopLoadtest(job.name, stop));
      buttons.append(stop);
    }
    row.append(
      cell(`${job.label ?? job.kind ?? "-"}${job.chatIntervalSeconds ? ` (채팅 ${job.chatIntervalSeconds}초)` : ""}`),
      cell(job.count ?? "-"),
      cell(job.rampSeconds !== null && job.holdSeconds !== null ? `${job.rampSeconds}+${job.holdSeconds}초` : "-"),
      cell(formatTime(job.createdAt)),
      cell(LOAD_STATES[job.state] ?? job.state, running ? "warn" : ""),
      buttons,
    );
    body.append(row);
  }
  // 부하가 도는 동안에는 새 부하를 시작할 수 없다 (서버도 409로 막는다).
  const busy = items.some((job) => job.state === "running" || job.state === "stopping");
  for (const button of document.querySelectorAll(".load-form button")) {
    button.disabled = !actionsEnabled || busy;
    button.title = !actionsEnabled ? "ADMIN_ACTIONS_ENABLED가 꺼져 있어요" : busy ? "실행 중인 부하가 끝나면 누를 수 있어요" : "";
  }
}

async function refreshLoadtests() {
  try {
    const res = await fetch("/admin/api/loadtests", { credentials: "same-origin" });
    if (res.ok) {
      renderLoadtests((await res.json()).items);
    } else if (res.status !== 401) {
      document.getElementById("loadtests").replaceChildren();
      setText("action-message", await errorMessage(res, "부하 목록을 불러오지 못했어요"));
      for (const button of document.querySelectorAll(".load-form button")) button.disabled = true;
    }
  } catch {
    // 상태 영역이 이미 연결 실패를 보여 준다
  }
}

async function startLoadtest(form) {
  const button = form.querySelector("button");
  const label = form.querySelector("h3").textContent;
  const body = {
    count: Number(form.count.value),
    rampSeconds: Number(form.rampSeconds.value),
    holdSeconds: Number(form.holdSeconds.value),
  };
  // 채팅 폭증에만 있는 칸
  const rawInterval = form.chatIntervalSeconds?.value;
  if (rawInterval !== undefined && rawInterval !== "") body.chatIntervalSeconds = Number(rawInterval);
  const interval = body.chatIntervalSeconds !== undefined ? ` (채팅 평균 ${body.chatIntervalSeconds}초 간격)` : "";
  if (!confirm(`${label}: ${body.count}명${interval}, ${body.rampSeconds}초 동안 늘리고 ${body.holdSeconds}초 유지할까요?`)) return;
  button.disabled = true;
  setText("action-message", "");
  try {
    const res = await postJson(`/admin/api/loadtests/${form.dataset.kind}`, body);
    if (!res.ok) setText("action-message", await errorMessage(res, `${label}을(를) 시작하지 못했어요`));
  } catch {
    setText("action-message", "서버에 연결하지 못했어요");
  }
  await refreshLoadtests();
}

async function stopLoadtest(name, button) {
  if (!confirm("이 부하를 멈출까요?")) return;
  button.disabled = true;
  try {
    const res = await postJson(`/admin/api/loadtests/${encodeURIComponent(name)}`, {}, "DELETE");
    if (!res.ok) setText("action-message", await errorMessage(res, "멈추지 못했어요"));
  } catch {
    setText("action-message", "서버에 연결하지 못했어요");
  }
  await refreshLoadtests();
}

async function showResult(name) {
  const pre = document.getElementById("loadtest-result");
  pre.hidden = false;
  pre.textContent = "불러오는 중...";
  try {
    const res = await fetch(`/admin/api/loadtests/${encodeURIComponent(name)}/result`, { credentials: "same-origin" });
    pre.textContent = res.ok ? (await res.json()).log || "아직 출력이 없어요" : await errorMessage(res, "결과를 불러오지 못했어요");
  } catch {
    pre.textContent = "서버에 연결하지 못했어요";
  }
}

const CHAT_TRANSPORTS = { websocket: "웹소켓", polling: "폴링 (하트비트)" };
let randomRunning = false;
let chatTransport = null;

function formatPercent(value) {
  return value === null || value === undefined ? "-" : `${formatNumber(value * 100, 2)}%`;
}

function formatMs(seconds) {
  return seconds === null || seconds === undefined ? "-" : `${formatNumber(seconds * 1000)}ms`;
}

function renderEvents(items) {
  const body = document.getElementById("events");
  body.replaceChildren();
  if (items.length === 0) {
    const row = document.createElement("tr");
    const empty = cell("아직 기록이 없어요", "empty");
    empty.colSpan = 6;
    row.append(empty);
    body.append(row);
    return;
  }
  for (const event of items) {
    const row = document.createElement("tr");
    row.append(
      cell(formatTime(event.at)),
      cell(event.label),
      cell(event.detail),
      cell(event.ok ? "성공" : "실패", event.ok ? "ok" : "error-text"),
      cell(formatPercent(event.errorRate)),
      cell(formatMs(event.heartbeatP95Seconds)),
    );
    body.append(row);
  }
}

async function refreshEvents() {
  try {
    const res = await fetch("/admin/api/events", { credentials: "same-origin" });
    if (res.ok) renderEvents((await res.json()).items);
  } catch {
    // 상태 영역이 이미 연결 실패를 보여 준다
  }
}

function renderRandom(status) {
  randomRunning = status.running;
  const form = document.getElementById("random-form");
  form.querySelector("button[type=submit]").hidden = status.running;
  document.getElementById("random-stop").hidden = !status.running;
  setText(
    "random-status",
    status.running
      ? `실행 중: ${formatTime(status.endsAt)}까지, ${status.steps}번 실행 (${status.requestedBy})`
      : status.startedAt ? `마지막 실행: ${formatTime(status.startedAt)} 시작, ${status.steps}번 실행` : "",
  );
  updateActionButtons();
}

async function refreshRandom() {
  try {
    const res = await fetch("/admin/api/random", { credentials: "same-origin" });
    if (res.ok) renderRandom(await res.json());
  } catch {
    // 상태 영역이 이미 연결 실패를 보여 준다
  }
}

function renderChatTransport(transport, error = "") {
  chatTransport = transport;
  setText("chat-transport", transport ? CHAT_TRANSPORTS[transport] || transport : error || "-");
  updateActionButtons();
}

async function refreshChatTransport() {
  try {
    const res = await fetch("/admin/api/chat-transport", { credentials: "same-origin" });
    if (res.ok) {
      renderChatTransport((await res.json()).transport);
    } else if (res.status !== 401) {
      renderChatTransport(null, await errorMessage(res, "불러오지 못했어요"));
    }
  } catch {
    // 상태 영역이 이미 연결 실패를 보여 준다
  }
}

function updateActionButtons() {
  const restartButton = document.querySelector("#restart-form button");
  const rolling = RESTART_TARGETS.filter((name) => lastComponents[name]?.rollingOut);
  restartButton.disabled = !actionsEnabled || rolling.length > 0;
  restartButton.title = !actionsEnabled
    ? "ADMIN_ACTIONS_ENABLED가 꺼져 있어요"
    : rolling.length > 0 ? `배포가 끝나면 누를 수 있어요 (${rolling.join(", ")})` : "";

  const killButton = document.getElementById("kill-pod");
  const apiReady = lastComponents.api?.ready ?? 0;
  killButton.disabled = !actionsEnabled || apiReady < MIN_READY_TO_KILL;
  killButton.title = !actionsEnabled
    ? "ADMIN_ACTIONS_ENABLED가 꺼져 있어요"
    : apiReady < MIN_READY_TO_KILL ? `준비된 api 파드가 ${apiReady}개라 지울 수 없어요` : "";

  const randomButton = document.querySelector("#random-form button[type=submit]");
  randomButton.disabled = !actionsEnabled || randomRunning;
  randomButton.title = !actionsEnabled ? "ADMIN_ACTIONS_ENABLED가 꺼져 있어요" : "";

  for (const button of document.querySelectorAll(".chat-transport")) {
    button.disabled = !actionsEnabled || chatTransport === null || button.dataset.transport === chatTransport;
    button.title = !actionsEnabled ? "ADMIN_ACTIONS_ENABLED가 꺼져 있어요" : "";
  }
}

async function runAction(path, body, confirmText, describe, method = "POST") {
  if (!confirm(confirmText)) return;
  setText("action-message", "");
  setText("action-info", "");
  try {
    const res = await postJson(path, body, method);
    if (res.ok) {
      setText("action-info", describe(await res.json()));
    } else {
      setText("action-message", await errorMessage(res, "실행하지 못했어요"));
    }
  } catch {
    setText("action-message", "서버에 연결하지 못했어요");
  }
  refreshStatus();
  refreshEvents();
}

function formatDuration(startIso, endIso) {
  if (!startIso) return "-";
  const seconds = Math.max(0, Math.round(((endIso ? new Date(endIso) : new Date()) - new Date(startIso)) / 1000));
  return `${Math.floor(seconds / 60)}분 ${seconds % 60}초`;
}

function renderPipeline(data) {
  const body = document.getElementById("pipeline");
  const note = document.getElementById("pipeline-note");
  body.replaceChildren();
  note.hidden = data.available;
  if (!data.available) {
    note.textContent = data.reason;
    return;
  }
  if (data.runs.length === 0) {
    const row = document.createElement("tr");
    const td = cell("아직 실행 기록이 없어요", "empty");
    td.colSpan = 6;
    row.append(td);
    body.append(row);
  }
  for (const run of data.runs) {
    const row = document.createElement("tr");
    const stateClass = run.state === "running" ? "warn" : run.state === "failed" ? "error-text" : run.state === "succeeded" ? "ok" : "";
    const tasks = (run.tasks || []).map((task) => `${TASK_MARKS[task.state] ?? "·"} ${task.name}`).join("  ");
    row.append(
      cell(run.sha ?? "-", "mono"),
      cell(run.title || "-"),
      cell(formatTime(run.startedAt)),
      cell(formatDuration(run.startedAt, run.completedAt)),
      cell(PIPELINE_STATES[run.state] ?? run.state, stateClass),
      cell(tasks || "", "tasks"),
    );
    body.append(row);
  }
}

async function refreshPipeline() {
  try {
    const res = await fetch("/admin/api/pipeline", { credentials: "same-origin" });
    if (res.ok) {
      renderPipeline(await res.json());
    } else if (res.status !== 401) {
      renderPipeline({ available: false, reason: await errorMessage(res, "파이프라인 상태를 불러오지 못했어요") });
    }
  } catch {
    // 상태 영역이 이미 연결 실패를 보여 준다
  }
}

async function refreshStatus() {
  try {
    const res = await fetch("/admin/api/status", { credentials: "same-origin" });
    if (res.status === 401) {
      showLogin("로그인이 만료됐어요");
      return;
    }
    if (res.ok) renderStatus(await res.json());
  } catch {
    setText("updated-at", "서버에 연결하지 못했어요");
  }
}

function refreshAll() {
  refreshStatus();
  refreshLoadtests();
  refreshPipeline();
  refreshEvents();
  refreshRandom();
  refreshChatTransport();
}

function startRefresh() {
  stopRefresh();
  refreshAll();
  refreshTimer = setInterval(() => {
    if (!document.hidden) refreshAll();
  }, REFRESH_MS);
}

function stopRefresh() {
  if (refreshTimer !== null) clearInterval(refreshTimer);
  refreshTimer = null;
}

function showLogin(message = "") {
  stopRefresh();
  dashboardView.hidden = true;
  loginView.hidden = false;
  loginError.textContent = message;
  loginForm.username.focus();
}

function showDashboard(session) {
  setText("env", session.env);
  setText("username", session.username);
  actionsEnabled = session.actionsEnabled;
  document.getElementById("actions-off").hidden = session.actionsEnabled;
  updateActionButtons();
  loginView.hidden = true;
  dashboardView.hidden = false;
  startRefresh();
}

async function loadSession() {
  try {
    const res = await fetch("/admin/api/session", { credentials: "same-origin" });
    if (res.ok) {
      showDashboard(await res.json());
    } else {
      showLogin();
    }
  } catch {
    showLogin("서버에 연결하지 못했어요");
  }
}

loginForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  const button = loginForm.querySelector("button");
  button.disabled = true;
  loginError.textContent = "";
  try {
    const res = await postJson("/admin/api/login", {
      username: loginForm.username.value,
      password: loginForm.password.value,
    });
    if (res.ok) {
      loginForm.reset();
      await loadSession();
    } else {
      const data = await res.json().catch(() => ({}));
      loginError.textContent = data.error || "로그인하지 못했어요";
    }
  } catch {
    loginError.textContent = "서버에 연결하지 못했어요";
  } finally {
    button.disabled = false;
  }
});

document.getElementById("logout").addEventListener("click", async () => {
  await postJson("/admin/api/logout", {}).catch(() => {});
  showLogin();
});

document.addEventListener("visibilitychange", () => {
  if (!document.hidden && refreshTimer !== null) refreshAll();
});

for (const form of document.querySelectorAll(".load-form")) {
  form.addEventListener("submit", (event) => {
    event.preventDefault();
    startLoadtest(form);
  });
}

document.getElementById("restart-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const targets = [...event.target.querySelectorAll("input[name=target]:checked")].map((input) => input.value);
  if (targets.length === 0) {
    setText("action-message", "배포할 서비스를 하나 이상 골라 주세요");
    return;
  }
  runAction(
    "/admin/api/actions/restart",
    { targets },
    `${targets.join(", ")}을(를) 롤링 재시작할까요?`,
    (result) => `배포 시작: ${result.targets.join(", ")} 롤링 재시작 (${formatTime(result.restartedAt)})`,
  );
});

document.getElementById("kill-pod").addEventListener("click", () => {
  runAction(
    "/admin/api/actions/kill-pod",
    {},
    "준비된 api 파드 중 1개를 지울까요?",
    (result) => `방 죽이기: ${result.pod} 삭제, 남은 준비 파드 ${result.remainingReady}개`,
  );
});

document.getElementById("random-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const form = event.target;
  const actions = [...form.querySelectorAll("input[name=randomAction]:checked")].map((input) => input.value);
  if (actions.length === 0) {
    setText("action-message", "무작위로 누를 버튼을 하나 이상 골라 주세요");
    return;
  }
  const body = {
    durationSeconds: Number(form.durationSeconds.value),
    minIntervalSeconds: Number(form.minIntervalSeconds.value),
    maxIntervalSeconds: Number(form.maxIntervalSeconds.value),
    actions,
  };
  runAction(
    "/admin/api/random",
    body,
    `${body.durationSeconds}초 동안 ${body.minIntervalSeconds}~${body.maxIntervalSeconds}초 간격으로 무작위 실행할까요?`,
    (result) => `무작위 시작: ${formatTime(result.endsAt)}까지`,
  ).then(refreshRandom);
});

document.getElementById("random-stop").addEventListener("click", async () => {
  if (!confirm("무작위 실행을 멈출까요?")) return;
  try {
    const res = await postJson("/admin/api/random", {}, "DELETE");
    if (!res.ok) setText("action-message", await errorMessage(res, "멈추지 못했어요"));
  } catch {
    setText("action-message", "서버에 연결하지 못했어요");
  }
  refreshRandom();
  refreshEvents();
});

for (const button of document.querySelectorAll(".chat-transport")) {
  button.addEventListener("click", () => {
    const transport = button.dataset.transport;
    runAction(
      "/admin/api/chat-transport",
      { transport },
      `채팅 전송 방식을 ${CHAT_TRANSPORTS[transport]}(으)로 바꿀까요?`,
      (result) => `채팅 전송 방식: ${CHAT_TRANSPORTS[result.transport]}`,
      "PUT",
    ).then(refreshChatTransport);
  });
}

loadSession();
