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
    const aiReady = !!s.cloudConfigured || s.activeModel === "ollama";
    const mapReady = !!s.amapConfigured;
    if (desc) desc.textContent = `智能规划：${aiReady ? "已就绪" : "待配置"} · 地图与天气：${mapReady ? "已就绪" : "待配置"}`;
    if (showToastMsg) App.toast("服务状态已更新", "success");
  } catch (e) {
    if (desc) desc.textContent = "暂未连接到后端服务，请确认服务已启动";
    if (showToastMsg) App.toast("检测失败：" + e.message, "error");
  }
}

/* ================= 登录态与鉴权 ================= */

let pendingWorkspaceSave = false;
let pendingLoginPrompt = null;
let pendingPostLoginRoute = null;

function requireLogin(actionLabel = "使用该功能") {
  if (App.state.token) {
    if (App.state.banned) {
      App.toast("您账号已被封禁，当前仅支持只读查看", "error");
      return false;
    }
    return true;
  }
  App.toast(`请先登录后再${actionLabel}`);
  openAuthDialog("login");
  return false;
}

function applyProfileData(data) {
  if (!data) return;
  if (data.username !== undefined) App.state.username = data.username || null;
  if (data.banned !== undefined) App.state.banned = !!data.banned;
  if (data.bannedUntil !== undefined) App.state.bannedUntil = data.bannedUntil || "";
  if (data.nickname !== undefined) App.state.nickname = data.nickname || "";
  if (data.displayName !== undefined) App.state.displayName = data.displayName || data.nickname || data.username || "";
  if (data.avatarUrl !== undefined) App.state.avatarUrl = data.avatarUrl || "";
  if (data.signature !== undefined) App.state.signature = data.signature || "";
  if (data.bio !== undefined) App.state.bio = data.bio || "";
  if (data.postCount !== undefined) App.state.postCount = Number(data.postCount) || 0;
  if (data.tripCount !== undefined) App.state.tripCount = Number(data.tripCount) || 0;
  if (data.favoriteCount !== undefined) App.state.favoriteCount = Number(data.favoriteCount) || 0;
  if (data.securityConfigured !== undefined) App.state.securityConfigured = !!data.securityConfigured;
  if (data.securityQuestion !== undefined) App.state.securityQuestion = data.securityQuestion || "";
}

function clearAuthState() {
  if (typeof pauseWorkspaceGeneration === "function") pauseWorkspaceGeneration(true);
  App.state.token = null;
  App.state.tripId = null;
  App.state.tripPlan = null;
  App.state.tripDetail = null;
  App.state.tripEditMode = false;
  App.state.tripDraftPlan = null;
  App.state.workspace.draftId = null;
  App.state.workspace.sourceTripId = null;
  App.state.workspace.plan = null;
  App.state.workspace.diff = null;
  App.state.workspace.routeStats = null;
  App.state.pendingWorkspacePrompt = null;
  pendingWorkspaceSave = false;
  pendingLoginPrompt = null;
  pendingPostLoginRoute = null;
  applyProfileData({
    username: null, nickname: "", displayName: "", avatarUrl: "",
    signature: "", bio: "", postCount: 0, tripCount: 0, favoriteCount: 0,
    securityConfigured: false, securityQuestion: "",
  });
  localStorage.removeItem("travelToken");
  sessionStorage.removeItem("travelToken");
  localStorage.removeItem("travelCurrentTrip");
  localStorage.removeItem("travelWsDraftId");
  App.fav._cache = null;
}

App.onUnauthorized = function onUnauthorized() {
  clearAuthState();
  updateUserChip(null);
  renderSettingsAuth();
  App.toast("登录已过期，请重新登录", "error");
  openAuthDialog("login");
};

async function initAuth() {
  updateUserChip(null);
  if (!App.state.token) { renderSettingsAuth(); return; }
  try {
    const me = await App.api.auth.me();
    if (me.authenticated) {
      applyProfileData(me);
      updateUserChip(me.username);
      if (App.state.securityConfigured) {
        await App.fav.sync();
        if (App.ui.currentRoute() === "settings") { loadMyProfile(); loadMyPosts(); }
        if (App.ui.currentRoute() === "home") loadHomeTrips();
        if (App.ui.currentRoute() === "trips") loadTrips();
        if (App.ui.currentRoute() === "admin") App.onRouteEnter("admin", App.ui.parseLocation());
      } else {
        openSecurityDialog(true);
      }
    } else {
      clearAuthState();
    }
  } catch { /* 网络异常时保持当前状态 */ }
  renderSettingsAuth();
  if (App.ui.currentRoute() === "favorites" && App.state.securityConfigured) renderFavs();
  if (App.ui.currentRoute() === "community") loadCommunity();
  if (App.ui.currentRoute() === "post-detail") {
    const { param } = App.ui.parseLocation();
    if (param) loadPostDetailPage(param);
  }
  if (App.ui.currentRoute() === "destinations") {
    const { param } = App.ui.parseLocation();
    if (param) loadDestinationDetail(param);
  }
  if (App.ui.currentRoute() === "workspace") {
    const loc = App.ui.parseLocation();
    if (loc.query.get("templateId") || loc.query.get("city")) App.onRouteEnter("workspace", loc);
  }
}

function updateUserChip(username) {
  const chip = $("#userChip");
  const name = $("#userChipName");
  const chipAvatar = chip?.querySelector(".avatar");
  const label = App.state.displayName || username;
  if (chip && name) {
    name.textContent = label || "未登录";
    chip.classList.toggle("authed", !!username);
    chip.title = username ? "已登录 " + label : "登录后可保存行程与收藏";
  }
  if (chipAvatar) {
    chipAvatar.innerHTML = username
      ? App.ui.avatarInner(App.state.avatarUrl, label)
      : '<svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>';
  }
  const isAdmin = username === "admin";
  document.querySelectorAll("[data-user-nav='1']").forEach((el) => { el.hidden = isAdmin; });
  document.querySelectorAll("[data-admin-nav='1']").forEach((el) => { el.hidden = !isAdmin; });
  const brandEn = document.querySelector(".brand-en");
  if (brandEn) brandEn.textContent = isAdmin ? "TripTrace · Admin" : "TripTrace";
  const brandLink = document.querySelector(".sidebar .brand");
  if (brandLink) brandLink.setAttribute("href", isAdmin ? "#/admin/overview" : "#/home");
}

let regCaptchaId = "";
let forgotCaptchaId = "";

async function refreshCaptcha(target) {
  const img = target === "forgot" ? $("#forgotCaptchaImg") : $("#regCaptchaImg");
  try {
    const res = await App.api.auth.captcha();
    if (target === "forgot") forgotCaptchaId = res.captchaId || "";
    else regCaptchaId = res.captchaId || "";
    if (img && res.image) img.src = res.image;
  } catch { if (img) img.removeAttribute("src"); }
}

function switchAuthPanel(mode) {
  const tabs = $("#authHeaderTabs");
  if (tabs) tabs.hidden = (mode === "forgot");
  $$("#authHeaderTabs .auth-tab-line").forEach((t) => {
    const active = t.dataset.authMode === mode;
    t.classList.toggle("active", active);
    t.setAttribute("aria-selected", String(active));
  });
  [["login", "#authPanelLogin"], ["register", "#authPanelRegister"], ["forgot", "#authPanelForgot"]].forEach(([m, sel]) => {
    const el = $(sel);
    if (!el) return;
    el.hidden = m !== mode;
    el.classList.toggle("active", m === mode);
  });
  App.setHint($("#loginHint"), "", null);
  App.setHint($("#regHint"), "", null);
  App.setHint($("#forgotHint"), "", null);
  if (mode === "register") { $("#regCaptchaCode").value = ""; refreshCaptcha("register"); }
  else if (mode === "forgot") {
    $("#forgotStep2").hidden = true;
    $("#btnDoReset").hidden = true;
    $("#forgotQuestionText").textContent = "";
    $("#forgotAnswer").value = "";
    $("#forgotPass").value = "";
    $("#forgotPass2").value = "";
    $("#forgotCaptchaCode").value = "";
  }
}

async function onAuthSuccess(data, toastMsg, remember = true) {
  App.state.token = data.token;
  if (remember) {
    localStorage.setItem("travelToken", data.token);
    sessionStorage.removeItem("travelToken");
  } else {
    sessionStorage.setItem("travelToken", data.token);
    localStorage.removeItem("travelToken");
  }
  App.state.username = data.username;
  App.state.displayName = data.username;
  App.state.securityConfigured = !!data.securityConfigured;
  try {
    const me = await App.api.auth.me();
    if (me.authenticated) applyProfileData(me);
  } catch { /* 忽略 */ }
  updateUserChip(App.state.username);
  renderSettingsAuth();
  App.toast(toastMsg, "success");
  $("#authDialog").close();
  if (!App.state.securityConfigured) {
    openSecurityDialog(true);
    return;
  }
  await App.fav.sync();
  if (pendingWorkspaceSave) {
    pendingWorkspaceSave = false;
    saveWorkspaceDraft();
  }
  if (pendingPostLoginRoute) {
    const nextHash = pendingPostLoginRoute;
    pendingPostLoginRoute = null;
    App.ui.navigate(nextHash);
    return;
  }
  if (pendingLoginPrompt) {
    const { promptText, prefPatch } = pendingLoginPrompt;
    pendingLoginPrompt = null;
    launchWorkspaceWithPrompt(promptText, prefPatch);
    return;
  }
  refreshActiveRouteAfterAuth();
}

function refreshActiveRouteAfterAuth() {
  const loc = App.ui.parseLocation();
  const r = loc.route;
  if (r === "workspace") {
    if (loc.query.get("templateId") || loc.query.get("city")) {
      App.onRouteEnter("workspace", loc);
      return;
    }
    syncWorkspaceAuthGate();
  }
  if (r === "destinations" && loc.param) loadDestinationDetail(loc.param);
  if (r === "post-detail" && loc.param) loadPostDetailPage(loc.param);
  if (r === "trips") loadTrips();
  if (r === "home") { loadHomeTrips(); renderHomeContinuePill(); }
  if (r === "favorites") renderFavs();
  if (r === "community") loadCommunity();
  if (r === "plan") {
    App.onRouteEnter("plan", loc);
  }
  if (r === "settings") { loadMyProfile(); loadMyPosts(); }
}

async function doLoginSubmit(e) {
  e.preventDefault();
  const username = $("#loginUser").value.trim();
  const password = $("#loginPass").value;
  const hint = $("#loginHint");
  if (!username || !password) { App.setHint(hint, "请填写用户名和密码", "error"); return; }
  const btn = $("#btnDoLogin");
  const remember = $("#loginRemember") ? $("#loginRemember").checked : true;
  btn.disabled = true;
  try {
    const data = await App.api.auth.login({ username, password });
    await onAuthSuccess(data, "登录成功", remember);
    if (username === "admin") App.ui.navigate("admin/overview");
    else if (App.ui.currentRoute() === "admin") {
      const ah = $("#adminHost");
      if (ah) ah.innerHTML = "";
      App.ui.navigate("home");
    }
  } catch (err) { App.setHint(hint, err.message, "error"); }
  finally { btn.disabled = false; }
}

async function doRegisterSubmit(e) {
  e.preventDefault();
  const username = $("#regUser").value.trim();
  const password = $("#regPass").value;
  const confirmPassword = $("#regPass2").value;
  const captchaCode = $("#regCaptchaCode").value.trim();
  const hint = $("#regHint");
  if (!username || username.length < 3) { App.setHint(hint, "用户名至少 3 个字符", "error"); $("#regUser").focus(); return; }
  if (!password || password.length < 6) { App.setHint(hint, "密码长度至少 6 位", "error"); $("#regPass").focus(); return; }
  if (password !== confirmPassword) { App.setHint(hint, "两次输入的密码不一致", "error"); $("#regPass2").focus(); return; }
  if (!captchaCode) { App.setHint(hint, "请输入图形验证码", "error"); $("#regCaptchaCode").focus(); return; }
  const btn = $("#btnDoRegister");
  btn.disabled = true;
  try {
    const data = await App.api.auth.register({ username, password, confirmPassword, captchaId: regCaptchaId || "missing", captchaCode });
    await onAuthSuccess(data, "注册成功，请设置密保问题");
  } catch (err) {
    App.setHint(hint, err.message, "error");
    $("#regCaptchaCode").value = "";
    refreshCaptcha("register");
  } finally { btn.disabled = false; }
}

async function doForgotLookup() {
  const username = $("#forgotUser").value.trim();
  const hint = $("#forgotHint");
  if (!username) { App.setHint(hint, "请先输入用户名", "error"); $("#forgotUser").focus(); return; }
  const btn = $("#btnForgotLookup");
  btn.disabled = true;
  try {
    const res = await App.api.auth.securityQuestion(username);
    $("#forgotQuestionText").textContent = res.question || "";
    $("#forgotStep2").hidden = false;
    $("#btnDoReset").hidden = false;
    App.setHint(hint, "请回答密保问题并设置新密码", "success");
    refreshCaptcha("forgot");
  } catch (err) {
    $("#forgotStep2").hidden = true;
    $("#btnDoReset").hidden = true;
    App.setHint(hint, err.message, "error");
  } finally { btn.disabled = false; }
}

async function doResetSubmit(e) {
  e.preventDefault();
  const username = $("#forgotUser").value.trim();
  const securityAnswer = $("#forgotAnswer").value.trim();
  const newPassword = $("#forgotPass").value;
  const confirmPassword = $("#forgotPass2").value;
  const captchaCode = $("#forgotCaptchaCode").value.trim();
  const hint = $("#forgotHint");
  if (!username || !securityAnswer || !newPassword || newPassword.length < 6 || newPassword !== confirmPassword || !captchaCode) {
    App.setHint(hint, "请完整填写密保答案、至少 6 位一致的新密码与验证码", "error");
    return;
  }
  const btn = $("#btnDoReset");
  btn.disabled = true;
  try {
    await App.api.auth.resetPassword({ username, securityAnswer, newPassword, confirmPassword, captchaId: forgotCaptchaId || "missing", captchaCode });
    App.toast("密码重置成功，请使用新密码登录", "success");
    switchAuthPanel("login");
    $("#loginUser").value = username;
    $("#loginPass").value = "";
  } catch (err) {
    App.setHint(hint, err.message, "error");
    $("#forgotCaptchaCode").value = "";
    refreshCaptcha("forgot");
  } finally { btn.disabled = false; }
}

let secMandatoryMode = true;

function openSecurityDialog(mandatory = true) {
  secMandatoryMode = !!mandatory;
  $("#secDialogTitle").textContent = mandatory ? "首次登录请先设置密保" : "修改密保问题";
  $("#secDialogDesc").textContent = mandatory
    ? "为保障账号安全与支持密码找回，请先设置密保问题后再继续使用系统。"
    : "更新你的密保问题与答案，设置后即时生效。";
  $("#btnSecSecondary").textContent = mandatory ? "退出登录" : "取消";
  $("#secAnswer").value = "";
  $("#secAnswer2").value = "";
  App.setHint($("#secHint"), "", null);

  const sel = $("#secQuestionSelect");
  const curQ = App.state.securityQuestion || "";
  const matched = Array.from(sel.options).some((o) => o.value === curQ && o.value !== "__custom__");
  if (curQ && matched) { sel.value = curQ; $("#secCustomWrap").hidden = true; $("#secQuestionCustom").value = ""; }
  else if (curQ) { sel.value = "__custom__"; $("#secCustomWrap").hidden = false; $("#secQuestionCustom").value = curQ; }
  else { sel.selectedIndex = 0; $("#secCustomWrap").hidden = true; $("#secQuestionCustom").value = ""; }
  const dlg = $("#securityDialog");
  if (!dlg.open) dlg.showModal();
}

async function doSecuritySubmit(e) {
  e.preventDefault();
  const selVal = $("#secQuestionSelect").value;
  const question = selVal === "__custom__" ? $("#secQuestionCustom").value.trim() : selVal;
  const answer = $("#secAnswer").value.trim();
  const answer2 = $("#secAnswer2").value.trim();
  const hint = $("#secHint");
  if (!question || !answer || answer !== answer2) {
    App.setHint(hint, "请填写密保问题并确保两次答案一致", "error");
    return;
  }
  const btn = $("#btnSecSave");
  btn.disabled = true;
  try {
    const res = await App.api.auth.saveSecurityQuestion({ question, answer });
    App.state.securityConfigured = true;
    App.state.securityQuestion = res.question || question;
    $("#securityDialog").close();
    renderSettingsAuth();
    App.toast("密保问题已保存", "success");
    await App.fav.sync();
    if (pendingWorkspaceSave) { pendingWorkspaceSave = false; saveWorkspaceDraft(); }
    if (pendingLoginPrompt) {
      const { promptText, prefPatch } = pendingLoginPrompt;
      pendingLoginPrompt = null;
      launchWorkspaceWithPrompt(promptText, prefPatch);
      return;
    }
    refreshActiveRouteAfterAuth();
  } catch (err) { App.setHint(hint, err.message, "error"); }
  finally { btn.disabled = false; }
}

App.onSecurityRequired = function onSecurityRequired() {
  if (App.state.token) { App.state.securityConfigured = false; openSecurityDialog(true); }
};

function logout() {
  const ah = $("#adminHost");
  if (ah) ah.innerHTML = "";
  if (App.ui.currentRoute() === "admin") App.ui.navigate("home");
  clearAuthState();
  if ($("#securityDialog")?.open) $("#securityDialog").close();
  updateUserChip(null);
  renderSettingsAuth();
  App.toast("已退出登录");
  refreshActiveRouteAfterAuth();
}

/* ================= 首页 (首页.png) & 城市目的地详情 ================= */

let hotDestsCache = [];
let hotDestsLoading = false;
let homeCatFilter = "all";
let currentDestDetail = null;
let destShowAllLandmarks = false;

async function loadHomeDests(force = false) {
  const grid = $("#hotRow");
  if (!grid) return;
  if (hotDestsCache.length && !force) {
    renderHomeDests();
    return;
  }
  if (hotDestsLoading) return;
  hotDestsLoading = true;
  grid.innerHTML = App.ui.skeletonCards(3).replace('class="trip-grid-3"', 'class="dest-grid-3"');
  try {
    const list = await App.api.destinations.hot();
    hotDestsCache = Array.isArray(list) ? list : [];
    renderHomeDests();
  } catch (e) {
    grid.innerHTML = App.ui.errorState("热门城市加载失败：" + e.message, "btnHomeHotRetry");
    $("#btnHomeHotRetry")?.addEventListener("click", () => loadHomeDests(true));
  } finally {
    hotDestsLoading = false;
  }
}

function renderHomeDests() {
  const grid = $("#hotRow");
  if (!grid) return;
  let list = hotDestsCache;
  if (homeCatFilter.startsWith("region:")) {
    const region = homeCatFilter.slice(7);
    list = hotDestsCache.filter((d) => (d.region || "国内") === region);
  } else if (homeCatFilter !== "all") {
    list = hotDestsCache.filter((d) => d.tag === homeCatFilter);
  }
  if (!list.length) {
    grid.innerHTML = App.ui.emptyState({
      icon: "i-map",
      title: "该分类下暂无推荐城市",
      desc: "切换其它标签或进入「AI 智能规划」输入任意国内外城市。",
    });
    return;
  }
  grid.innerHTML = list.map((d) => `<a class="dest-card-v2" href="#/destinations/${encodeURIComponent(d.cityCode)}">
    <div class="dest-media"><img src="${App.esc(d.coverUrl)}" alt="${App.esc(d.name)}" loading="lazy"></div>
    <div class="dest-body">
      <div class="dest-row">
        <span class="dest-name">${App.esc(d.name)}</span>
        <span class="dest-tag">${App.esc(d.region === "国际" ? `国际 · ${d.tag}` : d.tag)}</span>
      </div>
      <div class="dest-meta">
        <span class="num">${App.esc(d.subtitle || (d.recommendedDays ? `${d.recommendedDays}` : ""))} · 人均约 ¥${App.esc(d.budgetPerPerson || 2000)}</span>
        <svg class="icon" style="width:14px;height:14px" aria-hidden="true"><use href="#i-right"/></svg>
      </div>
    </div>
  </a>`).join("");
}

function bindHome() {
  loadHomeDests();
  $$("#homeDestTabs [data-home-cat]").forEach((tab) => {
    tab.addEventListener("click", () => {
      homeCatFilter = tab.dataset.homeCat || "all";
      $$("#homeDestTabs [data-home-cat]").forEach((t) => {
        const on = t === tab;
        t.classList.toggle("active", on);
        t.setAttribute("aria-selected", String(on));
      });
      renderHomeDests();
    });
  });

  $("#btnHomePlan")?.addEventListener("click", () => {
    if (!App.state.token) {
      pendingPostLoginRoute = "#/workspace";
      requireLogin("使用 AI 智能规划");
      return;
    }
    App.ui.navigate("workspace");
  });
  $$("#homeHotKeywords [data-kw]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const kwText = btn.dataset.kw || "";
      if (kwText) launchWorkspaceWithPrompt(kwText);
    });
  });
}

async function loadDestinationDetail(cityCode) {
  const host = $("#destDetailHost");
  if (!host) return;
  const code = String(cityCode || "").trim() || "hangzhou";
  destShowAllLandmarks = false;
  host.innerHTML = App.ui.loadingState("正在加载城市攻略详情…");
  try {
    const detail = await App.api.destinations.detail(code);
    currentDestDetail = detail;
    renderDestinationDetail();
  } catch (e) {
    currentDestDetail = null;
    host.innerHTML = App.ui.errorState(e.message || "无法加载城市目的地详情", "btnDestRetry");
    $("#btnDestRetry")?.addEventListener("click", () => loadDestinationDetail(code));
  }
}

function renderDestinationDetail() {
  const host = $("#destDetailHost");
  const d = currentDestDetail;
  if (!host || !d) return;

  const allLandmarks = Array.isArray(d.landmarks) ? d.landmarks : [];
  const visibleLandmarks = destShowAllLandmarks ? allLandmarks : allLandmarks.slice(0, 4);
  const canToggleLandmarks = allLandmarks.length > 4;

  const landmarksHtml = visibleLandmarks.map((lm) => {
    const ratingStr = lm.rating != null ? Number(lm.rating).toFixed(1) : "4.8";
    const visited = lm.visitedCountText ? ` · ${lm.visitedCountText}` : "";
    const tagsHtml = (lm.tags || []).slice(0, 3)
      .map((t) => `<span class="landmark-tag">${App.esc(t)}</span>`).join("");
    return `<article class="landmark-card">
      <div class="landmark-media">
        <img src="${App.esc(lm.imageUrl || d.coverUrl)}" alt="${App.esc(lm.name)}" loading="lazy">
        <span class="landmark-rating-pill num">
          <svg class="icon" aria-hidden="true"><use href="#i-star"/></svg>
          ${App.esc(ratingStr + visited)}
        </span>
      </div>
      <div class="landmark-body">
        <h3 class="landmark-title">${App.esc(lm.name)}</h3>
        <p class="landmark-desc">${App.esc(lm.summary || "")}</p>
        <div class="landmark-foot">
          <button class="landmark-fav-btn${lm.favorited ? " is-faved" : ""}" type="button" data-lm-fav="${App.esc(lm.id)}" aria-pressed="${lm.favorited ? "true" : "false"}" aria-label="${lm.favorited ? "取消收藏" : "收藏"}${App.esc(lm.name)}" title="${lm.favorited ? "取消收藏" : "加入收藏地点"}">
            <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
          </button>
          ${tagsHtml}
        </div>
      </div>
    </article>`;
  }).join("");

  const routesHtml = (d.routes || []).map((r) => {
    const isWarm = r.highlightTone === "warm";
    const badgeIcon = isWarm ? "i-user" : "i-compass";
    const daysItems = (r.daysSummary || []).map((day) =>
      `<li class="num"><strong>${App.esc(day.dayLabel)}:</strong> ${App.esc(day.routeText)}</li>`
    ).join("");
    return `<article class="ref-route-card">
      <span class="ref-route-badge ${isWarm ? "is-warm" : "is-accent"}">
        <svg class="icon" aria-hidden="true"><use href="#${badgeIcon}"/></svg>
        ${App.esc(r.highlightTag)}
      </span>
      <h3 class="ref-route-title">${App.esc(r.title)}</h3>
      <ol class="ref-route-days">${daysItems}</ol>
      <div class="ref-route-foot">
        <span class="ref-route-meta num">${App.esc(r.daysLabel)} · ${App.esc(r.audienceNote)} · 人均约 ¥${App.esc(r.budgetPerPerson)}</span>
        <button class="btn small ref-apply-btn" type="button" data-tpl-id="${App.esc(r.templateId)}">套用此路线</button>
      </div>
    </article>`;
  }).join("");

  host.innerHTML = `
    <div class="dest-hero">
      <img class="dest-hero-img" src="${App.esc(d.coverUrl)}" alt="${App.esc(d.name)}">
      <div class="dest-hero-scrim" aria-hidden="true"></div>
      <div class="dest-hero-content">
        <h1 class="dest-hero-title">${App.esc(d.headline || d.name)}</h1>
        <p class="dest-hero-sub">${App.esc(d.subtitle || "")}</p>
        <div class="dest-hero-pills num">
          <span class="dest-hero-pill"><svg class="icon" aria-hidden="true"><use href="#i-sun"/></svg>最佳季节：${App.esc(d.bestSeason || "四季皆宜")}</span>
          <span class="dest-hero-pill"><svg class="icon" aria-hidden="true"><use href="#i-calendar"/></svg>建议游玩：${App.esc(d.recommendedDays || "3-4天")}</span>
          <span class="dest-hero-pill"><svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>人均参考：¥${App.esc(d.budgetPerPerson || 2000)}</span>
        </div>
      </div>
      <button id="btnDestCustomAi" class="btn primary dest-hero-cta" type="button">
        <svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg> 用 AI 定制${App.esc(d.name)}行程 <svg class="icon" aria-hidden="true"><use href="#i-arrow"/></svg>
      </button>
    </div>

    <div class="section">
      <div class="section-head">
        <h2 class="section-title">必去经典地标</h2>
        ${canToggleLandmarks ? `<button id="btnDestToggleLandmarks" class="link" type="button" style="background:none;border:none;cursor:pointer;font:inherit">${destShowAllLandmarks ? "收起部分" : "查看全部 ›"}</button>` : ""}
      </div>
      <div class="dest-landmark-grid">${landmarksHtml}</div>
    </div>

    <div class="section">
      <div class="section-head">
        <h2 class="section-title">精选参考路线</h2>
      </div>
      <div class="dest-route-grid">${routesHtml}</div>
    </div>`;
}

async function toggleLandmarkFavorite(landmarkId) {
  if (!requireLogin("收藏地点")) return;
  const d = currentDestDetail;
  if (!d) return;
  const lm = (d.landmarks || []).find((x) => x.id === landmarkId);
  if (!lm) return;

  try {
    if (lm.favorited && lm.favoriteId) {
      await App.fav.remove(lm.favoriteId);
      lm.favorited = false;
      lm.favoriteId = null;
      renderDestinationDetail();
      App.toast(`已取消收藏「${lm.name}」`);
      return;
    }

    const res = await App.api.favorites.add({
      name: lm.name,
      location: lm.location || d.name,
      dest: d.name,
      note: lm.summary || "",
      category: lm.category || "",
      rating: lm.rating != null ? Number(lm.rating) : null,
      tags: Array.isArray(lm.tags) ? lm.tags : [],
    });
    if (res.added && res.item) {
      lm.favorited = true;
      lm.favoriteId = res.item.id;
      App.fav._cache = [res.item, ...(App.fav._cache || [])];
      App.toast(`已收藏「${lm.name}」`, "success");
    } else {
      await App.fav.sync(true);
      const existing = App.fav.list().find((f) => f.name === lm.name && (!lm.location || f.location === lm.location));
      lm.favorited = true;
      lm.favoriteId = existing?.id || lm.favoriteId;
      App.toast(`「${lm.name}」已在你的收藏地点中`);
    }
    renderDestinationDetail();
  } catch (e) {
    App.toast("操作失败：" + e.message, "error");
  }
}

