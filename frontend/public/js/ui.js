/* 小游 UI 层：hash 路由、原型级渲染组件（首页/工作台/社区3列/行程3列/详情预算与时间轴/收藏3列/弹窗）、收藏存储。 */
"use strict";

window.App = window.App || {};

/* ---------- Hash 路由 ---------- */
App.ui = {};

App.ui.routes = ["home", "destinations", "workspace", "community", "post-detail", "trips", "plan", "favorites", "settings", "admin"];

App.ui.routeAliases = {
  planner: "workspace",
  destination: "destinations",
  chat: "workspace",
  create: "workspace",
  adjust: "workspace",
};

App.ui.navGroupMap = {
  home: "home",
  destinations: "home",
  workspace: "workspace",
  community: "community",
  "post-detail": "community",
  trips: "trips",
  plan: "trips",
  favorites: "favorites",
  settings: "settings",
  admin: "admin",
};

App.ui.parseLocation = function parseLocation() {
  let rawHash = (location.hash || "").replace(/^#\/?/, "");
  if (!rawHash && location.pathname && location.pathname !== "/") {
    rawHash = location.pathname.replace(/^\/+/, "") + (location.search || "");
  }
  const [pathPart, queryPart = ""] = rawHash.split("?");
  const segs = (pathPart || "home").split("/").filter(Boolean);
  const head = segs[0] || "home";
  const mapped = App.ui.routeAliases[head] || head;
  const query = new URLSearchParams(queryPart);
  if (mapped === "community" && segs[1]) {
    return { route: "post-detail", param: decodeURIComponent(segs[1]), query };
  }
  const route = App.ui.routes.includes(mapped) ? mapped : "home";
  const param = segs[1] ? decodeURIComponent(segs[1]) : "";
  return { route, param, query };
};

App.ui.navigate = function navigate(routeOrHash) {
  const clean = String(routeOrHash || "home").replace(/^#\/?/, "");
  const head = clean.split("?")[0].split("/")[0];
  const mapped = App.ui.routeAliases[head];
  const normalized = mapped && !clean.includes("?") && !clean.includes("/") ? mapped : clean;
  const targetHash = "#/" + normalized;
  if (location.hash === targetHash) App.ui.applyRoute(App.ui.currentRoute());
  else location.hash = targetHash;
};

App.ui.currentRoute = function currentRoute() {
  return App.ui.parseLocation().route;
};

App.ui.applyRoute = function applyRoute(route) {
  const loc = App.ui.parseLocation();
  let activeRoute = route || loc.route;
  const isAdmin = App.state?.username === "admin";
  if (isAdmin && !String(activeRoute).startsWith("admin")) {
    location.hash = "#/admin/overview";
    return;
  }
  if (!isAdmin && String(activeRoute).startsWith("admin")) {
    location.hash = "#/home";
    return;
  }
  const navKey = App.ui.navGroupMap[activeRoute] || "home";
  document.querySelectorAll(".view").forEach((v) => {
    v.classList.toggle("active", v.dataset.view === activeRoute);
  });
  document.querySelectorAll(".nav-item").forEach((a) => {
    const active = activeRoute === "admin"
      ? (a.dataset.route === "admin" && (a.dataset.adminTab || "overview") === (loc.param || "overview"))
      : (a.dataset.route === navKey);
    a.classList.toggle("active", active);
    if (active) a.setAttribute("aria-current", "page");
    else a.removeAttribute("aria-current");
  });
  window.scrollTo({ top: 0 });
  if (typeof App.onRouteEnter === "function") App.onRouteEnter(activeRoute, loc);
};

App.ui.initRouter = function initRouter() {
  window.addEventListener("hashchange", () => App.ui.applyRoute(App.ui.currentRoute()));
  App.ui.applyRoute(App.ui.currentRoute());
};

/* ---------- 目的地封面图匹配 ---------- */

const DEST_IMAGES = [
  ["杭州", "img/dest-hangzhou.jpg"],
  ["西湖", "img/dest-hangzhou.jpg"],
  ["北京", "img/dest-beijing.jpg"],
  ["故宫", "img/dest-beijing.jpg"],
  ["成都", "img/dest-chengdu.jpg"],
  ["熊猫", "img/dest-chengdu.jpg"],
  ["大理", "img/dest-dali.jpg"],
  ["洱海", "img/dest-dali.jpg"],
  ["西安", "img/dest-xian.jpg"],
  ["长安", "img/dest-xian.jpg"],
  ["厦门", "img/dest-xiamen.jpg"],
  ["鼓浪屿", "img/dest-xiamen.jpg"],
  ["重庆", "img/dest-chongqing.jpg"],
  ["大阪", "img/dest-osaka.jpg"],
  ["京都", "img/dest-kyoto.jpg"],
  ["东京", "img/banner-hero.jpg"],
  ["日本", "img/dest-osaka.jpg"],
];

App.covers = {
  _key: "travelCustomCoversV1",
  _load() {
    try { return JSON.parse(localStorage.getItem(this._key) || "{}") || {}; } catch { return {}; }
  },
  get(type, id) {
    if (!type || !id) return "";
    return this._load()[`${type}:${id}`] || "";
  },
  set(type, id, url) {
    if (!type || !id) return;
    const map = this._load();
    if (url) map[`${type}:${id}`] = url;
    else delete map[`${type}:${id}`];
    try { localStorage.setItem(this._key, JSON.stringify(map)); } catch {}
  },
  pickFile(onLoad) {
    const inp = document.createElement("input");
    inp.type = "file";
    inp.accept = "image/*";
    inp.onchange = (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => onLoad(String(reader.result || ""));
      reader.readAsDataURL(file);
    };
    inp.click();
  },
};

App.ui.destCover = function destCover(text) {
  const s = String(text || "");
  if (s.includes("灵隐")) return "img/spot-hz-lingyin.jpg";
  if (s.includes("西溪")) return "img/spot-hz-xixi.jpg";
  if (s.includes("龙井") && !s.includes("西湖风景区")) return "img/spot-hz-longjing.jpg";
  for (const [kw, path] of DEST_IMAGES) {
    if (s.includes(kw)) return path;
  }
  return "img/banner-hero.jpg";
};

/* ---------- 通用状态与分页组件 ---------- */

App.ui.emptyState = function emptyState(opts = {}) {
  return `<div class="empty-state card">
    <div class="empty-icon"><svg class="icon" aria-hidden="true"><use href="#${opts.icon || "i-map"}"/></svg></div>
    <p class="empty-title">${App.esc(opts.title || "暂无内容")}</p>
    ${opts.desc ? `<p class="hint">${App.esc(opts.desc)}</p>` : ""}
    ${opts.actionText ? `<a class="btn primary" ${opts.actionRoute ? `href="#/${opts.actionRoute}"` : ""} ${opts.actionId ? `id="${opts.actionId}"` : ""}>${App.esc(opts.actionText)}</a>` : ""}
  </div>`;
};

App.ui.loadingState = function loadingState(text = "加载中…") {
  return `<div class="empty-state card"><span class="spin" role="status"></span>${App.esc(text)}</div>`;
};

App.ui.skeletonCards = function skeletonCards(n = 3) {
  let html = '<div class="trip-grid-3">';
  for (let i = 0; i < n; i++) html += '<div class="card skeleton skeleton-card"></div>';
  return html + "</div>";
};

App.ui.errorState = function errorState(message, retryId) {
  return `<div class="empty-state card">
    <div class="empty-icon"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></div>
    <p class="empty-title">加载失败</p>
    <p class="hint" data-state="error">${App.esc(message)}</p>
    ${retryId ? `<button id="${retryId}" class="btn" type="button">重试</button>` : ""}
  </div>`;
};

App.ui.pagerHtml = function pagerHtml(page, totalPages, total) {
  return `<button class="btn small" type="button" data-page="${page - 1}" ${page <= 1 ? "disabled" : ""}>上一页</button>
    <span class="num">第 ${page} / ${totalPages} 页 · 共 ${total} 条</span>
    <button class="btn small" type="button" data-page="${page + 1}" ${page >= totalPages ? "disabled" : ""}>下一页</button>`;
};

/* ---------- 收藏（仅登录后同步 PostgreSQL，未登录禁止增删本地伪造数据） ---------- */

App.fav = {
  _cache: null,
  list() {
    if (!App.state.token) return [];
    return Array.isArray(this._cache) ? this._cache : [];
  },
  async sync(throwOnError = false) {
    if (!App.state.token) {
      this._cache = null;
      return [];
    }
    try {
      const rows = await App.api.favorites.list();
      this._cache = Array.isArray(rows) ? rows : [];
      return this._cache;
    } catch (e) {
      if (throwOnError) throw e;
      return this.list();
    }
  },
  has(name, location) {
    if (!App.state.token) return false;
    const loc = location || "";
    return this.list().some((f) => f.name === name && (f.location || "") === loc);
  },
  async add(item) {
    if (!App.state.token) {
      throw new Error("请先登录后再收藏地点");
    }
    const payload = {
      name: item.name,
      location: item.location || "",
      dest: item.dest || "",
      note: item.note || "",
      category: item.category || "",
      rating: item.rating != null && item.rating !== "" ? Number(item.rating) : null,
      tags: Array.isArray(item.tags) ? item.tags : [],
      openingHours: item.openingHours || "",
      ticketInfo: item.ticketInfo || "",
      lng: item.lng ?? null,
      lat: item.lat ?? null,
    };
    const res = await App.api.favorites.add(payload);
    if (res.added && res.item) {
      this._cache = [res.item, ...(this._cache || [])];
      return true;
    }
    return false;
  },
  async update(id, patch) {
    if (!App.state.token) {
      throw new Error("请先登录后再管理收藏");
    }
    const updated = await App.api.favorites.update(id, patch);
    this._cache = (this._cache || []).map((f) => (f.id === id ? updated : f));
    return updated;
  },
  async remove(id) {
    if (!App.state.token) {
      throw new Error("请先登录后再管理收藏");
    }
    await App.api.favorites.remove(id);
    this._cache = (this._cache || []).filter((f) => f.id !== id);
  },
};

/* ---------- 日期、状态与真实距离工具 ---------- */

App.ui.fmtDate = function fmtDate(iso) {
  if (!iso) return "";
  try {
    const d = new Date(iso);
    if (isNaN(d.getTime())) return String(iso);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  } catch { return String(iso); }
};

App.ui.addDays = function addDays(isoDate, offset) {
  if (!isoDate) return "";
  const parts = String(isoDate).split("-").map(Number);
  if (parts.length !== 3 || parts.some(isNaN)) return "";
  const d = new Date(parts[0], parts[1] - 1, parts[2] + offset);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
};

App.ui.fmtShortDay = function fmtShortDay(isoDate, offset) {
  const target = App.ui.addDays(isoDate, offset);
  if (!target) return "";
  const parts = target.split("-").map(Number);
  const d = new Date(parts[0], parts[1] - 1, parts[2]);
  const weekdays = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];
  return `${parts[1]}月${parts[2]}日 ${weekdays[d.getDay()]}`;
};

App.ui.tripStatus = function tripStatus(startDate, days) {
  if (!startDate) return { key: "ongoing", label: "待出发", chipClass: "status-chip on" };
  const parts = String(startDate).split("-").map(Number);
  if (parts.length !== 3 || parts.some(isNaN)) return { key: "ongoing", label: "进行中", chipClass: "status-chip on" };
  const start = new Date(parts[0], parts[1] - 1, parts[2]);
  const end = new Date(parts[0], parts[1] - 1, parts[2] + Math.max(0, (Number(days) || 1) - 1));
  const now = new Date();
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  if (today > end) return { key: "completed", label: "已完成", chipClass: "status-chip" };
  return { key: "ongoing", label: today >= start ? "进行中" : "待出发", chipClass: "status-chip on" };
};

App.ui.calcRouteKm = function calcRouteKm(points) {
  if (!points || points.length < 2) return 0;
  let km = 0;
  const toRad = (deg) => (deg * Math.PI) / 180;
  for (let i = 1; i < points.length; i++) {
    const a = points[i - 1], b = points[i];
    if (a.lat == null || a.lng == null || b.lat == null || b.lng == null) continue;
    const dLat = toRad(b.lat - a.lat);
    const dLng = toRad(b.lng - a.lng);
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.sin(dLng / 2) ** 2;
    km += 2 * 6371 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
  }
  return Math.round(km * 10) / 10;
};

/* ---------- 行程详情页组件 (我的行程子-查看详情.png) ---------- */

App.ui.budgetCard = function budgetCard(plan) {
  const b = plan.budgetBreakdown || {};
  const rows = [
    ["交通", b.transport, "i-route"],
    ["住宿", b.accommodation, "i-bed"],
    ["景点门票", b.tickets, "i-ticket"],
    ["餐饮", b.food, "i-utensils"],
    ["其他", b.other, "i-wallet"],
  ].filter(([, v]) => v != null && Number(v) > 0);

  if (!rows.length && plan.budgetEstimate == null) return "";

  const tiles = rows.map(([label, v, icon]) => `<div class="budget-tile">
    <div class="budget-tile-label"><svg class="icon" aria-hidden="true"><use href="#${icon}"/></svg>${App.esc(label)}</div>
    <div class="budget-tile-val num">¥${App.esc(v)}</div>
  </div>`).join("");

  const totalLabel = "预计总计";
  const totalTile = plan.budgetEstimate != null
    ? `<div class="budget-tile total">
        <div class="budget-tile-label"><svg class="icon" aria-hidden="true"><use href="#i-wallet"/></svg>${totalLabel}</div>
        <div class="budget-tile-val num">¥${App.esc(plan.budgetEstimate)}</div>
      </div>`
    : "";

  return `<div class="budget-grid-v2">${tiles}${totalTile}</div>`;
};

App.ui.itemCard = function itemCard(item, dayIndex, idx, opts = {}) {
  const srcMap = {
    kb: ["攻略", "src-kb"],
    web: ["联网", "src-web"],
    manual: ["手动", "src-manual"],
    generated: ["规划", "src-ai"],
  };
  const t = srcMap[item.sourceType] || srcMap.generated;
  const faved = App.fav.has(item.title, item.location || "");
  const editMode = !!opts.editMode;
  const totalInDay = opts.totalInDay || 1;
  const itemKey = `${dayIndex}-${idx}`;

  return `<li class="item-card${editMode ? "" : " clickable"}" data-item-key="${App.esc(itemKey)}" data-day-idx="${dayIndex}" data-item-idx="${idx}">
    <button class="fav-star${faved ? " on" : ""}" type="button" title="${faved ? "取消收藏" : "收藏此地点"}" aria-label="${faved ? "取消收藏" : "收藏此地点"}"
      data-fav="1" data-name="${App.esc(item.title || "")}" data-loc="${App.esc(item.location || "")}"
      data-note="${App.esc(item.description || "")}" data-type="${App.esc(item.type || "")}" data-key="${App.esc(itemKey)}">
      <svg class="icon" aria-hidden="true"><use href="#i-star"/></svg>
    </button>
    <div class="item-head">
      ${item.time ? `<time class="item-time num">${App.esc(item.time)}</time>` : ""}
      ${item.type ? `<span class="item-type">${App.esc(item.type)}</span>` : ""}
      <span class="item-title">${App.esc(item.title || "")}</span>
      ${item.durationMinutes ? `<span class="item-meta-pill num">建议 ${App.esc(item.durationMinutes)} 分钟</span>` : ""}
      ${item.cost != null ? `<span class="item-cost num">${item.cost > 0 ? "约 ¥" + App.esc(item.cost) : "免费"}</span>` : ""}
      <span class="src-tag ${t[1]}">${t[0]}</span>
    </div>
    ${item.description ? `<p class="item-desc">${App.esc(item.description)}</p>` : ""}
    <div class="item-foot-meta">
      ${item.location ? `<span class="item-meta-pill"><svg class="icon" aria-hidden="true"><use href="#i-pin"/></svg>${App.esc(item.location)}</span>` : ""}
      ${!editMode && item.lng != null && item.lat != null ? `<button class="text-link" type="button" data-focus-map="${App.esc(item.title || "")}">地图定位</button>` : ""}
    </div>
    ${item.tip ? `<div class="item-tip">贴士：${App.esc(item.tip)}</div>` : ""}
    ${editMode ? `<div class="item-edit-actions">
      <button class="btn small" type="button" data-item-act="up" ${idx === 0 ? "disabled" : ""}><svg class="icon" aria-hidden="true"><use href="#i-up"/></svg> 上移</button>
      <button class="btn small" type="button" data-item-act="down" ${idx >= totalInDay - 1 ? "disabled" : ""}><svg class="icon" aria-hidden="true"><use href="#i-down"/></svg> 下移</button>
      <button class="btn small" type="button" data-item-act="edit"><svg class="icon" aria-hidden="true"><use href="#i-edit"/></svg> 编辑</button>
      <button class="btn small danger" type="button" data-item-act="delete"><svg class="icon" aria-hidden="true"><use href="#i-trash"/></svg> 删除</button>
    </div>` : ""}
  </li>`;
};

App.ui.timeline = function timeline(plan, startDate, opts = {}) {
  const days = plan.dayPlans || [];
  if (!days.length) return `<p class="hint">行程内容为空。</p>`;
  const baseDate = plan.startDate || startDate || "";
  const editMode = !!opts.editMode;
  return `<ol class="timeline">` + days.map((day, idx) => {
    const dayNum = day.dayIndex ?? (idx + 1);
    const shortDate = baseDate ? App.ui.fmtShortDay(baseDate, idx) : "";
    const list = day.items || [];
    const items = list.map((item, i) => App.ui.itemCard(item, idx, i, { editMode, totalInDay: list.length })).join("");
    return `<li class="day-block" data-day-idx="${idx}">
      <div class="day-aside">
        <span class="day-badge num">第${App.esc(dayNum)}天</span>
        ${shortDate ? `<time class="day-date num">${App.esc(shortDate)}</time>` : ""}
      </div>
      <div class="day-content">
        ${day.theme ? `<h3 class="day-theme">${App.esc(day.theme)}</h3>` : ""}
        <ol class="day-items">${items || '<li class="hint">当日暂无活动</li>'}</ol>
        ${editMode ? `<button class="btn small day-add-btn" type="button" data-add-item-day="${idx}"><svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg> 在第 ${App.esc(dayNum)} 天添加活动</button>` : ""}
      </div>
    </li>`;
  }).join("") + `</ol>`;
};

App.ui.routePanel = function routePanel(plan) {
  const days = plan.dayPlans || [];
  if (!days.length) return `<p class="hint">暂无路线信息。</p>`;
  const dest = plan.destination || "";
  return `<ol class="route-days">` + days.map((day, dIdx) => {
    const stops = (day.items || []).filter((it) => it.location || it.title);
    const listHtml = stops.map((it, i) => {
      const q = (it.location || it.title || "").trim();
      const amapUrl = it.lng != null && it.lat != null
        ? `https://uri.amap.com/marker?position=${it.lng},${it.lat}&name=${encodeURIComponent(it.title || q)}`
        : `https://uri.amap.com/search?keyword=${encodeURIComponent(dest ? dest + " " + q : q)}&city=${encodeURIComponent(dest)}`;
      return `<li class="route-stop">
        <span class="route-num num">${i + 1}</span>
        <div class="route-stop-main">
          <div class="route-stop-name">${App.esc(it.title || q)}</div>
          <div class="route-stop-loc num">${App.esc(it.location || dest)}${it.time ? " · " + App.esc(it.time) : ""}</div>
        </div>
        <a class="btn small" href="${App.esc(amapUrl)}" target="_blank" rel="noopener">高德导航</a>
      </li>`;
    }).join("");
    return `<li class="route-day-block">
      <h3 class="route-day-title">第${App.esc(day.dayIndex ?? (dIdx + 1))}天${day.theme ? " · " + App.esc(day.theme) : ""}</h3>
      <ol class="route-stop-list">${listHtml || '<li class="hint">当日无具体地点</li>'}</ol>
    </li>`;
  }).join("") + `</ol>`;
};

App.ui.costPanel = function costPanel(plan) {
  let html = "";
  const warnTagOf = (w) => {
    const s = String(w || "");
    if (/重叠/.test(s)) return "时段重叠";
    if (/公里|转场|顺路/.test(s)) return "转场距离";
    if (/偏紧|偏满|精简/.test(s)) return "节奏偏紧";
    if (/预算|超支/.test(s)) return "预算提醒";
    return "行程提醒";
  };
  const renderWarnItem = (w, stripDayPrefix) => {
    const text = stripDayPrefix ? String(w).replace(/^第\s*\d+\s*天\s*/, "") : String(w);
    return `<li class="cost-item cost-item-warn">
      <span class="cost-item-badge warn">${App.esc(warnTagOf(w))}</span>
      <span class="cost-item-text">${App.esc(text)}</span>
    </li>`;
  };
  if (plan.warnings && plan.warnings.length) {
    const groups = new Map();
    plan.warnings.forEach((w) => {
      const m = String(w).match(/第\s*(\d+)\s*天|Day\s*(\d+)/i);
      const key = m ? `day-${m[1] || m[2]}` : "general";
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(w);
    });
    const keys = Array.from(groups.keys()).sort((a, b) => {
      if (a === "general") return 1;
      if (b === "general") return -1;
      return Number(a.slice(4)) - Number(b.slice(4));
    });
    const labelOf = (k) => (k === "general" ? "通用提醒" : `第${k.slice(4)}天`);
    if (keys.length > 1) {
      const firstKey = keys[0];
      const tabs = keys.map((k) =>
        `<button type="button" class="btn small${k === firstKey ? " primary" : ""}" role="tab" aria-selected="${k === firstKey ? "true" : "false"}" data-warn-day-tab="${k}">${App.esc(labelOf(k))} (${groups.get(k).length})</button>`
      ).join("") + `<button type="button" class="btn small" role="tab" aria-selected="false" data-warn-day-tab="all">全部 (${plan.warnings.length})</button>`;
      const panels = keys.map((k) =>
        `<div class="cost-day-group" data-warn-day-panel="${k}"${k === firstKey ? "" : " hidden"}>
          <div class="cost-day-title">${App.esc(labelOf(k))}</div>
          <ul class="cost-item-list">${groups.get(k).map((w) => renderWarnItem(w, k !== "general")).join("")}</ul>
        </div>`
      ).join("");
      html += `<div class="risk-block" role="alert">
        <b>可行性提醒（按天分类）</b>
        <div class="cost-day-tabs" role="tablist" aria-label="按天查看提醒">${tabs}</div>
        ${panels}
      </div>`;
    } else {
      html += `<div class="risk-block" role="alert"><b>可行性提醒</b><ul class="cost-item-list">${plan.warnings.map((w) => renderWarnItem(w, false)).join("")}</ul></div>`;
    }
  }
  if (plan.budgetLimit != null && plan.budgetEstimate != null) {
    const diff = Math.round(Number(plan.budgetLimit) - Number(plan.budgetEstimate));
    const over = diff < 0;
    html += `<div class="${over ? "risk-block" : "tips-block"}"><b>预算对比</b>
      <p class="num" style="margin-top:var(--space-2)">设定上限 ¥${App.esc(plan.budgetLimit)} · 当前预估 ¥${App.esc(plan.budgetEstimate)}（${over ? `超出约 ¥${Math.abs(diff)}，建议在「调整方案」中压缩住宿或餐饮` : `仍在预算内，结余约 ¥${diff}`}）</p>
    </div>`;
  }
  if (plan.tips && plan.tips.length) {
    const tipTagOf = (t) => {
      const s = String(t || "");
      if (/机票|航班|直飞|中转|高铁|动车|地铁|机场|快线|交通|通票|步行/.test(s)) return "交通";
      if (/住宿|青旅|胶囊|酒店|民宿/.test(s)) return "住宿";
      if (/餐饮|美食|便利店|超市|小吃|拉面|牛丼|立食/.test(s)) return "餐饮";
      if (/门票|免费|预约|开放|打卡|拍照|机位/.test(s)) return "游玩";
      return "贴士";
    };
    html += `<div class="tips-block">
      <b>实用贴士</b>
      <ul class="cost-item-list">${plan.tips.map((t, i) => `
        <li class="cost-item">
          <span class="cost-item-badge">${App.esc(tipTagOf(t))}</span>
          <span class="cost-item-text">${App.esc(t)}</span>
        </li>`).join("")}
      </ul>
    </div>`;
  }
  return html || `<p class="hint">当前行程暂无额外提醒或实用贴士。</p>`;
};

App.ui.tripHero = function tripHero(plan, meta, detail) {
  const fallbackCover = App.ui.destCover(plan.destination || plan.title);
  const cover = App.covers.get("trip", detail?.id || App.state.tripId) || fallbackCover;
  const pills = [];
  if (plan.destination) pills.push(`<span class="tag">${App.esc(plan.destination)}</span>`);
  if (detail && detail.version) pills.push(`<span class="tag num">v${App.esc(detail.version)}</span>`);
  if (plan.pace) pills.push(`<span class="tag">${App.esc(plan.pace)}</span>`);
  if (plan.interests && plan.interests.length) {
    plan.interests.slice(0, 3).forEach((tag) => pills.push(`<span class="tag">${App.esc(tag)}</span>`));
  }
  if (plan.warnings && plan.warnings.length) {
    pills.push(`<span class="tag warn num">${plan.warnings.length} 条提醒</span>`);
  }
  return `<div class="trip-hero">
    <div class="trip-hero-cover"><img src="${App.esc(cover)}" alt="${App.esc(plan.destination || "行程封面")}" onerror="this.onerror=null;this.src='${App.esc(fallbackCover)}'"></div>
    <div class="trip-hero-body">
      <h2 class="trip-hero-title">${App.esc(plan.title || (plan.destination || "") + "行程")}</h2>
      <p class="trip-hero-meta num">${App.esc(meta)}</p>
      ${pills.length ? `<div class="tag-row">${pills.join("")}</div>` : ""}
      ${plan.summary ? `<p class="trip-hero-summary">${App.esc(plan.summary)}</p>` : ""}
    </div>
  </div>`;
};

App.ui.spotDetail = function spotDetail(item, dest, geo) {
  const name = item.title || item.name || "地点详情";
  const loc = item.location || dest || "";
  const cover = App.ui.destCover(dest || loc || name);
  const lng = item.lng ?? geo?.lng ?? null;
  const lat = item.lat ?? geo?.lat ?? null;
  const amapUrl = lng != null && lat != null
    ? `https://uri.amap.com/marker?position=${lng},${lat}&name=${encodeURIComponent(name)}`
    : `https://uri.amap.com/search?keyword=${encodeURIComponent(dest ? dest + " " + (loc || name) : (loc || name))}`;
  const faved = App.fav.has(name, loc);

  return `<div class="post-detail">
    <div class="dialog-head" style="margin-bottom:var(--space-3)">
      <div class="dialog-head-text">
        <h2 class="dialog-title">${App.esc(name)}</h2>
        ${loc ? `<p class="dialog-sub"><svg class="icon" style="vertical-align:-2px;margin-right:4px" aria-hidden="true"><use href="#i-pin"/></svg>${App.esc(loc)}</p>` : ""}
      </div>
      <button id="btnSpotClose" class="icon-btn" type="button" aria-label="关闭"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></button>
    </div>

    <div class="spot-detail-cover">
      <img src="${App.esc(cover)}" alt="${App.esc(name)}">
    </div>

    <div class="spot-meta-grid">
      <div class="spot-meta-cell">
        <div class="spot-meta-label">分类</div>
        <div class="spot-meta-val">${App.esc(item.category || item.type || "旅行地点")}</div>
      </div>
      <div class="spot-meta-cell">
        <div class="spot-meta-label">推荐时段 / 评分</div>
        <div class="spot-meta-val num">${item.rating != null ? `<svg class="icon" style="width:13px;height:13px;fill:currentColor;vertical-align:-2px;margin-right:2px;color:var(--color-status-warning)" aria-hidden="true"><use href="#i-star"/></svg>${Number(item.rating).toFixed(1)} 分` : App.esc(item.time || "自由安排")}${item.durationMinutes ? ` · ${item.durationMinutes} 分钟` : ""}</div>
      </div>
      <div class="spot-meta-cell">
        <div class="spot-meta-label">预估费用</div>
        <div class="spot-meta-val num">${item.cost != null ? (item.cost > 0 ? "¥" + item.cost : "免费") : "未标注"}</div>
      </div>
      <div class="spot-meta-cell">
        <div class="spot-meta-label">地理坐标</div>
        <div class="spot-meta-val num">${lng != null && lat != null ? `${Number(lng).toFixed(4)}, ${Number(lat).toFixed(4)}` : "待解析"}</div>
      </div>
    </div>

    ${(item.description || item.note) ? `<div class="post-detail-content">${App.esc(item.description || item.note)}</div>` : ""}
    ${item.tip ? `<div class="item-tip" style="margin-bottom:var(--space-3)">实用贴士：${App.esc(item.tip)}</div>` : ""}

    <div class="auth-actions">
      <button id="btnSpotFav" class="btn small dialog-foot-left${faved ? " active-fav" : ""}" type="button">
        <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg> ${faved ? "已收藏" : "收藏地点"}
      </button>
      <a class="btn small" href="${App.esc(amapUrl)}" target="_blank" rel="noopener">高德导航</a>
      <button id="btnSpotPlanDest" class="btn small primary" type="button">加入智能规划</button>
    </div>
  </div>`;
};

App.ui.renderPlanPage = function renderPlanPage(plan, tripId) {
  const layout = document.getElementById("planLayout");
  const empty = document.getElementById("planEmpty");
  const activePlan = App.state.tripEditMode && App.state.tripDraftPlan ? App.state.tripDraftPlan : plan;
  if (!activePlan || !(activePlan.dayPlans || []).length) {
    if (empty) empty.hidden = false;
    if (layout) layout.hidden = true;
    return;
  }
  if (empty) empty.hidden = true;
  if (layout) layout.hidden = false;

  const days = (activePlan.dayPlans || []).length;
  const startDate = activePlan.startDate || "";
  const endDate = startDate ? App.ui.addDays(startDate, Math.max(0, days - 1)) : "";
  const metaBits = [];
  if (startDate && endDate && days > 1) metaBits.push(`${startDate} – ${endDate}`);
  else if (startDate) metaBits.push(startDate);
  metaBits.push(`${days} 天`);
  if (activePlan.travelers) metaBits.push(activePlan.travelers);

  document.getElementById("tripHero").innerHTML = App.ui.tripHero(activePlan, metaBits.join(" · "), App.state.tripDetail);
  const resolvedTripId = tripId || App.state.tripDetail?.id || App.state.tripId;
  const resolvedDest = activePlan.destination || "";
  if (resolvedTripId && resolvedDest && !App.covers.get("trip", resolvedTripId)) {
    const fallbackCover = App.ui.destCover(resolvedDest);
    if (!fallbackCover || fallbackCover.includes("banner-hero")) {
      fetch(`/api/info/poi-image?keyword=${encodeURIComponent(resolvedDest)}`)
        .then((r) => (r.ok ? r.json() : null))
        .then((d) => {
          if (d?.url) {
            App.covers.set("trip", resolvedTripId, d.url);
            const heroImg = document.querySelector("#tripHero .trip-hero-cover img");
            if (heroImg) heroImg.src = d.url;
          }
        })
        .catch(() => {});
    }
  }

  const budgetHtml = App.ui.budgetCard(activePlan);
  const budgetCard = document.getElementById("budgetCard");
  if (budgetHtml) {
    budgetCard.hidden = false;
    budgetCard.innerHTML = budgetHtml;
  } else {
    budgetCard.hidden = true;
  }

  const tlEl = document.getElementById("sub-panel-timeline");
  const dayTabsHtml = days > 1
    ? `<div class="plan-day-tabs" role="tablist" aria-label="按天查看行程" style="display:flex;gap:var(--space-2);flex-wrap:wrap;margin-bottom:var(--space-4)">
        ${(activePlan.dayPlans || []).map((d, idx) => {
          const dn = d.dayIndex ?? (idx + 1);
          const sd = startDate ? App.ui.fmtShortDay(startDate, idx) : "";
          return `<button type="button" class="btn small${idx === 0 ? " primary" : ""}" role="tab" aria-selected="${idx === 0 ? "true" : "false"}" data-plan-day-tab="${idx}">第${App.esc(dn)}天${sd ? ` · ${App.esc(sd)}` : ""}</button>`;
        }).join("")}
        <button type="button" class="btn small" role="tab" aria-selected="false" data-plan-day-tab="all">全部天数</button>
      </div>`
    : "";
  tlEl.innerHTML = dayTabsHtml + App.ui.timeline(activePlan, startDate, { editMode: App.state.tripEditMode });
  if (days > 1) {
    const applyDayFilter = (val) => {
      tlEl.querySelectorAll("[data-plan-day-tab]").forEach((b) => {
        const active = String(b.dataset.planDayTab) === String(val);
        b.classList.toggle("primary", active);
        b.setAttribute("aria-selected", active ? "true" : "false");
      });
      tlEl.querySelectorAll(".day-block[data-day-idx]").forEach((li) => {
        li.hidden = val !== "all" && String(li.dataset.dayIdx) !== String(val);
      });
    };
    tlEl.querySelectorAll("[data-plan-day-tab]").forEach((b) => {
      b.addEventListener("click", () => applyDayFilter(b.dataset.planDayTab));
    });
    applyDayFilter("0");
  }
  const costEl = document.getElementById("sub-panel-cost");
  costEl.innerHTML = App.ui.costPanel(activePlan);
  costEl.querySelectorAll("[data-warn-day-tab]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const val = btn.dataset.warnDayTab;
      costEl.querySelectorAll("[data-warn-day-tab]").forEach((b) => {
        const on = b.dataset.warnDayTab === val;
        b.classList.toggle("primary", on);
        b.setAttribute("aria-selected", on ? "true" : "false");
      });
      costEl.querySelectorAll("[data-warn-day-panel]").forEach((p) => {
        p.hidden = val !== "all" && p.dataset.warnDayPanel !== val;
      });
    });
  });

  const cityPill = document.getElementById("mapCityPill");
  if (cityPill) cityPill.textContent = activePlan.destination || "";

  const favBtn = document.getElementById("btnFavTrip");
  if (favBtn) {
    const title = activePlan.title || (activePlan.destination || "") + "行程";
    const faved = App.fav.has(title, activePlan.destination || "");
    favBtn.classList.toggle("active-fav", faved);
    favBtn.innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-star"/></svg> ${faved ? "已收藏" : "收藏"}`;
  }

  const editBar = document.getElementById("planEditBar");
  const editBtn = document.getElementById("btnEditTrip");
  if (editBar) editBar.hidden = !App.state.tripEditMode;
  if (editBtn) {
    editBtn.innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-edit"/></svg> ${App.state.tripEditMode ? "退出编辑" : "编辑日程"}`;
  }
};

