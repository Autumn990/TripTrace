/* 小游 API 层：鉴权头、统一错误处理、SSE 消费及按业务模块划分的后端接口封装。
 * 所有接口路径、请求体与返回字段严格对齐后端 Controller / DTO / VO。 */
"use strict";

window.App = window.App || {};

App.state = {
  conversationId: "ws-" + Math.random().toString(36).slice(2, 12),
  tripId: null,
  tripPlan: null,
  tripDetail: null,
  tripEditMode: false,
  tripDraftPlan: null,
  workspace: {
    draftId: null,
    sourceTripId: null,
    sourceTripVersion: null,
    plan: null,
    diff: null,
    routeStats: null,
    statusText: "",
    activeDay: 0,
    preferences: {
      destination: "",
      days: 3,
      travelers: "2人同行",
      budget: 2500,
      startDate: "",
      pace: "轻松慢游",
      interests: [],
    },
  },
  busy: false,
  weatherCity: null,
  lastTripBody: null,
  serviceStatus: null,
  token: localStorage.getItem("travelToken") || sessionStorage.getItem("travelToken") || null,
  username: null,
  role: "",
  banned: false,
  bannedUntil: "",
  nickname: "",
  displayName: "",
  avatarUrl: "",
  signature: "",
  bio: "",
  postCount: 0,
  tripCount: 0,
  favoriteCount: 0,
  securityConfigured: false,
  securityQuestion: "",
};

/** 转义，所有插值进 innerHTML 前必须调用。 */
App.esc = function esc(s) {
  return String(s ?? "").replace(/[&<>"']/g, (c) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
  }[c]));
};