function bindDestinations() {
  $("#btnDestBack")?.addEventListener("click", () => App.ui.navigate("home"));
  $("#destDetailHost")?.addEventListener("click", (e) => {
    const customBtn = e.target.closest("#btnDestCustomAi");
    if (customBtn && currentDestDetail) {
      const target = `#/planner?city=${encodeURIComponent(currentDestDetail.name)}`;
      if (!App.state.token) {
        pendingPostLoginRoute = target;
        requireLogin("定制 AI 行程");
        return;
      }
      App.ui.navigate(target);
      return;
    }

    const toggleBtn = e.target.closest("#btnDestToggleLandmarks");
    if (toggleBtn) {
      destShowAllLandmarks = !destShowAllLandmarks;
      renderDestinationDetail();
      return;
    }

    const lmCard = !e.target.closest("[data-lm-fav]") ? e.target.closest(".landmark-card") : null;
    if (lmCard && currentDestDetail) {
      const idx = Number(lmCard.dataset.lmIdx);
      const lm = (currentDestDetail.landmarks || [])[idx]
        || (currentDestDetail.landmarks || []).find((x) => x.name === lmCard.querySelector(".landmark-title")?.textContent?.trim());
      if (lm) {
        openFavoriteDrawer({
          id: lm.favoriteId || `lm-${lm.name}`,
          name: lm.name,
          dest: currentDestDetail.name,
          location: lm.location || `${currentDestDetail.name} · ${lm.name}`,
          category: (Array.isArray(lm.tags) && lm.tags[0]) || "必去地标",
          rating: lm.rating,
          image: lm.imageUrl,
          note: lm.summary || lm.description || "",
          openingHours: lm.openingHours || "",
          ticketInfo: lm.ticketInfo || "",
          lng: lm.lng,
          lat: lm.lat,
          _isPreviewOnly: !lm.favoriteId,
        }, false);
      }
      return;
    }

    const applyBtn = e.target.closest("[data-tpl-id]");
    if (applyBtn && currentDestDetail) {
      const tplId = applyBtn.dataset.tplId;
      const target = `#/planner?city=${encodeURIComponent(currentDestDetail.name)}&templateId=${encodeURIComponent(tplId)}`;
      if (!App.state.token) {
        pendingPostLoginRoute = target;
        requireLogin("套用参考路线");
        return;
      }
      App.ui.navigate(target);
      return;
    }

    const favBtn = e.target.closest("[data-lm-fav]");
    if (favBtn) {
      toggleLandmarkFavorite(favBtn.dataset.lmFav);
    }
  });
}

/** 从自然语言需求中轻量提取目的地/天数/人数/预算/节奏，立即可视化同步到工作台偏好条。 */
function extractPreferencesFromText(text) {
  const s = String(text || "").trim();
  const patch = {};
  const destMatch = s.match(/(?:去|到|游|玩)([\u4e00-\u9fa5]{2,8}?)(?:玩|游|旅游|旅行|自由行|慢游|度假|看|吃|\d|，|,|。|\s|$)/);
  if (destMatch && destMatch[1]) {
    const cand = destMatch[1].replace(/(?:一下|一趟|几天|周末|清明|五一|十一|国庆|春节)$/g, "");
    if (cand.length >= 2) patch.destination = cand;
  }
  const daysMatch = s.match(/(\d{1,2})\s*[天日]/);
  if (daysMatch) {
    const d = parseInt(daysMatch[1], 10);
    if (d >= 1 && d <= 15) patch.days = d;
  }
  const budgetMatch = s.match(/(?:预算|人均)[^\d]{0,6}(\d{3,6})/);
  if (budgetMatch) {
    const b = parseInt(budgetMatch[1], 10);
    if (b >= 100) patch.budget = b;
  }
  const travMatch = s.match(/(\d+\s*大\s*\d+\s*小|\d+\s*人(?:同行)?|一家三口|一家四口|带父母|带家人|情侣|闺蜜|独自|一个人)/);
  if (travMatch) patch.travelers = travMatch[1].replace(/\s+/g, "");
  if (/轻松|慢游|休闲|不赶/.test(s)) patch.pace = "轻松慢游";
  else if (/紧凑|特种兵|多逛/.test(s)) patch.pace = "紧凑";
  else if (/适中/.test(s)) patch.pace = "适中";
  return patch;
}

function renderHomeContinuePill() {
  const host = $("#homeHotKeywords");
  if (!host) return;
  const old = $("#btnHomeContinueWs");
  if (old) old.remove();
  const plan = App.state.workspace.plan;
  if (!plan) return;
  const btn = document.createElement("button");
  btn.id = "btnHomeContinueWs";
  btn.type = "button";
  btn.className = "fav-join-link";
  btn.style.marginLeft = "auto";
  btn.textContent = `继续上次规划：${plan.title || plan.destination || "行程草案"} ›`;
  btn.addEventListener("click", () => App.ui.navigate("workspace"));
  host.appendChild(btn);
}

async function loadHomeTrips() {
  const section = $("#homeTripsSection");
  const grid = $("#homeTrips");
  if (!App.state.token) { section.hidden = true; return; }
  try {
    const page = await App.api.trips.list(1, 3);
    const items = page.items || [];
    if (!items.length) { section.hidden = true; return; }
    section.hidden = false;
    grid.innerHTML = items.map(tripCardHtml).join("");
    bindTripCardEvents(grid);
  } catch { section.hidden = true; }
}

/* ================= AI 智能规划 · 双栏工作台 (AI智能规划.png) ================= */

let wsMapInstance = null;
let wsStreamAbortCtrl = null;
let wsActivePromptText = "";

function setWsBusyUi(busy) {
  App.state.busy = !!busy;
  const sendBtn = $("#btnWsSend");
  const stopBtn = $("#btnWsStop");
  if (sendBtn) {
    sendBtn.disabled = !!busy;
    sendBtn.hidden = !!busy;
  }
  if (stopBtn) {
    stopBtn.hidden = !busy;
    stopBtn.disabled = false;
  }
  $$("#wsQuickChips [data-ws-q]").forEach((btn) => { btn.disabled = !!busy; });
}

function pauseWorkspaceGeneration(silent = false) {
  if (!wsStreamAbortCtrl && !App.state.busy) return;
  if (wsStreamAbortCtrl) {
    wsStreamAbortCtrl.abort();
  }
  if (!silent) {
    const inp = $("#wsInput");
    if (inp && !inp.value.trim() && wsActivePromptText) {
      inp.value = wsActivePromptText;
    }
    inp?.focus();
    App.toast("已暂停本次生成，可修改输入后重新发送");
  }
}

function initWorkspaceState(resetDraft = false) {
  const ws = App.state.workspace;
  if (resetDraft) {
    pauseWorkspaceGeneration(true);
    stopWsThinkingTicker();
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = null;
    ws.sourceTripId = null;
    ws.plan = null;
    ws.diff = null;
    ws.routeStats = null;
    ws.activeDay = 0;
    ws.preferences = loadDefaultPrefs();
    localStorage.removeItem("travelWsDraftId");
    renderWsWelcome();
  }
  syncPrefInputsFromState();
  renderWsPrefSummary();
  renderWsPreview();
}

function renderWsWelcome() {
  const box = $("#wsMessages");
  if (!box) return;
  box.innerHTML = `<div class="ws-msg assistant">
    <span class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></span>
    <div class="ws-msg-bubble">您好！我是「游迹」AI 旅行规划助手。开始规划前，建议您先点击右上角「基础偏好」设定目的地、出行天数、同行人数、预算和节奏偏好（若暂未设置，我会在对话中先向您确认这些信息）：

例如：“想带家人去杭州玩 3 天，轻松慢游。第一天下午想看西湖雷峰塔落日、吃地道杭帮菜，第二天去灵隐寺，第三天逛龙井茶山和河坊街。”</div>
  </div>`;
}

function appendWsMsg(role, text) {
  const box = $("#wsMessages");
  const row = document.createElement("div");
  row.className = "ws-msg " + role;
  if (role === "assistant") {
    row.innerHTML = `<span class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></span>
      <div class="ws-msg-bubble"></div>`;
  } else {
    row.innerHTML = `<div class="ws-msg-bubble"></div>`;
  }
  const bubble = row.querySelector(".ws-msg-bubble");
  bubble.textContent = text;
  box.appendChild(row);
  box.scrollTop = box.scrollHeight;
  return bubble;
}

function normalizePaceLabel(pace) {
  if (!pace) return "轻松慢游";
  if (pace === "休闲") return "轻松慢游";
  if (pace === "适中") return "标准舒适";
  if (pace === "紧凑") return "紧凑打卡";
  return pace;
}

function diffIsoDays(startIso, endIso) {
  if (!startIso || !endIso) return 0;
  const sp = String(startIso).split("-").map(Number);
  const ep = String(endIso).split("-").map(Number);
  if (sp.length !== 3 || ep.length !== 3 || sp.some(isNaN) || ep.some(isNaN)) return 0;
  const t1 = Date.UTC(sp[0], sp[1] - 1, sp[2]);
  const t2 = Date.UTC(ep[0], ep[1] - 1, ep[2]);
  return Math.round((t2 - t1) / 86400000) + 1;
}

function updateWpDateTriggerDisplays() {
  const s = $("#wpStartDate")?.value || "";
  const e = $("#wpEndDate")?.value || "";
  const sText = $("#wpStartText");
  const eText = $("#wpEndText");
  if (sText) {
    sText.textContent = s || "年 / 月 / 日";
    sText.classList.toggle("is-placeholder", !s);
  }
  if (eText) {
    eText.textContent = e || "年 / 月 / 日";
    eText.classList.toggle("is-placeholder", !e);
  }
}

function syncPrefInputsFromState() {
  const p = App.state.workspace.preferences;
  if ($("#wpOrigin")) $("#wpOrigin").value = p.origin || "";
  if ($("#wpDest")) $("#wpDest").value = p.destination || "";
  const days = Math.max(1, Math.min(15, Number(p.days) || 3));
  if ($("#wpDays")) $("#wpDays").value = days;
  if ($("#wpTravelers")) $("#wpTravelers").value = p.travelers || "2人";
  if ($("#wpBudget")) $("#wpBudget").value = p.budget || 2500;
  if ($("#wpStartDate")) $("#wpStartDate").value = p.startDate || "";
  if ($("#wpEndDate")) {
    $("#wpEndDate").value = p.startDate ? App.ui.addDays(p.startDate, days - 1) : "";
  }
  updateWpDateTriggerDisplays();
  const paceVal = normalizePaceLabel(p.pace);
  $$("#wpPaceGroup [data-pace]").forEach((btn) => {
    btn.setAttribute("aria-checked", String(btn.dataset.pace === paceVal));
  });
  const chosen = new Set(Array.isArray(p.interests) ? p.interests : []);
  $$("#wpInterestGroup [data-interest]").forEach((btn) => {
    btn.setAttribute("aria-pressed", String(chosen.has(btn.dataset.interest)));
  });
}

function readPrefInputsToState() {
  const p = App.state.workspace.preferences;
  p.origin = $("#wpOrigin") ? $("#wpOrigin").value.trim() : "";
  p.destination = $("#wpDest").value.trim();
  p.startDate = $("#wpStartDate").value || "";
  const endDate = $("#wpEndDate")?.value || "";
  if (p.startDate && endDate) {
    const diff = diffIsoDays(p.startDate, endDate);
    p.days = Math.max(1, Math.min(15, diff || (parseInt($("#wpDays").value, 10) || 3)));
  } else {
    p.days = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
  }
  p.endDate = p.startDate ? App.ui.addDays(p.startDate, p.days - 1) : "";
  p.travelers = $("#wpTravelers").value.trim() || "2人";
  p.budget = Math.max(0, parseFloat($("#wpBudget").value) || 0) || null;
  const activePace = $("#wpPaceGroup [aria-checked='true']")?.dataset?.pace;
  p.pace = activePace || "轻松慢游";
  p.interests = $$("#wpInterestGroup [aria-pressed='true']").map((btn) => btn.dataset.interest);
  renderWsPrefSummary();
}

function renderWsPrefSummary() {
  const el = $("#wsPrefSummary");
  if (!el) return;
  const ws = App.state.workspace;
  const p = ws.preferences;
  const dest = p.destination || ws.plan?.destination || "待定目的地";
  const days = p.days || ws.plan?.days || 3;
  const startDate = p.startDate || ws.plan?.startDate || "";
  const daysLabel = days > 1 ? `${days}天${days - 1}晚` : "1日游";
  const dateLabel = startDate
    ? (days > 1 ? `${startDate.slice(5)}~${App.ui.addDays(startDate, days - 1).slice(5)} · ${daysLabel}` : `${startDate.slice(5)} · ${daysLabel}`)
    : daysLabel;
  const travelers = p.travelers || ws.plan?.travelers || "2人";
  const budget = p.budget ?? ws.plan?.budgetLimit ?? ws.plan?.budgetEstimate;
  const pace = normalizePaceLabel(p.pace || ws.plan?.pace || "轻松慢游");
  const interests = (Array.isArray(p.interests) && p.interests.length)
    ? p.interests
    : (Array.isArray(ws.plan?.interests) ? ws.plan.interests : []);

  el.innerHTML = `
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-pin"/></svg>${App.esc(dest)}</span>
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-calendar"/></svg>${App.esc(dateLabel)}</span>
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>${App.esc(travelers)}</span>
    ${budget ? `<span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-wallet"/></svg>预算 ¥${App.esc(Math.round(budget))}/人</span>` : ""}
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-compass"/></svg>${App.esc(pace)}</span>
    ${interests.length ? `<span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg>${App.esc(interests.join(" · "))}</span>` : ""}
  `;
}

function setWsStatus(text, busy = null) {
  const el = $("#wsStatusText");
  if (el) el.textContent = text;
  const dot = $("#wsStatusLine .ws-status-dot");
  if (dot && busy !== null) dot.classList.toggle("busy", !!busy);
}

let wsActiveTicker = null;

function stopWsThinkingTicker() {
  if (wsActiveTicker) {
    wsActiveTicker.stop();
    wsActiveTicker = null;
  }
}

function startWsThinkingTicker(bubble, destHint, isRevise) {
  stopWsThinkingTicker();
  const destLabel = destHint ? `「${destHint}」` : "目的地";
  const createLines = [
    `正在翻箱倒柜搜罗${destLabel}私藏攻略…`,
    "先替你在脑海里走一遍路线，顺便避开冤枉路…",
    "正在对比景点开放时间与顺路动线，别让腿替钱包受累…",
    "顺手打听当地人常去的老馆子，可不能只逛游客区…",
    "正在掐指算预算，争取把钱花在真正好玩的刀刃上…",
    "把早晚节奏再揉松一点，留出慢慢逛和喝杯茶的空档…",
    "快写好啦，正在把灵感整理成每日路线与预算…",
  ];
  const reviseLines = [
    "收到你的微调想法，正在重新梳理这版日程…",
    "正在比对前后站点顺路度，看看怎么改更省心…",
    "调整时段衔接与体力分配，保留原先喜欢的亮点…",
    "同步重算分项预算与转场时间，确保节奏舒适…",
    "马上就好，修改后的新版路线很快呈现在右侧…",
  ];
  const enrichLines = [
    "文字思路已写好，正在生成右侧时间轴与预算卡片…",
    "正在逐站匹配高德地图坐标与路线串联…",
    "正在校准相邻景点距离与换乘合理性…",
    "最后核对一次总预算，马上为你呈现完整方案…",
  ];

  const thinkLines = isRevise ? reviseLines : createLines;
  let phase = "thinking"; // thinking -> enriching -> done
  let idx = 0;

  const setEmptyHint = (msg, active) => {
    const emptyTitle = $("#wsPreviewEmpty .empty-title");
    const emptyDesc = $("#wsPreviewEmpty .hint");
    if (!emptyTitle || !emptyDesc) return;
    if (active) {
      emptyTitle.textContent = "正在为你编织专属行程草案";
      emptyDesc.textContent = msg;
    } else {
      emptyTitle.textContent = "右侧将实时同步你的专属行程与路线图";
      emptyDesc.textContent = "在左侧用自然语言描述目的地与偏好，生成后可继续多轮微调，满意再点击「保存至我的行程」。";
    }
  };

  const renderBubblePhrase = (line) => {
    if (!bubble || phase !== "thinking") return;
    bubble.innerHTML = `<span class="ws-thinking-row"><span class="spin" aria-hidden="true"></span><span class="ws-thinking-text">${App.esc(line)}</span></span>`;
    $("#wsMessages").scrollTop = $("#wsMessages").scrollHeight;
  };

  renderBubblePhrase(thinkLines[0]);
  setWsStatus(thinkLines[0], true);
  setEmptyHint(thinkLines[0], true);

  const timer = setInterval(() => {
    idx += 1;
    if (phase === "thinking") {
      const line = thinkLines[idx % thinkLines.length];
      renderBubblePhrase(line);
      setWsStatus(line, true);
      setEmptyHint(line, true);
    } else if (phase === "enriching") {
      const line = enrichLines[idx % enrichLines.length];
      setWsStatus(line, true);
      setEmptyHint(line, true);
    }
  }, 3500);

  const ctrl = {
    stopBubble() {
      if (phase === "thinking") phase = "streaming";
    },
    switchToEnriching() {
      phase = "enriching";
      idx = 0;
      setWsStatus(enrichLines[0], true);
      setEmptyHint(enrichLines[0], true);
    },
    stop() {
      phase = "done";
      clearInterval(timer);
      setWsStatus($("#wsStatusText")?.textContent || "待命", false);
      setEmptyHint("", false);
    },
  };
  wsActiveTicker = ctrl;
  return ctrl;
}

function renderWsPreview() {
  const ws = App.state.workspace;
  const plan = ws.plan;
  const empty = $("#wsPreviewEmpty");
  const scroll = $("#wsPreviewScroll");
  const foot = $("#wsPreviewFoot");
  const pillsEl = $("#wsDayPills");

  const shareBtn = $("#btnWsShare");
  if (!plan || !(plan.dayPlans || []).length) {
    if (empty) empty.hidden = false;
    if (scroll) scroll.hidden = true;
    if (foot) foot.hidden = true;
    if (shareBtn) shareBtn.hidden = true;
    if (pillsEl) pillsEl.innerHTML = "";
    $("#wsPreviewTitle").textContent = "专属行程实时预览";
    setWsStatus(ws.statusText || "等待输入需求后自动生成");
    return;
  }

  if (empty) empty.hidden = true;
  if (scroll) scroll.hidden = false;
  if (foot) foot.hidden = false;
  if (shareBtn) shareBtn.hidden = false;
  $("#wsPreviewTitle").textContent = plan.title || `${plan.destination || ""} ${plan.days || plan.dayPlans.length}日游方案`;
  setWsStatus(ws.statusText || (ws.diff ? "实时生成 · 已更新" : "实时生成 · 草案已就绪"));

  const days = plan.dayPlans || [];
  pillsEl.innerHTML = `<button class="ws-day-pill num${ws.activeDay === 0 ? " active" : ""}" type="button" data-ws-day="0">全部</button>` +
    days.map((d, i) => {
      const idx = d.dayIndex ?? (i + 1);
      return `<button class="ws-day-pill num${ws.activeDay === idx ? " active" : ""}" type="button" data-ws-day="${idx}">Day ${idx}</button>`;
    }).join("");
  pillsEl.querySelectorAll("[data-ws-day]").forEach((btn) => {
    btn.addEventListener("click", () => {
      ws.activeDay = parseInt(btn.dataset.wsDay, 10) || 0;
      renderWsPreview();
    });
  });

  // 风险提示（默认折叠的单行轻提示条）
  const warnHost = $("#wsWarningsHost");
  if (warnHost) {
    if (plan.warnings && plan.warnings.length) {
      const firstWarn = String(plan.warnings[0] || "").trim();
      const summaryText = plan.warnings.length > 1
        ? `可行性提醒：${firstWarn}（共 ${plan.warnings.length} 条建议）`
        : `可行性提醒：${firstWarn}`;
      warnHost.innerHTML = `<details class="ws-warn-collapse" role="alert">
        <summary class="ws-warn-bar">
          <span class="ws-warn-bar-left"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg><span class="ws-warn-bar-text">${App.esc(summaryText)}</span></span>
          <span class="ws-warn-toggle-hint">点击展开 ▾</span>
        </summary>
        <ul class="ws-warn-list">${plan.warnings.map((w) => `<li>${App.esc(w)}</li>`).join("")}</ul>
      </details>`;
    } else {
      warnHost.innerHTML = "";
    }
  }

  // 右侧绿点时间轴（带编号与地图双向联动）
  const shownDays = ws.activeDay ? days.filter((d, i) => (d.dayIndex ?? (i + 1)) === ws.activeDay) : days;
  let stopSeq = 0;
  $("#wsTimelineHost").innerHTML = shownDays.map((day, idx) => {
    const dNum = day.dayIndex ?? (idx + 1);
    const items = day.items || [];
    return `<div class="ws-day-section">
      <span class="ws-day-dot" aria-hidden="true"></span>
      <div class="ws-day-title num">Day ${App.esc(dNum)}${day.theme ? " · " + App.esc(day.theme) : ""}</div>
      <div class="ws-stop-list">
        ${items.map((it) => {
          const hasCoords = it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat));
          const seqNum = hasCoords ? ++stopSeq : null;
          return `<div class="ws-stop-row" data-ws-stop-name="${App.esc(it.title || "")}">
            <span class="ws-stop-time num">${App.esc(it.time || "时段待定")}</span>
            ${seqNum ? `<span class="ws-stop-badge num">${seqNum}</span>` : ""}
            <span class="ws-stop-text"><strong>${App.esc(it.title || "")}</strong>${it.description ? "，" + App.esc(it.description) : ""}</span>
            ${it.cost != null && Number(it.cost) > 0 ? `<span class="ws-stop-cost num">¥${App.esc(it.cost)}</span>` : ""}
          </div>`;
        }).join("")}
      </div>
    </div>`;
  }).join("");

  // 底部摘要与保存按钮文案
  const metaBits = [
    plan.travelers || ws.preferences.travelers || "2人同行",
    plan.budgetEstimate != null ? `预计总花费 <strong>¥${App.esc(plan.budgetEstimate)}</strong>` : "",
    plan.pace || ws.preferences.pace || "轻松慢游",
  ].filter(Boolean);
  $("#wsFootMeta").innerHTML = metaBits.join(" · ");
  const saveLabel = ws.sourceTripId ? "更新保存至我的行程" : "保存至我的行程";
  $("#btnWsSaveBottom").innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-save"/></svg> ${saveLabel} →`;

  renderWsPrefSummary();
  renderWorkspaceMap(plan, ws.activeDay, ws.routeStats);
}

function highlightWsStopByName(name, shouldScroll = false) {
  const rows = $$("#wsTimelineHost .ws-stop-row");
  rows.forEach((r) => r.classList.remove("is-active"));
  if (!name) return;
  const hit = rows.find((r) => r.dataset.wsStopName === name || (r.dataset.wsStopName && name.includes(r.dataset.wsStopName)));
  if (hit) {
    hit.classList.add("is-active");
    if (shouldScroll) hit.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }
}

function renderWorkspaceMap(plan, filterDay, routeStats) {
  const canvas = $("#wsMapCanvas");
  if (!canvas) return;
  const rawPts = [];
  (plan.dayPlans || []).forEach((d, idx) => {
    const dNum = d.dayIndex ?? (idx + 1);
    if (filterDay && dNum !== filterDay) return;
    (d.items || []).forEach((it) => {
      if (it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat))) {
        rawPts.push({ dayIndex: dNum, name: it.title || it.location || "", type: it.type || "", lng: Number(it.lng), lat: Number(it.lat) });
      }
    });
  });

  if (wsMapInstance) {
    try {
      if (typeof wsMapInstance.destroy === "function") wsMapInstance.destroy();
      else wsMapInstance.remove();
    } catch { /* 忽略 */ }
    wsMapInstance = null;
  }

  wsMapInstance = App.cartoonMap.mount(canvas, {
    pts: rawPts,
    city: plan.destination || "",
    km: rawPts.length < 2 ? (routeStats?.estimatedKm || 0) : null,
    height: "248px",
    padding: [36, 36],
    onPointClick: (p) => highlightWsStopByName(p.name, true),
    onPointHover: (p) => highlightWsStopByName(p.name, false),
  });
}

function syncWorkspaceAuthGate() {
  const authed = !!App.state.token;
  const gate = $("#wsAuthGate");
  const grid = $("#wsGrid");
  const headActions = document.querySelector('.view[data-view="workspace"] .head-actions');
  if (gate) gate.hidden = authed;
  if (grid) grid.hidden = !authed;
  if (headActions) headActions.hidden = !authed;
}

