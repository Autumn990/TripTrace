/* 游迹前端模块：我的行程列表与筛选 */
"use strict";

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
          const url = App.buildShareUrl(data.token);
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
    const totalPages = res.totalPages || Math.ceil((res.total || 0) / (res.size || 12));
    if (totalPages > 1) {
      pager.hidden = false;
      pager.innerHTML = App.ui.pagerHtml(res.page, totalPages, res.total);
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
  const onTripsSearch = App.debounce((val) => { tripsQuery = val.trim(); renderFilteredTrips(); }, 200);
  $("#tripsSearchInput")?.addEventListener("input", (e) => onTripsSearch(e.target.value));
  $("#btnTripsNew")?.addEventListener("click", () => {
    if (!requireLogin("新建行程")) return;
    initWorkspaceState(true);
    App.ui.navigate("workspace");
  });
  document.addEventListener("click", closeAllTripMenus);
}

