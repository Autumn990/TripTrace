/* 游迹前端模块：行程详情页、地图、编辑、预算与分享 */
"use strict";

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

let weatherLoadSeq = 0;
let mapLoadSeq = 0;

window.addEventListener("beforeunload", (e) => {
  if (App.state?.tripEditMode) {
    e.preventDefault();
    e.returnValue = "";
  }
});

async function loadWeatherInfo(city) {
  if (!city) return;
  const seq = ++weatherLoadSeq;
  const card = $("#weatherCard");
  card.hidden = false;
  $("#weatherBody").innerHTML = '<span class="spin" role="status"></span>正在查询天气…';
  try {
    const w = await App.api.info.weather(city);
    if (seq !== weatherLoadSeq) return;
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
    if (seq !== weatherLoadSeq) return;
    $("#weatherBody").innerHTML = `<p class="hint" data-state="error">${App.esc(e.message)}</p>
      <button id="btnWeatherRetry" class="btn small" type="button" style="margin-top:8px">重试</button>`;
    $("#btnWeatherRetry")?.addEventListener("click", () => loadWeatherInfo(city));
  }
}

async function loadMapInfo(city, plan) {
  if (!city) return;
  const seq = ++mapLoadSeq;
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
      if (seq !== mapLoadSeq) return;
      settled.forEach((res) => { if (res.status === "fulfilled" && res.value) points.push(res.value); });
    }

    let fallbackUrl = `https://uri.amap.com/search?keyword=${encodeURIComponent(city)}`;
    if (!points.length) {
      const cityGeo = await App.api.info.geo(city);
      if (seq !== mapLoadSeq) return;
      if (cityGeo?.lng != null && cityGeo?.lat != null) {
        points.push({ dayIndex: 1, name: city, lng: Number(cityGeo.lng), lat: Number(cityGeo.lat) });
        fallbackUrl = `https://uri.amap.com/marker?position=${cityGeo.lng},${cityGeo.lat}&name=${encodeURIComponent(city)}`;
      }
    } else {
      fallbackUrl = `https://uri.amap.com/marker?position=${points[0].lng},${points[0].lat}&name=${encodeURIComponent(city)}`;
    }
    if (seq !== mapLoadSeq) return;
    renderInteractiveMap(points, city, fallbackUrl, 0);
  } catch (e) {
    if (seq !== mapLoadSeq) return;
    $("#mapBody").innerHTML = `<p class="hint" data-state="error">${App.esc(e.message)}</p>
      <button id="btnMapRetry" class="btn small" type="button" style="margin-top:8px">重试</button>`;
    $("#btnMapRetry")?.addEventListener("click", () => loadMapInfo(city, plan));
  }
}

function loadWeather(city, plan) {
  loadWeatherInfo(city);
  loadMapInfo(city, plan);
}

function highlightItemCardByTitle(name, shouldScroll = false) {
  $$(".item-card.highlighted").forEach((el) => el.classList.remove("highlighted"));
  if (!name) return;
  const target = $$(".item-card").find((el) => el.querySelector(".item-title")?.textContent.trim() === name);
  if (target) {
    target.classList.add("highlighted");
    if (shouldScroll) target.scrollIntoView({ behavior: "smooth", block: "center" });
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
    onPointClick: (p) => highlightItemCardByTitle(p.name, true),
    onPointHover: (p) => highlightItemCardByTitle(p.name, false),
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
      if (resp.status === 401 && App.state.token && typeof App.onUnauthorized === "function") {
        App.onUnauthorized();
      }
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
  const url = App.buildShareUrl(detail.shareToken);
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
    body.innerHTML = versions.map((v) => {
      const isPending = String(v.status || "").toUpperCase() === "PENDING";
      return `<div class="version-row">
      <span class="version-badge num">v${App.esc(v.version)}</span>
      <span class="version-note">${App.esc(v.note || "行程更新")}${isPending ? "（待确认）" : ""} · <span class="num">${App.esc(App.ui.fmtDate(v.createdAt))}</span></span>
      ${isPending ? `<button class="btn small primary" type="button" data-apply-v="${App.esc(v.version)}">应用修订</button>` : ""}
      <button class="btn small" type="button" data-rollback-v="${App.esc(v.version)}">回滚至此版</button>
    </div>`;
    }).join("");
    body.querySelectorAll("[data-apply-v]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        btn.disabled = true;
        try {
          await App.api.revise.apply(App.state.tripId, btn.dataset.applyV);
          const fresh = await App.api.trips.detail(App.state.tripId);
          setCurrentTrip(fresh.id, fresh.plan, null, fresh);
          App.ui.renderPlanPage(fresh.plan, fresh.id);
          loadPlanVersions();
          App.toast(`已应用修订版本 v${btn.dataset.applyV}`, "success");
        } catch (err) { App.toast("应用失败：" + err.message, "error"); btn.disabled = false; }
      });
    });
  } catch { card.hidden = true; }
}