async function sendWorkspaceMessage(customText) {
  if (!requireLogin("使用 AI 智能规划")) return;
  const input = $("#wsInput");
  const text = (customText ?? input.value).trim();
  if (!text || App.state.busy) return;
  wsActivePromptText = text;

  const curPrefs = App.state.workspace?.preferences || {};
  if (!curPrefs.destination && !App.state.workspace?.plan) {
    if (!customText && input) input.value = "";
    const list = $("#wsMsgList");
    if (list) {
      const userDiv = document.createElement("div");
      userDiv.className = "ws-msg ws-msg-user";
      userDiv.innerHTML = `<div class="ws-msg-bubble">${App.esc(text)}</div>`;
      list.appendChild(userDiv);
      const aiDiv = document.createElement("div");
      aiDiv.className = "ws-msg ws-msg-ai";
      aiDiv.innerHTML = `<div class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></div>
        <div class="ws-msg-bubble">在为您规划行程之前，请先确认「基础行程偏好」中的以下信息：<br>
        1. <strong>目的地</strong>（如：庐山、杭州、成都）<br>
        2. <strong>出行日期与天数</strong><br>
        3. <strong>出行人数</strong><br>
        4. <strong>人均预算</strong><br>
        5. <strong>行程节奏</strong>（轻松慢游 / 标准舒适 / 紧凑打卡）<br>
        6. <strong>旅行偏好</strong>（自然风光 / 地道美食 / 历史人文 / 亲子游乐 / 拍照打卡 / 购物休闲 / 户外徒步）<br><br>
        已为您打开右上角「基础行程偏好」设置面板，填写并点击「应用偏好并更新」后，我再为您生成专属行程。</div>`;
      list.appendChild(aiDiv);
      list.scrollTop = list.scrollHeight;
    }
    $("#btnTogglePref")?.click();
    return;
  }

  // 若用户在对话中明确表达“收藏某地点”的意图，自动提取地点并同步写入「收藏地点」
  if (/(收藏|加入收藏|帮我存一下|存到收藏)/.test(text) && App.state.token) {
    const destCtx = App.state.workspace?.preferences?.destination || App.state.workspace?.plan?.destination || extractPreferencesFromText(text).destination || "";
    const cleaned = text.replace(/[，。！？、,.!?]*(请|麻烦|帮我)?(收藏|加入收藏|帮我存一下|存到收藏)(一下|吧)?/g, "").trim();
    const mSpot = cleaned.match(/(?:想去|去|到|在)(?:[\u4e00-\u9fa5]{2,6}的)?([\u4e00-\u9fa5A-Za-z0-9·]{2,16})$/)
      || cleaned.match(/([\u4e00-\u9fa5A-Za-z0-9·]{2,16})$/);
    let spotName = (mSpot && mSpot[1] ? mSpot[1] : "").replace(/^(这个地方|这里|它|一下)$/g, "").trim();
    if (destCtx && spotName.startsWith(`${destCtx}的`)) spotName = spotName.slice(destCtx.length + 1);
    if (spotName) {
      const cat = /(寺|庙|塔|宫|故居|古迹|博物馆|城|陵)/.test(spotName) ? "人文古迹"
        : /(食|菜|面|馆|餐厅|小吃|咖啡|夜市)/.test(spotName) ? "特色美食"
        : /(湖|山|公园|海|岛|湿地|峡谷|花)/.test(spotName) ? "自然风光" : "休闲娱乐";
      App.api.favorites.add({
        name: spotName,
        dest: destCtx,
        location: destCtx ? `${destCtx} · ${spotName}` : spotName,
        category: cat,
        note: "通过 AI 规划助手对话收藏",
      }).then(async (created) => {
        if (created?.id) {
          try {
            const q = destCtx ? `${destCtx} ${spotName}` : spotName;
            const res = await fetch(`/api/info/poi-image?keyword=${encodeURIComponent(q)}`);
            if (res.ok) {
              const data = await res.json();
              if (data?.url) App.covers.set("fav", created.id, data.url);
            }
          } catch {}
        }
        App.fav.sync(true).catch(() => {});
        App.toast(`已将「${spotName}」自动加入我的收藏`, "success");
      }).catch(() => {});
    }
  }
  const abortCtrl = new AbortController();
  const signal = abortCtrl.signal;
  wsStreamAbortCtrl = abortCtrl;
  setWsBusyUi(true);
  input.value = "";
  appendWsMsg("user", text);

  const bubble = appendWsMsg("assistant", "");
  let acc = "";
  let shownLen = 0;
  let typeTimer = null;
  const startTypewriter = () => {
    if (typeTimer) return;
    typeTimer = setInterval(() => {
      if (signal.aborted) { clearInterval(typeTimer); typeTimer = null; return; }
      if (shownLen < acc.length) {
        shownLen += 1;
        bubble.textContent = acc.slice(0, shownLen);
        const box = $("#wsMessages");
        if (box) box.scrollTop = box.scrollHeight;
      } else {
        clearInterval(typeTimer);
        typeTimer = null;
      }
    }, 18);
  };
  const stopTypewriter = () => {
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; }
  };
  const ws = App.state.workspace;
  const destHint = ws.preferences?.destination || ws.plan?.destination || extractPreferencesFromText(text).destination || "";
  const ticker = startWsThinkingTicker(bubble, destHint, !!(ws.plan || ws.sourceTripId));

  try {
    await App.api.workspace.planStream({
      conversationId: App.state.conversationId,
      draftId: ws.draftId,
      sourceTripId: ws.sourceTripId,
      message: text,
      preferences: ws.preferences,
    }, (event, data) => {
      if (signal.aborted) return;
      if (event === "meta") {
        if (data?.conversationId) App.state.conversationId = data.conversationId;
        if (data?.draftId) {
          ws.draftId = data.draftId;
          localStorage.setItem("travelWsDraftId", data.draftId);
        }
      } else if (event === "status" && data?.text) {
        if (data.stage === "enriching") {
          ticker.switchToEnriching();
        } else {
          setWsStatus(data.text, true);
        }
      } else if (event === "token") {
        if (!acc) ticker.stopBubble();
        acc += typeof data === "string" ? data : JSON.stringify(data);
        startTypewriter();
      } else if (event === "plan" && data?.plan) {
        ticker.stop();
        ws.draftId = data.draftId || ws.draftId;
        ws.plan = data.plan;
        ws.diff = data.diff || null;
        ws.routeStats = data.routeStats || null;
        ws.statusText = data.diff ? "实时生成 · 已更新" : "实时生成 · 草案已就绪";
        ws.activeDay = 0;
        if (data.plan.destination) ws.preferences.destination = data.plan.destination;
        if (data.plan.days) ws.preferences.days = data.plan.days;
        if (data.plan.travelers) ws.preferences.travelers = data.plan.travelers;
        if (data.plan.startDate) ws.preferences.startDate = data.plan.startDate;
        if (data.plan.pace) ws.preferences.pace = normalizePaceLabel(data.plan.pace);
        if (Array.isArray(data.plan.interests) && data.plan.interests.length) ws.preferences.interests = data.plan.interests;
        if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
        syncPrefInputsFromState();
        renderWsPreview();
      } else if (event === "error") {
        stopTypewriter();
        ticker.stop();
        stopWsThinkingTicker();
        bubble.parentElement.className = "ws-msg error";
        bubble.textContent = typeof data === "string" ? data : (data?.message || "规划出现异常，请重试");
        setWsStatus("生成中断，可重试", false);
        setWsBusyUi(false);
        if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
      } else if (event === "done") {
        ticker.stop();
        stopWsThinkingTicker();
        if (!acc) bubble.textContent = "已为你同步最新行程方案，可在右侧查看细节。";
        if (data?.hasPlan || ws.plan) setWsStatus(ws.statusText || "实时生成 · 草案已就绪", false);
        else setWsStatus("等待补充目的地或天数", false);
        setWsBusyUi(false);
        if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
      }
    }, signal);
  } catch (e) {
    if ((e && e.name === "AbortError") || signal.aborted) {
      stopTypewriter();
      ticker.stop();
      bubble.parentElement.className = "ws-msg paused";
      bubble.textContent = acc ? `${acc}\n\n（已暂停生成）` : "已暂停本次生成，你可以直接修改输入内容后重新发送。";
      setWsStatus(ws.plan ? "已暂停更新 · 可修改后重发" : "已暂停生成 · 可修改后重新发送", false);
    } else if (e && (e.status === 404 || e.status === 401 || e.status === 405 || e.status === 500)) {
      await runWorkspaceFallbackStream(text, bubble, ticker, signal);
    } else {
      ticker.stop();
      bubble.parentElement.className = "ws-msg error";
      bubble.textContent = `请求失败：${e.message}`;
      setWsStatus("连接异常", false);
    }
  } finally {
    if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
    stopWsThinkingTicker();
    setWsBusyUi(false);
    $("#wsInput")?.focus();
  }
}

async function runWorkspaceFallbackStream(text, bubble, ticker, signal) {
  const ws = App.state.workspace;
  let acc = "";
  let hadError = false;
  try {
    await App.api.chat.stream({
      conversationId: App.state.conversationId,
      message: text,
      model: "auto",
      useRag: true,
      useTools: true,
    }, (event, data) => {
      if (signal?.aborted) return;
      if (event === "meta" && data?.conversationId) App.state.conversationId = data.conversationId;
      else if (event === "token") {
        if (!acc && ticker) ticker.stopBubble();
        acc += typeof data === "string" ? data : JSON.stringify(data);
        bubble.textContent = acc;
        $("#wsMessages").scrollTop = $("#wsMessages").scrollHeight;
      } else if (event === "error") {
        hadError = true;
        if (ticker) ticker.stop();
        bubble.parentElement.className = "ws-msg error";
        const msg = typeof data === "string" ? data : (data?.message || JSON.stringify(data));
        bubble.textContent = acc ? acc + "\n" + msg : msg;
        setWsStatus("模型服务暂不可用，请重试", false);
      }
    }, signal);
    if (signal?.aborted) return;
    if (!hadError && acc && acc.length > 40) {
      if (ticker) ticker.switchToEnriching();
      const res = await App.api.agent.toTrip({ goal: text, content: acc, model: "auto" });
      if (signal?.aborted) return;
      if (ticker) ticker.stop();
      if (res && res.plan && (res.plan.dayPlans || []).length) {
        ws.draftId = null;
        ws.fallbackTripId = res.id;
        ws.plan = res.plan;
        ws.statusText = "实时生成 · 草案已就绪";
        ws.activeDay = 0;
        if (res.plan.destination) ws.preferences.destination = res.plan.destination;
        if (res.plan.days) ws.preferences.days = res.plan.days;
        syncPrefInputsFromState();
        renderWsPreview();
      }
    } else if (!hadError && !ws.plan) {
      if (ticker) ticker.stop();
      setWsStatus("等待补充目的地或天数", false);
    }
  } catch (err) {
    if (ticker) ticker.stop();
    if ((err && err.name === "AbortError") || signal?.aborted) {
      bubble.parentElement.className = "ws-msg paused";
      bubble.textContent = acc ? `${acc}\n\n（已暂停生成）` : "已暂停本次生成，你可以直接修改输入内容后重新发送。";
      setWsStatus(ws.plan ? "已暂停更新 · 可修改后重发" : "已暂停生成 · 可修改后重新发送", false);
      return;
    }
    bubble.parentElement.className = "ws-msg error";
    bubble.textContent = `请求失败：${err.message}`;
    setWsStatus("生成中断，请重试", false);
  }
}

async function saveWorkspaceDraft() {
  const ws = App.state.workspace;
  if (!ws.plan || (!ws.draftId && !ws.fallbackTripId && !ws.sourceTripId)) {
    App.toast("请先在左侧输入需求生成行程草案", "error");
    return;
  }
  if (!App.state.token) {
    pendingWorkspaceSave = true;
    App.toast("登录后即可保存至「我的行程」");
    openAuthDialog("login");
    return;
  }
  const btn = $("#btnWsSaveBottom");
  if (btn) btn.disabled = true;
  try {
    let detail;
    if (ws.draftId) {
      detail = await App.api.workspace.saveDraft(ws.draftId, { saveAsNew: false });
    } else if (ws.fallbackTripId) {
      detail = await App.api.trips.claim(ws.fallbackTripId).catch(() => App.api.trips.detail(ws.fallbackTripId));
    } else if (ws.sourceTripId) {
      detail = await App.api.trips.update(ws.sourceTripId, { plan: ws.plan, note: "工作台同步保存", recalculateBudget: true });
    }
    ws.sourceTripId = detail.id;
    const coverDest = detail.plan?.destination || ws.preferences?.destination || "";
    if (coverDest && !App.covers.get("trip", detail.id)) {
      try {
        const imgRes = await fetch(`/api/info/poi-image?keyword=${encodeURIComponent(coverDest)}`);
        if (imgRes.ok) {
          const imgData = await imgRes.json();
          if (imgData?.url) App.covers.set("trip", detail.id, imgData.url);
        }
      } catch {}
    }
    setCurrentTrip(detail.id, detail.plan, null, detail);
    App.toast(`已正式保存至「我的行程」（v${detail.version || 1}）`, "success");
    App.ui.renderPlanPage(detail.plan, detail.id);
    App.ui.navigate("plan");
  } catch (e) {
    App.toast("保存失败：" + e.message, "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}

function launchWorkspaceWithPrompt(promptText, prefPatch = null) {
  if (!App.state.token) {
    pendingLoginPrompt = { promptText, prefPatch };
    requireLogin("使用 AI 智能规划");
    return;
  }
  const parsed = extractPreferencesFromText(promptText);
  const mergedPatch = { ...parsed, ...(prefPatch || {}) };
  const ws = App.state.workspace;
  const hasExisting = !!ws.plan;
  const switchingDest = !!(mergedPatch.destination && ws.plan?.destination && mergedPatch.destination !== ws.plan.destination);
  // 若尚无草案，或首页明确输入了新的目的地，则开启新会话；否则无缝承接当前工作台上下文继续微调
  if (!hasExisting || switchingDest || prefPatch) {
    initWorkspaceState(true);
  }
  Object.assign(App.state.workspace.preferences, mergedPatch);
  syncPrefInputsFromState();
  renderWsPrefSummary();
  App.state.pendingWorkspacePrompt = promptText;
  App.ui.navigate("workspace");
}

async function openTripInWorkspace(tripId) {
  if (!tripId) return;
  if (!App.state.token) { openAuthDialog("login"); return; }
  try {
    let data;
    try {
      data = await App.api.workspace.fromTrip(tripId);
    } catch (err) {
      if (err && (err.status === 404 || err.status === 405 || err.status === 500)) {
        const detail = await App.api.trips.detail(tripId);
        data = { draftId: null, plan: detail.plan, routeStats: null };
      } else {
        throw err;
      }
    }
    const ws = App.state.workspace;
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = data.draftId || null;
    ws.fallbackTripId = null;
    ws.sourceTripId = tripId;
    ws.plan = data.plan;
    ws.diff = null;
    ws.routeStats = data.routeStats || null;
    ws.activeDay = 0;
    ws.statusText = "已载入现有行程 · 可对话微调";
    ws.preferences = {
      ...loadDefaultPrefs(),
      destination: data.plan.destination || "",
      days: data.plan.days || (data.plan.dayPlans || []).length || 3,
      travelers: data.plan.travelers || "2人",
      budget: data.plan.budgetLimit || data.plan.budgetEstimate || 2500,
      startDate: data.plan.startDate || "",
      pace: normalizePaceLabel(data.plan.pace || "轻松慢游"),
      interests: Array.isArray(data.plan.interests) ? [...data.plan.interests] : [],
    };
    if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
    renderWsWelcome();
    appendWsMsg("assistant", `已为您载入【${data.plan.title || data.plan.destination + "行程"}】。请直接告诉我您想怎么调整（如增减景点、放慢节奏或压缩预算），右侧将实时同步变更。`);
    syncPrefInputsFromState();
    App.ui.navigate("workspace");
  } catch (e) {
    App.toast("载入行程失败：" + e.message, "error");
  }
}

async function applyTemplateInWorkspace(templateId, cityHint = "") {
  if (!templateId) return;
  if (!App.state.token) {
    pendingPostLoginRoute = `#/planner?city=${encodeURIComponent(cityHint)}&templateId=${encodeURIComponent(templateId)}`;
    requireLogin("套用参考路线");
    return;
  }
  const ws = App.state.workspace;
  setWsStatus("正在载入参考路线草案…", true);
  try {
    const data = await App.api.workspace.fromTemplate(templateId);
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = data.draftId || null;
    ws.fallbackTripId = null;
    ws.sourceTripId = null;
    ws.plan = data.plan;
    ws.diff = null;
    ws.routeStats = data.routeStats || null;
    ws.activeDay = 0;
    ws.statusText = "已载入参考路线 · 可对话微调";
    ws.preferences = {
      ...loadDefaultPrefs(),
      destination: data.plan?.destination || cityHint || "",
      days: data.plan?.days || (data.plan?.dayPlans || []).length || 3,
      travelers: data.plan?.travelers || "2人",
      budget: data.plan?.budgetLimit || data.plan?.budgetEstimate || 2200,
      startDate: data.plan?.startDate || "",
      pace: normalizePaceLabel(data.plan?.pace || "轻松慢游"),
      interests: Array.isArray(data.plan?.interests) ? [...data.plan.interests] : [],
    };
    if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
    renderWsWelcome();
    appendWsMsg(
      "assistant",
      `已为您载入【${data.plan?.title || (cityHint + "参考路线")}】作为右侧初始草案。您可以直接在左侧继续对话微调（如调整节奏、替换景点或控制预算），满意后点击右下角「保存至我的行程」。`
    );
    syncPrefInputsFromState();
    renderWsPrefSummary();
    (async () => {
      const menu = $("#wsTripMenu");
      const lbl = $("#wsTripPickerLabel");
      if (!menu || !App.state.token) return;
      try {
        const res = await App.api.trips.list(1, 30);
        const list = res?.items || [];
        const cur = App.state.workspace?.sourceTripId || "";
        const curItem = list.find((t) => t.id === cur);
        if (lbl) lbl.textContent = curItem ? (curItem.title || curItem.destination || "已载入行程") : "载入已有行程";
        menu.innerHTML = list.length
          ? list.map((t) => {
              const title = t.title || t.destination || "未命名行程";
              const meta = t.days ? `${t.days}天` : "";
              const active = t.id === cur;
              return `<button type="button" class="ws-trip-opt${active ? " active" : ""}" role="option" aria-selected="${active ? "true" : "false"}" data-ws-trip-id="${App.esc(t.id)}" data-ws-trip-title="${App.esc(title)}">
                <span class="ws-trip-opt-title">${App.esc(title)}</span>
                ${meta ? `<span class="ws-trip-opt-meta num">${App.esc(meta)}</span>` : ""}
              </button>`;
            }).join("")
          : `<div class="hint" style="padding:var(--space-2) var(--space-3)">暂无已保存的行程</div>`;
        menu.querySelectorAll("[data-ws-trip-id]").forEach((opt) => {
          opt.addEventListener("click", async () => {
            const id = opt.dataset.wsTripId;
            menu.hidden = true;
            $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
            if (!id) return;
            if (!requireLogin("载入已有行程")) return;
            if (lbl) lbl.textContent = opt.dataset.wsTripTitle || "载入已有行程";
            await openTripInWorkspace(id);
          });
        });
      } catch {}
    })();
    renderWsPreview();
    setWsStatus("已载入参考路线 · 可对话微调", false);
    if (location.hash.includes("templateId=")) {
      history.replaceState(null, "", "#/workspace");
    }
  } catch (e) {
    setWsStatus("载入参考路线失败", false);
    App.toast("载入参考路线失败：" + e.message, "error");
  }
}

function prepareCityPlanner(city) {
  const cleanCity = String(city || "").trim();
  if (!cleanCity) return;
  const matchedHot = hotDestsCache.find((d) => d.name === cleanCity || d.cityCode === cleanCity);
  const resolvedCity = matchedHot?.name || cleanCity;
  initWorkspaceState(true);
  Object.assign(App.state.workspace.preferences, {
    destination: resolvedCity,
    days: matchedHot?.days || App.state.workspace.preferences.days || 3,
    budget: matchedHot?.budgetPerPerson || App.state.workspace.preferences.budget || 2500,
  });
  syncPrefInputsFromState();
  renderWsPrefSummary();
  renderWsWelcome();
  appendWsMsg(
    "assistant",
    `已为您锁定目的地「${resolvedCity}」（可在上方「基础偏好」调整天数、人数与预算）。请直接告诉我您期待的玩法、必去景点或餐饮偏好，我马上为您定制专属行程！`
  );
  renderWsPreview();
  setWsStatus(`已预设「${resolvedCity}」· 等待输入定制需求`, false);
  const inp = $("#wsInput");
  if (inp) {
    inp.placeholder = `例如：帮我定制一套${resolvedCity} ${App.state.workspace.preferences.days || 3}日轻松慢游，偏爱经典风光和地道美食…`;
    inp.focus();
  }
  if (location.hash.includes("city=")) {
    history.replaceState(null, "", "#/workspace");
  }
}

function bindWorkspace() {
  App.state.workspace.preferences = loadDefaultPrefs();
  renderWsWelcome();
  syncPrefInputsFromState();
  renderWsPrefSummary();

  const now = new Date();
  const drpState = {
    open: false,
    focusField: "start",
    viewYear: now.getFullYear(),
    viewMonth: now.getMonth(),
    draftStart: "",
    draftEnd: "",
    hoverDate: "",
  };

  const todayIso = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-${String(now.getDate()).padStart(2, "0")}`;

  const fmtDrpDate = (iso, withYear = false) => {
    const parts = String(iso || "").split("-").map(Number);
    if (parts.length !== 3 || parts.some(isNaN)) return "";
    return withYear ? `${parts[0]}年${parts[1]}月${parts[2]}日` : `${parts[1]}月${parts[2]}日`;
  };

  const positionDrpCaret = () => {
    const anchor = $("#wpDateAnchor");
    const trigger = drpState.focusField === "end" ? $("#wpEndTrigger") : $("#wpStartTrigger");
    const caret = $("#wpDateCaret");
    if (!anchor || !trigger || !caret) return;
    const aRect = anchor.getBoundingClientRect();
    const tRect = trigger.getBoundingClientRect();
    if (aRect.width > 0 && tRect.width > 0) {
      const left = Math.max(24, Math.min(aRect.width - 24, tRect.left - aRect.left + tRect.width / 2 - 4));
      caret.style.left = `${Math.round(left)}px`;
    }
  };

  const updateDrpTriggerUI = () => {
    const sBtn = $("#wpStartTrigger");
    const eBtn = $("#wpEndTrigger");
    sBtn?.classList.toggle("is-active", drpState.open && drpState.focusField === "start");
    eBtn?.classList.toggle("is-active", drpState.open && drpState.focusField === "end");
    sBtn?.setAttribute("aria-expanded", String(drpState.open && drpState.focusField === "start"));
    eBtn?.setAttribute("aria-expanded", String(drpState.open && drpState.focusField === "end"));
    if (drpState.open) positionDrpCaret();
  };

  const updateDrpSummary = () => {
    const el = $("#wpDrpSummary");
    if (!el) return;
    const s = drpState.draftStart;
    const e = drpState.draftEnd;
    if (s && e) {
      const crossYear = s.slice(0, 4) !== e.slice(0, 4);
      const count = Math.max(1, diffIsoDays(s, e));
      el.textContent = `已选：${fmtDrpDate(s, crossYear)} - ${fmtDrpDate(e, crossYear)} · 共 ${count} 天`;
    } else if (s) {
      el.textContent = `已选开始：${fmtDrpDate(s)}，请选择返程日期`;
    } else {
      el.textContent = "请选择出发与返程日期";
    }
  };

  const updateDrpCellHighlights = () => {
    const s = drpState.draftStart;
    const candidateEnd = drpState.draftEnd || (s && drpState.hoverDate && drpState.hoverDate >= s ? drpState.hoverDate : "");
    const hasRange = Boolean(s && candidateEnd && candidateEnd >= s);
    const isSingle = Boolean(hasRange && s === candidateEnd);
    $$("#wpDrpMonths .drp-day-cell[data-date]").forEach((cell) => {
      const iso = cell.dataset.date;
      const inRange = hasRange && iso >= s && iso <= candidateEnd;
      const isStart = Boolean(s && iso === s);
      const isEnd = Boolean(hasRange && iso === candidateEnd);
      cell.classList.toggle("in-range", inRange);
      cell.classList.toggle("is-range-start", isStart);
      cell.classList.toggle("is-range-end", isEnd);
      cell.classList.toggle("is-single", isSingle || !hasRange);
      const btn = cell.querySelector(".drp-day");
      if (btn) btn.classList.toggle("is-edge", isStart || isEnd);
    });
  };

  const buildDrpMonthHtml = (year, monthIndex, panelIdx) => {
    const daysInMonth = new Date(year, monthIndex + 1, 0).getDate();
    const firstDow = new Date(year, monthIndex, 1).getDay();
    const weekdays = ["日", "一", "二", "三", "四", "五", "六"];
    const headLeft = panelIdx === 0
      ? `<button class="drp-nav-btn" type="button" data-drp-nav="-1" aria-label="上一月"><svg class="icon" aria-hidden="true"><use href="#i-left"/></svg></button>`
      : `<span></span>`;
    const headRight = panelIdx === 1
      ? `<button class="drp-nav-btn" type="button" data-drp-nav="1" aria-label="下一月"><svg class="icon" aria-hidden="true"><use href="#i-right"/></svg></button>`
      : `<button class="drp-nav-btn mobile-only-next" type="button" data-drp-nav="1" aria-label="下一月"><svg class="icon" aria-hidden="true"><use href="#i-right"/></svg></button>`;

    const cells = [];
    for (let i = 0; i < firstDow; i++) {
      cells.push(`<div class="drp-day-cell" aria-hidden="true"></div>`);
    }
    for (let d = 1; d <= daysInMonth; d++) {
      const col = (firstDow + d - 1) % 7;
      const iso = `${year}-${String(monthIndex + 1).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
      const cls = ["drp-day-cell"];
      if (col === 0 || d === 1) cls.push("is-row-start");
      if (col === 6 || d === daysInMonth) cls.push("is-row-end");
      const todayCls = iso === todayIso ? " is-today" : "";
      cells.push(
        `<div class="${cls.join(" ")}" data-date="${iso}">`
        + `<button class="drp-day num${todayCls}" type="button" data-date="${iso}" aria-label="${year}年${monthIndex + 1}月${d}日">${d}</button>`
        + `</div>`
      );
    }

    return `
      <div class="drp-month">
        <div class="drp-month-head">
          ${headLeft}
          <div class="drp-month-title num">${year}年 ${monthIndex + 1}月</div>
          ${headRight}
        </div>
        <div class="drp-weekdays">${weekdays.map((w) => `<span class="drp-weekday">${w}</span>`).join("")}</div>
        <div class="drp-days">${cells.join("")}</div>
      </div>`;
  };

  const renderDrp = () => {
    const container = $("#wpDrpMonths");
    if (!container) return;
    const d1 = new Date(drpState.viewYear, drpState.viewMonth, 1);
    const d2 = new Date(drpState.viewYear, drpState.viewMonth + 1, 1);
    container.innerHTML = buildDrpMonthHtml(d1.getFullYear(), d1.getMonth(), 0)
      + buildDrpMonthHtml(d2.getFullYear(), d2.getMonth(), 1);
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  };

  const closeDrp = () => {
    if (!drpState.open && $("#wpDatePopover")?.hidden) return;
    drpState.open = false;
    drpState.hoverDate = "";
    const pop = $("#wpDatePopover");
    if (pop) pop.hidden = true;
    updateDrpTriggerUI();
  };

  const openDrp = (field) => {
    if (drpState.open && drpState.focusField === field) {
      closeDrp();
      return;
    }
    drpState.open = true;
    drpState.focusField = field;
    drpState.draftStart = $("#wpStartDate")?.value || "";
    drpState.draftEnd = $("#wpEndDate")?.value || "";
    drpState.hoverDate = "";
    const baseIso = drpState.draftStart || todayIso;
    const bp = baseIso.split("-").map(Number);
    if (bp.length === 3 && !bp.some(isNaN)) {
      drpState.viewYear = bp[0];
      drpState.viewMonth = bp[1] - 1;
    }
    const pop = $("#wpDatePopover");
    if (pop) pop.hidden = false;
    renderDrp();
    requestAnimationFrame(positionDrpCaret);
  };

  $("#btnWsLoginGate")?.addEventListener("click", () => openAuthDialog("login"));
  $("#btnTogglePref").addEventListener("click", () => {
    if (!requireLogin("调整规划偏好")) return;
    closeDrp();
    syncPrefInputsFromState();
    $("#wsPrefDialog").showModal();
  });
  $("#btnWpCloseX")?.addEventListener("click", () => { closeDrp(); $("#wsPrefDialog").close(); });
  $("#btnWpCancel")?.addEventListener("click", () => { closeDrp(); $("#wsPrefDialog").close(); });
  $("#wsPrefDialog")?.addEventListener("cancel", (e) => {
    if (drpState.open) {
      e.preventDefault();
      closeDrp();
    }
  });
  $("#wsPrefDialog")?.addEventListener("click", (e) => {
    if (drpState.open && e.target?.isConnected && !$("#wpDateAnchor")?.contains(e.target)) closeDrp();
  });
  $("#btnWpClearDest")?.addEventListener("click", () => {
    $("#wpDest").value = "";
    $("#wpDest").focus();
  });

  $("#wpStartTrigger")?.addEventListener("click", () => openDrp("start"));
  $("#wpEndTrigger")?.addEventListener("click", () => openDrp("end"));

  $("#wpDrpMonths")?.addEventListener("click", (e) => {
    const navBtn = e.target.closest("[data-drp-nav]");
    if (navBtn) {
      const delta = parseInt(navBtn.dataset.drpNav, 10) || 0;
      const d = new Date(drpState.viewYear, drpState.viewMonth + delta, 1);
      drpState.viewYear = d.getFullYear();
      drpState.viewMonth = d.getMonth();
      renderDrp();
      return;
    }
    const dayBtn = e.target.closest("button.drp-day[data-date]");
    if (!dayBtn) return;
    const clicked = dayBtn.dataset.date;
    if (!drpState.draftStart || (drpState.draftStart && drpState.draftEnd && drpState.focusField === "start")) {
      drpState.draftStart = clicked;
      drpState.draftEnd = "";
      drpState.hoverDate = "";
      drpState.focusField = "end";
    } else if (drpState.draftStart && drpState.draftEnd && drpState.focusField === "end") {
      if (clicked < drpState.draftStart) {
        drpState.draftStart = clicked;
        drpState.draftEnd = "";
        drpState.hoverDate = "";
        drpState.focusField = "end";
      } else {
        const diff = diffIsoDays(drpState.draftStart, clicked);
        if (diff > 15) {
          drpState.draftEnd = App.ui.addDays(drpState.draftStart, 14);
          App.toast("单次行程最多规划 15 天");
        } else {
          drpState.draftEnd = clicked;
        }
      }
    } else {
      if (clicked < drpState.draftStart) {
        drpState.draftStart = clicked;
        drpState.draftEnd = "";
        drpState.hoverDate = "";
        drpState.focusField = "end";
      } else {
        const diff = diffIsoDays(drpState.draftStart, clicked);
        if (diff > 15) {
          drpState.draftEnd = App.ui.addDays(drpState.draftStart, 14);
          App.toast("单次行程最多规划 15 天");
        } else {
          drpState.draftEnd = clicked;
        }
      }
    }
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  });

  $("#wpDrpMonths")?.addEventListener("mouseover", (e) => {
    if (!drpState.open || !drpState.draftStart || drpState.draftEnd) return;
    const dayBtn = e.target.closest("button.drp-day[data-date]");
    const nextHover = dayBtn ? dayBtn.dataset.date : "";
    if (nextHover !== drpState.hoverDate) {
      drpState.hoverDate = nextHover;
      updateDrpCellHighlights();
    }
  });

  $("#btnWpDrpClear")?.addEventListener("click", () => {
    drpState.draftStart = "";
    drpState.draftEnd = "";
    drpState.hoverDate = "";
    drpState.focusField = "start";
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  });

  $("#btnWpDrpConfirm")?.addEventListener("click", () => {
    const start = drpState.draftStart;
    let end = drpState.draftEnd;
    if (start && !end) {
      const days = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
      end = App.ui.addDays(start, days - 1);
    }
    if (start && end) {
      const diff = Math.max(1, Math.min(15, diffIsoDays(start, end) || 1));
      $("#wpStartDate").value = start;
      $("#wpEndDate").value = App.ui.addDays(start, diff - 1);
      $("#wpDays").value = diff;
    } else {
      $("#wpStartDate").value = "";
      $("#wpEndDate").value = "";
    }
    updateWpDateTriggerDisplays();
    closeDrp();
  });

  // 天数输入框与返程日期同步
  $("#wpDays")?.addEventListener("input", () => {
    const s = $("#wpStartDate").value;
    const d = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
    if (s) {
      const nextEnd = App.ui.addDays(s, d - 1);
      $("#wpEndDate").value = nextEnd;
      updateWpDateTriggerDisplays();
      if (drpState.open) {
        drpState.draftStart = s;
        drpState.draftEnd = nextEnd;
        updateDrpCellHighlights();
        updateDrpSummary();
      }
    }
  });

  // 人数步进器
  const stepTravelers = (delta) => {
    const inp = $("#wpTravelers");
    const m = String(inp.value || "").match(/(\d+)/);
    const cur = m ? parseInt(m[1], 10) : 2;
    const next = Math.max(1, Math.min(20, cur + delta));
    inp.value = `${next}人`;
  };
  $("#btnWpTravMinus")?.addEventListener("click", () => stepTravelers(-1));
  $("#btnWpTravPlus")?.addEventListener("click", () => stepTravelers(1));

  // 行程节奏单选
  $$("#wpPaceGroup [data-pace]").forEach((btn) => {
    btn.addEventListener("click", () => {
      $$("#wpPaceGroup [data-pace]").forEach((b) => b.setAttribute("aria-checked", String(b === btn)));
    });
  });

  // 旅行偏好（多选）
  $$("#wpInterestGroup [data-interest]").forEach((btn) => {
    btn.addEventListener("click", () => {
      btn.setAttribute("aria-pressed", String(btn.getAttribute("aria-pressed") !== "true"));
    });
  });

  $("#wsPrefForm")?.addEventListener("submit", (e) => {
    e.preventDefault();
    if (!requireLogin("调整规划偏好")) return;
    closeDrp();
    readPrefInputsToState();
    $("#wsPrefDialog").close();
    App.toast("基础行程偏好已更新", "success");
    const ws = App.state.workspace;
    const p = ws.preferences;
    if ((ws.plan || p.destination) && !App.state.busy) {
      const parts = [
        p.origin ? `出发地：${p.origin}` : "",
        p.destination ? `目的地：${p.destination}` : "",
        p.startDate ? `出行日期：${p.startDate} 至 ${p.endDate || App.ui.addDays(p.startDate, (p.days || 3) - 1)}（共${p.days}天）` : `出行天数：${p.days}天`,
        `出行人数：${p.travelers}`,
        p.budget ? `人均预算：¥${Math.round(p.budget)}` : "",
        `行程节奏：${p.pace}`,
        p.interests && p.interests.length ? `旅行偏好：${p.interests.join("、")}` : "",
      ].filter(Boolean);
      const transitHint = p.origin && p.destination
        ? `请从${p.origin}出发开始规划，明确给出从${p.origin}前往${p.destination}及返程的大交通建议（高铁/动车/航班/自驾或接驳车等）。`
        : "";
      const budgetModeHint = p.pace === "穷游省钱"
        ? `【穷游省钱模式】请务必联网搜索省钱攻略，重点对比从${p.origin || "出发地"}直达与经国内其他低价中转城市（如上海、青岛、宁波、广州、香港等廉航/特价机票枢纽）中转前往${p.destination || "目的地"}的往返方案，怎么便宜怎么来；住宿优先青旅/胶囊/高性价比民宿，景点优先免费打卡点，餐饮与市内交通给足省钱避坑与通票攻略。`
        : "";
      const prefix = ws.plan ? "请按我最新调整的基础行程偏好同步更新当前规划方案" : "请按我的基础行程偏好为我生成专属旅行规划方案";
      sendWorkspaceMessage(`${prefix}（${parts.join("，")}）。${transitHint}${budgetModeHint}`);
    }
  });
  $("#btnWsNew").addEventListener("click", () => {
    if (!requireLogin("新建规划")) return;
    initWorkspaceState(true);
    const lbl = $("#wsTripPickerLabel");
    if (lbl) lbl.textContent = "载入已有行程";
    App.toast("已开启全新规划工作台");
    $("#btnTogglePref")?.click();
  });
  $("#btnWsTripPicker")?.addEventListener("click", (e) => {
    e.stopPropagation();
    const menu = $("#wsTripMenu");
    if (!menu) return;
    const willOpen = menu.hidden;
    menu.hidden = !willOpen;
    $("#btnWsTripPicker")?.setAttribute("aria-expanded", willOpen ? "true" : "false");
  });
  document.addEventListener("click", (e) => {
    const picker = $("#wsTripPicker");
    const menu = $("#wsTripMenu");
    if (menu && !menu.hidden && picker && !picker.contains(e.target)) {
      menu.hidden = true;
      $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
    }
  });
  $("#btnWsSaveBottom").addEventListener("click", saveWorkspaceDraft);
  $("#btnWsShare").addEventListener("click", () => {
    const ws = App.state.workspace;
    if (!ws.plan) {
      App.toast("请先生成或载入行程后再分享");
      return;
    }
    openShareExportDialog({
      plan: ws.plan,
      tripId: ws.sourceTripId || null,
      draftId: ws.draftId || null,
      shareToken: (ws.sourceTripId && App.state.tripId === ws.sourceTripId) ? App.state.tripDetail?.shareToken : null,
      onTripSaved: (savedDetail) => {
        ws.sourceTripId = savedDetail.id;
        setCurrentTrip(savedDetail.id, savedDetail.plan, null, savedDetail);
      },
    });
  });

  $$("#wsQuickChips [data-ws-q]").forEach((btn) => {
    btn.addEventListener("click", () => sendWorkspaceMessage(btn.dataset.wsQ));
  });
  $("#btnWsStop")?.addEventListener("click", () => pauseWorkspaceGeneration(false));
  $("#wsForm").addEventListener("submit", (e) => { e.preventDefault(); sendWorkspaceMessage(); });
  $("#wsInput").addEventListener("keydown", (e) => {
    if (e.key === "Escape" && App.state.busy) {
      e.preventDefault();
      pauseWorkspaceGeneration(false);
      return;
    }
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      if (!App.state.busy) sendWorkspaceMessage();
    }
  });
}

/* ================= 行程详情页 (#/plan) + 路线地图 + 手动编辑 ================= */

let leafletMapInstance = null;
let mapMarkersByName = new Map();

function setCurrentTrip(id, plan, body, detail = null) {
  if (App.state.tripId !== id) activePlanMode = "timeline";
  activeBudgetLedger = null;
  expenseFilterDay = 0;
  App.state.tripId = id;
  App.state.tripPlan = plan;
  App.state.tripDetail = detail || (id ? { id, persisted: !!App.state.token, canEdit: !!App.state.token } : null);
  App.state.tripEditMode = false;
  App.state.tripDraftPlan = null;
  App.state.weatherCity = null;
  if (body) App.state.lastTripBody = body;
  try {
    localStorage.setItem("travelCurrentTrip", JSON.stringify({ id, plan, detail: App.state.tripDetail }));
  } catch { /* 忽略 */ }
  updateCacheSizeLabel();
}

function restoreCurrentTrip() {
  if (!App.state.token) return;
  try {
    const saved = JSON.parse(localStorage.getItem("travelCurrentTrip") || "null");
    if (saved && saved.plan) {
      App.state.tripId = saved.id || null;
      App.state.tripPlan = saved.plan;
      App.state.tripDetail = saved.detail || null;
    }
  } catch { /* 忽略 */ }
}

async function loadWeatherInfo(city) {
  if (!city) return;
  const card = $("#weatherCard");
  card.hidden = false;
  $("#weatherBody").innerHTML = '<span class="spin" role="status"></span>正在查询天气…';
  try {
    const w = await App.api.info.weather(city);
    const casts = (w.forecast || []).slice(0, 4);
    if (!w.current && !casts.length) { $("#weatherBody").innerHTML = '<p class="hint">暂无天气数据。</p>'; return; }
    let html = `<div class="weather-now"><span class="temp num">${App.esc(w.current?.temperature ?? "--")}°</span>
      <span>${App.esc(w.current?.condition ?? "")} · 湿度 ${App.esc(w.current?.humidity ?? "--")}%</span></div>
      <div class="forecast-row">`;
    casts.forEach((d) => {
      html += `<div class="forecast-item"><div class="d num">${App.esc(d.date?.slice(5))}</div>
        <div class="w">${App.esc(d.dayWeather)}</div><div class="t num">${App.esc(d.nightTemp)}~${App.esc(d.dayTemp)}°</div></div>`;
    });
    html += "</div>";
    $("#weatherBody").innerHTML = html;
  } catch (e) {
    $("#weatherBody").innerHTML = `<p class="hint" data-state="error">${App.esc(e.message)}</p>
      <button id="btnWeatherRetry" class="btn small" type="button" style="margin-top:8px">重试</button>`;
    $("#btnWeatherRetry")?.addEventListener("click", () => loadWeatherInfo(city));
  }
}

async function loadMapInfo(city, plan) {
  if (!city) return;
  const mapCard = $("#mapCard");
  if ($("#mapCityPill")) $("#mapCityPill").textContent = city;
  mapCard.hidden = false;
  $("#mapBody").innerHTML = '<span class="spin" role="status"></span>正在解析景点坐标与路线…';

  try {
    const points = [];
    const needGeo = [];
    const seen = new Set();

    (plan?.dayPlans || []).forEach((d, idx) => {
      const dayIdx = d.dayIndex ?? (idx + 1);
      (d.items || []).forEach((it) => {
        const label = (it.title || it.location || "").trim();
        const addr = (it.location || it.title || "").trim();
        if (!label || seen.has(label)) return;
        seen.add(label);
        if (it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat))) {
          points.push({ dayIndex: dayIdx, name: label, lng: Number(it.lng), lat: Number(it.lat) });
        } else if (addr && needGeo.length < 8) {
          needGeo.push({ dayIndex: dayIdx, name: label, query: addr.includes(city) ? addr : `${city}${addr}` });
        }
      });
    });

    if (needGeo.length) {
      const settled = await Promise.allSettled(
        needGeo.map((s) => App.api.info.geo(s.query).then((g) => (g && g.lng != null && g.lat != null
          ? { dayIndex: s.dayIndex, name: s.name, lng: Number(g.lng), lat: Number(g.lat) } : null)))
      );
      settled.forEach((res) => { if (res.status === "fulfilled" && res.value) points.push(res.value); });
    }

    let fallbackUrl = `https://uri.amap.com/search?keyword=${encodeURIComponent(city)}`;
    if (!points.length) {
      const cityGeo = await App.api.info.geo(city);
      if (cityGeo?.lng != null && cityGeo?.lat != null) {
        points.push({ dayIndex: 1, name: city, lng: Number(cityGeo.lng), lat: Number(cityGeo.lat) });
        fallbackUrl = `https://uri.amap.com/marker?position=${cityGeo.lng},${cityGeo.lat}&name=${encodeURIComponent(city)}`;
      }
    } else {
      fallbackUrl = `https://uri.amap.com/marker?position=${points[0].lng},${points[0].lat}&name=${encodeURIComponent(city)}`;
    }
    renderInteractiveMap(points, city, fallbackUrl, 0);
  } catch (e) {
    $("#mapBody").innerHTML = `<p class="hint" data-state="error">${App.esc(e.message)}</p>
      <button id="btnMapRetry" class="btn small" type="button" style="margin-top:8px">重试</button>`;
    $("#btnMapRetry")?.addEventListener("click", () => loadMapInfo(city, plan));
  }
}

