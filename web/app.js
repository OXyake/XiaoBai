"use strict";

const TOKEN_KEY = "xiaobai-token";

function token() {
  const fromUrl = new URLSearchParams(location.search).get("token");
  if (fromUrl) {
    localStorage.setItem(TOKEN_KEY, fromUrl);
    history.replaceState(null, "", location.pathname);
    return fromUrl;
  }
  return localStorage.getItem(TOKEN_KEY) || "";
}

async function api(path, options = {}) {
  const headers = Object.assign({ "X-Token": token() }, options.headers || {});
  if (options.body) headers["Content-Type"] = "application/json";
  const response = await fetch(path, Object.assign({}, options, { headers }));
  let data;
  try {
    data = await response.json();
  } catch {
    throw new Error("服务返回了无法解析的内容");
  }
  if (!response.ok || data.ok === false) {
    throw new Error(data.message || "操作失败（" + response.status + "）");
  }
  return data;
}

function toast(message) {
  const box = document.getElementById("toast");
  box.textContent = message;
  box.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { box.hidden = true; }, 3200);
}

function addMessage(role, text) {
  const messages = document.getElementById("messages");
  const node = document.createElement("div");
  node.className = "msg " + role;
  node.textContent = text;
  messages.appendChild(node);
  messages.scrollTop = messages.scrollHeight;
  return node;
}

function formatTime(seconds) {
  if (!seconds) return "";
  const m = Math.floor(seconds / 60);
  const s = String(seconds % 60).padStart(2, "0");
  return m + ":" + s;
}

function renderResults(kind, items) {
  const list = document.getElementById(kind + "Results");
  list.textContent = "";
  if (!items.length) {
    const empty = document.createElement("li");
    empty.className = "empty";
    empty.textContent = "没有找到结果，换个关键词试试。";
    list.appendChild(empty);
    return;
  }
  for (const item of items) {
    const li = document.createElement("li");
    const meta = document.createElement("div");
    meta.className = "meta";
    const title = document.createElement("strong");
    title.textContent = item.title || "未命名";
    const sub = document.createElement("span");
    sub.textContent = [item.artist, formatTime(item.duration)].filter(Boolean).join(" · ");
    meta.append(title, sub);
    const play = document.createElement("button");
    play.textContent = "▶ 播放";
    play.addEventListener("click", async () => {
      play.disabled = true;
      try {
        await api("/api/play", { method: "POST", body: JSON.stringify({ url: item.url, title: item.title }) });
        toast("已发送播放：" + (item.title || ""));
        refreshStatus();
      } catch (error) {
        toast(error.message);
      } finally {
        play.disabled = false;
      }
    });
    li.append(meta, play);
    list.appendChild(li);
  }
}

async function refreshStatus() {
  try {
    const data = await api("/api/status");
    const device = document.getElementById("deviceLine");
    if (data.connected) {
      const playerState = data.player.state === "unknown" ? "" : " · 播放器 " + data.player.state;
      device.textContent = "设备 " + data.serial + playerState;
      device.className = "sub ok";
    } else {
      device.textContent = "设备未连接（检查 USB 与调试授权）";
      device.className = "sub bad";
    }
    document.getElementById("setupDevice").textContent = data.connected
      ? "已连接：" + data.serial + "，播放器状态：" + data.player.state
      : "未连接。插好 USB 后在机器人上允许调试。";
    document.getElementById("setupLlm").textContent = data.llm.mock
      ? "演示模式（未调用真实模型）"
      : data.llm.configured
        ? "已配置：" + data.llm.model + " @ " + data.llm.base_url
        : "未配置：需要在 config.json 填 api_key";
    document.getElementById("setupTts").textContent = data.tts.ready
      ? "就绪：" + data.tts.voice
      : "缺少 edge-tts，检查 config.json 的 tts.edge_tts_bin";
  } catch (error) {
    document.getElementById("deviceLine").textContent = error.message;
    document.getElementById("deviceLine").className = "sub bad";
  }
}

function bindTabs() {
  for (const tab of document.querySelectorAll(".tab")) {
    tab.addEventListener("click", () => {
      for (const other of document.querySelectorAll(".tab")) other.classList.toggle("active", other === tab);
      for (const panel of document.querySelectorAll(".panel")) {
        panel.classList.toggle("active", panel.id === "tab-" + tab.dataset.tab);
      }
    });
  }
}

function bindChat() {
  document.getElementById("chatForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    const input = document.getElementById("chatInput");
    const text = input.value.trim();
    if (!text) return;
    addMessage("user", text);
    input.value = "";
    const pending = addMessage("bot pending", "正在思考…");
    try {
      const data = await api("/api/chat", { method: "POST", body: JSON.stringify({ text }) });
      pending.textContent = data.reply;
      pending.className = "msg bot";
    } catch (error) {
      pending.textContent = error.message;
      pending.className = "msg bot error";
    }
  });
}

function bindControls() {
  const call = (action) => api("/api/control", { method: "POST", body: JSON.stringify({ action }) })
    .then(refreshStatus)
    .catch((error) => toast(error.message));
  document.getElementById("btnStop").addEventListener("click", () => call("stop"));
  document.getElementById("btnPause").addEventListener("click", () => call("pause"));
  document.getElementById("btnVolUp").addEventListener("click", () => call("vol_up"));
  document.getElementById("btnVolDown").addEventListener("click", () => call("vol_down"));
  for (const form of document.querySelectorAll(".searchbar")) {
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      const kind = form.dataset.kind;
      const query = form.querySelector("input").value.trim();
      if (!query) return;
      try {
        const data = await fetch("/api/search?kind=" + kind + "&q=" + encodeURIComponent(query),
          { headers: { "X-Token": token() } }).then((r) => r.json());
        if (data.ok === false) throw new Error(data.message);
        renderResults(kind, data.items || []);
      } catch (error) {
        toast(error.message);
      }
    });
  }
}

bindTabs();
bindChat();
bindControls();
refreshStatus();
setInterval(refreshStatus, 15000);
