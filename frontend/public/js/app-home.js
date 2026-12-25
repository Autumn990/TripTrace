/* 游迹前端模块：首页热门推荐与城市目的地详情 */
"use strict";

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