function loadWeather(city, plan) {
  loadWeatherInfo(city);
  loadMapInfo(city, plan);
}

function highlightItemCardByTitle(name) {
  $$(".item-card.highlighted").forEach((el) => el.classList.remove("highlighted"));
  if (!name) return;
  const target = $$(".item-card").find((el) => el.querySelector(".item-title")?.textContent.trim() === name);
  if (target) {
    target.classList.add("highlighted");
    target.scrollIntoView({ behavior: "smooth", block: "center" });
  }
}

function renderInteractiveMap(points, city, fallbackUrl, filterDay = 0) {
  const host = $("#mapBody");
  mapMarkersByName = new Map();
  if (!points || !points.length) { host.innerHTML = `<p class="hint">暂无可用地理坐标。</p>`; return; }
  if (typeof window.L === "undefined") { host.innerHTML = App.ui.renderGeoPlot(points, city, fallbackUrl); return; }

  const days = Array.from(new Set(points.map((p) => p.dayIndex))).sort((a, b) => a - b);
  const shown = filterDay ? points.filter((p) => p.dayIndex === filterDay) : points;
  const activePoints = shown.length ? shown : points;
  const routeKm = App.ui.calcRouteKm(activePoints);

  const dayTabsHtml = `<div class="detail-route-tabs">
    <button class="detail-route-tab${filterDay === 0 ? " active" : ""}" type="button" data-map-day="0">全部路线</button>
    ${days.map((d) => `<button class="detail-route-tab num${filterDay === d ? " active" : ""}" type="button" data-map-day="${d}">第${d}天</button>`).join("")}
  </div>`;

  const floatCardHtml = activePoints.length >= 2 ? `<div class="map-float-card">
    <div class="map-float-label">${filterDay ? `第 ${filterDay} 天推荐动线` : "行程推荐动线"}</div>
    <div class="map-float-route">${App.esc(activePoints[0].name)} → ${App.esc(activePoints[activePoints.length - 1].name)}</div>
    <div class="map-float-dist num">共 ${activePoints.length} 站 · 约 ${routeKm} km</div>
  </div>` : "";

  const legend = activePoints.map((c, i) => {
    const uri = `https://uri.amap.com/marker?position=${c.lng},${c.lat}&name=${encodeURIComponent(c.name || city)}`;
    return `<li class="geo-legend-item" data-legend-name="${App.esc(c.name)}" style="cursor:pointer">
      <span class="geo-legend-num num">${i + 1}</span>
      <span class="geo-legend-name">${App.esc(c.name)}</span>
      <a class="geo-legend-link" href="${App.esc(uri)}" target="_blank" rel="noopener">导航</a>
    </li>`;
  }).join("");

  host.innerHTML = `${dayTabsHtml}
    ${floatCardHtml}
    <div id="leafletMap" class="leaflet-map-box" aria-label="${App.esc(city)} 路线图"></div>
    <ol class="geo-legend">${legend}</ol>
    <a class="btn small block" href="${App.esc(fallbackUrl)}" target="_blank" rel="noopener">在高德地图中打开 →</a>`;

  host.querySelectorAll("[data-map-day]").forEach((btn) => {
    btn.addEventListener("click", () => renderInteractiveMap(points, city, fallbackUrl, parseInt(btn.dataset.mapDay, 10) || 0));
  });

  if (leafletMapInstance) { try { leafletMapInstance.remove(); } catch { /* 忽略 */ } leafletMapInstance = null; }

  const ctrl = App.cartoonMap.mount($("#leafletMap"), {
    pts: activePoints,
    city,
    height: "240px",
    padding: [32, 32],
    onPointClick: (p) => highlightItemCardByTitle(p.name),
    onPointHover: (p) => highlightItemCardByTitle(p.name),
  });
  if (ctrl) {
    leafletMapInstance = ctrl.map;
    ctrl.markersByName.forEach((val, key) => mapMarkersByName.set(key, val));
  }

  host.querySelectorAll("[data-legend-name]").forEach((li) => {
    li.addEventListener("click", (e) => {
      if (e.target.closest("a")) return;
      const name = li.dataset.legendName;
      const rec = mapMarkersByName.get(name);
      if (rec && leafletMapInstance) {
        leafletMapInstance.setView(rec.ll, Math.max(leafletMapInstance.getZoom(), 14));
        rec.marker.openPopup();
      }
      highlightItemCardByTitle(name);
    });
  });
}

async function downloadWithAuth(url, fallbackName) {
  try {
    const resp = await fetch(url, { headers: App.authHeaders() });
    if (!resp.ok) {
      const err = await resp.json().catch(() => ({}));
      throw new Error(err.message || err.error || `导出失败（${resp.status}）`);
    }
    const cd = resp.headers.get("Content-Disposition") || "";
    const m = cd.match(/filename\*=UTF-8''([^;]+)/i) || cd.match(/filename="([^"]+)"/i);
    const filename = m ? decodeURIComponent(m[1]) : fallbackName;
    const blob = await resp.blob();
    const objUrl = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = objUrl; a.download = filename;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(objUrl), 1000);
  } catch (e) { App.toast(e.message, "error"); }
}

function recalcDraftBudget(plan) {
  const bd = { accommodation: 0, food: 0, transport: 0, tickets: 0, other: 0 };
  let sum = 0;
  (plan.dayPlans || []).forEach((d) => {
    (d.items || []).forEach((it) => {
      const c = Number(it.cost) || 0;
      sum += c;
      if (it.type === "住宿") bd.accommodation += c;
      else if (it.type === "餐饮") bd.food += c;
      else if (it.type === "交通") bd.transport += c;
      else if (it.type === "景点") bd.tickets += c;
      else bd.other += c;
    });
  });
  plan.budgetBreakdown = bd;
  plan.budgetEstimate = Math.round(sum * 100) / 100;
}

let editTargetDay = 0;
let editTargetIdx = -1;

function openItemEditDialog(dayIdx, itemIdx) {
  editTargetDay = dayIdx;
  editTargetIdx = itemIdx;
  const day = App.state.tripDraftPlan?.dayPlans?.[dayIdx];
  const item = itemIdx >= 0 ? day?.items?.[itemIdx] : null;
  $("#itemEditTitle").textContent = item ? "编辑活动节点" : `在第 ${(day?.dayIndex ?? dayIdx + 1)} 天新增活动`;
  $("#ieTime").value = item?.time || "14:00 - 16:00";
  $("#ieType").value = item?.type || "景点";
  $("#ieTitle").value = item?.title || "";
  $("#ieLoc").value = item?.location || App.state.tripDraftPlan?.destination || "";
  $("#ieCost").value = item?.cost != null ? item.cost : 0;
  $("#ieDuration").value = item?.durationMinutes != null ? item.durationMinutes : 60;
  $("#ieDesc").value = item?.description || "";
  $("#ieTip").value = item?.tip || "";
  $("#itemEditDialog").showModal();
}

async function openSpotDetail(item, dest) {
  const dlg = $("#spotDetailDialog");
  const body = $("#spotDetailBody");
  let geo = null;
  body.innerHTML = App.ui.spotDetail(item, dest, null);
  if (!dlg.open) dlg.showModal();

  const wire = () => {
    $("#btnSpotClose")?.addEventListener("click", () => dlg.close());
    $("#btnSpotFav")?.addEventListener("click", async () => {
      if (!requireLogin("收藏地点")) { dlg.close(); return; }
      const name = item.title || item.name || "";
      const loc = item.location || dest || "";
      try {
        const existing = App.fav.list().find((x) => x.name === name && (x.location || "") === loc);
        if (existing) { await App.fav.remove(existing.id); App.toast("已取消收藏"); }
        else { await App.fav.add({ name, location: loc, note: item.description || item.note || "", dest: dest || "", category: mapItemTypeToFavCat(item.type) }); App.toast("已收藏地点", "success"); }
        body.innerHTML = App.ui.spotDetail(item, dest, geo);
        wire();
        if (App.ui.currentRoute() === "plan" && App.state.tripPlan) App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
        if (App.ui.currentRoute() === "favorites") renderFavs();
      } catch (e) { App.toast(e.message, "error"); }
    });
    $("#btnSpotPlanDest")?.addEventListener("click", () => {
      dlg.close();
      const name = item.title || item.name || "";
      launchWorkspaceWithPrompt(`帮我规划包含「${name}」的${dest || ""}旅行路线，并合理安排周边景点与美食`, { destination: dest || "" });
    });
  };
  wire();

  if (item.lng == null && item.lat == null && (item.location || item.title || item.name)) {
    const q = item.location || item.title || item.name;
    try {
      geo = await App.api.info.geo(dest && !q.includes(dest) ? `${dest}${q}` : q);
      if (dlg.open && geo?.lng != null) { body.innerHTML = App.ui.spotDetail(item, dest, geo); wire(); }
    } catch { /* 静默 */ }
  }
}

function mapItemTypeToFavCat(type) {
  if (type === "餐饮") return "特色美食";
  if (type === "景点") return "人文古迹";
  return "休闲娱乐";
}

function renderShareBox() {
  const box = $("#planShareBox");
  const detail = App.state.tripDetail;
  if (!box) return;
  if (!detail || !detail.shareToken) { box.hidden = true; box.innerHTML = ""; return; }
  const url = location.origin + "/share/" + detail.shareToken;
  box.hidden = false;
  box.innerHTML = `<div><span>只读分享链接：</span><a class="share-link-text" href="${App.esc(url)}" target="_blank" rel="noopener">${App.esc(url)}</a></div>
    <div style="display:flex;gap:var(--space-2)">
      <button id="btnCopyShare" class="btn small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-copy"/></svg> 复制</button>
      <button id="btnRevokeShare" class="btn small danger" type="button">撤销分享</button>
    </div>`;
  $("#btnCopyShare")?.addEventListener("click", async () => {
    try { await navigator.clipboard.writeText(url); App.toast("链接已复制", "success"); }
    catch { prompt("请复制分享链接：", url); }
  });
  $("#btnRevokeShare")?.addEventListener("click", async () => {
    if (!confirm("撤销后原分享链接将立即失效，确定撤销？")) return;
    try {
      await App.api.trips.revokeShare(App.state.tripId);
      App.state.tripDetail.shareToken = null;
      renderShareBox();
      App.toast("已撤销分享链接");
    } catch (e) { App.toast(e.message, "error"); }
  });
}

async function loadPlanVersions() {
  const card = $("#planVersionsCard");
  const body = $("#planVersionsBody");
  if (!card || !body || !App.state.tripId || !App.state.token) { if (card) card.hidden = true; return; }
  try {
    const versions = await App.api.revise.versions(App.state.tripId);
    if (!versions || versions.length <= 1) { card.hidden = true; return; }
    card.hidden = false;
    body.innerHTML = versions.map((v) => `<div class="version-row">
      <span class="version-badge num">v${App.esc(v.version)}</span>
      <span class="version-note">${App.esc(v.note || "行程更新")} · <span class="num">${App.esc(App.ui.fmtDate(v.createdAt))}</span></span>
      <button class="btn small" type="button" data-rollback-v="${App.esc(v.version)}">回滚至此版</button>
    </div>`).join("");
  } catch { card.hidden = true; }
}

let activePlanMode = "timeline";
let activeBudgetLedger = null;
let expenseFilterDay = 0;
let editingExpenseId = null;
let planRouteFocusMap = null;
let shareModalCtx = null;

function switchPlanMode(mode = "timeline") {
  activePlanMode = ["timeline", "map", "budget"].includes(mode) ? mode : "timeline";
  $$("#planModeTabs [data-plan-mode]").forEach((t) => {
    const on = t.dataset.planMode === activePlanMode;
    t.classList.toggle("active", on);
    t.setAttribute("aria-selected", String(on));
  });
  const hasPlan = !!(App.state.tripPlan && (App.state.tripPlan.dayPlans || []).length);
  const layout = $("#planLayout");
  const focus = $("#planRouteFocus");
  const budget = $("#planBudgetHost");
  const addExpBtn = $("#btnPlanAddExpense");
  if (!hasPlan) {
    if (layout) layout.hidden = true;
    if (focus) focus.hidden = true;
    if (budget) budget.hidden = true;
    if (addExpBtn) addExpBtn.hidden = true;
    return;
  }
  if (layout) layout.hidden = activePlanMode !== "timeline";
  if (focus) focus.hidden = activePlanMode !== "map";
  if (budget) budget.hidden = activePlanMode !== "budget";
  if (addExpBtn) addExpBtn.hidden = activePlanMode !== "budget";

  if (activePlanMode === "timeline" && leafletMapInstance) {
    setTimeout(() => { try { leafletMapInstance.invalidateSize(); } catch {} }, 40);
  } else if (activePlanMode === "map") {
    renderPlanRouteFocusView();
  } else if (activePlanMode === "budget") {
    loadPlanBudgetLedger();
  }
}

async function renderPlanRouteFocusView() {
  const plan = App.state.tripPlan;
  if (!plan) return;
  const city = plan.destination || "";
  if ($("#mapFocusCityPill")) $("#mapFocusCityPill").textContent = city;
  const stopsHost = $("#mapFocusStopsHost");
  if (stopsHost) stopsHost.innerHTML = App.ui.routePanel(plan);

  const canvas = $("#mapFocusCanvasHost");
  if (!canvas) return;
  if (planRouteFocusMap) {
    try {
      if (typeof planRouteFocusMap.destroy === "function") planRouteFocusMap.destroy();
      else planRouteFocusMap.remove();
    } catch {}
    planRouteFocusMap = null;
  }
  const pts = [];
  (plan.dayPlans || []).forEach((d, idx) => {
    const dNum = d.dayIndex ?? (idx + 1);
    (d.items || []).forEach((it) => {
      if (it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat))) {
        pts.push({ dayIndex: dNum, name: it.title || it.location || "", type: it.type || "", lng: Number(it.lng), lat: Number(it.lat) });
      }
    });
  });
  planRouteFocusMap = App.cartoonMap.mount(canvas, {
    pts,
    city,
    height: "440px",
    padding: [36, 36],
  });
}

async function loadPlanBudgetLedger() {
  const host = $("#planBudgetHost");
  if (!host || !App.state.tripId || !App.state.token) return;
  host.innerHTML = App.ui.loadingState("正在加载预算明细与消费清单…");
  try {
    activeBudgetLedger = await App.api.trips.expenses.list(App.state.tripId);
    renderBudgetHostUi();
  } catch (e) {
    host.innerHTML = App.ui.errorState(e.message || "加载预算明细失败", "btnBudgetRetry");
    $("#btnBudgetRetry")?.addEventListener("click", loadPlanBudgetLedger);
  }
}

function renderBudgetHostUi() {
  const host = $("#planBudgetHost");
  if (!host || !activeBudgetLedger) return;
  host.innerHTML = App.ui.renderBudgetLedger(activeBudgetLedger, expenseFilterDay);
  $("#expenseDayFilter")?.addEventListener("change", (e) => {
    expenseFilterDay = parseInt(e.target.value, 10) || 0;
    renderBudgetHostUi();
  });
  host.querySelectorAll("[data-exp-edit]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const exp = (activeBudgetLedger?.expenses || []).find((x) => x.id === btn.dataset.expEdit);
      if (exp) openExpenseDialog(exp);
    });
  });
  host.querySelectorAll("[data-exp-del]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      if (!confirm("确定删除这笔消费记录吗？")) return;
      try {
        activeBudgetLedger = await App.api.trips.expenses.remove(App.state.tripId, btn.dataset.expDel);
        renderBudgetHostUi();
        App.toast("已删除消费记录");
      } catch (e) { App.toast(e.message, "error"); }
    });
  });
}

