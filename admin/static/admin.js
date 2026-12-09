"use strict";

const loginView = document.getElementById("login-view");
const dashboardView = document.getElementById("dashboard-view");
const loginForm = document.getElementById("login-form");
const loginError = document.getElementById("login-error");

async function postJson(path, body) {
  return fetch(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    credentials: "same-origin",
    body: JSON.stringify(body),
  });
}

function showLogin(message = "") {
  dashboardView.hidden = true;
  loginView.hidden = false;
  loginError.textContent = message;
  loginForm.username.focus();
}

function showDashboard(session) {
  document.getElementById("env").textContent = session.env;
  document.getElementById("username").textContent = session.username;
  document.getElementById("actions-off").hidden = session.actionsEnabled;
  loginView.hidden = true;
  dashboardView.hidden = false;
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

loadSession();
