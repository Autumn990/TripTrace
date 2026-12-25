/* 游迹前端主入口：路由分发与启动装配（业务按模块拆分至 app-*.js） */
"use strict";

/* ================= 路由进入钩子 ================= */

App.onRouteEnter = async function onRouteEnter(route, loc) {
  const parsedLoc = loc || App.ui.parseLocation();
  if (route !== "plan") {
    if (typeof leafletMapInstance !== "undefined" && leafletMapInstance) {
      try { leafletMapInstance.remove(); } catch {}
      leafletMapInstance = null;
    }
    if (typeof planRouteFocusMap !== "undefined" && planRouteFocusMap) {
      try { planRouteFocusMap.remove(); } catch {}
      planRouteFocusMap = null;
    }
  }
  if (route !== "workspace" && typeof wsMapInstance !== "undefined" && wsMapInstance) {
    try { wsMapInstance.remove(); } catch {}
    wsMapInstance = null;
  }
  if (route !== "share" && typeof shareMapInstance !== "undefined" && shareMapInstance) {
    try { shareMapInstance.remove(); } catch {}
    shareMapInstance = null;
  }
  if (route === "admin") {
    App.admin?.enter(parsedLoc.param || "overview");
    return;
  }
  if (route === "share") {
    loadPublicSharePage(parsedLoc.param || "");
    return;
  }
  if (route === "join") {
    handleJoinTripRoute(parsedLoc.param || "");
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
          App.state.workspace.sourceTripVersion = data.sourceTripVersion ?? null;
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
  if ("serviceWorker" in navigator) {
    navigator.serviceWorker.register("sw.js").catch(() => {});
  }
});
