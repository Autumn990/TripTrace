/* 游迹前端模块：登录态、注册、密保、忘记密码与账号菜单 */
"use strict";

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

function isAdminAccount() {
  return App.state?.role === "ADMIN";
}

function applyProfileData(data) {
  if (!data) return;
  if (data.username !== undefined) App.state.username = data.username || null;
  if (data.role !== undefined) App.state.role = data.role || "USER";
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
  App.state.workspace.sourceTripVersion = null;
  App.state.workspace.fallbackTripId = null;
  App.state.workspace.plan = null;
  App.state.workspace.diff = null;
  App.state.workspace.routeStats = null;
  App.state.pendingWorkspacePrompt = null;
  pendingWorkspaceSave = false;
  pendingLoginPrompt = null;
  pendingPostLoginRoute = null;
  applyProfileData({
    username: null, role: "", banned: false, bannedUntil: "",
    nickname: "", displayName: "", avatarUrl: "",
    signature: "", bio: "", postCount: 0, tripCount: 0, favoriteCount: 0,
    securityConfigured: false, securityQuestion: "",
  });
  localStorage.removeItem("travelToken");
  sessionStorage.removeItem("travelToken");
  localStorage.removeItem("travelCurrentTrip");
  localStorage.removeItem("travelWsDraftId");
  App.fav._cache = null;
  if ("caches" in window) {
    caches.delete("triptrace-trips-v1").catch(() => {});
    caches.delete("triptrace-trips-v2").catch(() => {});
  }
  try {
    navigator.serviceWorker?.controller?.postMessage({ type: "CLEAR_USER_CACHE" });
  } catch {}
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
        if (isAdminAccount() && App.ui.currentRoute() !== "admin") {
          App.ui.navigate("admin/overview");
          return;
        }
        if (!isAdminAccount() && App.ui.currentRoute() === "admin") {
          App.ui.navigate("home");
          return;
        }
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
  const isAdmin = isAdminAccount();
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
  App.state.role = data.role || "USER";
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
    if (isAdminAccount()) App.ui.navigate("admin/overview");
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
  if (App.state?.token && App.api?.auth?.logout) {
    App.api.auth.logout().catch(() => {});
  }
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
      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:10px 12px;border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-card)">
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
        btn.disabled = true;
        try {
          const r = await fetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.adminPin)}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json", Authorization: `Bearer ${App.state.token}` },
            body: JSON.stringify({ isPinned: btn.dataset.val === "true" }),
          });
          if (!r.ok) {
            const err = await r.json().catch(() => ({}));
            throw new Error(err.message || err.error || `HTTP ${r.status}`);
          }
          App.toast("置顶状态已更新", "success");
          await loadAdminDestinations();
          loadHomeDests(true);
        } catch (e) { App.toast("更新失败：" + e.message, "error"); }
        finally { btn.disabled = false; }
      });
    });
    host.querySelectorAll("[data-admin-active]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        btn.disabled = true;
        try {
          const r = await fetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.adminActive)}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json", Authorization: `Bearer ${App.state.token}` },
            body: JSON.stringify({ isActive: btn.dataset.val === "true" }),
          });
          if (!r.ok) {
            const err = await r.json().catch(() => ({}));
            throw new Error(err.message || err.error || `HTTP ${r.status}`);
          }
          App.toast("上下架状态已更新", "success");
          await loadAdminDestinations();
          loadHomeDests(true);
        } catch (e) { App.toast("更新失败：" + e.message, "error"); }
        finally { btn.disabled = false; }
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
    $("#cpOldPass").value = "";
    $("#cpNewPass").value = "";
    $("#cpConfirmPass").value = "";
    App.setHint($("#cpHint"), "", null);
    $("#changePwdDialog")?.showModal();
  });
  $("#btnOpenChangePwd")?.addEventListener("click", () => {
    $("#sysSettingsDialog")?.close();
    if (!App.state.token || !App.state.username) { openAuthDialog("login"); return; }
    $("#cpOldPass").value = "";
    $("#cpNewPass").value = "";
    $("#cpConfirmPass").value = "";
    App.setHint($("#cpHint"), "", null);
    $("#changePwdDialog")?.showModal();
  });
  $("#btnCpCloseX")?.addEventListener("click", () => $("#changePwdDialog")?.close());
  $("#btnCpCancel")?.addEventListener("click", () => $("#changePwdDialog")?.close());
  $("#changePwdForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const oldPassword = $("#cpOldPass").value;
    const newPassword = $("#cpNewPass").value;
    const confirmPassword = $("#cpConfirmPass").value;
    const hint = $("#cpHint");
    if (!oldPassword || !newPassword) { App.setHint(hint, "请填写当前密码和新密码", "error"); return; }
    if (newPassword.length < 6) { App.setHint(hint, "新密码长度至少为 6 位", "error"); return; }
    if (newPassword !== confirmPassword) { App.setHint(hint, "两次输入的新密码不一致", "error"); return; }
    const btn = $("#btnCpSave");
    if (btn) btn.disabled = true;
    try {
      const res = await App.api.auth.changePassword({ oldPassword, newPassword, confirmPassword });
      if (res?.token) {
        App.state.token = res.token;
        if (localStorage.getItem("travelToken")) localStorage.setItem("travelToken", res.token);
        else sessionStorage.setItem("travelToken", res.token);
      }
      $("#changePwdDialog")?.close();
      App.toast("密码已修改，旧设备登录状态已失效", "success");
    } catch (err) {
      App.setHint(hint, err.message, "error");
    } finally {
      if (btn) btn.disabled = false;
    }
  });
  $("#btnOpenDeleteAccount")?.addEventListener("click", () => {
    $("#sysSettingsDialog")?.close();
    if (!App.state.token || !App.state.username) { openAuthDialog("login"); return; }
    $("#daPassword").value = "";
    App.setHint($("#daHint"), "", null);
    $("#deleteAccountDialog")?.showModal();
  });
  $("#btnDaCloseX")?.addEventListener("click", () => $("#deleteAccountDialog")?.close());
  $("#btnDaCancel")?.addEventListener("click", () => $("#deleteAccountDialog")?.close());
  $("#deleteAccountForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const password = $("#daPassword").value;
    const hint = $("#daHint");
    if (!password) { App.setHint(hint, "请输入当前密码确认注销", "error"); return; }
    if (!window.confirm("注销后账号与全部行程、收藏、发帖数据将被永久删除，确认继续吗？")) return;
    const btn = $("#btnDaConfirm");
    if (btn) btn.disabled = true;
    try {
      await App.api.auth.deleteAccount({ password });
      $("#deleteAccountDialog")?.close();
      clearAuthState();
      updateUserChip(null);
      renderSettingsAuth();
      App.toast("账号已永久注销", "success");
      App.ui.navigate("home");
    } catch (err) {
      App.setHint(hint, err.message, "error");
    } finally {
      if (btn) btn.disabled = false;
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
      const r = await fetch("/api/admin/destinations/refresh-heat", {
        method: "POST",
        headers: { Authorization: `Bearer ${App.state.token}` },
      });
      if (!r.ok) {
        const err = await r.json().catch(() => ({}));
        throw new Error(err.message || err.error || `HTTP ${r.status}`);
      }
      App.toast("已刷新全站城市实时热度", "success");
      await loadAdminDestinations();
      loadHomeDests(true);
    } catch (e) { App.toast("刷新失败：" + e.message, "error"); }
    finally { if (btn) btn.disabled = false; }
  });
  $("#userChip")?.addEventListener("click", () => {
    const adminBtn = $("#btnAccMenuAdmin");
    if (adminBtn) adminBtn.hidden = !isAdminAccount();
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