/** 基于真实坐标的轻量 SVG 路线图（Leaflet 离线兜底）。 */
App.ui.renderGeoPlot = function renderGeoPlot(points, city, fallbackUrl) {
  if (!points || !points.length) return "";
  const w = 320, h = 200, padX = 40, padY = 30;
  const lngs = points.map((p) => p.lng), lats = points.map((p) => p.lat);
  const minLng = Math.min(...lngs), maxLng = Math.max(...lngs);
  const minLat = Math.min(...lats), maxLat = Math.max(...lats);
  const spanLng = maxLng - minLng || 0.02, spanLat = maxLat - minLat || 0.02;

  const coords = points.map((p) => ({
    ...p,
    x: points.length === 1 ? 160 : Math.round(padX + ((p.lng - minLng) / spanLng) * (w - padX * 2)),
    y: points.length === 1 ? 100 : Math.round(h - padY - ((p.lat - minLat) / spanLat) * (h - padY * 2)),
  }));

  const polyline = coords.map((c) => `${c.x},${c.y}`).join(" ");
  const pins = coords.map((c, i) => `
    <g>
      <circle cx="${c.x}" cy="${c.y}" r="11" class="geo-pin"/>
      <text x="${c.x}" y="${c.y + 4}" text-anchor="middle" class="geo-pin-num">${i + 1}</text>
    </g>`).join("");

  const legend = coords.map((c, i) => {
    const uri = `https://uri.amap.com/marker?position=${c.lng},${c.lat}&name=${encodeURIComponent(c.name || city)}`;
    return `<li class="geo-legend-item">
      <span class="geo-legend-num num">${i + 1}</span>
      <span class="geo-legend-name">${App.esc(c.name)}</span>
      <a class="geo-legend-link" href="${App.esc(uri)}" target="_blank" rel="noopener">导航</a>
    </li>`;
  }).join("");

  return `<div class="geo-canvas">
    <svg class="geo-svg" viewBox="0 0 ${w} ${h}" role="img" aria-label="${App.esc(city)} 路线示意图">
      <line x1="0" y1="66" x2="${w}" y2="66" class="geo-grid"/>
      <line x1="0" y1="133" x2="${w}" y2="133" class="geo-grid"/>
      <line x1="106" y1="0" x2="106" y2="${h}" class="geo-grid"/>
      <line x1="213" y1="0" x2="213" y2="${h}" class="geo-grid"/>
      ${coords.length > 1 ? `<polyline points="${polyline}" class="geo-line"/>` : ""}
      ${pins}
    </svg>
  </div>
  <ol class="geo-legend">${legend}</ol>
  ${fallbackUrl ? `<a class="btn small block" href="${App.esc(fallbackUrl)}" target="_blank" rel="noopener">在高德地图中打开 →</a>` : ""}`;
};

