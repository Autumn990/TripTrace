/* 小游前端主逻辑：统一 6 大导航视图 + AI 智能规划双栏工作台 + 全套真实后端接口联动。 */
"use strict";

const $ = (sel) => document.querySelector(sel);
const $$ = (sel) => Array.from(document.querySelectorAll(sel));

/* ================= 默认出行偏好与主题 ================= */

const DEFAULT_PREF_KEY = "travelDefaultPrefs";

function loadDefaultPrefs() {
  try {
    const saved = JSON.parse(localStorage.getItem(DEFAULT_PREF_KEY) || "null");
    if (saved) {
      return {
        destination: "",
        days: Number(saved.days) || 3,
        travelers: saved.travelers || "2人同行",
        budget: Number(saved.budget) || 2500,
        startDate: "",
        pace: saved.pace || "轻松慢游",
        interests: [],
      };
    }
  } catch { /* 忽略损坏数据 */ }
  return { destination: "", days: 3, travelers: "2人同行", budget: 2500, startDate: "", pace: "轻松慢游", interests: [] };
}

function updateDefaultPrefDesc() {
  const el = $("#settingsDefaultPrefDesc");
  if (!el) return;
  const p = loadDefaultPrefs();
  el.textContent = `当前默认：${p.days}天 · ${p.travelers} · 预算 ¥${p.budget}/人 · ${p.pace}`;
}

function applyTheme(theme) {
  const mode = theme === "dark" ? "dark" : "light";
  document.documentElement.dataset.theme = mode;
  localStorage.setItem("travelTheme", mode);
  const iconUse = $("#themeIcon use");
  if (iconUse) iconUse.setAttribute("href", mode === "dark" ? "#i-sun" : "#i-moon");
}

function initTheme() {
  applyTheme(localStorage.getItem("travelTheme") || "light");
  const toggle = () => applyTheme(document.documentElement.dataset.theme === "dark" ? "light" : "dark");
  $("#btnTheme")?.addEventListener("click", toggle);
}

function updateCacheSizeLabel() {
  const el = $("#cacheSizeText");
  if (!el) return;
  let bytes = 0;
  ["travelCurrentTrip", "travelFavorites", "travelTheme", DEFAULT_PREF_KEY, "travelWsDraftId"].forEach((k) => {
    const v = localStorage.getItem(k);
    if (v) bytes += v.length * 2;
  });
  el.textContent = bytes >= 1024 ? (bytes / 1024).toFixed(1) + " KB" : bytes + " B";
}

/* ================= 服务状态检测 (GET /api/status) ================= */

async function loadServiceStatus(showToastMsg = false) {
  const desc = $("#settingsServiceDesc");
  try {
    const s = await App.api.info.status();
    App.state.serviceStatus = s;
    const aiReady = s.aiReady !== undefined
      ? !!s.aiReady
      : (!!s.cloudConfigured || s.activeModel === "ollama");
    const mapReady = !!s.amapConfigured;
    if (desc) desc.textContent = `智能规划：${aiReady ? "已就绪" : "待配置"} · 地图与天气：${mapReady ? "已就绪" : "待配置"}`;
    if (showToastMsg) App.toast("服务状态已更新", "success");
  } catch (e) {
    if (desc) desc.textContent = "暂未连接到后端服务，请确认服务已启动";
    if (showToastMsg) App.toast("检测失败：" + e.message, "error");
  }
}


function compressImageToDataUrl(file, maxSide = 1280, quality = 0.8) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error("read failed"));
    reader.onload = () => {
      const img = new Image();
      img.onerror = () => reject(new Error("decode failed"));
      img.onload = () => {
        const ratio = Math.min(1, maxSide / Math.max(img.width || 1, img.height || 1));
        const w = Math.max(1, Math.round(img.width * ratio));
        const h = Math.max(1, Math.round(img.height * ratio));
        const canvas = document.createElement("canvas");
        canvas.width = w;
        canvas.height = h;
        const ctx = canvas.getContext("2d");
        if (!ctx) { reject(new Error("canvas unavailable")); return; }
        const bg = getComputedStyle(document.documentElement).getPropertyValue("--color-card").trim();
        if (bg) { ctx.fillStyle = bg; ctx.fillRect(0, 0, w, h); }
        ctx.drawImage(img, 0, 0, w, h);
        let q = quality;
        let out = canvas.toDataURL("image/jpeg", q);
        while (out.length > 520000 && q > 0.4) {
          q -= 0.12;
          out = canvas.toDataURL("image/jpeg", q);
        }
        resolve(out);
      };
      img.src = String(reader.result || "");
    };
    reader.readAsDataURL(file);
  });
}


async function uploadMediaImage(file) {
  if (!file) throw new Error("请选择图片文件");
  if (App.state?.token && App.api?.media?.upload) {
    try {
      const res = await App.api.media.upload(file);
      if (res && res.url) return res.url;
    } catch (e) {
      console.warn("media upload fallback to compressed dataUrl:", e.message);
    }
  }
  return compressImageToDataUrl(file);
}

/** 通用防抖函数，用于搜索输入框等高频输入场景。 */
App.debounce = function debounce(fn, wait = 250) {
  let timer = null;
  return function debounced(...args) {
    clearTimeout(timer);
    timer = setTimeout(() => fn.apply(this, args), wait);
  };
};

/** 通用按钮防连点锁。 */
App.withButtonLock = async function withButtonLock(btn, asyncFn) {
  if (!btn) return asyncFn();
  if (btn.disabled) return undefined;
  btn.disabled = true;
  try {
    return await asyncFn();
  } finally {
    btn.disabled = false;
  }
};

/** 全局未捕获异步异常兜底，避免静默失败。 */
window.addEventListener("unhandledrejection", (event) => {
  const reason = event?.reason;
  if (!reason || reason?.name === "AbortError") return;
  console.error("[TripTrace unhandledrejection]", reason);
  if (typeof App.toast === "function") {
    const msg = reason?.message || "操作出现异常，请稍后重试";
    App.toast(msg, "error");
  }
});