function openExpenseDialog(existing = null) {
  if (!requireLogin("记录行程消费")) return;
  if (!App.state.tripId) { App.toast("请先选择或保存行程", "error"); return; }
  editingExpenseId = existing ? existing.id : null;
  $("#expenseDlgTitle").textContent = existing ? "编辑消费记录" : "记一笔消费";
  const days = Math.max(1, (App.state.tripPlan?.dayPlans || []).length || App.state.tripPlan?.days || 3);
  const sel = $("#expDay");
  if (sel) {
    sel.innerHTML = Array.from({ length: days }, (_, i) => {
      const d = i + 1;
      const dateStr = App.state.tripPlan?.startDate ? ` · ${App.ui.addDays(App.state.tripPlan.startDate, i)}` : "";
      return `<option value="${d}">Day ${d}${dateStr}</option>`;
    }).join("");
    sel.value = String(existing?.dayIndex || expenseFilterDay || 1);
  }
  $("#expCategory").value = existing?.category || "餐饮美食";
  $("#expTitle").value = existing?.title || "";
  $("#expAmount").value = existing?.amount != null ? String(Math.round(existing.amount)) : "";
  $("#expNote").value = existing?.note || "";
  $("#expenseDialog").showModal();
  $("#expTitle").focus();
}

async function openShareExportDialog(ctx) {
  if (!ctx || !ctx.plan) return;
  if (!requireLogin("分享与导出方案")) return;
  shareModalCtx = { ...ctx };
  const dlg = $("#shareExportDialog");
  const plan = ctx.plan;
  const posterCover = App.covers.get("trip", ctx.tripId || App.state.tripId) || App.ui.destCover(plan.destination || plan.title);
  $("#sharePosterImg").src = posterCover;
  $("#sharePosterTitle").textContent = plan.title || `${plan.destination || ""} ${plan.days || (plan.dayPlans || []).length}日游方案`;
  const daysEl = $("#sharePosterDays");
  if (daysEl) {
    daysEl.innerHTML = (plan.dayPlans || []).slice(0, 3).map((d, i) => {
      const dNum = d.dayIndex ?? (i + 1);
      const stops = (d.items || []).slice(0, 3).map((it) => it.title || "").filter(Boolean).join(" · ");
      return `<li class="num"><strong>Day ${App.esc(dNum)} · ${App.esc(d.theme || "精选路线")}</strong><span>${App.esc(stops || "自由探索")}</span></li>`;
    }).join("");
  }

  const linkInput = $("#shareLinkInput");
  const revokeBtn = $("#btnShareRevokeLink");
  linkInput.value = "正在生成分享短链…";
  if (revokeBtn) revokeBtn.hidden = true;
  App.ui.drawQrCanvas($("#shareQrCanvas"), location.href);
  if (!dlg.open) dlg.showModal();

  try {
    let tripId = shareModalCtx.tripId;
    if (!tripId && shareModalCtx.draftId) {
      const saved = await App.api.workspace.saveDraft(shareModalCtx.draftId, { saveAsNew: false });
      tripId = saved.id;
      shareModalCtx.tripId = tripId;
      shareModalCtx.shareToken = saved.shareToken || null;
      if (typeof ctx.onTripSaved === "function") ctx.onTripSaved(saved);
    }
    if (!tripId) {
      linkInput.value = location.origin + "/#/workspace";
      $("#shareLinkHint").textContent = "请先保存行程后即可签发免登录只读链接";
      return;
    }
    let token = shareModalCtx.shareToken;
    if (!token) {
      const res = await App.api.trips.issueShare(tripId);
      token = res.token;
      shareModalCtx.shareToken = token;
      if (App.state.tripId === tripId && App.state.tripDetail) {
        App.state.tripDetail.shareToken = token;
      }
    }
    const shareUrl = location.origin + "/share/" + token;
    shareModalCtx.shareUrl = shareUrl;
    linkInput.value = shareUrl;
    $("#shareLinkHint").textContent = "任何持有链接的朋友均可免登录查看完整行程";
    if (revokeBtn) revokeBtn.hidden = false;
    App.ui.drawQrCanvas($("#shareQrCanvas"), shareUrl);
  } catch (e) {
    linkInput.value = location.href;
    App.toast("生成分享链接失败：" + e.message, "error");
  }
}

function bindPlan() {
  const closePlanMore = () => {
    const m = $("#planMoreMenu");
    if (m) m.hidden = true;
    $("#btnPlanMore")?.setAttribute("aria-expanded", "false");
  };
  $("#btnPlanMore")?.addEventListener("click", (e) => {
    e.stopPropagation();
    const m = $("#planMoreMenu");
    if (!m) return;
    const willOpen = m.hidden;
    closeAllTripMenus();
    m.hidden = !willOpen;
    $("#btnPlanMore").setAttribute("aria-expanded", String(willOpen));
  });
  document.addEventListener("click", closePlanMore);

  $$("#planModeTabs [data-plan-mode]").forEach((tab) => {
    tab.addEventListener("click", () => switchPlanMode(tab.dataset.planMode));
  });
  $("#btnPlanAddExpense")?.addEventListener("click", () => {
    switchPlanMode("budget");
    openExpenseDialog(null);
  });
  $("#btnExpCloseX")?.addEventListener("click", () => $("#expenseDialog").close());
  $("#btnExpCancel")?.addEventListener("click", () => $("#expenseDialog").close());
  $("#expenseForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!App.state.tripId) return;
    const title = $("#expTitle").value.trim();
    const amount = parseFloat($("#expAmount").value);
    if (!title) { App.toast("请填写消费项目名称", "error"); $("#expTitle").focus(); return; }
    if (isNaN(amount) || amount < 0) { App.toast("请填写有效的消费金额", "error"); $("#expAmount").focus(); return; }
    const payload = {
      dayIndex: parseInt($("#expDay").value, 10) || 1,
      category: $("#expCategory").value,
      title,
      amount,
      note: $("#expNote").value.trim(),
    };
    const btn = $("#btnExpSave");
    btn.disabled = true;
    try {
      activeBudgetLedger = editingExpenseId
        ? await App.api.trips.expenses.update(App.state.tripId, editingExpenseId, payload)
        : await App.api.trips.expenses.add(App.state.tripId, payload);
      $("#expenseDialog").close();
      renderBudgetHostUi();
      App.toast(editingExpenseId ? "消费记录已更新" : "已新增一笔消费记录", "success");
    } catch (err) { App.toast("保存失败：" + err.message, "error"); }
    finally { btn.disabled = false; }
  });

  $("#btnShareModalOpen")?.addEventListener("click", () => {
    closePlanMore();
    if (!App.state.tripPlan) return;
    openShareExportDialog({
      plan: App.state.tripPlan,
      tripId: App.state.tripId,
      shareToken: App.state.tripDetail?.shareToken || null,
    });
  });
  $("#btnShareDlgCloseX")?.addEventListener("click", () => $("#shareExportDialog").close());
  $("#btnShareDlgCancel")?.addEventListener("click", () => $("#shareExportDialog").close());
  $("#btnShareDlgOk")?.addEventListener("click", () => $("#shareExportDialog").close());
  $("#btnShareCopyLink")?.addEventListener("click", async () => {
    const val = $("#shareLinkInput")?.value || "";
    if (!val) return;
    try { await navigator.clipboard.writeText(val); App.toast("分享链接已复制", "success"); }
    catch { prompt("请复制分享链接：", val); }
  });
  $("#btnShareRevokeLink")?.addEventListener("click", async () => {
    if (!shareModalCtx?.tripId || !confirm("撤销后原分享链接将立即失效，确定撤销？")) return;
    try {
      await App.api.trips.revokeShare(shareModalCtx.tripId);
      shareModalCtx.shareToken = null;
      if (App.state.tripId === shareModalCtx.tripId && App.state.tripDetail) {
        App.state.tripDetail.shareToken = null;
      }
      $("#shareExportDialog").close();
      renderShareBox();
      App.toast("已撤销分享链接");
    } catch (err) { App.toast(err.message, "error"); }
  });
  $("#btnShareExportPdf")?.addEventListener("click", () => {
    if (!shareModalCtx?.tripId) { App.toast("请先保存行程后再导出 PDF", "error"); return; }
    downloadWithAuth(App.api.trips.pdfUrl(shareModalCtx.tripId), `行程单-${shareModalCtx.plan?.destination || shareModalCtx.tripId}.pdf`);
  });
  $("#btnShareDownloadPoster")?.addEventListener("click", () => {
    if (!shareModalCtx?.plan) return;
    App.ui.downloadSharePoster(shareModalCtx.plan, shareModalCtx.shareUrl || $("#shareLinkInput")?.value);
  });
  $("#btnShareGoCommunity")?.addEventListener("click", () => {
    if (!shareModalCtx?.plan) return;
    $("#shareExportDialog").close();
    openPostDialog({
      tripId: shareModalCtx.tripId || "",
      destination: shareModalCtx.plan.destination || "",
      suggestedTitle: (shareModalCtx.plan.title || (shareModalCtx.plan.destination || "") + "行程") + " 路线分享",
    });
  });

  $("#btnExport").addEventListener("click", () => {
    closePlanMore();
    if (!App.state.tripId) { App.toast("请先选择行程", "error"); return; }
    downloadWithAuth(App.api.trips.pdfUrl(App.state.tripId), `行程单-${App.state.tripPlan?.destination || App.state.tripId}.pdf`);
  });
  $("#btnIcs").addEventListener("click", () => {
    closePlanMore();
    if (!App.state.tripId) { App.toast("请先选择行程", "error"); return; }
    downloadWithAuth(App.api.trips.icsUrl(App.state.tripId, App.state.tripPlan?.startDate), `行程-${App.state.tripPlan?.destination || App.state.tripId}.ics`);
  });
  $("#btnAdjust").addEventListener("click", () => {
    if (App.state.tripId && App.state.token) openTripInWorkspace(App.state.tripId);
    else App.ui.navigate("workspace");
  });
  $("#btnPublishTrip")?.addEventListener("click", () => {
    closePlanMore();
    if (!App.state.tripPlan) return;
    if (!App.state.token) { openAuthDialog("login"); return; }
    openPostDialog({
      tripId: App.state.tripId || "",
      destination: App.state.tripPlan.destination || "",
      suggestedTitle: (App.state.tripPlan.title || (App.state.tripPlan.destination || "") + "行程") + " 路线分享",
    });
  });
  $("#btnFavTrip").addEventListener("click", async () => {
    if (!requireLogin("收藏行程")) return;
    const plan = App.state.tripPlan;
    if (!plan) return;
    const name = plan.title || (plan.destination || "") + "行程";
    const loc = plan.destination || "";
    const existing = App.fav.list().find((x) => x.name === name && (x.location || "") === loc);
    try {
      if (existing) { await App.fav.remove(existing.id); App.toast("已取消收藏"); }
      else { await App.fav.add({ name, location: loc, note: plan.summary || "", dest: loc, category: "自然风光" }); App.toast("已收藏到「收藏地点」", "success"); }
      App.ui.renderPlanPage(plan, App.state.tripId);
    } catch (e) { App.toast(e.message, "error"); }
  });

  $("#btnEditTrip").addEventListener("click", () => {
    if (!App.state.tripPlan || !App.state.tripId) return;
    if (!App.state.token) { openAuthDialog("login"); return; }
    if (App.state.tripEditMode) { App.state.tripEditMode = false; App.state.tripDraftPlan = null; }
    else { App.state.tripEditMode = true; App.state.tripDraftPlan = JSON.parse(JSON.stringify(App.state.tripPlan)); $("#editSaveNote").value = ""; }
    App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
  });
  $("#btnCancelEditTrip").addEventListener("click", () => {
    App.state.tripEditMode = false;
    App.state.tripDraftPlan = null;
    App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
  });
  $("#btnSaveEditTrip").addEventListener("click", async () => {
    if (!App.state.tripDraftPlan || !App.state.tripId) return;
    const btn = $("#btnSaveEditTrip");
    btn.disabled = true;
    try {
      const updated = await App.api.trips.update(App.state.tripId, {
        plan: App.state.tripDraftPlan,
        note: $("#editSaveNote").value.trim() || "手动编辑日程",
        recalculateBudget: true,
      });
      setCurrentTrip(updated.id, updated.plan, null, updated);
      App.ui.renderPlanPage(updated.plan, updated.id);
      loadPlanVersions();
      App.toast(`已保存新版本 v${updated.version}`, "success");
      if (updated.plan?.destination) loadMapInfo(updated.plan.destination, updated.plan);
    } catch (e) { App.toast("保存失败：" + e.message, "error"); }
    finally { btn.disabled = false; }
  });

  $("#btnIeCancel").addEventListener("click", () => $("#itemEditDialog").close());
  $("#btnIeCloseX").addEventListener("click", () => $("#itemEditDialog").close());
  $("#itemEditForm").addEventListener("submit", (e) => {
    e.preventDefault();
    const title = $("#ieTitle").value.trim();
    if (!title) { App.toast("请填写活动名称", "error"); $("#ieTitle").focus(); return; }
    const day = App.state.tripDraftPlan?.dayPlans?.[editTargetDay];
    if (!day) return;
    if (!Array.isArray(day.items)) day.items = [];
    const existing = editTargetIdx >= 0 ? day.items[editTargetIdx] : {};
    const updatedItem = {
      ...existing,
      time: $("#ieTime").value.trim(),
      type: $("#ieType").value,
      title,
      location: $("#ieLoc").value.trim(),
      cost: Math.max(0, parseFloat($("#ieCost").value) || 0),
      durationMinutes: parseInt($("#ieDuration").value, 10) || null,
      description: $("#ieDesc").value.trim(),
      tip: $("#ieTip").value.trim(),
      sourceType: "manual",
      sourceName: "手动编辑",
    };
    if (editTargetIdx >= 0) day.items[editTargetIdx] = updatedItem;
    else day.items.push(updatedItem);
    recalcDraftBudget(App.state.tripDraftPlan);
    $("#itemEditDialog").close();
    App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
  });

  $$(".subtab").forEach((t) => t.addEventListener("click", () => {
    $$(".subtab").forEach((x) => { x.classList.toggle("active", x === t); x.setAttribute("aria-selected", String(x === t)); });
    $$(".sub-panel").forEach((p) => p.classList.toggle("active", p.id === "sub-panel-" + t.dataset.subtab));
  }));

  $("#planVersionsBody")?.addEventListener("click", async (e) => {
    const btn = e.target.closest("[data-rollback-v]");
    if (!btn || !App.state.tripId) return;
    if (!confirm(`确定回滚到版本 v${btn.dataset.rollbackV}？`)) return;
    try {
      await App.api.revise.rollback(App.state.tripId, btn.dataset.rollbackV);
      const detail = await App.api.trips.detail(App.state.tripId);
      setCurrentTrip(detail.id, detail.plan, null, detail);
      App.ui.renderPlanPage(detail.plan, detail.id);
      loadPlanVersions();
      App.toast("已回滚至所选版本", "success");
    } catch (err) { App.toast(err.message, "error"); }
  });

  $("#planLayout").addEventListener("click", async (e) => {
    const star = e.target.closest("[data-fav]");
    if (star) {
      e.stopPropagation();
      const name = star.dataset.name, loc = star.dataset.loc, note = star.dataset.note || "";
      if (!name) return;
      try {
        if (star.classList.contains("on")) {
          const f = App.fav.list().find((x) => x.name === name && (x.location || "") === (loc || ""));
          if (f) { await App.fav.remove(f.id); star.classList.remove("on"); App.toast("已取消收藏"); }
        } else {
          const ok = await App.fav.add({
            name, location: loc || App.state.tripPlan?.destination || "",
            note, dest: App.state.tripPlan?.destination || "", category: mapItemTypeToFavCat(star.dataset.type),
          });
          if (ok) { star.classList.add("on"); App.toast("已收藏地点", "success"); }
        }
      } catch (err) { App.toast(err.message, "error"); }
      return;
    }

    const focusBtn = e.target.closest("[data-focus-map]");
    if (focusBtn) {
      e.stopPropagation();
      const name = focusBtn.dataset.focusMap;
      const rec = mapMarkersByName.get(name);
      if (rec && leafletMapInstance) {
        leafletMapInstance.setView(rec.ll, Math.max(leafletMapInstance.getZoom(), 14));
        rec.marker.openPopup();
        highlightItemCardByTitle(name);
      }
      return;
    }

    const addBtn = e.target.closest("[data-add-item-day]");
    if (addBtn) { openItemEditDialog(parseInt(addBtn.dataset.addItemDay, 10), -1); return; }

    const actBtn = e.target.closest("[data-item-act]");
    if (actBtn && App.state.tripEditMode && App.state.tripDraftPlan) {
      e.stopPropagation();
      const card = actBtn.closest(".item-card");
      const dIdx = parseInt(card.dataset.dayIdx, 10);
      const iIdx = parseInt(card.dataset.itemIdx, 10);
      const items = App.state.tripDraftPlan.dayPlans?.[dIdx]?.items || [];
      const act = actBtn.dataset.itemAct;
      if (act === "up" && iIdx > 0) [items[iIdx - 1], items[iIdx]] = [items[iIdx], items[iIdx - 1]];
      else if (act === "down" && iIdx < items.length - 1) [items[iIdx + 1], items[iIdx]] = [items[iIdx], items[iIdx + 1]];
      else if (act === "edit") { openItemEditDialog(dIdx, iIdx); return; }
      else if (act === "delete") { items.splice(iIdx, 1); recalcDraftBudget(App.state.tripDraftPlan); }
      App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
      return;
    }

    const itemCard = e.target.closest(".item-card.clickable");
    if (itemCard && !App.state.tripEditMode) {
      const dIdx = parseInt(itemCard.dataset.dayIdx, 10);
      const iIdx = parseInt(itemCard.dataset.itemIdx, 10);
      const item = App.state.tripPlan?.dayPlans?.[dIdx]?.items?.[iIdx];
      if (item) openSpotDetail(item, App.state.tripPlan?.destination || "");
    }
  });
}

/* ================= 我的行程 (我的行程.png) ================= */

let tripsPage = 1;
let tripsFilter = "all";
let tripsQuery = "";
let tripsCachedItems = [];

function tripCardHtml(t) {
  const fallbackCover = App.ui.destCover(t.destination || t.title);
  const cover = App.covers.get("trip", t.id) || fallbackCover;
  const status = App.ui.tripStatus(t.startDate, t.days);
  const title = t.title || (t.destination || "") + "行程";
  const faved = App.fav.has(title, t.destination || "");
  const dateRange = t.startDate
    ? (t.days > 1 ? `${t.startDate} – ${App.ui.addDays(t.startDate, t.days - 1)}` : t.startDate)
    : `${t.days} 天行程`;
  const metaParts = [dateRange, t.travelers || "", t.budgetEstimate != null ? `¥${t.budgetEstimate}` : ""].filter(Boolean);

  return `<article class="trip-card-v2" data-trip-id="${App.esc(t.id)}" data-trip-dest="${App.esc(t.destination || "")}" data-trip-days="${App.esc(t.days || "")}">
    <div class="trip-card-v2-cover" data-act="view">
      <img src="${App.esc(cover)}" alt="${App.esc(title)}" loading="lazy" onerror="this.onerror=null;this.src='${App.esc(fallbackCover)}'">
      <button class="trip-cover-fav${faved ? " on" : ""}" type="button" data-act="fav" title="收藏此行程" aria-label="收藏此行程">
        <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
      </button>
    </div>
    <div class="trip-card-v2-body">
      <div class="trip-card-v2-top">
        <h3 class="trip-card-v2-title">${App.esc(title)}</h3>
        <span class="${status.chipClass}">${App.esc(status.label)}</span>
      </div>
      <p class="trip-card-v2-meta num">${App.esc(metaParts.join(" · "))}</p>
      <div class="trip-card-v2-actions">
        <button class="btn small grow" type="button" data-act="view">查看详情</button>
        <button class="btn small grow" type="button" data-act="edit">编辑</button>
        <button class="btn small" type="button" data-act="more" aria-label="更多操作"><svg class="icon" aria-hidden="true"><use href="#i-more"/></svg></button>
        <div class="trip-more-menu" hidden>
          <button class="trip-more-item" type="button" data-act="adjust"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg> AI 对话调整</button>
          <button class="trip-more-item" type="button" data-act="rename"><svg class="icon" aria-hidden="true"><use href="#i-edit"/></svg> 重命名</button>
          <button class="trip-more-item" type="button" data-act="share"><svg class="icon" aria-hidden="true"><use href="#i-share"/></svg> 分享链接</button>
          <button class="trip-more-item danger" type="button" data-act="delete"><svg class="icon" aria-hidden="true"><use href="#i-trash"/></svg> 删除行程</button>
        </div>
      </div>
    </div>
  </article>`;
}

function closeAllTripMenus() {
  $$(".trip-more-menu").forEach((m) => { m.hidden = true; });
}

function bindTripCardEvents(root) {
  root.querySelectorAll("[data-trip-id] [data-act]").forEach((btn) => {
    btn.addEventListener("click", async (e) => {
      e.stopPropagation();
      const card = btn.closest("[data-trip-id]");
      const id = card.dataset.tripId;
      const act = btn.dataset.act;
      const item = tripsCachedItems.find((x) => x.id === id);

      if (act === "more") {
        const menu = card.querySelector(".trip-more-menu");
        const wasOpen = !menu.hidden;
        closeAllTripMenus();
        menu.hidden = wasOpen;
        return;
      }
      closeAllTripMenus();

      if (act === "fav") {
        const title = card.querySelector(".trip-card-v2-title").textContent;
        const dest = item?.destination || card.dataset.tripDest || "";
        const days = item?.days || card.dataset.tripDays || "";
        const existing = App.fav.list().find((x) => x.name === title && (x.location || "") === dest);
        try {
          if (existing) { await App.fav.remove(existing.id); btn.classList.remove("on"); App.toast("已取消收藏"); }
          else { await App.fav.add({ name: title, location: dest, dest, note: `${days}天行程`, category: "自然风光" }); btn.classList.add("on"); App.toast("已收藏到「收藏地点」", "success"); }
        } catch (err) { App.toast(err.message, "error"); }
      } else if (act === "view" || act === "edit") {
        btn.disabled = true;
        try {
          const detail = await App.api.trips.detail(id);
          setCurrentTrip(detail.id, detail.plan, null, detail);
          if (act === "edit") { App.state.tripEditMode = true; App.state.tripDraftPlan = JSON.parse(JSON.stringify(detail.plan)); }
          App.ui.renderPlanPage(detail.plan, detail.id);
          App.ui.navigate("plan");
        } catch (err) { App.toast(err.message, "error"); }
        btn.disabled = false;
      } else if (act === "adjust") {
        openTripInWorkspace(id);
      } else if (act === "rename") {
        const name = prompt("新的行程名称：", card.querySelector(".trip-card-v2-title").textContent);
        if (name == null || !name.trim()) return;
        try {
          await App.api.trips.rename(id, name.trim());
          App.toast("已重命名", "success");
          loadTrips();
          if (App.ui.currentRoute() === "home") loadHomeTrips();
        } catch (err) { App.toast(err.message, "error"); }
      } else if (act === "share") {
        try {
          const data = await App.api.trips.issueShare(id);
          const url = location.origin + "/share/" + data.token;
          try { await navigator.clipboard.writeText(url); App.toast("分享链接已复制", "success"); }
          catch { prompt("分享链接：", url); }
        } catch (err) { App.toast(err.message, "error"); }
      } else if (act === "delete") {
        if (!confirm("确定删除这份行程？删除后不可恢复。")) return;
        try {
          await App.api.trips.remove(id);
          App.toast("已删除", "success");
          if (App.state.tripId === id) { App.state.tripId = null; App.state.tripPlan = null; App.state.tripDetail = null; localStorage.removeItem("travelCurrentTrip"); }
          loadTrips();
          if (App.ui.currentRoute() === "home") loadHomeTrips();
        } catch (err) { App.toast(err.message, "error"); }
      }
    });
  });
}

function renderFilteredTrips() {
  const stateBox = $("#tripsState");
  const grid = $("#tripsGrid");
  const ongoingCnt = tripsCachedItems.filter((t) => App.ui.tripStatus(t.startDate, t.days).key === "ongoing").length;
  const doneCnt = tripsCachedItems.length - ongoingCnt;
  if ($("#tripCntAll")) $("#tripCntAll").textContent = String(tripsCachedItems.length);
  if ($("#tripCntOngoing")) $("#tripCntOngoing").textContent = String(ongoingCnt);
  if ($("#tripCntDone")) $("#tripCntDone").textContent = String(doneCnt);

  const q = tripsQuery.toLowerCase();
  const filtered = tripsCachedItems.filter((t) => {
    const st = App.ui.tripStatus(t.startDate, t.days).key;
    if (tripsFilter !== "all" && st !== tripsFilter) return false;
    if (q && !(String(t.title || "").toLowerCase().includes(q) || String(t.destination || "").toLowerCase().includes(q))) return false;
    return true;
  });

  if (!filtered.length) {
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-route",
      title: tripsCachedItems.length ? "当前筛选下暂无行程" : "还没有保存的行程",
      desc: tripsCachedItems.length ? "切换筛选状态或清空关键词试试。" : "前往「AI 智能规划」生成你的第一份专属行程吧。",
      actionText: tripsCachedItems.length ? "" : "去智能规划",
      actionRoute: "workspace",
    });
    return;
  }
  stateBox.innerHTML = "";
  grid.innerHTML = filtered.map(tripCardHtml).join("");
  bindTripCardEvents(grid);
  filtered.forEach((t) => {
    const dest = t.destination || "";
    if (!t.id || !dest || App.covers.get("trip", t.id)) return;
    const fb = App.ui.destCover(dest);
    if (fb && !fb.includes("banner-hero")) return;
    fetch(`/api/info/poi-image?keyword=${encodeURIComponent(dest)}`)
      .then((r) => (r.ok ? r.json() : null))
      .then((d) => {
        if (!d?.url) return;
        App.covers.set("trip", t.id, d.url);
        const card = grid.querySelector(`[data-trip-id="${CSS.escape(t.id)}"]`);
        const img = card?.querySelector("img");
        if (img) img.src = d.url;
      })
      .catch(() => {});
  });
}

async function loadTrips(page = tripsPage) {
  tripsPage = Math.max(1, page);
  const stateBox = $("#tripsState");
  const grid = $("#tripsGrid");
  const pager = $("#tripsPager");

  const toolbar = $("#tripsToolbar");
  if (!App.state.token) {
    if (toolbar) toolbar.hidden = true;
    pager.hidden = true;
    tripsCachedItems = [];
    if ($("#tripCntAll")) $("#tripCntAll").textContent = "0";
    if ($("#tripCntOngoing")) $("#tripCntOngoing").textContent = "0";
    if ($("#tripCntDone")) $("#tripCntDone").textContent = "0";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-lock", title: "登录后查看我的行程",
      desc: "未登录时仅可浏览社区公开内容；登录后可创建、编辑、分享与云端同步行程。",
      actionText: "去登录", actionId: "btnTripsLogin",
    });
    grid.innerHTML = "";
    $("#btnTripsLogin")?.addEventListener("click", () => openAuthDialog("login"));
    return;
  }
  if (toolbar) toolbar.hidden = false;

  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  pager.hidden = true;
  try {
    const res = await App.api.trips.list(tripsPage, 12);
    tripsCachedItems = res.items || [];
    renderFilteredTrips();
    if (res.totalPages > 1) {
      pager.hidden = false;
      pager.innerHTML = App.ui.pagerHtml(res.page, res.totalPages, res.total);
      pager.querySelectorAll("[data-page]").forEach((btn) => btn.addEventListener("click", () => loadTrips(parseInt(btn.dataset.page, 10))));
    }
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnTripsRetry");
    $("#btnTripsRetry")?.addEventListener("click", () => loadTrips(tripsPage));
  }
}

function bindTripsToolbar() {
  $$("#tripsStatusTabs [data-trip-filter]").forEach((tab) => {
    tab.addEventListener("click", () => {
      tripsFilter = tab.dataset.tripFilter || "all";
      $$("#tripsStatusTabs [data-trip-filter]").forEach((t) => { t.classList.toggle("active", t === tab); t.setAttribute("aria-selected", String(t === tab)); });
      renderFilteredTrips();
    });
  });
  $("#tripsSearchInput")?.addEventListener("input", (e) => { tripsQuery = e.target.value.trim(); renderFilteredTrips(); });
  $("#btnTripsNew")?.addEventListener("click", () => {
    if (!requireLogin("新建行程")) return;
    initWorkspaceState(true);
    App.ui.navigate("workspace");
  });
  document.addEventListener("click", closeAllTripMenus);
}