let activePlanMode = "timeline";
let activeBudgetLedger = null;
let expenseFilterDay = 0;
let editingExpenseId = null;
let planRouteFocusMap = null;
let shareModalCtx = null;

function switchPlanMode(mode = "timeline") {
  activePlanMode = ["timeline", "map", "budget", "checklist", "collab"].includes(mode) ? mode : "timeline";
  $$("#planModeTabs [data-plan-mode]").forEach((t) => {
    const on = t.dataset.planMode === activePlanMode;
    t.classList.toggle("active", on);
    t.setAttribute("aria-selected", String(on));
  });
  const hasPlan = !!(App.state.tripPlan && (App.state.tripPlan.dayPlans || []).length);
  const layout = $("#planLayout");
  const focus = $("#planRouteFocus");
  const budget = $("#planBudgetHost");
  const checklist = $("#planChecklistHost");
  const collab = $("#planCollabHost");
  const addExpBtn = $("#btnPlanAddExpense");
  if (!hasPlan) {
    if (layout) layout.hidden = true;
    if (focus) focus.hidden = true;
    if (budget) budget.hidden = true;
    if (checklist) checklist.hidden = true;
    if (collab) collab.hidden = true;
    if (addExpBtn) addExpBtn.hidden = true;
    return;
  }
  if (layout) layout.hidden = activePlanMode !== "timeline";
  if (focus) focus.hidden = activePlanMode !== "map";
  if (budget) budget.hidden = activePlanMode !== "budget";
  if (checklist) checklist.hidden = activePlanMode !== "checklist";
  if (collab) collab.hidden = activePlanMode !== "collab";
  if (addExpBtn) addExpBtn.hidden = activePlanMode !== "budget";

  if (activePlanMode === "timeline" && leafletMapInstance) {
    setTimeout(() => { try { leafletMapInstance.invalidateSize(); } catch {} }, 40);
  } else if (activePlanMode === "map") {
    renderPlanRouteFocusView();
  } else if (activePlanMode === "budget") {
    loadPlanBudgetLedger();
  } else if (activePlanMode === "checklist") {
    loadPlanChecklist();
  } else if (activePlanMode === "collab") {
    loadPlanCollab();
  }
}