/** 校验用户可控 URL 协议（阻断 javascript: / data:text/html / data:image/svg+xml）。 */
App.safeUrl = function safeUrl(url, fallback = "") {
  const s = String(url ?? "").trim();
  if (!s) return fallback;
  if (/^https?:\/\/[^\s<>"']+$/i.test(s)) return s;
  if (/^(img\/|\/api\/|\/share\/)[a-zA-Z0-9._\-\/%?=&]+$/.test(s) && !s.includes("..")) return s;
  if (/^data:image\/(png|jpeg|jpg|webp|gif);base64,[A-Za-z0-9+/=]+$/i.test(s)) return s;
  return fallback;
};

/** 构造带 JWT 的请求头（登录态时附加 Authorization）。 */
App.authHeaders = function authHeaders(extra = {}) {
  const h = { ...extra };
  if (App.state.token) h["Authorization"] = "Bearer " + App.state.token;
  return h;
};

async function parseErr(resp, fallback) {
  const data = await resp.json().catch(() => ({}));
  if (data.code === "SECURITY_QUESTION_REQUIRED" && typeof App.onSecurityRequired === "function") {
    App.onSecurityRequired();
  }
  if (resp.status === 401 && App.state.token && typeof App.onUnauthorized === "function") {
    App.onUnauthorized();
  }
  const detail = Array.isArray(data.details) && data.details.length
    ? (data.details[0].message || data.details[0])
    : null;
  const err = new Error(detail || data.message || data.error || fallback || `请求失败（${resp.status}）`);
  err.status = resp.status;
  err.code = data.code || "";
  return err;
}

App.getJSON = async function getJSON(url) {
  const resp = await fetch(url, { headers: App.authHeaders() });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

App.postJSON = async function postJSON(url, body) {
  const resp = await fetch(url, {
    method: "POST",
    headers: App.authHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify(body ?? {}),
  });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

App.putJSON = async function putJSON(url, body) {
  const resp = await fetch(url, {
    method: "PUT",
    headers: App.authHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify(body ?? {}),
  });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

App.patchJSON = async function patchJSON(url, body) {
  const resp = await fetch(url, {
    method: "PATCH",
    headers: App.authHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify(body ?? {}),
  });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

App.delJSON = async function delJSON(url) {
  const resp = await fetch(url, { method: "DELETE", headers: App.authHeaders() });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

App.uploadFile = async function uploadFile(url, formData) {
  const resp = await fetch(url, {
    method: "POST",
    headers: App.authHeaders(),
    body: formData,
  });
  if (!resp.ok) throw await parseErr(resp);
  return resp.json();
};

/** 消费 SSE 流（POST + ReadableStream），逐事件回调 onEvent(event, data)。 */
App.consumeSSE = async function consumeSSE(url, body, onEvent, signal) {
  const resp = await fetch(url, {
    method: "POST",
    headers: App.authHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify(body),
    signal,
  });
  if (!resp.ok) throw await parseErr(resp);
  if (!resp.body) throw new Error("当前浏览器不支持流式响应读取");
  const reader = resp.body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  let eventName = "message";
  try {
    const flushLine = (rawLine) => {
      const line = rawLine.replace(/\r$/, "");
      if (!line) {
        eventName = "message";
      } else if (line.startsWith("event:")) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith("data:")) {
        const raw = line.slice(5).trim();
        let data;
        try { data = JSON.parse(raw); } catch { data = raw; }
        onEvent(eventName, data);
      }
    };
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let idx;
      while ((idx = buffer.indexOf("\n")) >= 0) {
        const line = buffer.slice(0, idx);
        buffer = buffer.slice(idx + 1);
        flushLine(line);
      }
    }
    buffer += decoder.decode();
    if (buffer.trim()) {
      buffer.split("\n").forEach(flushLine);
    }
  } finally {
    try { reader.releaseLock(); } catch { /* 忽略 */ }
  }
};

/* ================= 分模块后端接口封装 ================= */

/** 统一构造只读分享链接（使用 hash 路由确保静态托管环境无 404）。 */
App.buildShareUrl = function buildShareUrl(token) {
  return `${location.origin}${location.pathname}#/share/${encodeURIComponent(token || "")}`;
};

App.api = {
  auth: {
    captcha: () => App.getJSON("/api/auth/captcha"),
    login: (body) => App.postJSON("/api/auth/login", body),
    register: (body) => App.postJSON("/api/auth/register", body),
    logout: () => App.postJSON("/api/auth/logout", {}),
    me: () => App.getJSON("/api/auth/me"),
    securityQuestion: (username) => App.getJSON("/api/auth/security-question?username=" + encodeURIComponent(username)),
    saveSecurityQuestion: (body) => App.postJSON("/api/auth/security-question", body),
    resetPassword: (body) => App.postJSON("/api/auth/reset-password", body),
    changePassword: (body) => App.postJSON("/api/auth/change-password", body),
    deleteAccount: (body) => App.postJSON("/api/auth/delete-account", body),
  },
  media: {
    upload: (file) => {
      const fd = new FormData();
      fd.append("file", file);
      return App.uploadFile("/api/media/upload", fd);
    },
  },
  share: {
    get: (token) => App.getJSON("/api/share/" + encodeURIComponent(token)),
  },
  trips: {
    generate: (body) => App.postJSON("/api/trips/generate", body),
    list: (page = 1, size = 12) => App.getJSON(`/api/trips?page=${page}&size=${size}`),
    detail: (id) => App.getJSON("/api/trips/" + encodeURIComponent(id)),
    createManual: (body) => App.postJSON("/api/trips", body),
    claim: (guestId) => App.postJSON("/api/trips/claim/" + encodeURIComponent(guestId), {}),
    update: (id, body) => App.putJSON("/api/trips/" + encodeURIComponent(id), body),
    rename: (id, title) => App.patchJSON("/api/trips/" + encodeURIComponent(id), { title }),
    remove: (id) => App.delJSON("/api/trips/" + encodeURIComponent(id)),
    issueShare: (id) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/share`, {}),
    revokeShare: (id) => App.delJSON(`/api/trips/${encodeURIComponent(id)}/share`),
    appendItem: (id, body) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/items`, body),
    optimizeRoute: (id, dayIndex = null) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/optimize-route`, dayIndex ? { dayIndex } : {}),
    checklist: {
      list: (tripId) => App.getJSON(`/api/trips/${encodeURIComponent(tripId)}/checklist`),
      add: (tripId, body) => App.postJSON(`/api/trips/${encodeURIComponent(tripId)}/checklist`, body),
      update: (tripId, itemId, body) => App.patchJSON(`/api/trips/${encodeURIComponent(tripId)}/checklist/${encodeURIComponent(itemId)}`, body),
      remove: (tripId, itemId) => App.delJSON(`/api/trips/${encodeURIComponent(tripId)}/checklist/${encodeURIComponent(itemId)}`),
    },
    collab: {
      members: (tripId) => App.getJSON(`/api/trips/${encodeURIComponent(tripId)}/members`),
      invite: (tripId) => App.postJSON(`/api/trips/${encodeURIComponent(tripId)}/invite`, {}),
      revokeInvite: (tripId) => App.delJSON(`/api/trips/${encodeURIComponent(tripId)}/invite`),
      join: (token) => App.postJSON(`/api/trips/join/${encodeURIComponent(token)}`, {}),
      removeMember: (tripId, userId) => App.delJSON(`/api/trips/${encodeURIComponent(tripId)}/members/${encodeURIComponent(userId)}`),
    },
    expenses: {
      list: (tripId) => App.getJSON(`/api/trips/${encodeURIComponent(tripId)}/expenses`),
      add: (tripId, body) => App.postJSON(`/api/trips/${encodeURIComponent(tripId)}/expenses`, body),
      update: (tripId, expId, body) => App.putJSON(`/api/trips/${encodeURIComponent(tripId)}/expenses/${encodeURIComponent(expId)}`, body),
      remove: (tripId, expId) => App.delJSON(`/api/trips/${encodeURIComponent(tripId)}/expenses/${encodeURIComponent(expId)}`),
    },
    pdfUrl: (id) => `/api/trips/${encodeURIComponent(id)}/export/pdf`,
    icsUrl: (id, startDate) => `/api/trips/${encodeURIComponent(id)}/export/ics` + (startDate ? `?startDate=${encodeURIComponent(startDate)}` : ""),
  },
  revise: {
    run: (id, body) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/revise`, body),
    apply: (id, version) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/revisions/${encodeURIComponent(version)}/apply`, {}),
    rollback: (id, version) => App.postJSON(`/api/trips/${encodeURIComponent(id)}/revisions/${encodeURIComponent(version)}/rollback`, {}),
    versions: (id) => App.getJSON(`/api/trips/${encodeURIComponent(id)}/revisions`),
  },
  chat: {
    stream: (body, onEvent, signal) => App.consumeSSE("/api/chat/stream", body, onEvent, signal),
    conversations: (page = 1, size = 30) => App.getJSON(`/api/chat/conversations?page=${page}&size=${size}`),
    messages: (id) => App.getJSON(`/api/chat/conversations/${encodeURIComponent(id)}/messages`),
    deleteConversation: (id) => App.delJSON(`/api/chat/conversations/${encodeURIComponent(id)}`),
    clearHistory: (id) => App.delJSON(`/api/chat/history/${encodeURIComponent(id)}`),
  },
  workspace: {
    planStream: (body, onEvent, signal) => App.consumeSSE("/api/workspace/plan/stream", body, onEvent, signal),
    getDraft: (draftId) => App.getJSON("/api/workspace/draft/" + encodeURIComponent(draftId)),
    getDraftByConversation: (conversationId) => App.getJSON("/api/workspace/draft-by-conversation/" + encodeURIComponent(conversationId)),
    fromTrip: (tripId) => App.postJSON("/api/workspace/from-trip/" + encodeURIComponent(tripId), {}),
    fromTemplate: (templateId) => App.postJSON("/api/workspace/from-template/" + encodeURIComponent(templateId), {}),
    fromPost: (postId) => App.postJSON("/api/workspace/from-post/" + encodeURIComponent(postId), {}),
    saveDraft: (draftId, body = {}) => App.postJSON(`/api/workspace/draft/${encodeURIComponent(draftId)}/save`, body),
  },
  destinations: {
    hot: () => App.getJSON("/api/destinations/hot"),
    detail: (cityCode) => App.getJSON("/api/destinations/" + encodeURIComponent(cityCode)),
  },
  agent: {
    stream: (body, onEvent, signal) => App.consumeSSE("/api/agent/stream", body, onEvent, signal),
    toTrip: (body) => App.postJSON("/api/agent/to-trip", body),
  },
  favorites: {
    list: () => App.getJSON("/api/favorites"),
    add: (body) => App.postJSON("/api/favorites", body),
    update: (id, body) => App.patchJSON("/api/favorites/" + encodeURIComponent(id), body),
    remove: (id) => App.delJSON("/api/favorites/" + encodeURIComponent(id)),
  },
  knowledge: {
    overview: () => App.getJSON("/api/knowledge/overview"),
    upload: (file) => {
      const fd = new FormData();
      fd.append("file", file);
      return App.uploadFile("/api/knowledge/upload", fd);
    },
    remove: (source) => App.delJSON("/api/knowledge/documents?source=" + encodeURIComponent(source)),
  },
  posts: {
    listPaged: (q = "", dest = "", page = 1, size = 12) => {
      const p = new URLSearchParams({ page: String(page), size: String(size) });
      if (q) p.set("q", q);
      if (dest) p.set("dest", dest);
      return App.getJSON("/api/posts/paged?" + p.toString());
    },
    minePaged: (filter = "all", page = 1, size = 12) =>
      App.getJSON(`/api/posts/mine/paged?filter=${encodeURIComponent(filter)}&page=${page}&size=${size}`),
    byUser: (username) => App.getJSON("/api/posts/user/" + encodeURIComponent(username)),
    detail: (id) => App.getJSON("/api/posts/" + encodeURIComponent(id)),
    create: (body) => App.postJSON("/api/posts", body),
    update: (id, body) => App.putJSON("/api/posts/" + encodeURIComponent(id), body),
    remove: (id) => App.delJSON("/api/posts/" + encodeURIComponent(id)),
    toggleLike: (id) => App.postJSON(`/api/posts/${encodeURIComponent(id)}/like`, {}),
    toggleFavorite: (id) => App.postJSON(`/api/posts/${encodeURIComponent(id)}/favorite`, {}),
    comments: (id) => App.getJSON(`/api/posts/${encodeURIComponent(id)}/comments`),
    addComment: (id, body) => App.postJSON(`/api/posts/${encodeURIComponent(id)}/comments`, body),
    deleteComment: (commentId) => App.delJSON(`/api/posts/comments/${encodeURIComponent(commentId)}`),
    toggleCommentLike: (commentId) => App.postJSON(`/api/posts/comments/${encodeURIComponent(commentId)}/like`, {}),
    report: (id, body) => App.postJSON(`/api/posts/${encodeURIComponent(id)}/report`, body),
    reportComment: (commentId, body) => App.postJSON(`/api/posts/comments/${encodeURIComponent(commentId)}/report`, body),
    cloneTrip: (id) => App.postJSON(`/api/posts/${encodeURIComponent(id)}/clone-trip`, {}),
  },
  profile: {
    me: () => App.getJSON("/api/profile/me"),
    update: (body) => App.putJSON("/api/profile", body),
    uploadAvatar: (file) => {
      const fd = new FormData();
      fd.append("file", file);
      return App.uploadFile("/api/profile/avatar", fd);
    },
    publicProfile: (username) => App.getJSON("/api/profile/user/" + encodeURIComponent(username)),
  },
  info: {
    status: () => App.getJSON("/api/status"),
    weather: (city) => App.getJSON("/api/weather?city=" + encodeURIComponent(city)),
    geo: (address) => App.getJSON("/api/geo?address=" + encodeURIComponent(address)),
  },
};

/** 轻量消息提示。 */
App.toast = function toast(text, kind = "default") {
  const wrap = document.getElementById("toastWrap");
  if (!wrap) return;
  const openDialogs = document.querySelectorAll("dialog[open]");
  const host = openDialogs.length ? openDialogs[openDialogs.length - 1] : document.body;
  if (wrap.parentElement !== host) host.appendChild(wrap);
  const el = document.createElement("div");
  el.className = "toast" + (kind !== "default" ? " " + kind : "");
  el.textContent = text;
  wrap.appendChild(el);
  setTimeout(() => {
    el.style.opacity = "0";
    el.style.transition = "opacity 100ms";
    setTimeout(() => el.remove(), 120);
  }, 2200);
};

/** 设置 hint 元素文案与状态色。 */
App.setHint = function setHint(el, text, kind) {
  if (!el) return;
  el.textContent = text;
  if (kind) el.dataset.state = kind;
  else delete el.dataset.state;
};