/* ================= 收藏地点 (收藏地点.png & 手动收藏弹窗) ================= */

const FAV_CATEGORIES = ["全部", "人文古迹", "自然风光", "特色美食", "休闲娱乐"];
let favCatFilter = "全部";
let favSearchQuery = "";

function renderFavCatTabs(list) {
  const host = $("#favCatTabs");
  if (!host) return;
  host.innerHTML = FAV_CATEGORIES.map((cat) => {
    const cnt = cat === "全部" ? list.length : list.filter((f) => (f.category || "") === cat).length;
    const on = favCatFilter === cat;
    return `<button class="pill-tab num${on ? " active" : ""}" type="button" role="tab" aria-selected="${on}" data-fav-cat="${App.esc(cat)}">${App.esc(cat)} (${cnt})</button>`;
  }).join("");
  host.querySelectorAll("[data-fav-cat]").forEach((btn) => {
    btn.addEventListener("click", () => { favCatFilter = btn.dataset.favCat; renderFavs(); });
  });
}

async function renderFavs() {
  const stateBox = $("#favState");
  const grid = $("#favGrid");
  const descText = $("#favDescText");
  const toolbar = $("#favToolbar");
  const addBtn = $("#btnFavAdd");

  if (!App.state.token) {
    if (addBtn) addBtn.hidden = true;
    if (toolbar) toolbar.hidden = true;
    if (descText) descText.textContent = "未登录状态仅支持浏览公开信息；登录后可收藏、分类与管理心仪地点。";
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-lock",
      title: "登录后管理收藏地点",
      desc: "登录后即可手动添加、删除与同步个人收藏地点。",
      actionText: "去登录",
      actionId: "btnFavLoginGate",
    });
    $("#btnFavLoginGate")?.addEventListener("click", () => openAuthDialog("login"));
    return;
  }

  if (addBtn) addBtn.hidden = false;
  if (toolbar) toolbar.hidden = false;
  if (descText) descText.textContent = "已开启云端同步：你的收藏已保存到当前账号，切换设备不丢失。";

  let list;
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  try { list = await App.fav.sync(true); }
  catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnFavRetry");
    $("#btnFavRetry")?.addEventListener("click", renderFavs);
    return;
  }

  renderFavCatTabs(list);
  const q = favSearchQuery.toLowerCase();
  const shown = list.filter((f) => {
    if (favCatFilter !== "全部" && (f.category || "") !== favCatFilter) return false;
    if (q && !(String(f.name || "").toLowerCase().includes(q) || String(f.location || "").toLowerCase().includes(q) || String(f.note || "").toLowerCase().includes(q))) return false;
    return true;
  });

  stateBox.innerHTML = "";
  if (!shown.length) {
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-heart",
      title: list.length ? "当前分类或搜索下暂无地点" : "还没有收藏的地点",
      desc: list.length ? "切换分类或清空搜索关键词试试。" : "点击右上角「手动收藏」，或在行程方案中收藏心仪景点。",
      actionText: list.length ? "" : "手动收藏",
      actionId: "btnFavEmpty",
    });
    $("#btnFavEmpty")?.addEventListener("click", openFavDialog);
    return;
  }

  const extractFavCity = (f) => {
    const raw = `${f.dest || ""} ${f.location || ""}`.trim();
    const known = ["杭州", "成都", "北京", "西安", "厦门", "大理", "重庆", "上海", "广州", "深圳", "南京", "苏州", "武汉", "长沙", "青岛", "三亚", "丽江", "拉萨", "东京", "大阪", "京都"];
    for (const c of known) {
      if (raw.includes(c)) return c.endsWith("市") || ["东京", "大阪", "京都"].includes(c) ? c : `${c}市`;
    }
    const m = raw.match(/([\u4e00-\u9fa5]{2,6}市)/);
    if (m) return m[1];
    if (f.dest && f.dest.trim()) return f.dest.trim();
    return "其他城市";
  };

  const groups = new Map();
  shown.forEach((f) => {
    const city = extractFavCity(f);
    if (!groups.has(city)) groups.set(city, []);
    groups.get(city).push(f);
  });

  const renderFavCard = (f) => {
    const cover = App.covers.get("fav", f.id) || App.ui.destCover(`${f.name || ""} ${f.dest || ""} ${f.location || ""}`);
    return `<article class="fav-card-v2" data-fav-id="${App.esc(f.id)}">
      <div class="fav-media" data-act="detail"><img src="${App.esc(cover)}" alt="${App.esc(f.name)}" loading="lazy"></div>
      <div class="fav-body">
        <div class="fav-meta-top">
          <div class="fav-meta-left">
            ${f.location ? `<span><svg class="icon" style="width:12px;height:12px;vertical-align:-2px;margin-right:2px" aria-hidden="true"><use href="#i-pin"/></svg>${App.esc(f.location)}</span>` : ""}
            ${f.category ? `<span class="fav-cat-pill">${App.esc(f.category)}</span>` : ""}
          </div>
          ${f.rating != null ? `<span class="fav-rating num"><svg class="icon" style="width:12px;height:12px;fill:currentColor;vertical-align:-2px;margin-right:2px" aria-hidden="true"><use href="#i-star"/></svg>${Number(f.rating).toFixed(1)}</span>` : ""}
        </div>
        <h3 class="fav-card-title" data-act="detail" style="cursor:pointer">${App.esc(f.name)}</h3>
        <div class="fav-note-box">${f.note ? `备注：${App.esc(f.note)}` : "暂无备注，点击可查看地点详情"}</div>
        <div class="fav-foot-v2">
          <button class="fav-heart-btn" type="button" data-act="unfav" title="点击取消收藏">
            <svg class="icon" style="width:14px;height:14px" aria-hidden="true"><use href="#i-heart"/></svg> 已收藏
          </button>
          <button class="fav-join-link" type="button" data-act="plan">加入行程 ›</button>
        </div>
      </div>
    </article>`;
  };

  grid.innerHTML = Array.from(groups.entries()).map(([city, items]) => `
    <section class="fav-city-group" style="grid-column:1 / -1;margin-bottom:var(--space-6)">
      <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:var(--space-3);padding-bottom:var(--space-2);border-bottom:1px solid var(--color-border)">
        <h3 style="margin:0;font-size:var(--font-size-h3);font-weight:var(--font-weight-semibold);display:flex;align-items:center;gap:8px">
          <svg class="icon" style="width:16px;height:16px;color:var(--color-accent)" aria-hidden="true"><use href="#i-pin"/></svg>
          <span>${App.esc(city)}</span>
          <span class="fav-cat-pill num">${items.length}</span>
        </h3>
      </div>
      <div class="fav-grid-3">${items.map(renderFavCard).join("")}</div>
    </section>
  `).join("");

  grid.querySelectorAll("[data-fav-id]").forEach((card) => {
    const id = card.dataset.favId;
    const item = shown.find((x) => x.id === id);
    card.querySelectorAll("[data-act='detail']").forEach((el) => el.addEventListener("click", () => { if (item) openFavoriteDrawer(item, false); }));
    card.querySelector("[data-act='unfav']")?.addEventListener("click", async () => {
      try { await App.fav.remove(id); App.toast("已取消收藏"); renderFavs(); }
      catch (e) { App.toast(e.message, "error"); }
    });
    card.querySelector("[data-act='plan']")?.addEventListener("click", () => {
      if (item) openFavoriteDrawer(item, true);
    });
  });
}

let favDrawerMapInstance = null;
let favDrawerActiveId = null;

function mapFavCategoryToItemType(category) {
  const c = String(category || "");
  if (/美食|餐|吃/.test(c)) return "餐饮";
  if (/住|酒/.test(c)) return "住宿";
  if (/交|车|站/.test(c)) return "交通";
  return "景点";
}

function populateDrawerSlots(daysCount) {
  const slotSel = $("#favJoinSlotSelect");
  if (!slotSel) return;
  const total = Math.max(1, Number(daysCount) || 3);
  const opts = [];
  for (let d = 1; d <= total; d++) {
    opts.push(`<option value="${d}|上午">Day ${d} 上午</option>`);
    opts.push(`<option value="${d}|下午">Day ${d} 下午</option>`);
  }
  slotSel.innerHTML = opts.join("");
}

function mountFavDrawerMap(lng, lat, label) {
  const box = $("#favDrawerMap");
  if (!box) return;
  if (favDrawerMapInstance) {
    try { favDrawerMapInstance.remove(); } catch {}
    favDrawerMapInstance = null;
  }
  if (lng == null || lat == null || isNaN(Number(lng)) || isNaN(Number(lat)) || !window.L) {
    box.innerHTML = '<div class="fav-drawer-map-empty">暂无精确地理坐标</div>';
    return;
  }
  box.innerHTML = "";
  const numLng = Number(lng);
  const numLat = Number(lat);
  const map = window.L.map(box, { zoomControl: false, attributionControl: false }).setView([numLat, numLng], 14);
  favDrawerMapInstance = map;
  App.cartoonMap.addSmartTileLayer(map, numLng, numLat);
  const icon = window.L.divIcon({ className: "map-num-marker", html: '<span><svg class="icon" style="width:12px;height:12px" aria-hidden="true"><use href="#i-pin"/></svg></span>', iconSize: [24, 24], iconAnchor: [12, 12] });
  window.L.marker([numLat, numLng], { icon }).addTo(map).bindPopup(`<b>${App.esc(label)}</b>`);
  setTimeout(() => { try { map.invalidateSize(); } catch {} }, 60);
}

function closeFavoriteDrawer() {
  const drawer = $("#favDrawer");
  const backdrop = $("#favDrawerBackdrop");
  if (!drawer || drawer.hidden) return;
  drawer.classList.remove("open");
  if (favDrawerMapInstance) {
    try { favDrawerMapInstance.remove(); } catch {}
    favDrawerMapInstance = null;
  }
  favDrawerActiveId = null;
  setTimeout(() => {
    if (!drawer.classList.contains("open")) {
      drawer.hidden = true;
      if (backdrop) backdrop.hidden = true;
    }
  }, 110);
}

async function openFavoriteDrawer(fav, focusJoin = false) {
  if (!fav) return;
  if (!requireLogin("查看与编辑收藏地点")) return;
  const drawer = $("#favDrawer");
  const backdrop = $("#favDrawerBackdrop");
  const host = $("#favDrawerHost");
  if (!drawer || !host) return;
  favDrawerActiveId = fav.id;
  if (backdrop) backdrop.hidden = false;
  drawer.hidden = false;
  requestAnimationFrame(() => drawer.classList.add("open"));

  host.innerHTML = App.ui.renderFavoriteDrawer(fav, [], null);
  $("#btnFavDrawerClose")?.addEventListener("click", closeFavoriteDrawer);

  try {
    const [tripsPage, geoRes] = await Promise.all([
      App.api.trips.list(1, 30).catch(() => ({ items: [] })),
      (fav.lng == null || fav.lat == null) && (fav.name || fav.location)
        ? App.api.info.geo(`${fav.dest || ""} ${fav.name}`.trim()).catch(() => null)
        : Promise.resolve(null),
    ]);
    if (favDrawerActiveId !== fav.id) return;
    const trips = (tripsPage && tripsPage.items) || [];
    const resolvedLng = fav.lng ?? geoRes?.lng ?? null;
    const resolvedLat = fav.lat ?? geoRes?.lat ?? null;

    host.innerHTML = App.ui.renderFavoriteDrawer(fav, trips, geoRes);
    mountFavDrawerMap(resolvedLng, resolvedLat, fav.name);

    $("#btnFavDrawerClose")?.addEventListener("click", closeFavoriteDrawer);
    $("#btnFavDrawerHeart")?.addEventListener("click", async () => {
      try {
        await App.fav.remove(fav.id);
        App.toast("已取消收藏");
        closeFavoriteDrawer();
        renderFavs();
      } catch (e) { App.toast(e.message, "error"); }
    });
    $("#btnFavDrawerSaveNote")?.addEventListener("click", async () => {
      const noteVal = ($("#favDrawerNote")?.value || "").trim();
      const btn = $("#btnFavDrawerSaveNote");
      if (btn) btn.disabled = true;
      try {
        const updated = await App.fav.update(fav.id, { note: noteVal });
        fav.note = updated?.note ?? noteVal;
        renderFavs();
        App.toast("备注已保存", "success");
      } catch (e) { App.toast(e.message, "error"); }
      finally { if (btn) btn.disabled = false; }
    });

    const tripSel = $("#favJoinTripSelect");
    if (tripSel && App.state.tripId && trips.some((t) => t.id === App.state.tripId)) {
      tripSel.value = App.state.tripId;
      const opt = tripSel.selectedOptions[0];
      if (opt) populateDrawerSlots(opt.dataset.days);
    }
    tripSel?.addEventListener("change", () => {
      const opt = tripSel.selectedOptions[0];
      if (opt) populateDrawerSlots(opt.dataset.days);
    });
    if (focusJoin && tripSel) setTimeout(() => tripSel.focus(), 80);

    $("#btnFavJoinConfirm")?.addEventListener("click", async () => {
      const tripId = $("#favJoinTripSelect")?.value;
      const slotRaw = $("#favJoinSlotSelect")?.value || "1|上午";
      if (!tripId) { App.toast("暂无可加入的行程，请先创建行程", "error"); return; }
      const [dayStr, slot] = slotRaw.split("|");
      const dayIndex = parseInt(dayStr, 10) || 1;
      const btn = $("#btnFavJoinConfirm");
      btn.disabled = true;
      try {
        const updatedDetail = await App.api.trips.appendItem(tripId, {
          dayIndex,
          slot,
          title: fav.name,
          type: mapFavCategoryToItemType(fav.category),
          location: fav.location || fav.dest || fav.name,
          description: ($("#favDrawerNote")?.value || fav.note || "").trim() || `${fav.category || "精选"}地点打卡`,
          tip: fav.openingHours ? `开放时间：${fav.openingHours}` : "",
          lng: resolvedLng,
          lat: resolvedLat,
        });
        if (App.state.tripId === tripId && updatedDetail?.plan) {
          setCurrentTrip(tripId, updatedDetail.plan, null, updatedDetail);
          if (App.ui.currentRoute() === "plan") {
            App.ui.renderPlanPage(updatedDetail.plan, tripId);
            switchPlanMode(activePlanMode);
          }
        }
        App.toast(`已将「${fav.name}」加入 Day ${dayIndex} ${slot}`, "success");
        closeFavoriteDrawer();
      } catch (e) { App.toast("加入失败：" + e.message, "error"); }
      finally { btn.disabled = false; }
    });
  } catch (e) {
    host.innerHTML = `<div style="padding:var(--space-6)">${App.ui.errorState(e.message, "btnFavDrawerRetry")}</div>`;
    $("#btnFavDrawerRetry")?.addEventListener("click", () => openFavoriteDrawer(fav, focusJoin));
  }
}

function bindFavoriteDrawer() {
  $("#favDrawerBackdrop")?.addEventListener("click", closeFavoriteDrawer);
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && !$("#favDrawer")?.hidden) closeFavoriteDrawer();
  });
}

function openFavDialog() {
  if (!requireLogin("添加收藏地点")) return;
  $("#favName").value = "";
  $("#favLoc").value = "";
  $("#favNote").value = "";
  $("#favCategory").value = "人文古迹";
  $("#favRating").value = "4.8";
  $$("#favTagPicker .tag-pick-chip").forEach((c) => c.setAttribute("aria-pressed", "false"));
  if ($("#favImageInput")) $("#favImageInput").value = "";
  if ($("#favImagePreview")) $("#favImagePreview").src = "";
  if ($("#favImagePreviewWrap")) $("#favImagePreviewWrap").hidden = true;
  $("#favDialog").showModal();
}

function bindFavorites() {
  $("#btnFavAdd").addEventListener("click", openFavDialog);
  $("#btnFavCancel").addEventListener("click", () => $("#favDialog").close());
  $("#btnFavCloseX").addEventListener("click", () => $("#favDialog").close());
  $("#btnFavUploadImg")?.addEventListener("click", () => $("#favImageInput")?.click());
  $("#favImageInput")?.addEventListener("change", (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      if ($("#favImagePreview")) $("#favImagePreview").src = String(reader.result || "");
      if ($("#favImagePreviewWrap")) $("#favImagePreviewWrap").hidden = false;
    };
    reader.readAsDataURL(file);
  });
  $("#btnFavRemoveImg")?.addEventListener("click", () => {
    if ($("#favImageInput")) $("#favImageInput").value = "";
    if ($("#favImagePreview")) $("#favImagePreview").src = "";
    if ($("#favImagePreviewWrap")) $("#favImagePreviewWrap").hidden = true;
  });
  $("#favSearchInput")?.addEventListener("input", (e) => { favSearchQuery = e.target.value.trim(); renderFavs(); });
  $$("#favTagPicker .tag-pick-chip").forEach((chip) => {
    chip.addEventListener("click", () => chip.setAttribute("aria-pressed", String(chip.getAttribute("aria-pressed") !== "true")));
  });
  $("#favForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!requireLogin("添加收藏地点")) return;
    const name = $("#favName").value.trim();
    if (!name) { App.toast("请填写地点名称", "error"); $("#favName").focus(); return; }
    const loc = $("#favLoc").value.trim();
    const tags = $$("#favTagPicker .tag-pick-chip[aria-pressed='true']").map((c) => c.dataset.tag);
    try {
      const ok = await App.fav.add({
        name,
        location: loc,
        dest: loc.split(/[·\s市]/)[0] || "",
        note: $("#favNote").value.trim(),
        category: $("#favCategory").value,
        rating: $("#favRating").value ? Number($("#favRating").value) : null,
        tags,
      });
      App.toast(ok ? "已保存地点" : "该地点已在收藏中", ok ? "success" : "default");
      $("#favDialog").close();
      renderFavs();
    } catch (err) { App.toast(err.message, "error"); }
  });
}

/* ================= 个人主页 / 设置 / 我的帖子 ================= */

let activeProfileTab = "posts";
let myPostFilter = "all";
let profDraftAvatarUrl = "";
let profPendingAvatarFile = null;
let editingPostId = null;

async function loadMyProfile() {
  if (!App.state.token || !App.state.securityConfigured) { renderSettingsAuth(); return; }
  try {
    const prof = await App.api.profile.me();
    applyProfileData(prof);
    updateUserChip(App.state.username);
    renderSettingsAuth();
  } catch { /* 保持缓存 */ }
}

function renderSettingsAuth() {
  const box = $("#settingsAuth");
  const newPostBtn = $("#btnMyNewPost");
  if (!box) return;
  if (App.state.username) {
    const display = App.state.displayName || App.state.username;
    const intro = App.state.signature || App.state.bio || "热爱自然风光与城市漫步，记录每一次出发。";
    box.innerHTML = `<div class="profile-hero">
      <button id="btnQuickAvatar" class="profile-avatar-btn" type="button" title="点击编辑头像与资料" aria-label="编辑头像与资料">
        <span class="account-avatar profile-avatar-lg">${App.ui.avatarInner(App.state.avatarUrl, display)}</span>
        <span class="profile-avatar-badge" aria-hidden="true"><svg class="icon"><use href="#i-camera"/></svg></span>
      </button>
      <div class="profile-main">
        <div class="profile-name-row">
          <h2 class="profile-name">${App.esc(display)}</h2>
          ${App.state.banned ? `<span class="fav-cat-pill danger-text" role="status" style="background:var(--color-status-danger-bg);color:var(--color-status-danger);border:1px solid var(--color-status-danger)">${App.state.bannedUntil ? `账号已被封禁 · 解封日期 ${App.esc(App.state.bannedUntil)}` : "账号已被永久封禁"}</span>` : ""}
        </div>
        <span class="profile-username">@${App.esc(App.state.username)}</span>
        <p class="profile-bio${(App.state.signature || App.state.bio) ? "" : " empty"}">${App.esc(intro)}</p>
        <div class="profile-stats-row num">
          <span class="profile-stat"><strong>${App.esc(App.state.tripCount || 0)}</strong>我的行程</span>
          <span class="profile-stat-dot">·</span>
          <span class="profile-stat"><strong>${App.esc(App.state.favoriteCount || 0)}</strong>收藏地点</span>
          <span class="profile-stat-dot">·</span>
          <span class="profile-stat"><strong>${App.esc(App.state.postCount || 0)}</strong>发布的帖子</span>
        </div>
      </div>
      <div class="profile-actions">
        <button id="btnEditProfile" class="btn primary small" type="button">编辑资料</button>
      </div>
    </div>`;
    $("#btnQuickAvatar").addEventListener("click", openProfileDialog);
    $("#btnEditProfile").addEventListener("click", openProfileDialog);
    if (newPostBtn) newPostBtn.hidden = false;
  } else {
    box.innerHTML = `<div class="account-row">
      <span class="account-avatar guest"><svg class="icon" aria-hidden="true"><use href="#i-user"/></svg></span>
      <div class="account-info">
        <div class="account-name">未登录</div>
        <div class="account-sub">登录后可云端保存行程、收藏地点并发布旅行攻略贴。</div>
      </div>
      <button id="btnOpenAuth" class="btn primary small" type="button">登录 / 注册</button>
    </div>`;
    $("#btnOpenAuth").addEventListener("click", () => openAuthDialog("login"));
    if (newPostBtn) newPostBtn.hidden = true;
  }
  switchProfileTab(activeProfileTab, false);
}