/* ---------- 头像与 3 列社区帖子卡片 (旅游社区.png) ---------- */

App.ui.avatarInner = function avatarInner(avatarUrl, name) {
  if (avatarUrl) {
    return `<img class="avatar-img" src="${App.esc(avatarUrl)}" alt="${App.esc(name || "用户头像")}">`;
  }
  const ch = String(name || "").trim().charAt(0).toUpperCase();
  if (ch) return `<span>${App.esc(ch)}</span>`;
  return `<svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>`;
};

App.ui.postCard = function postCard(post, opts = {}) {
  const authorName = post.authorDisplayName || post.authorUsername || "旅友";
  const plan = post.tripPlan;
  const planDays = plan ? ((plan.dayPlans && plan.dayPlans.length) || plan.days || 0) : 0;
  const images = Array.isArray(post.images) ? post.images.filter(Boolean) : [];
  const cover = images[0] || App.covers.get("post", post.id) || App.ui.destCover(post.destination || plan?.destination || post.title);
  const isPrivate = String(post.visibility || "").toUpperCase() === "PRIVATE";
  const topBadge = planDays ? `${planDays}天 · ${plan.pace || "规划"}` : (isPrivate ? "私密笔记" : (post.destination || "游记"));

  if (opts.profileMode) {
    return `<article class="comm-card-v2" data-post-id="${App.esc(post.id)}">
      <div class="comm-card-cover" data-post-act="detail">
        <img src="${App.esc(cover)}" alt="${App.esc(post.title)}" loading="lazy">
        <span class="comm-cover-badge num">${App.esc(topBadge)}</span>
      </div>
      <div class="comm-card-body">
        <h3 class="comm-card-title" data-post-act="detail">${App.esc(post.title)}</h3>
        <p class="comm-card-excerpt">${App.esc(post.content || "")}</p>
        <div class="comm-card-metrics num">
          <span class="comm-card-metric is-like"><svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>${App.esc(post.likesCount ?? 0)}</span>
          <span class="comm-card-metric is-fav"><svg class="icon" aria-hidden="true"><use href="#i-star"/></svg>${App.esc(post.favoritesCount ?? post.likesCount ?? 0)}</span>
          ${isPrivate ? `<span class="hint">仅自己可见</span>` : ""}
        </div>
        <div class="comm-card-actions-split">
          <button class="btn small" type="button" data-post-act="detail">查看详情</button>
          <button class="btn small" type="button" data-post-act="edit">编辑</button>
        </div>
      </div>
    </article>`;
  }

  return `<article class="comm-card-v2" data-post-id="${App.esc(post.id)}">
    <div class="comm-card-cover" data-post-act="detail">
      <img src="${App.esc(cover)}" alt="${App.esc(post.title)}" loading="lazy">
      <span class="comm-cover-badge num">${App.esc(topBadge)}</span>
    </div>
    <div class="comm-card-body">
      <div class="comm-card-dest">${App.esc(post.destination || plan?.destination || "旅行分享")}${isPrivate ? " · 仅自己可见" : ""}</div>
      <h3 class="comm-card-title" data-post-act="detail">${App.esc(post.title)}</h3>
      <p class="comm-card-excerpt">${App.esc(post.content || "")}</p>
      <div class="comm-card-foot">
        <button class="post-author-btn" type="button" data-open-author="${App.esc(post.authorUsername)}" title="查看作者资料">
          <span class="post-avatar" style="width:24px;height:24px;font-size:11px">${App.ui.avatarInner(post.authorAvatarUrl, authorName)}</span>
          <span class="post-author-name" style="font-size:var(--font-size-caption)">${App.esc(authorName)}</span>
        </button>
        <div style="display:flex;align-items:center;gap:var(--space-2)">
          <button class="btn small ghost post-like-btn${post.likedByMe ? " active-like" : ""}" type="button" data-post-act="like" aria-pressed="${post.likedByMe ? "true" : "false"}">
            <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
            <span class="num">${App.esc(post.likesCount ?? 0)}</span>
          </button>
          ${opts.manageable && post.isMine ? `
            <button class="btn small" type="button" data-post-act="edit">编辑</button>
            <button class="btn small danger" type="button" data-post-act="delete">删除</button>
          ` : ""}
        </div>
      </div>
    </div>
  </article>`;
};