async function loadPlanChecklist() {
  const host = $("#planChecklistHost");
  if (!host || !App.state.tripId) return;
  host.innerHTML = App.ui.loadingState("正在加载行前待办清单…");
  const paint = (items) => {
    const done = (items || []).filter((it) => it.checked).length;
    host.innerHTML = `<div class="card" style="padding:var(--space-5)">
      <div class="card-head-row" style="margin-bottom:var(--space-3)">
        <h2 class="card-title">行前预约与行李清单（<span class="num">${done}/${(items || []).length}</span>）</h2>
      </div>
      <form id="chkAddForm" style="display:flex;gap:8px;margin-bottom:var(--space-4);flex-wrap:wrap">
        <select id="chkCat" class="input slim" style="width:120px">
          <option value="预约购票">预约购票</option>
          <option value="证件票务">证件票务</option>
          <option value="出行装备">出行装备</option>
          <option value="衣物洗护">衣物洗护</option>
          <option value="常备药品">常备药品</option>
          <option value="行前准备">行前准备</option>
        </select>
        <input id="chkTitle" class="input slim" style="flex:1;min-width:180px" maxlength="200" placeholder="新增待办事项，如：预约故宫门票">
        <button class="btn small primary" type="submit">添加</button>
      </form>
      <div style="display:flex;flex-direction:column;gap:8px">
        ${(items || []).map((it) => `<div style="display:flex;align-items:center;gap:10px;padding:10px 12px;border:1px solid var(--color-border);border-radius:var(--radius-sm)">
          <input type="checkbox" data-chk-toggle="${App.esc(it.id)}" ${it.checked ? "checked" : ""} aria-label="标记完成">
          <span class="fav-cat-pill">${App.esc(it.category || "行前准备")}</span>
          <span style="flex:1;${it.checked ? "text-decoration:line-through;color:var(--color-text-muted)" : ""}">${App.esc(it.title)}</span>
          <button class="btn small danger-text" type="button" data-chk-del="${App.esc(it.id)}">删除</button>
        </div>`).join("") || `<p class="hint">暂无待办项</p>`}
      </div>
    </div>`;
    host.querySelector("#chkAddForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const title = host.querySelector("#chkTitle")?.value.trim();
      const category = host.querySelector("#chkCat")?.value || "行前准备";
      if (!title) return;
      try {
        paint(await App.api.trips.checklist.add(App.state.tripId, { category, title }));
      } catch (err) { App.toast(err.message, "error"); }
    });
    host.querySelectorAll("[data-chk-toggle]").forEach((cb) => {
      cb.addEventListener("change", async () => {
        try {
          paint(await App.api.trips.checklist.update(App.state.tripId, cb.dataset.chkToggle, { checked: cb.checked }));
        } catch (err) { App.toast(err.message, "error"); }
      });
    });
    host.querySelectorAll("[data-chk-del]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        try {
          paint(await App.api.trips.checklist.remove(App.state.tripId, btn.dataset.chkDel));
        } catch (err) { App.toast(err.message, "error"); }
      });
    });
  };
  try { paint(await App.api.trips.checklist.list(App.state.tripId)); }
  catch (e) { host.innerHTML = App.ui.errorState(e.message, "btnChkRetry"); $("#btnChkRetry")?.addEventListener("click", loadPlanChecklist); }
}