function switchProfileTab(tab = "posts", shouldLoad = true) {
  activeProfileTab = ["posts", "trips", "favorites"].includes(tab) ? tab : "posts";
  $$("#profileMainTabs [data-profile-tab]").forEach((btn) => {
    const on = btn.dataset.profileTab === activeProfileTab;
    btn.classList.toggle("active", on);
    btn.setAttribute("aria-selected", String(on));
  });
  const panels = {
    posts: "#profileTabPosts",
    trips: "#profileTabTrips",
    favorites: "#profileTabFavs",
  };
  Object.entries(panels).forEach(([key, sel]) => {
    const el = $(sel);
    if (el) el.hidden = key !== activeProfileTab;
  });
  const actionBtn = $("#btnMyNewPost");
  if (actionBtn) {
    const labelMap = { posts: "发布帖子", trips: "新建规划", favorites: "手动收藏" };
    const text = labelMap[activeProfileTab] || "发布帖子";
    actionBtn.innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg> ${text}`;
  }
  if (!shouldLoad) return;
  if (activeProfileTab === "posts") loadMyPosts();
  else if (activeProfileTab === "trips") loadMyProfileTrips();
  else if (activeProfileTab === "favorites") loadMyProfileFavs();
}

function updateProfileAvatarPreview(srcUrl) {
  const preview = $("#profAvatarPreview");
  const name = $("#profNickname")?.value.trim() || App.state.username || "U";
  if (preview) preview.innerHTML = `<div class="account-avatar profile-avatar-lg">${App.ui.avatarInner(srcUrl, name)}</div>`;
  $$("#profPresetRow .prof-preset-btn").forEach((b) => b.classList.toggle("active", !!srcUrl && b.dataset.avatar === srcUrl));
}

function openProfileDialog() {
  if (!App.state.token) { openAuthDialog("login"); return; }
  profPendingAvatarFile = null;
  profDraftAvatarUrl = App.state.avatarUrl || "";
  $("#profAvatarFile").value = "";
  $("#profNickname").value = App.state.nickname || "";
  $("#profSignature").value = App.state.signature || "";
  $("#profBio").value = App.state.bio || "";
  App.setHint($("#profHint"), "", null);
  updateProfileAvatarPreview(profDraftAvatarUrl);
  $("#profileDialog").showModal();
}

async function doProfileSubmit(e) {
  e.preventDefault();
  const btn = $("#btnProfSave");
  const hint = $("#profHint");
  btn.disabled = true;
  App.setHint(hint, "正在保存资料…", null);
  try {
    let avatarToSave = profDraftAvatarUrl;
    if (profPendingAvatarFile) {
      const upRes = await App.api.profile.uploadAvatar(profPendingAvatarFile);
      avatarToSave = upRes.avatarUrl || "";
      profPendingAvatarFile = null;
    }
    const updated = await App.api.profile.update({
      nickname: $("#profNickname").value.trim(),
      avatarUrl: avatarToSave,
      signature: $("#profSignature").value.trim(),
      bio: $("#profBio").value.trim(),
    });
    applyProfileData(updated);
    updateUserChip(App.state.username);
    renderSettingsAuth();
    $("#profileDialog").close();
    App.toast("个人资料已更新", "success");
    if (App.ui.currentRoute() === "settings") loadMyPosts();
    if (App.ui.currentRoute() === "community") loadCommunity();
  } catch (err) { App.setHint(hint, err.message, "error"); }
  finally { btn.disabled = false; }
}

async function loadMyPosts() {
  const stateBox = $("#myPostsState");
  const grid = $("#myPostsGrid");
  const filterTabs = $("#myPostsTabs");
  if (!stateBox || !grid) return;
  if (!App.state.token) {
    if (filterTabs) filterTabs.hidden = true;
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-lock",
      title: "登录后查看个人发布",
      desc: "登录后可在此管理你发布的旅行攻略帖子与行程规划。",
      actionText: "去登录",
      actionId: "btnProfPostsLogin",
    });
    $("#btnProfPostsLogin")?.addEventListener("click", () => openAuthDialog("login"));
    return;
  }
  if (filterTabs) filterTabs.hidden = false;
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  try {
    const res = await App.api.posts.minePaged(myPostFilter, 1, 20);
    const posts = res.items || [];
    stateBox.innerHTML = "";
    if (!posts.length) {
      stateBox.innerHTML = App.ui.emptyState({
        icon: "i-edit",
        title: myPostFilter === "all" ? "还没有发布过帖子或旅行规划" : "该分类下暂无帖子",
        desc: "写下你的旅行心得，或将已保存的行程分享给大家。",
        actionText: "发布旅行规划",
        actionId: "btnEmptyNewPost",
      });
      $("#btnEmptyNewPost")?.addEventListener("click", () => openPostDialog());
      return;
    }
    grid.innerHTML = posts.map((p) => App.ui.postCard(p, { manageable: true, profileMode: true })).join("");
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnMyPostsRetry");
    $("#btnMyPostsRetry")?.addEventListener("click", loadMyPosts);
  }
}

async function loadMyProfileTrips() {
  const stateBox = $("#myProfileTripsState");
  const grid = $("#myProfileTripsGrid");
  if (!stateBox || !grid) return;
  if (!App.state.token) {
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-lock",
      title: "登录后查看我的行程",
      desc: "登录后可管理已规划保存的旅行方案与消费明细。",
      actionText: "去登录",
      actionId: "btnProfTripsLogin",
    });
    $("#btnProfTripsLogin")?.addEventListener("click", () => openAuthDialog("login"));
    return;
  }
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  try {
    const res = await App.api.trips.list(1, 24);
    const items = (res && res.items) || [];
    stateBox.innerHTML = "";
    if (!items.length) {
      stateBox.innerHTML = App.ui.emptyState({
        icon: "i-calendar",
        title: "还没有保存的行程",
        desc: "前往「AI 智能规划」生成专属旅行方案并保存。",
        actionText: "去智能规划",
        actionRoute: "workspace",
      });
      return;
    }
    grid.innerHTML = items.map(tripCardHtml).join("");
    bindTripCardEvents(grid);
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnProfTripsRetry");
    $("#btnProfTripsRetry")?.addEventListener("click", loadMyProfileTrips);
  }
}

async function loadMyProfileFavs() {
  const stateBox = $("#myProfileFavsState");
  const grid = $("#myProfileFavsGrid");
  if (!stateBox || !grid) return;
  if (!App.state.token) {
    grid.innerHTML = "";
    stateBox.innerHTML = App.ui.emptyState({
      icon: "i-lock",
      title: "登录后查看收藏地点",
      desc: "登录后可集中管理收藏的景点、餐厅与加入行程快捷操作。",
      actionText: "去登录",
      actionId: "btnProfFavsLogin",
    });
    $("#btnProfFavsLogin")?.addEventListener("click", () => openAuthDialog("login"));
    return;
  }
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  try {
    const list = await App.fav.list();
    stateBox.innerHTML = "";
    if (!list.length) {
      stateBox.innerHTML = App.ui.emptyState({
        icon: "i-heart",
        title: "还没有收藏任何地点",
        desc: "在城市攻略或行程时间轴中点击星标即可收藏。",
        actionText: "去收藏地点页",
        actionRoute: "favorites",
      });
      return;
    }
    grid.innerHTML = list.map((f) => {
      const cover = App.ui.destCover(f.dest || f.location || f.name);
      const cat = f.category || "景点";
      const rating = f.rating != null ? Number(f.rating).toFixed(1) : "4.8";
      return `<article class="fav-card-v2" data-fav-id="${App.esc(f.id)}">
        <div class="fav-media" data-act="detail"><img src="${App.esc(cover)}" alt="${App.esc(f.name)}" loading="lazy"></div>
        <div class="fav-body">
          <div class="fav-meta-top">
            <div class="fav-meta-left">
              <span class="fav-cat-pill">${App.esc(cat)}</span>
              <span>${App.esc(f.dest || (f.location || "").split(/[·\s]/)[0] || "精选")}</span>
            </div>
            <span class="fav-rating num"><svg class="icon" style="width:12px;height:12px;fill:currentColor;vertical-align:-1px;margin-right:2px" aria-hidden="true"><use href="#i-star"/></svg>${App.esc(rating)}</span>
          </div>
          <h3 class="fav-card-title" data-act="detail" style="cursor:pointer">${App.esc(f.name)}</h3>
          <div class="fav-note-box">${f.note ? `备注：${App.esc(f.note)}` : "暂无备注，点击可查看地点详情"}</div>
          <div class="fav-foot-v2">
            <button class="fav-heart-btn" type="button" data-act="unfav" title="点击取消收藏">
              <svg class="icon" style="width:14px;height:14px" aria-hidden="true"><use href="#i-heart"/></svg> 已收藏
            </button>
            <button class="fav-join-link" type="button" data-act="plan">加入行程 ›</button>
          </div>
        </div>
      </article>`;
    }).join("");
    grid.querySelectorAll("[data-fav-id]").forEach((card) => {
      const id = card.dataset.favId;
      const item = list.find((x) => x.id === id);
      card.querySelectorAll("[data-act='detail']").forEach((el) => el.addEventListener("click", () => { if (item) openFavoriteDrawer(item, false); }));
      card.querySelector("[data-act='unfav']")?.addEventListener("click", async () => {
        try { await App.fav.remove(id); App.toast("已取消收藏"); loadMyProfileFavs(); }
        catch (e) { App.toast(e.message, "error"); }
      });
      card.querySelector("[data-act='plan']")?.addEventListener("click", () => {
        if (item) openFavoriteDrawer(item, true);
      });
    });
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnProfFavsRetry");
    $("#btnProfFavsRetry")?.addEventListener("click", loadMyProfileFavs);
  }
}

/* ================= 旅行社区 (旅游社区.png & 发布帖子弹窗) ================= */

let commSearchQuery = "";
let commFilterDest = "";
let commPage = 1;

async function loadCommunity(page = commPage) {
  commPage = Math.max(1, page);
  const stateBox = $("#commState");
  const grid = $("#commGrid");
  const pager = $("#commPager");
  if (!stateBox || !grid) return;
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  if (pager) pager.hidden = true;
  try {
    const res = await App.api.posts.listPaged(commSearchQuery, commFilterDest, commPage, 12);
    const posts = res.items || [];
    stateBox.innerHTML = "";
    if (!posts.length) {
      stateBox.innerHTML = App.ui.emptyState({
        icon: "i-globe",
        title: (commSearchQuery || commFilterDest) ? "没有找到匹配的旅行帖子" : "社区还没有公开的旅行规划贴",
        desc: "来分享第一份目的地攻略或你的专属旅行路线吧。",
        actionText: "发布规划贴",
        actionId: "btnCommEmptyPost",
      });
      $("#btnCommEmptyPost")?.addEventListener("click", () => openPostDialog());
      return;
    }
    grid.innerHTML = posts.map((p) => App.ui.postCard(p, { manageable: false })).join("");
    posts.forEach((p) => {
      const dest = p.destination || p.tripPlan?.destination || "";
      if (!p.id || !dest) return;
      const hasRealImg = (Array.isArray(p.images) && p.images.some((u) => u && !String(u).includes("banner-hero")))
        || (App.covers.get("post", p.id) && !String(App.covers.get("post", p.id)).includes("banner-hero"));
      if (hasRealImg) return;
      const fb = App.ui.destCover(dest);
      if (fb && !fb.includes("banner-hero")) return;
      fetch(`/api/info/poi-image?keyword=${encodeURIComponent(dest)}`)
        .then((r) => (r.ok ? r.json() : null))
        .then((d) => {
          if (!d?.url) return;
          App.covers.set("post", p.id, d.url);
          const card = grid.querySelector(`[data-post-id="${CSS.escape(p.id)}"]`);
          const img = card?.querySelector(".post-card-cover img");
          if (img) img.src = d.url;
        })
        .catch(() => {});
    });
    if (pager && res.totalPages > 1) {
      pager.hidden = false;
      pager.innerHTML = App.ui.pagerHtml(res.page, res.totalPages, res.total);
      pager.querySelectorAll("[data-page]").forEach((btn) => btn.addEventListener("click", () => loadCommunity(parseInt(btn.dataset.page, 10))));
    }
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnCommRetry");
    $("#btnCommRetry")?.addEventListener("click", () => loadCommunity(commPage));
  }
}

async function populateTripSelect(selectedTripId, fallbackTitle) {
  const sel = $("#postTripId");
  const badge = $("#postTripLinkedBadge");
  if (!sel) return;
  sel.innerHTML = '<option value="">正在加载我的行程…</option>';
  try {
    const res = await App.api.trips.list(1, 50);
    const trips = res.items || [];
    let opts = '<option value="">不附带结构化行程（纯游记心得）</option>';
    let matched = false;
    trips.forEach((t) => {
      const label = `${t.title || t.destination + "行程"}（${t.days}天${t.days > 1 ? (t.days - 1) + "晚" : ""}）`;
      const isSel = selectedTripId && t.id === selectedTripId;
      if (isSel) matched = true;
      opts += `<option value="${App.esc(t.id)}" data-dest="${App.esc(t.destination || "")}"${isSel ? " selected" : ""}>${App.esc(label)}</option>`;
    });
    if (selectedTripId && !matched) {
      opts += `<option value="${App.esc(selectedTripId)}" selected>${App.esc(fallbackTitle || selectedTripId)}</option>`;
    }
    sel.innerHTML = opts;
  } catch {
    sel.innerHTML = '<option value="">不附带结构化行程（纯游记心得）</option>';
  }
  if (badge) badge.hidden = !sel.value;
}

let postDraftImages = [];
let postDraftCoverIdx = 0;

function renderPostImageGallery() {
  const wrap = $("#postImagePreviewWrap");
  if (!wrap) return;
  if (!postDraftImages.length) {
    wrap.hidden = true;
    wrap.innerHTML = "";
    return;
  }
  if (postDraftCoverIdx >= postDraftImages.length) postDraftCoverIdx = 0;
  wrap.hidden = false;
  wrap.innerHTML = postDraftImages.map((src, idx) => {
    const isCover = idx === postDraftCoverIdx;
    return `<div style="position:relative;width:64px;height:48px;border-radius:var(--radius-sm);overflow:hidden;border:2px solid ${isCover ? "var(--color-accent)" : "var(--color-border)"};cursor:pointer" data-post-img-idx="${idx}" title="${isCover ? "当前封面" : "点击设为封面"}">
      <img src="${src}" alt="配图 ${idx + 1}" style="width:100%;height:100%;object-fit:cover;display:block">
      ${isCover ? `<span style="position:absolute;left:2px;bottom:2px;font-size:10px;line-height:1;padding:2px 4px;border-radius:var(--radius-sm);background:var(--color-accent);color:var(--color-on-accent)">封面</span>` : ""}
      <button type="button" data-post-img-del="${idx}" aria-label="移除图片" style="position:absolute;right:2px;top:2px;width:16px;height:16px;border-radius:999px;border:none;background:var(--color-surface);color:var(--color-text);font-size:11px;line-height:1;cursor:pointer;display:flex;align-items:center;justify-content:center">×</button>
    </div>`;
  }).join("");
  wrap.querySelectorAll("[data-post-img-del]").forEach((btn) => {
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      const idx = Number(btn.dataset.postImgDel);
      postDraftImages.splice(idx, 1);
      if (postDraftCoverIdx === idx) postDraftCoverIdx = 0;
      else if (postDraftCoverIdx > idx) postDraftCoverIdx -= 1;
      renderPostImageGallery();
    });
  });
  wrap.querySelectorAll("[data-post-img-idx]").forEach((card) => {
    card.addEventListener("click", () => {
      postDraftCoverIdx = Number(card.dataset.postImgIdx) || 0;
      renderPostImageGallery();
    });
  });
}

async function openPostDialog(opts = {}) {
  if (!requireLogin("发布或编辑帖子")) return;
  const post = opts.post || null;
  editingPostId = post ? post.id : null;
  $("#postDialogTitle").textContent = post ? "编辑旅行帖子" : "发布旅行规划贴";
  $("#btnPostSave").textContent = post ? "保存修改" : "发布帖子";
  $("#postTitle").value = post ? (post.title || "") : (opts.suggestedTitle || "");
  $("#postDest").value = post ? (post.destination || "") : (opts.destination || "");
  $("#postVisibility").value = post ? (post.visibility || "PUBLIC") : "PUBLIC";
  $("#postContent").value = post ? (post.content || "") : "";
  $("#postCharCount").textContent = String($("#postContent").value.length);
  postDraftImages = [];
  postDraftCoverIdx = 0;
  if (Array.isArray(post?.images) && post.images.length) {
    postDraftImages = post.images.filter(Boolean).slice(0, 9);
  } else if (post?.id) {
    const existingCover = App.covers.get("post", post.id);
    if (existingCover) postDraftImages = [existingCover];
  }
  if ($("#postImageInput")) $("#postImageInput").value = "";
  renderPostImageGallery();
  App.setHint($("#postHint"), "", null);

  const targetTripId = post ? (post.tripId || "") : (opts.tripId || "");
  if ($("#postTripId")) $("#postTripId").value = targetTripId;
  $("#postDialog").showModal();
}

async function doPostSubmit(e) {
  e.preventDefault();
  const title = $("#postTitle").value.trim();
  const destination = $("#postDest").value.trim();
  const tripId = $("#postTripId").value.trim();
  const visibility = $("#postVisibility").value;
  const content = $("#postContent").value.trim();
  const hint = $("#postHint");
  if (!title) { App.setHint(hint, "请填写帖子标题", "error"); $("#postTitle").focus(); return; }
  if (!content) { App.setHint(hint, "请填写游记正文或路线心得", "error"); $("#postContent").focus(); return; }

  const btn = $("#btnPostSave");
  btn.disabled = true;
  App.setHint(hint, editingPostId ? "正在保存修改…" : "正在发布…", null);
  try {
    const coverImg = postDraftImages[postDraftCoverIdx];
    const orderedImages = coverImg
      ? [coverImg, ...postDraftImages.filter((_, idx) => idx !== postDraftCoverIdx)]
      : [...postDraftImages];
    if (!orderedImages.length && tripId) {
      let tripCover = App.covers.get("trip", tripId) || App.ui.destCover(destination || title);
      if ((!tripCover || String(tripCover).includes("banner-hero")) && destination) {
        try {
          const r = await fetch(`/api/info/poi-image?keyword=${encodeURIComponent(destination)}`);
          if (r.ok) {
            const d = await r.json();
            if (d?.url) {
              tripCover = d.url;
              App.covers.set("trip", tripId, d.url);
            }
          }
        } catch {}
      }
      if (tripCover && !String(tripCover).includes("banner-hero")) orderedImages.push(tripCover);
    }
    const body = { title, destination, content, tripId, visibility, images: orderedImages };
    let savedPost = null;
    if (editingPostId) { savedPost = await App.api.posts.update(editingPostId, body); App.toast("帖子已更新", "success"); }
    else { savedPost = await App.api.posts.create(body); App.toast("帖子已发布", "success"); }
    const imgSrc = orderedImages[0] || "";
    if (savedPost?.id && imgSrc) App.covers.set("post", savedPost.id, imgSrc);
    $("#postDialog").close();
    if (App.ui.currentRoute() === "settings") { loadMyProfile(); loadMyPosts(); }
    else if (App.ui.currentRoute() === "community") loadCommunity(1);
    else if (App.ui.currentRoute() === "post-detail" && editingPostId) loadPostDetailPage(editingPostId);
    else if (App.state.token) loadMyProfile();
  } catch (err) { App.setHint(hint, err.message, "error"); }
  finally { btn.disabled = false; }
}

async function loadPostDetailPage(postId) {
  const host = $("#postPageHost");
  if (!host) return;
  if (!postId) { App.ui.navigate("community"); return; }
  host.innerHTML = App.ui.loadingState("正在加载攻略详情…");
  try {
    const [post, comments] = await Promise.all([
      App.api.posts.detail(postId),
      App.api.posts.comments(postId).catch(() => []),
    ]);
    let currentComments = Array.isArray(comments) ? comments : [];
    const paint = () => {
      host.innerHTML = App.ui.renderPostPage(post, currentComments);
      bindPostPageHandlers(post, currentComments, paint, postId);
    };
    paint();
  } catch (e) {
    host.innerHTML = App.ui.errorState(e.message || "加载帖子详情失败", "btnPostPageRetry");
    $("#btnPostPageRetry")?.addEventListener("click", () => loadPostDetailPage(postId));
  }
}

function bindPostPageHandlers(post, currentComments, repaint, postId) {
  const host = $("#postPageHost");
  if (!host) return;
  $("#btnPostPageBack")?.addEventListener("click", () => App.ui.navigate("community"));

  const galleryImages = Array.isArray(post.images) && post.images.length
    ? post.images.filter(Boolean)
    : [App.covers.get("post", post.id) || App.ui.destCover(post.destination || post.title)].filter(Boolean);
  let galleryIdx = 0;
  const mainImg = $("#postGalleryMainImg");
  const counterEl = $("#postGalleryCounter");
  const setGalleryIdx = (next) => {
    if (!galleryImages.length) return;
    galleryIdx = (next + galleryImages.length) % galleryImages.length;
    if (mainImg) mainImg.src = galleryImages[galleryIdx];
    if (counterEl) counterEl.textContent = `${galleryIdx + 1} / ${galleryImages.length}`;
    host.querySelectorAll("[data-gallery-thumb]").forEach((b) => {
      const active = Number(b.dataset.galleryThumb) === galleryIdx;
      b.classList.toggle("active", active);
    });
    host.querySelectorAll("[data-gallery-dot]").forEach((d) => {
      const active = Number(d.dataset.galleryDot) === galleryIdx;
      d.classList.toggle("active", active);
      d.setAttribute("aria-selected", active ? "true" : "false");
    });
  };
  host.querySelector("[data-gallery-prev]")?.addEventListener("click", () => setGalleryIdx(galleryIdx - 1));
  host.querySelector("[data-gallery-next]")?.addEventListener("click", () => setGalleryIdx(galleryIdx + 1));
  host.querySelectorAll("[data-gallery-thumb]").forEach((b) => {
    b.addEventListener("click", () => setGalleryIdx(Number(b.dataset.galleryThumb) || 0));
  });
  host.querySelectorAll("[data-gallery-dot]").forEach((d) => {
    d.addEventListener("click", () => setGalleryIdx(Number(d.dataset.galleryDot) || 0));
  });
  const galleryWrap = host.querySelector("[data-post-gallery-wrap]");
  if (galleryWrap && galleryImages.length > 1) {
    let touchStartX = 0;
    galleryWrap.addEventListener("touchstart", (e) => { touchStartX = e.changedTouches[0]?.clientX || 0; }, { passive: true });
    galleryWrap.addEventListener("touchend", (e) => {
      const dx = (e.changedTouches[0]?.clientX || 0) - touchStartX;
      if (Math.abs(dx) > 40) setGalleryIdx(galleryIdx + (dx < 0 ? 1 : -1));
    }, { passive: true });
  }
  mainImg?.addEventListener("click", () => {
    if (!galleryImages.length) return;
    let dlg = $("#postLightboxDialog");
    if (!dlg) {
      dlg = document.createElement("dialog");
      dlg.id = "postLightboxDialog";
      dlg.className = "post-lightbox";
      dlg.innerHTML = `<div class="post-lightbox-head">
        <span id="lightboxCounter" class="num hint"></span>
        <button id="btnLightboxClose" type="button" class="icon-btn" aria-label="关闭大图">×</button>
      </div>
      <div class="post-lightbox-stage">
        <button id="btnLightboxPrev" type="button" class="post-gallery-nav prev" aria-label="上一张">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="15 18 9 12 15 6"/></svg>
        </button>
        <img id="lightboxImg" alt="放大预览">
        <button id="btnLightboxNext" type="button" class="post-gallery-nav next" aria-label="下一张">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="9 18 15 12 9 6"/></svg>
        </button>
      </div>`;
      document.body.appendChild(dlg);
      $("#btnLightboxClose")?.addEventListener("click", () => dlg.close());
      dlg.addEventListener("click", (ev) => { if (ev.target === dlg) dlg.close(); });
    }
    const syncLightbox = () => {
      const lbImg = $("#lightboxImg");
      const lbCounter = $("#lightboxCounter");
      const prevBtn = $("#btnLightboxPrev");
      const nextBtn = $("#btnLightboxNext");
      if (lbImg) lbImg.src = galleryImages[galleryIdx];
      if (lbCounter) lbCounter.textContent = `${galleryIdx + 1} / ${galleryImages.length}`;
      if (prevBtn) prevBtn.hidden = galleryImages.length <= 1;
      if (nextBtn) nextBtn.hidden = galleryImages.length <= 1;
    };
    $("#btnLightboxPrev").onclick = () => { setGalleryIdx(galleryIdx - 1); syncLightbox(); };
    $("#btnLightboxNext").onclick = () => { setGalleryIdx(galleryIdx + 1); syncLightbox(); };
    syncLightbox();
    dlg.showModal();
  });
  host.querySelectorAll("[data-open-author]").forEach((btn) => {
    btn.addEventListener("click", () => openAuthorProfile(btn.dataset.openAuthor));
  });

  $("#btnPostPageLike")?.addEventListener("click", async () => {
    if (!requireLogin("点赞帖子")) return;
    try {
      const res = await App.api.posts.toggleLike(post.id);
      post.likedByMe = !!res.liked;
      post.likesCount = res.likesCount;
      const btn = $("#btnPostPageLike");
      btn?.classList.toggle("active-like", !!res.liked);
      const span = btn?.querySelector("span");
      if (span) span.textContent = String(res.likesCount ?? 0);
      syncPostLikeInLists(post.id, res.liked, res.likesCount);
    } catch (e) { App.toast(e.message, "error"); }
  });

  $("#btnPostPageFav")?.addEventListener("click", async () => {
    if (!requireLogin("收藏攻略")) return;
    try {
      const res = await App.api.posts.toggleFavorite(post.id);
      post.favoritedByMe = !!res.favorited;
      const btn = $("#btnPostPageFav");
      btn?.classList.toggle("active-fav", !!res.favorited);
      const span = btn?.querySelector("span");
      if (span) span.textContent = res.favorited ? "已收藏" : "收藏";
      App.toast(res.favorited ? "已收藏该攻略" : "已取消攻略收藏");
    } catch (e) { App.toast(e.message, "error"); }
  });

  $("#btnPostPageShare")?.addEventListener("click", async () => {
    if (post.tripPlan) {
      openShareExportDialog({ plan: post.tripPlan, tripId: null, shareToken: null });
      return;
    }
    try {
      await navigator.clipboard.writeText(location.href);
      App.toast("攻略链接已复制到剪贴板", "success");
    } catch { App.toast("请复制浏览器地址栏链接分享"); }
  });

  $("#btnPostPageEdit")?.addEventListener("click", () => openPostDialog({ post }));
  $("#btnPostPageDelete")?.addEventListener("click", async () => {
    if (!requireLogin("删除帖子")) return;
    if (!confirm("确定删除这篇攻略帖子吗？")) return;
    try {
      await App.api.posts.remove(post.id);
      App.toast("帖子已删除", "success");
      App.ui.navigate("community");
    } catch (e) { App.toast(e.message, "error"); }
  });

  $("#postCommentForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!requireLogin("发表评论")) return;
    const input = $("#postCommentInput");
    const content = (input?.value || "").trim();
    if (!content) { App.toast("请先输入评论内容", "error"); input?.focus(); return; }
    const btn = $("#btnPostCommentSubmit");
    btn.disabled = true;
    try {
      const created = await App.api.posts.addComment(post.id, { content });
      currentComments.unshift(created);
      App.toast("评论已发表", "success");
      repaint();
    } catch (err) { App.toast("评论失败：" + err.message, "error"); }
    finally { btn.disabled = false; }
  });

  $("#postCommentsList")?.addEventListener("click", async (e) => {
    const likeBtn = e.target.closest("[data-cmt-like]");
    if (likeBtn) {
      if (!requireLogin("点赞评论")) return;
      const cid = likeBtn.dataset.cmtLike;
      try {
        const res = await App.api.posts.toggleCommentLike(cid);
        const target = currentComments.find((c) => c.id === cid);
        if (target) {
          target.likedByMe = !!res.liked;
          target.likesCount = res.likesCount;
        }
        likeBtn.classList.toggle("active-like", !!res.liked);
        const sp = likeBtn.querySelector("span");
        if (sp) sp.textContent = String(res.likesCount ?? 0);
      } catch (err) { App.toast(err.message, "error"); }
      return;
    }
    const delBtn = e.target.closest("[data-cmt-del]");
    if (delBtn) {
      if (!requireLogin("删除评论")) return;
      if (!confirm("确定删除这条评论吗？")) return;
      const cid = delBtn.dataset.cmtDel;
      try {
        await App.api.posts.deleteComment(cid);
        const idx = currentComments.findIndex((c) => c.id === cid);
        if (idx >= 0) currentComments.splice(idx, 1);
        App.toast("评论已删除");
        repaint();
      } catch (err) { App.toast(err.message, "error"); }
    }
  });

  $("#btnPostPageRemix")?.addEventListener("click", async () => {
    if (!requireLogin("复刻同款行程到 AI 工作台")) return;
    const btn = $("#btnPostPageRemix");
    btn.disabled = true;
    try {
      const data = await App.api.workspace.fromPost(post.id);
      const ws = App.state.workspace;
      App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
      ws.draftId = data.draftId || null;
      ws.fallbackTripId = null;
      ws.sourceTripId = null;
      ws.plan = data.plan;
      ws.diff = null;
      ws.routeStats = data.routeStats || null;
      ws.activeDay = 0;
      ws.statusText = "已从社区攻略复刻 · 可对话微调";
      ws.preferences = {
        ...loadDefaultPrefs(),
        destination: data.plan?.destination || post.destination || "",
        days: data.plan?.days || (data.plan?.dayPlans || []).length || 3,
        travelers: data.plan?.travelers || "2人",
        budget: data.plan?.budgetLimit || data.plan?.budgetEstimate || 2200,
        startDate: data.plan?.startDate || "",
        pace: normalizePaceLabel(data.plan?.pace || "轻松慢游"),
        interests: Array.isArray(data.plan?.interests) ? [...data.plan.interests] : [],
      };
      if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
      renderWsWelcome();
      appendWsMsg("assistant", `已为您从社区攻略【${post.title}】一键复刻同款行程草案！您可以直接让我调整节奏、替换景点或压缩预算，右侧将实时同步变更。`);
      syncPrefInputsFromState();
      renderWsPrefSummary();
    (async () => {
      const menu = $("#wsTripMenu");
      const lbl = $("#wsTripPickerLabel");
      if (!menu || !App.state.token) return;
      try {
        const res = await App.api.trips.list(1, 30);
        const list = res?.items || [];
        const cur = App.state.workspace?.sourceTripId || "";
        const curItem = list.find((t) => t.id === cur);
        if (lbl) lbl.textContent = curItem ? (curItem.title || curItem.destination || "已载入行程") : "载入已有行程";
        menu.innerHTML = list.length
          ? list.map((t) => {
              const title = t.title || t.destination || "未命名行程";
              const meta = t.days ? `${t.days}天` : "";
              const active = t.id === cur;
              return `<button type="button" class="ws-trip-opt${active ? " active" : ""}" role="option" aria-selected="${active ? "true" : "false"}" data-ws-trip-id="${App.esc(t.id)}" data-ws-trip-title="${App.esc(title)}">
                <span class="ws-trip-opt-title">${App.esc(title)}</span>
                ${meta ? `<span class="ws-trip-opt-meta num">${App.esc(meta)}</span>` : ""}
              </button>`;
            }).join("")
          : `<div class="hint" style="padding:var(--space-2) var(--space-3)">暂无已保存的行程</div>`;
        menu.querySelectorAll("[data-ws-trip-id]").forEach((opt) => {
          opt.addEventListener("click", async () => {
            const id = opt.dataset.wsTripId;
            menu.hidden = true;
            $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
            if (!id) return;
            if (!requireLogin("载入已有行程")) return;
            if (lbl) lbl.textContent = opt.dataset.wsTripTitle || "载入已有行程";
            await openTripInWorkspace(id);
          });
        });
      } catch {}
    })();
      renderWsPreview();
      App.toast("已将同款行程复刻到智能规划工作台", "success");
      App.ui.navigate("workspace");
    } catch (e) { App.toast("复刻失败：" + e.message, "error"); }
    finally { btn.disabled = false; }
  });

  $("#btnPostPageSaveRoute")?.addEventListener("click", async () => {
    if (!requireLogin("保存路线到我的行程")) return;
    const btn = $("#btnPostPageSaveRoute");
    btn.disabled = true;
    try {
      const res = await App.api.posts.cloneTrip(post.id);
      const detail = await App.api.trips.detail(res.id).catch(() => null);
      setCurrentTrip(res.id, detail?.plan || res.plan, null, detail);
      App.ui.renderPlanPage(App.state.tripPlan, res.id);
      App.toast("已保存路线到「我的行程」", "success");
      App.ui.navigate("plan");
    } catch (e) { App.toast("保存失败：" + e.message, "error"); }
    finally { btn.disabled = false; }
  });
}

async function openPostDetail(postId) {
  App.ui.navigate("community/" + encodeURIComponent(postId));
}

async function openAuthorProfile(username) {
  if (!username) return;
  const dlg = $("#authorDialog");
  const body = $("#authorDialogBody");
  body.innerHTML = App.ui.loadingState("正在加载作者主页…");
  if (!dlg.open) dlg.showModal();
  try {
    const [prof, posts] = await Promise.all([App.api.profile.publicProfile(username), App.api.posts.byUser(username)]);
    const display = prof.displayName || prof.username;
    body.innerHTML = `<div class="post-detail-top">
      <div class="profile-hero compact">
        <span class="account-avatar profile-avatar-lg">${App.ui.avatarInner(prof.avatarUrl, display)}</span>
        <div class="profile-main">
          <div class="profile-name-row"><h2 class="profile-name">${App.esc(display)}</h2><span class="profile-username">@${App.esc(prof.username)}</span></div>
          ${prof.signature ? `<p class="profile-signature">${App.esc(prof.signature)}</p>` : ""}
          ${prof.bio ? `<p class="profile-bio">${App.esc(prof.bio)}</p>` : ""}
        </div>
      </div>
      <button id="btnAuthorClose" class="icon-btn" type="button" aria-label="关闭"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></button>
    </div>
    <div class="author-posts-wrap">
      <h3 class="card-title">发布的公开旅行规划</h3>
      <div class="post-grid single">${(posts && posts.length) ? posts.map((p) => App.ui.postCard(p, { manageable: false })).join("") : '<p class="hint">暂无公开帖子</p>'}</div>
    </div>`;
    $("#btnAuthorClose")?.addEventListener("click", () => dlg.close());
  } catch (e) {
    body.innerHTML = `<div class="post-detail-top"><span></span><button id="btnAuthorErrClose" class="icon-btn" type="button" aria-label="关闭"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></button></div>${App.ui.errorState(e.message, "btnAuthorRetry")}`;
    $("#btnAuthorErrClose")?.addEventListener("click", () => dlg.close());
    $("#btnAuthorRetry")?.addEventListener("click", () => openAuthorProfile(username));
  }
}

function syncPostLikeInLists(postId, liked, likesCount) {
  document.querySelectorAll(`[data-post-id="${CSS.escape(postId)}"] [data-post-act="like"]`).forEach((btn) => {
    btn.classList.toggle("active-like", !!liked);
    btn.setAttribute("aria-pressed", String(!!liked));
    const span = btn.querySelector("span");
    if (span) span.textContent = String(likesCount ?? 0);
  });
}

async function handlePostContainerClick(e) {
  const authorBtn = e.target.closest("[data-open-author]");
  if (authorBtn) {
    if ($("#postDetailDialog")?.open) $("#postDetailDialog").close();
    openAuthorProfile(authorBtn.dataset.openAuthor);
    return;
  }
  const actEl = e.target.closest("[data-post-act]");
  if (!actEl) return;
  const card = actEl.closest("[data-post-id]");
  if (!card) return;
  const id = card.dataset.postId;
  const act = actEl.dataset.postAct;

  if (act === "detail") {
    if ($("#authorDialog")?.open) $("#authorDialog").close();
    App.ui.navigate("community/" + encodeURIComponent(id));
  }
  else if (act === "like") {
    if (!requireLogin("点赞帖子")) return;
    try { const res = await App.api.posts.toggleLike(id); syncPostLikeInLists(id, res.liked, res.likesCount); }
    catch (err) { App.toast(err.message, "error"); }
  } else if (act === "edit") {
    if (!requireLogin("编辑帖子")) return;
    try { const post = await App.api.posts.detail(id); openPostDialog({ post }); }
    catch (err) { App.toast(err.message, "error"); }
  } else if (act === "delete") {
    if (!requireLogin("删除帖子")) return;
    if (!confirm("确定删除这篇帖子吗？")) return;
    try { await App.api.posts.remove(id); App.toast("帖子已删除", "success"); loadMyProfile(); loadMyPosts(); if (App.ui.currentRoute() === "community") loadCommunity(); }
    catch (err) { App.toast(err.message, "error"); }
  }
}

function bindProfileAndPosts() {
  $("#btnProfCancel").addEventListener("click", () => $("#profileDialog").close());
  $("#btnProfCloseX").addEventListener("click", () => $("#profileDialog").close());
  $("#btnProfPickAvatar").addEventListener("click", () => $("#profAvatarFile").click());
  $("#btnProfResetAvatar").addEventListener("click", () => {
    profPendingAvatarFile = null; profDraftAvatarUrl = ""; $("#profAvatarFile").value = ""; updateProfileAvatarPreview("");
  });
  $("#profAvatarFile").addEventListener("change", (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    if (file.size > 5 * 1024 * 1024) { App.setHint($("#profHint"), "头像不能超过 5MB", "error"); e.target.value = ""; return; }
    const reader = new FileReader();
    reader.onload = () => { profPendingAvatarFile = file; profDraftAvatarUrl = String(reader.result || ""); App.setHint($("#profHint"), "", null); updateProfileAvatarPreview(profDraftAvatarUrl); };
    reader.readAsDataURL(file);
  });
  $("#profNickname").addEventListener("input", () => { if (!profDraftAvatarUrl) updateProfileAvatarPreview(""); });
  $$("#profPresetRow .prof-preset-btn").forEach((btn) => btn.addEventListener("click", () => {
    profPendingAvatarFile = null; profDraftAvatarUrl = btn.dataset.avatar || ""; $("#profAvatarFile").value = ""; updateProfileAvatarPreview(profDraftAvatarUrl);
  }));
  $("#profileForm").addEventListener("submit", doProfileSubmit);

  $$("#profileMainTabs [data-profile-tab]").forEach((tab) => {
    tab.addEventListener("click", () => switchProfileTab(tab.dataset.profileTab, true));
  });
  $("#btnSysCloseX")?.addEventListener("click", () => $("#sysSettingsDialog")?.close());
  $("#btnSysCloseOk")?.addEventListener("click", () => $("#sysSettingsDialog")?.close());
  $("#btnOpenDefaultPref")?.addEventListener("click", () => {
    if (!requireLogin("编辑默认出行偏好")) return;
    const p = loadDefaultPrefs();
    $("#dpTravelers").value = p.travelers;
    $("#dpDays").value = p.days;
    $("#dpBudget").value = p.budget;
    $("#dpPace").value = p.pace;
    $("#defaultPrefDialog").showModal();
  });
  $("#btnDpCancel")?.addEventListener("click", () => $("#defaultPrefDialog").close());
  $("#btnDpCloseX")?.addEventListener("click", () => $("#defaultPrefDialog").close());
  $("#defaultPrefForm")?.addEventListener("submit", (e) => {
    e.preventDefault();
    const saved = {
      travelers: $("#dpTravelers").value.trim() || "2人同行",
      days: Math.max(1, Math.min(15, parseInt($("#dpDays").value, 10) || 3)),
      budget: Math.max(100, parseInt($("#dpBudget").value, 10) || 2500),
      pace: $("#dpPace").value || "轻松慢游",
    };
    localStorage.setItem(DEFAULT_PREF_KEY, JSON.stringify(saved));
    Object.assign(App.state.workspace.preferences, saved);
    syncPrefInputsFromState();
    renderWsPrefSummary();
    (async () => {
      const menu = $("#wsTripMenu");
      const lbl = $("#wsTripPickerLabel");
      if (!menu || !App.state.token) return;
      try {
        const res = await App.api.trips.list(1, 30);
        const list = res?.items || [];
        const cur = App.state.workspace?.sourceTripId || "";
        const curItem = list.find((t) => t.id === cur);
        if (lbl) lbl.textContent = curItem ? (curItem.title || curItem.destination || "已载入行程") : "载入已有行程";
        menu.innerHTML = list.length
          ? list.map((t) => {
              const title = t.title || t.destination || "未命名行程";
              const meta = t.days ? `${t.days}天` : "";
              const active = t.id === cur;
              return `<button type="button" class="ws-trip-opt${active ? " active" : ""}" role="option" aria-selected="${active ? "true" : "false"}" data-ws-trip-id="${App.esc(t.id)}" data-ws-trip-title="${App.esc(title)}">
                <span class="ws-trip-opt-title">${App.esc(title)}</span>
                ${meta ? `<span class="ws-trip-opt-meta num">${App.esc(meta)}</span>` : ""}
              </button>`;
            }).join("")
          : `<div class="hint" style="padding:var(--space-2) var(--space-3)">暂无已保存的行程</div>`;
        menu.querySelectorAll("[data-ws-trip-id]").forEach((opt) => {
          opt.addEventListener("click", async () => {
            const id = opt.dataset.wsTripId;
            menu.hidden = true;
            $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
            if (!id) return;
            if (!requireLogin("载入已有行程")) return;
            if (lbl) lbl.textContent = opt.dataset.wsTripTitle || "载入已有行程";
            await openTripInWorkspace(id);
          });
        });
      } catch {}
    })();
    updateDefaultPrefDesc();
    updateCacheSizeLabel();
    $("#defaultPrefDialog").close();
    App.toast("默认出行偏好已保存", "success");
  });

  $("#btnCheckStatus")?.addEventListener("click", () => loadServiceStatus(true));
  $("#btnClearCache")?.addEventListener("click", () => {
    if (!requireLogin("清理缓存设置")) return;
    ["travelCurrentTrip", "travelFavorites", "travelWsDraftId"].forEach((k) => localStorage.removeItem(k));
    App.state.tripId = null; App.state.tripPlan = null; App.state.tripDetail = null;
    updateCacheSizeLabel();
    App.toast("已清除本地临时缓存", "success");
  });

  $("#btnMyNewPost")?.addEventListener("click", () => {
    if (activeProfileTab === "trips") { App.ui.navigate("workspace"); return; }
    if (activeProfileTab === "favorites") { openFavDialog(); return; }
    openPostDialog();
  });
  $$("#myPostsTabs [data-post-filter]").forEach((tab) => tab.addEventListener("click", () => {
    myPostFilter = tab.dataset.postFilter || "all";
    $$("#myPostsTabs [data-post-filter]").forEach((t) => { t.classList.toggle("active", t === tab); t.setAttribute("aria-selected", String(t === tab)); });
    loadMyPosts();
  }));

  $("#btnCommNewPost")?.addEventListener("click", () => openPostDialog());
  $("#commSearchForm")?.addEventListener("submit", (e) => { e.preventDefault(); commSearchQuery = $("#commSearchInput").value.trim(); loadCommunity(1); });
  $("#commSearchInput")?.addEventListener("input", (e) => { if (!e.target.value.trim() && commSearchQuery) { commSearchQuery = ""; loadCommunity(1); } });
  $$("#commDestChips [data-comm-dest]").forEach((chip) => chip.addEventListener("click", () => {
    commFilterDest = chip.dataset.commDest || "";
    $$("#commDestChips [data-comm-dest]").forEach((c) => { c.classList.toggle("active", c === chip); c.setAttribute("aria-selected", String(c === chip)); });
    loadCommunity(1);
  }));

  $("#btnPostCancel").addEventListener("click", () => $("#postDialog").close());
  $("#btnPostCloseX").addEventListener("click", () => $("#postDialog").close());
  $("#postTripId").addEventListener("change", () => {
    const sel = $("#postTripId");
    const d = sel.options[sel.selectedIndex]?.dataset?.dest || "";
    if (d && !$("#postDest").value.trim()) $("#postDest").value = d;
    if ($("#postTripLinkedBadge")) $("#postTripLinkedBadge").hidden = !sel.value;
  });
  $("#postContent").addEventListener("input", (e) => {
    $("#postCharCount").textContent = String(e.target.value.length);
  });
  $$(".editor-tool-btn").forEach((btn) => btn.addEventListener("click", () => {
    const ta = $("#postContent");
    const fmt = btn.dataset.fmt;
    const insert = fmt === "bold" ? "**重点内容**" : fmt === "list" ? "\n- 推荐亮点：" : "【地点名称】";
    const start = ta.selectionStart || ta.value.length;
    ta.value = ta.value.slice(0, start) + insert + ta.value.slice(ta.selectionEnd || start);
    $("#postCharCount").textContent = String(ta.value.length);
    ta.focus();
  }));
  $("#postForm").addEventListener("submit", doPostSubmit);
  $("#btnPostUploadImg")?.addEventListener("click", () => $("#postImageInput")?.click());
  $("#postImageInput")?.addEventListener("change", (e) => {
    const files = Array.from(e.target.files || []);
    if (!files.length) return;
    files.slice(0, 9 - postDraftImages.length).forEach((file) => {
      const reader = new FileReader();
      reader.onload = () => {
        const url = String(reader.result || "");
        if (url) { postDraftImages.push(url); renderPostImageGallery(); }
      };
      reader.readAsDataURL(file);
    });
    e.target.value = "";
  });

  $("#myPostsGrid")?.addEventListener("click", handlePostContainerClick);
  $("#commGrid")?.addEventListener("click", handlePostContainerClick);
  $("#postDetailBody")?.addEventListener("click", handlePostContainerClick);
  $("#authorDialogBody")?.addEventListener("click", handlePostContainerClick);
}

/* ================= 登录弹窗绑定 ================= */

function openAuthDialog(mode = "login") {
  switchAuthPanel(mode);
  $("#authDialog").showModal();
}

function openLegalDialog(kind) {
  const title = $("#legalTitle");
  const body = $("#legalBody");
  if (!title || !body) return;
  if (kind === "privacy") {
    title.textContent = "隐私政策";
    body.innerHTML = `<p><strong>1. 信息收集与使用</strong></p>
      <p>我们仅在你主动注册、登录、编辑资料或保存行程与收藏时，存储必要的账号标识、昵称头像、行程草案及收藏地点数据，用于跨设备云端同步。</p>
      <p><strong>2. 对话与位置服务</strong></p>
      <p>你在「AI 智能规划」中输入的目的地与需求仅用于生成旅行方案与路线坐标；如未登录，行程草案仅暂存在当前浏览器本地。</p>
      <p><strong>3. 账号安全与删除</strong></p>
      <p>密码与密保答案采用单向加密存储；你可随时在「个人主页」修改资料或删除个人发布的帖子与行程记录。</p>`;
  } else {
    title.textContent = "用户服务协议";
    body.innerHTML = `<p><strong>1. 服务内容</strong></p>
      <p>游迹（AI 智能旅游规划助手）提供行程路线规划建议、预算估算、日程编辑、景点收藏及社区游记分享功能，方便你制定与调整个人出行计划。</p>
      <p><strong>2. 出行信息提示</strong></p>
      <p>行程中展示的景点门票、营业时间、交通耗时与费用为参考预估，实际出行前请以景区官方及实时交通信息为准。</p>
      <p><strong>3. 社区规范</strong></p>
      <p>在「旅行社区」发布游记或行程攻略时，请分享真实友善的旅行经验，避免发布违规或误导性内容。</p>`;
  }
  $("#legalDialog").showModal();
}

function bindAuthDialogs() {
  $$("#authHeaderTabs .auth-tab-line").forEach((t) => t.addEventListener("click", () => switchAuthPanel(t.dataset.authMode)));
  $("#btnAuthCloseX")?.addEventListener("click", () => { pendingLoginPrompt = null; $("#authDialog").close(); });
  $("#authDialog")?.addEventListener("cancel", () => { pendingLoginPrompt = null; });
  $$("[data-toggle-pass]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const inp = document.getElementById(btn.dataset.togglePass);
      if (!inp) return;
      const show = inp.type === "password";
      inp.type = show ? "text" : "password";
      btn.setAttribute("aria-pressed", String(show));
      btn.setAttribute("aria-label", show ? "隐藏密码" : "显示密码");
      const use = btn.querySelector("use");
      if (use) use.setAttribute("href", show ? "#i-eye-off" : "#i-eye");
    });
  });
  $("#btnOpenTerms")?.addEventListener("click", () => openLegalDialog("terms"));
  $("#btnOpenPrivacy")?.addEventListener("click", () => openLegalDialog("privacy"));
  $("#btnOpenTermsReg")?.addEventListener("click", () => openLegalDialog("terms"));
  $("#btnOpenPrivacyReg")?.addEventListener("click", () => openLegalDialog("privacy"));
  $("#btnLegalCloseX")?.addEventListener("click", () => $("#legalDialog").close());
  $("#btnLegalConfirm")?.addEventListener("click", () => $("#legalDialog").close());

  $("#btnGoForgot").addEventListener("click", () => switchAuthPanel("forgot"));
  $("#btnBackToLogin").addEventListener("click", () => switchAuthPanel("login"));
  $("#btnForgotCancel").addEventListener("click", () => switchAuthPanel("login"));
  $("#btnRegCaptchaRefresh").addEventListener("click", () => refreshCaptcha("register"));
  $("#btnForgotCaptchaRefresh").addEventListener("click", () => refreshCaptcha("forgot"));
  $("#authPanelLogin").addEventListener("submit", doLoginSubmit);
  $("#authPanelRegister").addEventListener("submit", doRegisterSubmit);
  $("#btnForgotLookup").addEventListener("click", doForgotLookup);
  $("#authPanelForgot").addEventListener("submit", doResetSubmit);
  $("#secQuestionSelect").addEventListener("change", (e) => {
    const custom = e.target.value === "__custom__";
    $("#secCustomWrap").hidden = !custom;
    if (custom) $("#secQuestionCustom").focus();
  });
  $("#securityForm").addEventListener("submit", doSecuritySubmit);
  $("#btnSecSecondary").addEventListener("click", () => { if (secMandatoryMode) logout(); else $("#securityDialog").close(); });
  $("#securityDialog").addEventListener("cancel", (e) => { if (secMandatoryMode) e.preventDefault(); });
}

/* ================= 路由进入钩子 ================= */

App.onRouteEnter = async function onRouteEnter(route, loc) {
  const parsedLoc = loc || App.ui.parseLocation();
  if (route === "admin") {
    App.admin?.enter(parsedLoc.param || "overview");
    return;
  }
  if (route === "home") {
    loadHomeDests();
    loadHomeTrips();
    renderHomeContinuePill();
  }
  if (route === "destinations") {
    const code = parsedLoc.param || "hangzhou";
    loadDestinationDetail(code);
  }
  if (route === "workspace") {
    syncWorkspaceAuthGate();
    if (!App.state.token) return;
    const tplId = parsedLoc.query?.get("templateId");
    const cityParam = parsedLoc.query?.get("city");
    if (tplId) {
      await applyTemplateInWorkspace(tplId, cityParam || "");
      return;
    }
    if (cityParam) {
      prepareCityPlanner(cityParam);
      return;
    }
    renderWsPrefSummary();
    (async () => {
      const menu = $("#wsTripMenu");
      const lbl = $("#wsTripPickerLabel");
      if (!menu || !App.state.token) return;
      try {
        const res = await App.api.trips.list(1, 30);
        const list = res?.items || [];
        const cur = App.state.workspace?.sourceTripId || "";
        const curItem = list.find((t) => t.id === cur);
        if (lbl) lbl.textContent = curItem ? (curItem.title || curItem.destination || "已载入行程") : "载入已有行程";
        menu.innerHTML = list.length
          ? list.map((t) => {
              const title = t.title || t.destination || "未命名行程";
              const meta = t.days ? `${t.days}天` : "";
              const active = t.id === cur;
              return `<button type="button" class="ws-trip-opt${active ? " active" : ""}" role="option" aria-selected="${active ? "true" : "false"}" data-ws-trip-id="${App.esc(t.id)}" data-ws-trip-title="${App.esc(title)}">
                <span class="ws-trip-opt-title">${App.esc(title)}</span>
                ${meta ? `<span class="ws-trip-opt-meta num">${App.esc(meta)}</span>` : ""}
              </button>`;
            }).join("")
          : `<div class="hint" style="padding:var(--space-2) var(--space-3)">暂无已保存的行程</div>`;
        menu.querySelectorAll("[data-ws-trip-id]").forEach((opt) => {
          opt.addEventListener("click", async () => {
            const id = opt.dataset.wsTripId;
            menu.hidden = true;
            $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
            if (!id) return;
            if (!requireLogin("载入已有行程")) return;
            if (lbl) lbl.textContent = opt.dataset.wsTripTitle || "载入已有行程";
            await openTripInWorkspace(id);
          });
        });
      } catch {}
    })();
    if (!App.state.workspace.plan) {
      const savedDraftId = localStorage.getItem("travelWsDraftId");
      if (savedDraftId && !App.state.pendingWorkspacePrompt) {
        try {
          const data = await App.api.workspace.getDraft(savedDraftId);
          App.state.workspace.draftId = data.draftId;
          App.state.workspace.sourceTripId = data.sourceTripId || null;
          App.state.workspace.plan = data.plan;
          App.state.workspace.routeStats = data.routeStats || null;
          App.state.workspace.statusText = "已恢复上次草案";
        } catch { localStorage.removeItem("travelWsDraftId"); }
      }
    }
    if (!App.state.workspace?.preferences?.destination && !App.state.banned) {
      setTimeout(() => {
        const dlg = $("#prefDialog") || $("#wsPrefDialog");
        if (App.ui.currentRoute() === "workspace" && (!dlg || !dlg.open)) {
          $("#btnTogglePref")?.click();
        }
      }, 100);
    }
    renderWsPreview();
    if (App.state.pendingWorkspacePrompt) {
      const text = App.state.pendingWorkspacePrompt;
      App.state.pendingWorkspacePrompt = null;
      sendWorkspaceMessage(text);
    }
  }
  if (route === "community") loadCommunity();
  if (route === "post-detail") loadPostDetailPage(parsedLoc.param);
  if (route === "trips") loadTrips();
  if (route === "plan") {
    const headActions = document.querySelector("#planHead .head-actions");
    const empty = $("#planEmpty");
    const titleEl = $("#planHeadTitle");
    const subEl = $("#planHeadSub");
    if (!App.state.token) {
      if (headActions) headActions.hidden = true;
      if (titleEl) titleEl.textContent = "行程方案";
      if (subEl) subEl.textContent = "登录后查看、编辑与管理消费明细";
      App.ui.renderPlanPage(null, null);
      switchPlanMode("timeline");
      if (empty) {
        empty.innerHTML = App.ui.emptyState({
          icon: "i-lock",
          title: "登录后查看行程方案",
          desc: "未登录时仅可浏览「旅行社区」等公开信息；登录后可查看、编辑与导出你的行程方案。",
          actionText: "去登录",
          actionId: "btnPlanLoginGate",
        }).replace(/^<div class="empty-state card">|<\/div>$/g, "");
        $("#btnPlanLoginGate")?.addEventListener("click", () => openAuthDialog("login"));
      }
      return;
    }
    if (headActions) headActions.hidden = false;
    if (empty) {
      empty.innerHTML = `<div class="empty-icon"><svg class="icon" aria-hidden="true"><use href="#i-map"/></svg></div>
        <p class="empty-title">还没有选中的行程方案</p>
        <p class="hint">前往「AI 智能规划」生成你的专属行程，或在「我的行程」中选择已保存方案。</p>
        <a class="btn primary" href="#/workspace">去智能规划</a>`;
    }
    const p = App.state.tripPlan;
    if (titleEl) titleEl.textContent = p?.title || "行程方案";
    if (subEl) {
      subEl.textContent = p
        ? `${p.destination || ""}${p.days ? ` · ${p.days}天` : ""}${p.travelers ? ` · ${p.travelers}` : ""}${p.pace ? ` · ${p.pace}` : ""}`
        : "行程安排、路线导航与预算消费明细管理";
    }
    App.ui.renderPlanPage(App.state.tripPlan, App.state.tripId);
    switchPlanMode(activePlanMode);
    renderShareBox();
    loadPlanVersions();
    const dest = App.state.tripPlan?.destination;
    if (dest && App.state.weatherCity !== dest) {
      App.state.weatherCity = dest;
      loadWeather(dest, App.state.tripPlan);
    }
  }
  if (route === "favorites") renderFavs();
  if (route === "settings") {
    renderSettingsAuth();
    updateDefaultPrefDesc();
    updateCacheSizeLabel();
    if (App.state.token && App.state.securityConfigured) {
      loadMyProfile();
      switchProfileTab(activeProfileTab, true);
    } else {
      switchProfileTab(activeProfileTab, true);
    }
  }
};

function closeAccountMenu() {
  const menu = $("#accountMenu");
  const chip = $("#userChip");
  if (menu) menu.hidden = true;
  chip?.setAttribute("aria-expanded", "false");
}

async function loadAdminDestinations() {
  const host = $("#adminDestList");
  if (!host) return;
  host.innerHTML = `<p class="hint">正在加载城市列表…</p>`;
  try {
    const res = await fetch("/api/admin/destinations", {
      headers: { Authorization: `Bearer ${App.state.token}` },
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const list = await res.json();
    host.innerHTML = (list || []).map((d) => `
      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:10px 12px;border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-surface)">
        <div style="min-width:0">
          <div style="display:flex;align-items:center;gap:8px;font-weight:var(--font-weight-semibold)">
            <span>${App.esc(d.name)}</span>
            <span class="fav-cat-pill">${App.esc(d.region || "国内")}</span>
            ${d.isPinned ? `<span class="fav-cat-pill" style="background:var(--color-accent-soft);color:var(--color-accent)">已置顶</span>` : ""}
            ${!d.isActive ? `<span class="fav-cat-pill">已下架</span>` : ""}
          </div>
          <div class="hint num" style="margin-top:2px">热度分：${App.esc(d.heatScore ?? 0)} · 建议 ${App.esc(d.recommendedDays || "3-4天")} · 人均 ¥${App.esc(d.budgetPerPerson || 2000)}</div>
        </div>
        <div style="display:flex;align-items:center;gap:8px;flex-shrink:0">
          <button class="btn small" type="button" data-admin-pin="${App.esc(d.cityCode)}" data-val="${d.isPinned ? "false" : "true"}">${d.isPinned ? "取消置顶" : "置顶"}</button>
          <button class="btn small" type="button" data-admin-active="${App.esc(d.cityCode)}" data-val="${d.isActive ? "false" : "true"}">${d.isActive ? "下架" : "上架"}</button>
        </div>
      </div>
    `).join("");
    host.querySelectorAll("[data-admin-pin]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        await fetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.adminPin)}`, {
          method: "PATCH",
          headers: { "Content-Type": "application/json", Authorization: `Bearer ${App.state.token}` },
          body: JSON.stringify({ isPinned: btn.dataset.val === "true" }),
        });
        App.toast("置顶状态已更新", "success");
        await loadAdminDestinations();
        loadHomeDests();
      });
    });
    host.querySelectorAll("[data-admin-active]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        await fetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.adminActive)}`, {
          method: "PATCH",
          headers: { "Content-Type": "application/json", Authorization: `Bearer ${App.state.token}` },
          body: JSON.stringify({ isActive: btn.dataset.val === "true" }),
        });
        App.toast("上下架状态已更新", "success");
        await loadAdminDestinations();
        loadHomeDests();
      });
    });
  } catch (e) {
    host.innerHTML = `<p class="hint">加载失败：${App.esc(e.message)}</p>`;
  }
}