App.ui.postDetail = function postDetail(post) {
  const authorName = post.authorDisplayName || post.authorUsername || "旅友";
  const plan = post.tripPlan;
  const isPrivate = String(post.visibility || "").toUpperCase() === "PRIVATE";
  const budgetHtml = plan ? App.ui.budgetCard(plan) : "";

  return `<div class="post-detail">
    <div class="post-detail-top">
      <button class="post-author-btn" type="button" data-open-author="${App.esc(post.authorUsername)}">
        <span class="post-avatar">${App.ui.avatarInner(post.authorAvatarUrl, authorName)}</span>
        <span class="post-author-meta">
          <span class="post-author-name">${App.esc(authorName)}</span>
          ${post.authorSignature ? `<span class="post-author-sig">${App.esc(post.authorSignature)}</span>` : ""}
        </span>
      </button>
      <button id="btnPostDetailClose" class="icon-btn" type="button" aria-label="关闭"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></button>
    </div>

    <div class="post-detail-meta">
      ${post.destination ? `<span class="tag">${App.esc(post.destination)}</span>` : ""}
      ${isPrivate ? `<span class="status-chip"><svg class="icon" aria-hidden="true"><use href="#i-lock"/></svg>仅自己可见</span>` : `<span class="status-chip on">公开分享</span>`}
      ${post.createdAt ? `<time class="post-time num">发布于 ${App.esc(App.ui.fmtDate(post.createdAt))}</time>` : ""}
    </div>

    <h2 class="post-detail-title">${App.esc(post.title)}</h2>
    <div class="post-detail-content">${App.esc(post.content || "")}</div>

    ${plan ? `<div class="post-detail-trip">
      <div class="post-detail-trip-head">
        <div>
          <h3 class="card-title"><svg class="icon" aria-hidden="true"><use href="#i-map"/></svg>${App.esc(plan.title || "附带的旅行规划")}</h3>
          <p class="hint num">${App.esc(plan.destination || "")} · ${(plan.dayPlans || []).length} 天${plan.travelers ? " · " + App.esc(plan.travelers) : ""}</p>
        </div>
        <button id="btnDetailCloneTrip" class="btn primary small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-copy"/></svg> 保存为我的行程</button>
      </div>
      ${budgetHtml ? `<div class="post-detail-budget">${budgetHtml}</div>` : ""}
      <div class="post-detail-timeline">${App.ui.timeline(plan)}</div>
    </div>` : ""}

    <div class="auth-actions">
      <button id="btnDetailLike" class="btn small dialog-foot-left${post.likedByMe ? " active-like" : ""}" type="button">
        <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
        <span class="num">赞 (${App.esc(post.likesCount ?? 0)})</span>
      </button>
      ${post.isMine ? `
        <button id="btnDetailEdit" class="btn small" type="button">编辑</button>
        <button id="btnDetailDelete" class="btn small danger" type="button">删除</button>
      ` : ""}
    </div>
  </div>`;
};

