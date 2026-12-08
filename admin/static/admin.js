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

async function postJson(path, body) {
  return fetch(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    credentials: "same-origin",
    body: JSON.stringify(body),
  });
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

  const errors = document.getElementById("status-errors");
  errors.replaceChildren(...status.errors.map((message) => {
    const li = document.createElement("li");
    li.textContent = message;
    return li;
  }));
  errors.hidden = status.errors.length === 0;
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

function startRefresh() {
  stopRefresh();
  refreshStatus();
  refreshTimer = setInterval(() => {
    if (!document.hidden) refreshStatus();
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
  document.getElementById("actions-off").hidden = session.actionsEnabled;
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
  if (!document.hidden && refreshTimer !== null) refreshStatus();
});

loadSession();