function bindAccountMenu() {
  const chip = $("#userChip");
  const menu = $("#accountMenu");
  if (!chip || !menu) return;
  chip.addEventListener("click", (e) => {
    e.stopPropagation();
    if (!App.state.username) {
      closeAccountMenu();
      openAuthDialog("login");
      return;
    }
    const willOpen = menu.hidden;
    menu.hidden = !willOpen;
    chip.setAttribute("aria-expanded", String(willOpen));
  });
  menu.addEventListener("click", (e) => e.stopPropagation());
  $("#btnAccMenuSec")?.addEventListener("click", () => {
    closeAccountMenu();
    if (!App.state.token) { openAuthDialog("login"); return; }
    openSecurityDialog(!App.state.securityConfigured);
  });
  $("#btnAccMenuPwd")?.addEventListener("click", () => {
    closeAccountMenu();
    if (!App.state.token || !App.state.username) { openAuthDialog("login"); return; }
    openAuthDialog("forgot");
    const userInput = $("#forgotUser");
    if (userInput) {
      userInput.value = App.state.username;
      doForgotLookup();
    }
  });
  $("#btnAccMenuSys")?.addEventListener("click", () => {
    closeAccountMenu();
    updateDefaultPrefDesc();
    updateCacheSizeLabel();
    loadServiceStatus(false);
    $("#sysSettingsDialog")?.showModal();
  });
  $("#btnAccMenuAdmin")?.addEventListener("click", () => {
    closeAccountMenu();
    $("#adminDestDialog")?.showModal();
    loadAdminDestinations();
  });
  $("#btnAdminDestCloseX")?.addEventListener("click", () => $("#adminDestDialog")?.close());
  $("#btnAdminDestCloseOk")?.addEventListener("click", () => $("#adminDestDialog")?.close());
  $("#btnAdminRefreshHeat")?.addEventListener("click", async () => {
    const btn = $("#btnAdminRefreshHeat");
    if (btn) btn.disabled = true;
    try {
      await fetch("/api/admin/destinations/refresh-heat", {
        method: "POST",
        headers: { Authorization: `Bearer ${App.state.token}` },
      });
      App.toast("已刷新全站城市实时热度", "success");
      await loadAdminDestinations();
      loadHomeDests();
    } catch (e) { App.toast("刷新失败：" + e.message, "error"); }
    finally { if (btn) btn.disabled = false; }
  });
  $("#userChip")?.addEventListener("click", () => {
    const adminBtn = $("#btnAccMenuAdmin");
    if (adminBtn) adminBtn.hidden = App.state.username !== "admin";
  });
  $("#btnAccMenuLogout")?.addEventListener("click", () => {
    closeAccountMenu();
    logout();
  });
  document.addEventListener("click", closeAccountMenu);
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && !menu.hidden) closeAccountMenu();
  });
}

/* ================= 启动 ================= */

document.addEventListener("DOMContentLoaded", () => {
  initTheme();
  restoreCurrentTrip();
  updateDefaultPrefDesc();
  updateCacheSizeLabel();
  bindHome();
  bindDestinations();
  bindWorkspace();
  bindPlan();
  bindTripsToolbar();
  bindFavorites();
  bindFavoriteDrawer();
  bindProfileAndPosts();
  bindAuthDialogs();
  bindAccountMenu();

  App.ui.initRouter();
  initAuth();
  loadServiceStatus(false);
});