/* ---------- 分享二维码与高清长图海报绘制 ---------- */

App.ui.drawQrCanvas = function drawQrCanvas(canvas, text) {
  if (!canvas) return;
  const ctx = canvas.getContext("2d");
  if (!ctx) return;
  const cs = getComputedStyle(document.documentElement);
  const dark = cs.getPropertyValue("--color-neutral-900").trim() || cs.getPropertyValue("--color-text").trim();
  const light = cs.getPropertyValue("--color-neutral-0").trim() || cs.getPropertyValue("--color-card").trim();
  const size = canvas.width || 76;
  const n = 21;
  const pad = 4;
  const cell = (size - pad * 2) / n;
  ctx.fillStyle = light;
  ctx.fillRect(0, 0, size, size);

  const grid = Array.from({ length: n }, () => new Array(n).fill(false));
  const finder = (ox, oy) => {
    for (let y = 0; y < 7; y++) {
      for (let x = 0; x < 7; x++) {
        const edge = x === 0 || x === 6 || y === 0 || y === 6;
        const inner = x >= 2 && x <= 4 && y >= 2 && y <= 4;
        grid[oy + y][ox + x] = edge || inner;
      }
    }
  };
  finder(0, 0);
  finder(n - 7, 0);
  finder(0, n - 7);
  for (let i = 8; i < n - 8; i++) {
    grid[6][i] = i % 2 === 0;
    grid[i][6] = i % 2 === 0;
  }
  const s = String(text || "travel");
  let seed = 2166136261;
  for (let i = 0; i < s.length; i++) {
    seed ^= s.charCodeAt(i);
    seed = Math.imul(seed, 16777619);
  }
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const inFinder = (x < 8 && y < 8) || (x >= n - 8 && y < 8) || (x < 8 && y >= n - 8) || x === 6 || y === 6;
      if (inFinder) continue;
      seed ^= (x * 73 + y * 139 + 17);
      seed = Math.imul(seed, 16777619);
      grid[y][x] = ((seed >>> 24) & 1) === 1;
    }
  }
  ctx.fillStyle = dark;
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      if (grid[y][x]) ctx.fillRect(pad + x * cell, pad + y * cell, Math.ceil(cell), Math.ceil(cell));
    }
  }
};