async function loadPlanCollab() {
  const host = $("#planCollabHost");
  if (!host || !App.state.tripId) return;
  host.innerHTML = App.ui.loadingState("正在加载协作成员…");
  try {
    const data = await App.api.trips.collab.members(App.state.tripId);
    const inviteUrl = data.inviteToken ? `${location.origin}/#/join/${data.inviteToken}` : "";
    host.innerHTML = `<div class="card" style="padding:var(--space-5)">
      <div class="card-head-row" style="margin-bottom:var(--space-3)">
        <h2 class="card-title">同行协作成员（<span class="num">${(data.members || []).length}</span>）</h2>
        ${data.isOwner ? `<button id="btnCollabInvite" class="btn small primary" type="button">${data.inviteToken ? "刷新邀请链接" : "生成邀请链接"}</button>` : ""}
      </div>
      ${inviteUrl ? `<div style="display:flex;gap:8px;align-items:center;margin-bottom:var(--space-4)">
        <input id="collabInviteInput" class="input slim num" readonly value="${App.esc(inviteUrl)}" style="flex:1">
        <button id="btnCollabCopy" class="btn small" type="button">复制链接</button>
      </div>` : (data.isOwner ? `<p class="hint" style="margin-bottom:var(--space-3)">生成邀请链接后发给同行好友，对方登录后即可共同编辑行程与记账 AA。</p>` : "")}
      <div style="display:flex;flex-direction:column;gap:8px">
        ${(data.members || []).map((m) => `<div style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:10px 12px;border:1px solid var(--color-border);border-radius:var(--radius-sm)">
          <div>
            <strong>${App.esc(m.displayName || m.username)}</strong>
            <span class="hint">@${App.esc(m.username)}</span>
            <span class="fav-cat-pill" style="margin-left:6px">${m.role === "OWNER" ? "创建者" : "协作成员"}</span>
          </div>
          ${(m.role !== "OWNER" && (data.isOwner || m.username === App.state.username))
            ? `<button class="btn small danger-text" type="button" data-collab-rm="${App.esc(m.userId)}">${m.username === App.state.username ? "退出协作" : "移除"}</button>`
            : ""}
        </div>`).join("")}
      </div>
    </div>`;
    host.querySelector("#btnCollabInvite")?.addEventListener("click", async () => {
      try {
        await App.api.trips.collab.invite(App.state.tripId);
        App.toast("已生成协作邀请链接", "success");
        loadPlanCollab();
      } catch (e) { App.toast(e.message, "error"); }
    });
    host.querySelector("#btnCollabCopy")?.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(host.querySelector("#collabInviteInput").value);
        App.toast("邀请链接已复制", "success");
      } catch { App.toast("请手动复制链接"); }
    });
    host.querySelectorAll("[data-collab-rm]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const isSelf = btn.dataset.collabRm === String(data.members.find((m) => m.username === App.state.username)?.userId || "");
        if (!window.confirm(isSelf ? "确定退出该行程的协作吗？" : "确定移除该协作成员吗？")) return;
        btn.disabled = true;
        try {
          await App.api.trips.collab.removeMember(App.state.tripId, btn.dataset.collabRm);
          if (isSelf && !data.isOwner) {
            App.toast("已退出协作", "success");
            App.ui.navigate("trips");
            return;
          }
          App.toast("已更新协作成员", "success");
          loadPlanCollab();
        } catch (e) {
          App.toast(e.message, "error");
          btn.disabled = false;
        }
      });
    });
  } catch (e) {
    host.innerHTML = App.ui.errorState(e.message, "btnCollabRetry");
    $("#btnCollabRetry")?.addEventListener("click", loadPlanCollab);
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
  $("#expAmount").value = existing?.amount != null ? String(Number(existing.amount)) : "";
  $("#expNote").value = existing?.note || "";
  if ($("#expPayer")) $("#expPayer").value = existing?.payerName || "";
  if ($("#expSplit")) $("#expSplit").value = existing?.splitMembers || "";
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
    const shareUrl = App.buildShareUrl(token);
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
  $("#btnPlanOptimizeRoute")?.addEventListener("click", async () => {
    if (!requireLogin("顺路重排行程")) return;
    if (!App.state.tripId) return;
    const btn = $("#btnPlanOptimizeRoute");
    if (btn) btn.disabled = true;
    try {
      const res = await App.api.trips.optimizeRoute(App.state.tripId);
      if (res?.detail) {
        setCurrentTrip(res.detail.id, res.detail.plan, null, res.detail);
        App.ui.renderPlanPage(res.detail.plan, res.detail.id);
        loadPlanVersions();
      }
      if (res?.changed) {
        App.toast(`已顺路重排，预计节省约 ${Number(res.savedKm || 0).toFixed(1)} 公里`, "success");
      } else {
        App.toast("当前日程顺序已较优，或缺少足够坐标点", "default");
      }
    } catch (e) { App.toast("重排失败：" + e.message, "error"); }
    finally { if (btn) btn.disabled = false; }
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
      payerName: ($("#expPayer")?.value || "").trim(),
      splitMembers: ($("#expSplit")?.value || "").trim(),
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
        expectedVersion: App.state.tripDetail?.version,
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