App.ui.downloadSharePoster = function downloadSharePoster(plan, shareUrl) {
  if (!plan) return;
  const cs = getComputedStyle(document.documentElement);
  const cPage = cs.getPropertyValue("--color-page").trim();
  const cCard = cs.getPropertyValue("--color-card").trim();
  const cText = cs.getPropertyValue("--color-text").trim();
  const cMuted = cs.getPropertyValue("--color-text-muted").trim();
  const cAccent = cs.getPropertyValue("--color-accent").trim();
  const cSoft = cs.getPropertyValue("--color-accent-soft").trim();
  const cBorder = cs.getPropertyValue("--color-border").trim();

  const w = 720;
  const days = (plan.dayPlans || []).slice(0, 6);
  const h = 520 + days.length * 108;
  const canvas = document.createElement("canvas");
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext("2d");
  if (!ctx) return;

  ctx.fillStyle = cPage;
  ctx.fillRect(0, 0, w, h);

  const finishDraw = (imgObj) => {
    const px = 36, py = 32, pw = w - 72, ph = h - 64;
    ctx.fillStyle = cCard;
    ctx.strokeStyle = cBorder;
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.roundRect(px, py, pw, ph, 20);
    ctx.fill();
    ctx.stroke();

    const imgH = 220;
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(px, py, pw, imgH, [20, 20, 0, 0]);
    ctx.clip();
    if (imgObj) {
      const ratio = Math.max(pw / imgObj.width, imgH / imgObj.height);
      const dw = imgObj.width * ratio, dh = imgObj.height * ratio;
      ctx.drawImage(imgObj, px + (pw - dw) / 2, py + (imgH - dh) / 2, dw, dh);
    } else {
      ctx.fillStyle = cSoft;
      ctx.fillRect(px, py, pw, imgH);
    }
    ctx.restore();

    let cy = py + imgH + 40;
    ctx.fillStyle = cText;
    ctx.font = "600 28px system-ui, 'PingFang SC', 'Microsoft YaHei', sans-serif";
    ctx.fillText(String(plan.title || (plan.destination || "") + "行程").slice(0, 22), px + 28, cy);

    cy += 34;
    ctx.fillStyle = cAccent;
    ctx.font = "500 16px system-ui, 'PingFang SC', sans-serif";
    ctx.fillText(`游迹 · AI 旅行规划助手   |   ${plan.days || days.length}天 · ${plan.travelers || "2人"}${plan.budgetEstimate ? " · ¥" + Math.round(plan.budgetEstimate) : ""}`, px + 28, cy);

    cy += 24;
    ctx.strokeStyle = cBorder;
    ctx.beginPath();
    ctx.moveTo(px + 28, cy);
    ctx.lineTo(px + pw - 28, cy);
    ctx.stroke();

    cy += 32;
    days.forEach((day, idx) => {
      const dNum = day.dayIndex ?? (idx + 1);
      ctx.fillStyle = cAccent;
      ctx.beginPath();
      ctx.arc(px + 36, cy - 6, 6, 0, Math.PI * 2);
      ctx.fill();

      ctx.fillStyle = cText;
      ctx.font = "600 20px system-ui, 'PingFang SC', sans-serif";
      ctx.fillText(`Day ${dNum} · ${String(day.theme || "精彩安排").slice(0, 24)}`, px + 54, cy);

      const lineStops = (day.items || []).slice(0, 4).map((it) => it.title || "").filter(Boolean).join(" → ");
      ctx.fillStyle = cMuted;
      ctx.font = "400 16px system-ui, 'PingFang SC', sans-serif";
      ctx.fillText((lineStops || "自由漫步探索").slice(0, 38), px + 54, cy + 28);
      cy += 98;
    });

    const qrBoxY = py + ph - 122;
    ctx.fillStyle = cPage;
    ctx.beginPath();
    ctx.roundRect(px + 28, qrBoxY, pw - 56, 94, 12);
    ctx.fill();

    const qrCanvas = document.createElement("canvas");
    qrCanvas.width = 74;
    qrCanvas.height = 74;
    App.ui.drawQrCanvas(qrCanvas, shareUrl || location.href);
    ctx.drawImage(qrCanvas, px + 40, qrBoxY + 10);

    ctx.fillStyle = cText;
    ctx.font = "600 18px system-ui, 'PingFang SC', sans-serif";
    ctx.fillText("扫码用手机查看行程", px + 130, qrBoxY + 42);
    ctx.fillStyle = cMuted;
    ctx.font = "400 14px system-ui, 'PingFang SC', sans-serif";
    ctx.fillText("游迹 · 让每一段旅程，都有迹可循", px + 130, qrBoxY + 68);

    const a = document.createElement("a");
    a.download = `${(plan.destination || "行程")}-游迹长图海报.png`;
    a.href = canvas.toDataURL("image/png");
    a.click();
    App.toast("已生成并下载长图海报", "success");
  };

  const img = new Image();
  img.onload = () => finishDraw(img);
  img.onerror = () => finishDraw(null);
  img.src = App.covers.get("trip", App.state.tripId) || App.ui.destCover(plan.destination || plan.title);
};

/* ---------- 行程详情页：预算与费用明细看板 ---------- */

App.ui.renderBudgetLedger = function renderBudgetLedger(ledger, dayFilter = 0) {
  if (!ledger) return App.ui.loadingState("正在加载预算与费用明细…");
  const planned = Math.round(ledger.plannedBudget || 0);
  const total = Math.round(ledger.totalExpense || 0);
  const perPerson = Math.round(ledger.perPersonExpense || 0);
  const remaining = Math.round(ledger.remainingBudget || 0);
  const over = remaining < 0;
  const usagePct = Number(ledger.budgetUsagePercent || 0).toFixed(1);

  const catClsMap = {
    "住宿费用": { seg: "acc", pill: "cat-acc", icon: "i-bed" },
    "交通出行": { seg: "trans", pill: "cat-trans", icon: "i-route" },
    "餐饮美食": { seg: "food", pill: "cat-food", icon: "i-utensils" },
    "景点门票": { seg: "ticket", pill: "cat-ticket", icon: "i-ticket" },
    "其他开销": { seg: "other", pill: "cat-other", icon: "i-wallet" },
  };

  const stats = (ledger.categoryBreakdown || []).filter((s) => s.amount > 0);
  const arcLen = Math.PI * 66;
  let offset = 0;
  const segmentsHtml = stats.map((s) => {
    const share = total > 0 ? s.amount / total : 0;
    const segLen = share * arcLen;
    const cls = catClsMap[s.category]?.seg || "other";
    const el = `<circle class="budget-donut-seg is-${cls}" cx="80" cy="80" r="66" transform="rotate(180 80 80)" stroke-dasharray="${segLen.toFixed(2)} ${(arcLen * 2).toFixed(2)}" stroke-dashoffset="${(-offset).toFixed(2)}"/>`;
    offset += segLen;
    return el;
  }).join("");

  const catRowsHtml = (ledger.categoryBreakdown || []).map((s) => {
    const info = catClsMap[s.category] || catClsMap["其他开销"];
    const w = Math.max(0, Math.min(100, Number(s.percent || 0)));
    return `<div class="budget-cat-row">
      <div class="budget-cat-head">
        <span class="budget-cat-name"><svg class="icon is-${info.seg}" aria-hidden="true"><use href="#${info.icon}"/></svg>${App.esc(s.category)}</span>
        <span class="budget-cat-nums num"><strong>¥${App.esc(Math.round(s.amount))}</strong><span>${Number(s.percent || 0).toFixed(1)}%</span></span>
      </div>
      <div class="budget-bar-track"><span class="budget-bar-fill is-${info.seg}" style="width:${w}%"></span></div>
    </div>`;
  }).join("");

  const allExpenses = ledger.expenses || [];
  const daySet = Array.from(new Set(allExpenses.map((e) => e.dayIndex || 1))).sort((a, b) => a - b);
  const filtered = dayFilter ? allExpenses.filter((e) => (e.dayIndex || 1) === dayFilter) : allExpenses;

  const grouped = new Map();
  filtered.forEach((e) => {
    const k = e.dayIndex || 1;
    if (!grouped.has(k)) grouped.set(k, []);
    grouped.get(k).push(e);
  });

  const ledgerListHtml = grouped.size
    ? Array.from(grouped.entries()).sort((a, b) => a[0] - b[0]).map(([dayIdx, rows]) => {
      const subTotal = Math.round(rows.reduce((s, r) => s + Number(r.amount || 0), 0));
      const dateStr = rows.find((r) => r.expenseDate)?.expenseDate || "";
      return `<div class="expense-day-group">
        <div class="expense-day-head num">
          <span>Day ${App.esc(dayIdx)}${dateStr ? ` · ${App.esc(dateStr)}` : ""}</span>
          <span class="expense-day-sub">（小计 ¥${App.esc(subTotal.toLocaleString())}）</span>
        </div>
        <div class="expense-day-rows">
          ${rows.map((r) => {
            const info = catClsMap[r.category] || catClsMap["其他开销"];
            return `<div class="expense-row" data-exp-id="${App.esc(r.id)}">
              <div class="expense-row-main">
                <span class="expense-row-title">${App.esc(r.title)}</span>
                ${r.note ? `<span class="expense-row-note">${App.esc(r.note)}</span>` : ""}
              </div>
              <span class="expense-cat-pill ${info.pill}">${App.esc(r.category)}</span>
              <span class="expense-row-amount num">¥${App.esc(Math.round(r.amount).toLocaleString())}</span>
              <div class="expense-row-actions">
                <button class="icon-btn" type="button" data-exp-edit="${App.esc(r.id)}" aria-label="编辑消费"><svg class="icon" aria-hidden="true"><use href="#i-edit"/></svg></button>
                <button class="icon-btn danger" type="button" data-exp-del="${App.esc(r.id)}" aria-label="删除消费"><svg class="icon" aria-hidden="true"><use href="#i-trash"/></svg></button>
              </div>
            </div>`;
          }).join("")}
        </div>
      </div>`;
    }).join("")
    : App.ui.emptyState({
      icon: "i-wallet",
      title: "暂无消费记录",
      desc: "点击右上角「+ 记一笔」添加住宿、交通、餐饮或门票消费明细。",
    });

  return `
    <div class="budget-kpi-grid">
      <div class="card budget-kpi-card">
        <div class="budget-kpi-label"><svg class="icon" aria-hidden="true"><use href="#i-wallet"/></svg>计划总预算</div>
        <div class="budget-kpi-val num">¥${App.esc(planned.toLocaleString())}</div>
        <div class="budget-kpi-sub">已设定目标预算</div>
      </div>
      <div class="card budget-kpi-card">
        <div class="budget-kpi-label"><svg class="icon is-accent" aria-hidden="true"><use href="#i-compass"/></svg>预计总花费</div>
        <div class="budget-kpi-val is-accent num">¥${App.esc(total.toLocaleString())}</div>
        <div class="budget-kpi-sub num">预算使用率 ${App.esc(usagePct)}%</div>
      </div>
      <div class="card budget-kpi-card">
        <div class="budget-kpi-label"><svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>人均花费</div>
        <div class="budget-kpi-val num">¥${App.esc(perPerson.toLocaleString())}</div>
        <div class="budget-kpi-sub num">基于 ${App.esc(ledger.travelersCount || 2)} 人同行计算</div>
      </div>
      <div class="card budget-kpi-card">
        <div class="budget-kpi-label"><svg class="icon" aria-hidden="true"><use href="#i-sliders"/></svg>${over ? "预算超支" : "剩余可用"}</div>
        <div class="budget-kpi-val num${over ? " is-danger" : ""}">¥${App.esc(Math.abs(remaining).toLocaleString())}</div>
        <div class="budget-kpi-sub">${over ? "已超出目标预算，建议适当调整" : "费用充足，处于安全区间"}</div>
      </div>
    </div>

    <div class="budget-detail-grid">
      <div class="card budget-breakdown-card">
        <div class="card-head-row">
          <h2 class="card-title"><svg class="icon" aria-hidden="true"><use href="#i-compass"/></svg>费用分类占比</h2>
          <span class="hint num">共计 ¥${App.esc(total.toLocaleString())}</span>
        </div>
        <div class="budget-gauge-wrap">
          <svg class="budget-gauge-svg" viewBox="0 0 160 92" aria-hidden="true">
            <path class="budget-donut-track" d="M 14 80 A 66 66 0 0 1 146 80"/>
            ${segmentsHtml}
          </svg>
          <div class="budget-gauge-center">
            <span class="budget-gauge-sub">总花费</span>
            <span class="budget-gauge-num num">¥${App.esc(total.toLocaleString())}</span>
          </div>
        </div>
        <div class="budget-cat-list">${catRowsHtml}</div>
        <div class="budget-advice-pill">
          <svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg>
          <span>${App.esc(ledger.smartAdvice || "")}</span>
        </div>
      </div>

      <div class="card budget-ledger-card">
        <div class="card-head-row">
          <h2 class="card-title"><svg class="icon" aria-hidden="true"><use href="#i-calendar"/></svg>每日消费清单</h2>
          <select id="expenseDayFilter" class="input slim num" aria-label="按日期筛选消费">
            <option value="0" ${dayFilter === 0 ? "selected" : ""}>按日期筛选 · 全部</option>
            ${daySet.map((d) => `<option value="${d}" ${dayFilter === d ? "selected" : ""}>仅看 Day ${d}</option>`).join("")}
          </select>
        </div>
        <div class="expense-ledger-list">${ledgerListHtml}</div>
      </div>
    </div>
  `;
};

/* ---------- 社区攻略帖子独立详情页 ---------- */

App.ui.renderPostPage = function renderPostPage(post, comments = []) {
  const authorName = post.authorDisplayName || post.authorUsername || "旅友";
  const images = Array.isArray(post.images) && post.images.length
    ? post.images.filter(Boolean)
    : (App.covers.get("post", post.id) ? [App.covers.get("post", post.id)] : []);
  const cover = images[0] || "";
  const plan = post.tripPlan;
  const paragraphs = String(post.content || "").split(/\n+/).filter((p) => p.trim());
  const formattedBody = paragraphs.map((p) => {
    const trimmed = p.trim();
    if (/^(\[Day\s*\d+|【|##)/i.test(trimmed)) {
      return `<h3 class="post-article-heading">${App.esc(trimmed.replace(/^##\s*/, ""))}</h3>`;
    }
    return `<p>${App.esc(trimmed)}</p>`;
  }).join("");

  const dayTimelineHtml = plan && (plan.dayPlans || []).length
    ? `<ol class="post-linked-days">
        ${plan.dayPlans.slice(0, 5).map((d, i) => {
          const dNum = d.dayIndex ?? (i + 1);
          const stops = (d.items || []).slice(0, 3).map((it) => `<li>${App.esc(it.title || "")}</li>`).join("");
          return `<li>
            <div class="post-linked-day-title num">Day ${dNum}${d.theme ? " · " + App.esc(d.theme) : ""}</div>
            ${stops ? `<ul class="post-linked-stops">${stops}</ul>` : ""}
          </li>`;
        }).join("")}
      </ol>`
    : `<p class="hint">该帖为纯游记分享，点击左上角返回社区查看更多线路攻略。</p>`;

  const commentsHtml = comments.length
    ? comments.map((c) => `<div class="post-comment-item" data-comment-id="${App.esc(c.id)}">
        <span class="post-avatar">${App.ui.avatarInner(c.authorAvatarUrl, c.authorDisplayName || c.authorUsername)}</span>
        <div class="post-comment-main">
          <div class="post-comment-head">
            <strong class="post-comment-author">${App.esc(c.authorDisplayName || c.authorUsername)}</strong>
            <span class="post-comment-time num">${App.esc(App.ui.fmtDate(c.createdAt))}</span>
          </div>
          <p class="post-comment-text">${App.esc(c.content)}</p>
        </div>
        <div class="post-comment-actions">
          <button class="btn small ghost post-cmt-like${c.likedByMe ? " active-like" : ""}" type="button" data-cmt-like="${App.esc(c.id)}">
            <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
            <span class="num">${App.esc(c.likesCount || 0)}</span>
          </button>
          ${c.isMine ? `<button class="icon-btn danger" type="button" data-cmt-del="${App.esc(c.id)}" aria-label="删除评论"><svg class="icon" aria-hidden="true"><use href="#i-trash"/></svg></button>` : ""}
        </div>
      </div>`).join("")
    : `<p class="hint" style="padding:var(--space-3) 0">暂无评论，快来分享你的看法吧。</p>`;

  return `
    <div class="post-page-topbar">
      <button id="btnPostPageBack" class="btn ghost small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-back"/></svg> 返回社区</button>
      <div class="post-page-top-actions">
        <button id="btnPostPageLike" class="btn small${post.likedByMe ? " active-like" : ""}" type="button">
          <svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg>
          <span class="num">${App.esc(post.likesCount ?? 0)}</span>
        </button>
        <button id="btnPostPageFav" class="btn small${post.favoritedByMe ? " active-fav" : ""}" type="button">
          <svg class="icon" aria-hidden="true"><use href="#i-star"/></svg>
          <span class="num">${post.favoritedByMe ? "已收藏" : "收藏"}</span>
        </button>
        <button id="btnPostPageShare" class="btn small" type="button">
          <svg class="icon" aria-hidden="true"><use href="#i-share"/></svg> 分享
        </button>
        ${post.isMine ? `
          <button id="btnPostPageEdit" class="btn small" type="button">编辑</button>
          <button id="btnPostPageDelete" class="btn small danger" type="button">删除</button>
        ` : ""}
      </div>
    </div>

    <div class="post-page-grid">
      <article class="card post-page-article">
        ${images.length ? `
        <div class="post-page-cover" data-post-gallery-wrap>
          <img id="postGalleryMainImg" src="${App.esc(cover)}" alt="${App.esc(post.title)}">
          ${images.length > 1 ? `
            <button type="button" class="post-gallery-nav prev" data-gallery-prev aria-label="上一张">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="15 18 9 12 15 6"/></svg>
            </button>
            <button type="button" class="post-gallery-nav next" data-gallery-next aria-label="下一张">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="9 18 15 12 9 6"/></svg>
            </button>
            <span id="postGalleryCounter" class="post-gallery-counter num">1 / ${images.length}</span>
          ` : ""}
        </div>
        ${images.length > 1 ? `
          <div class="post-gallery-dots" role="tablist" aria-label="图片切换指示器">
            ${images.map((_, idx) => `<button type="button" class="post-gallery-dot${idx === 0 ? " active" : ""}" data-gallery-dot="${idx}" role="tab" aria-selected="${idx === 0 ? "true" : "false"}" aria-label="第 ${idx + 1} 张"></button>`).join("")}
          </div>
          <div class="post-gallery-thumbs">
            ${images.map((src, idx) => `<button type="button" class="post-gallery-thumb${idx === 0 ? " active" : ""}" data-gallery-thumb="${idx}" aria-label="查看第 ${idx + 1} 张图片"><img src="${App.esc(src)}" alt="${App.esc(post.title)} 配图 ${idx + 1}"></button>`).join("")}
          </div>
        ` : ""}
        ` : ""}
        <h1 class="post-page-title">${App.esc(post.title)}</h1>
        <div class="post-page-meta">
          <button class="post-author-btn" type="button" data-open-author="${App.esc(post.authorUsername)}">
            <span class="post-avatar">${App.ui.avatarInner(post.authorAvatarUrl, authorName)}</span>
            <span class="post-author-name">${App.esc(authorName)}</span>
          </button>
          ${post.createdAt ? `<span class="num">发布于 ${App.esc(App.ui.fmtDate(post.createdAt))}</span>` : ""}
          ${post.destination ? `<span>· ${App.esc(post.destination)}</span>` : ""}
          <span class="post-guide-pill">精选攻略</span>
        </div>

        <div class="post-article-body">${formattedBody}</div>

        <div class="post-comments-section">
          <h2 class="section-title num" style="font-size:var(--font-size-title3)">精选评论 (${App.esc(comments.length)})</h2>
          <form id="postCommentForm" class="post-comment-form">
            <input id="postCommentInput" class="input" maxlength="1000" placeholder="说点什么吧，与旅友交流…">
            <button id="btnPostCommentSubmit" class="btn primary small" type="submit">发表</button>
          </form>
          <div id="postCommentsList" class="post-comments-list">${commentsHtml}</div>
        </div>
      </article>

      <aside class="post-page-side">
        <div class="card post-linked-card">
          <h2 class="card-title">关联行程卡片</h2>
          ${plan ? `
            <div class="post-linked-head">
              <span class="hint">关联行程</span>
              <span class="fav-cat-pill num">${App.esc(post.cloneCount ?? 0)} 人复刻</span>
            </div>
            <h3 class="post-linked-title">${App.esc(plan.title || (plan.destination + "行程"))}</h3>
            <p class="hint num">${plan.budgetEstimate != null ? `人均 ¥${App.esc(Math.round(plan.budgetEstimate))} · ` : ""}${App.esc(plan.travelers || "2人同行")}${plan.pace ? " · " + App.esc(plan.pace) : ""}</p>
            ${dayTimelineHtml}
            <div class="post-linked-actions">
              <button id="btnPostPageRemix" class="btn primary block" type="button"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg> 一键复刻同款行程</button>
              <button id="btnPostPageSaveRoute" class="btn block" type="button"><svg class="icon" aria-hidden="true"><use href="#i-bookmark"/></svg> 保存路线</button>
            </div>
          ` : dayTimelineHtml}
        </div>
      </aside>
    </div>
  `;
};

/* ---------- 收藏地点右侧滑出抽屉 ---------- */

App.ui.renderFavoriteDrawer = function renderFavoriteDrawer(fav, trips = [], geo = null) {
  const cover = App.covers.get("fav", fav.id) || fav.image || App.ui.destCover(fav.dest || fav.location || fav.name);
  const lng = fav.lng ?? geo?.lng ?? null;
  const lat = fav.lat ?? geo?.lat ?? null;
  const activeTrip = trips[0] || null;
  const daysCount = Math.max(1, Number(activeTrip?.days) || 3);

  const daySlots = [];
  for (let d = 1; d <= daysCount; d++) {
    daySlots.push(`<option value="${d}|上午">Day ${d} 上午</option>`);
    daySlots.push(`<option value="${d}|下午">Day ${d} 下午</option>`);
  }

  return `
    <div class="fav-drawer-hero">
      <img src="${App.esc(cover)}" alt="${App.esc(fav.name)}">
      <button id="btnFavDrawerClose" class="drawer-float-btn left" type="button" aria-label="关闭详情"><svg class="icon" aria-hidden="true"><use href="#i-close"/></svg></button>
      <button id="btnFavDrawerHeart" class="drawer-float-btn right${fav._isPreviewOnly ? "" : " is-faved"}" type="button" aria-label="${fav._isPreviewOnly ? "收藏" : "取消收藏"}" aria-pressed="${fav._isPreviewOnly ? "false" : "true"}"><svg class="icon" aria-hidden="true"><use href="#i-heart"/></svg></button>
    </div>
    <div class="fav-drawer-scroll">
      <h2 id="favDrawerName" class="fav-drawer-title">${App.esc(fav.name)}</h2>
      <div class="fav-drawer-badges">
        ${fav.category ? `<span class="fav-cat-pill">${App.esc(fav.category)}</span>` : ""}
        ${fav.rating != null ? `<span class="fav-rating num"><svg class="icon" aria-hidden="true"><use href="#i-star"/></svg>${Number(fav.rating).toFixed(1)}</span>` : ""}
      </div>
      <ul class="fav-drawer-info">
        <li><svg class="icon" aria-hidden="true"><use href="#i-pin"/></svg><span>地址：${App.esc(fav.location || fav.dest || "待补充位置信息")}</span></li>
        <li><svg class="icon" aria-hidden="true"><use href="#i-clock"/></svg><span>开放时间：${App.esc(fav.openingHours || "全天或以景区当日公告为准")}</span></li>
        <li><svg class="icon" aria-hidden="true"><use href="#i-ticket"/></svg><span>门票：${App.esc(fav.ticketInfo || "免费或按现场公示购票")}</span></li>
      </ul>

      <div class="fav-drawer-note-card">
        <div class="fav-drawer-note-head">
          <span><svg class="icon" aria-hidden="true"><use href="#i-edit"/></svg> 我的备注</span>
          <button id="btnFavDrawerSaveNote" class="btn small ghost" type="button">保存备注</button>
        </div>
        <textarea id="favDrawerNote" class="input fav-drawer-note-input" rows="3" maxlength="1000" placeholder="记录交通方式、打卡时间或避坑建议…">${App.esc(fav.note || "")}</textarea>
      </div>

      <div class="fav-drawer-map-section">
        <div class="fav-drawer-subhead"><svg class="icon" aria-hidden="true"><use href="#i-map"/></svg> 位置与周边</div>
        <div id="favDrawerMap" class="fav-drawer-map" data-lng="${lng ?? ""}" data-lat="${lat ?? ""}"></div>
      </div>
    </div>

    <div class="fav-drawer-foot">
      <div class="fav-drawer-join-title"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg> 快速加入行程</div>
      <div class="fav-drawer-join-grid">
        <div class="field">
          <label for="favJoinTripSelect">选择行程</label>
          <select id="favJoinTripSelect" class="input">
            ${trips.length ? trips.map((t) => `<option value="${App.esc(t.id)}" data-days="${App.esc(t.days || 3)}">${App.esc(t.title || t.destination)}</option>`).join("") : `<option value="">暂无已保存行程</option>`}
          </select>
        </div>
        <div class="field">
          <label for="favJoinSlotSelect">选择日程</label>
          <select id="favJoinSlotSelect" class="input num">${daySlots.join("")}</select>
        </div>
      </div>
      <button id="btnFavJoinConfirm" class="btn primary block" type="button" ${trips.length ? "" : "disabled"}>
        <svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg> 确认加入该行程
      </button>
      <p class="hint fav-drawer-join-tip">加入后，地点将写入对应行程日程并自动更新预算与坐标。</p>
    </div>
  `;
};
