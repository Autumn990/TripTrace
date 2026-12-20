/* 小游地图组件：清新卡通插画风 + 标准模式切换、卡通地标 SVG、翡翠绿虚线路线、统一悬浮控件。 */
"use strict";

window.App = window.App || {};

(function initCartoonMapModule() {
  const MAP_STYLE_KEY = "travelMapStyle";

  const CITY_CENTER_ANCHORS = {
    "杭州": [120.1551, 30.2741],
    "北京": [116.4074, 39.9042],
    "成都": [104.0665, 30.5723],
    "大理": [100.1636, 25.6960],
    "西安": [108.9398, 34.3416],
    "厦门": [118.0894, 24.4798],
    "重庆": [106.5516, 29.5630],
    "上海": [121.4737, 31.2304],
    "大阪": [135.5023, 34.6937],
    "京都": [135.7681, 35.0116],
    "东京": [139.7671, 35.6812],
    "新加坡": [103.8519, 1.2903],
    "首尔": [126.9780, 37.5665],
    "曼谷": [100.5018, 13.7563],
  };

  function haversineKm(lng1, lat1, lng2, lat2) {
    const rad = Math.PI / 180;
    const dLat = (lat2 - lat1) * rad;
    const dLng = (lng2 - lng1) * rad;
    const a = Math.sin(dLat / 2) ** 2 + Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(dLng / 2) ** 2;
    return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  function filterMapOutliers(pts, city) {
    const cityKey = Object.keys(CITY_CENTER_ANCHORS).find((k) => String(city || "").includes(k));
    const anchor = cityKey ? CITY_CENTER_ANCHORS[cityKey] : null;
    if (!pts || !pts.length) return { validPts: [], anchor };
    if (anchor) {
      const valid = pts.filter((p) => haversineKm(p.lng, p.lat, anchor[0], anchor[1]) <= 120);
      return { validPts: valid, anchor };
    }
    if (pts.length >= 3) {
      const lats = pts.map((p) => p.lat).sort((a, b) => a - b);
      const lngs = pts.map((p) => p.lng).sort((a, b) => a - b);
      const midLat = lats[Math.floor(lats.length / 2)];
      const midLng = lngs[Math.floor(lngs.length / 2)];
      const valid = pts.filter((p) => haversineKm(p.lng, p.lat, midLng, midLat) <= 150);
      return { validPts: valid.length ? valid : pts, anchor: [midLng, midLat] };
    }
    return { validPts: pts, anchor: [pts[0].lng, pts[0].lat] };
  }

  function addSmartTileLayer(map, lng, lat) {
    const nLng = Number(lng);
    const nLat = Number(lat);
    const isOverseas = !isNaN(nLng) && !isNaN(nLat) && (nLng > 135.05 || nLng < 73 || nLat < 18 || nLat > 54);
    if (isOverseas) {
      return window.L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
        maxZoom: 19,
      }).addTo(map);
    }
    return window.L.tileLayer("https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}", {
      subdomains: "1234",
      maxZoom: 18,
    }).addTo(map);
  }

  function pickLandmarkKind(name, type) {
    const text = `${name || ""} ${type || ""}`;
    if (/站|机场|地铁|高铁|火车|码头|交通/.test(text)) return "transit";
    if (/餐|菜|面|锅|烤|烧|茶|咖啡|小吃|美食|市|食|饮/.test(text)) return "food";
    if (/寺|庙|神社|宫|城|楼|阁|故居|博物馆|纪念|古|遗址/.test(text)) return "temple";
    if (/塔|sky|展望|广场|中心|大厦|大桥|地标/.test(text)) return "tower";
    if (/商|街|购物|百货|mall|奥莱|心斋桥|银座/.test(text)) return "shop";
    if (/园|山|湖|海|溪|竹|林|湿|花|岛|谷|滩|景/.test(text)) return "park";
    return "spot";
  }

  function cartoonSvgForKind(kind) {
    switch (kind) {
      case "temple":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <path d="M4 11c4-1 8-4 10-6 2 2 6 5 10 6l-2 2H6l-2-2z" fill="var(--color-status-danger)"/>
          <rect x="7" y="13" width="14" height="2.2" rx="1" fill="var(--color-status-warning)"/>
          <path d="M8 15.2v7.8h3v-5h6v5h3v-7.8z" fill="var(--color-card)" stroke="var(--color-status-danger)" stroke-width="1.3"/>
          <rect x="5" y="23" width="18" height="2" rx="1" fill="var(--color-border-strong)"/>
        </svg>`;
      case "tower":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <path d="M14 2v4M12 6h4l1 7h-6l1-7z" fill="var(--color-status-danger)"/>
          <path d="M10.5 13h7l2.5 11H8l2.5-11z" fill="var(--color-card)" stroke="var(--color-status-danger)" stroke-width="1.4"/>
          <rect x="9" y="15.5" width="10" height="2" rx="1" fill="var(--color-status-warning)"/>
          <rect x="6" y="24" width="16" height="2" rx="1" fill="var(--color-border-strong)"/>
        </svg>`;
      case "park":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <circle cx="11" cy="12" r="6" fill="var(--color-accent)" opacity="0.88"/>
          <circle cx="17.5" cy="13.5" r="5" fill="var(--color-accent-hover)" opacity="0.85"/>
          <rect x="13" y="17" width="2.2" height="7" rx="1" fill="var(--color-status-warning)"/>
          <ellipse cx="14" cy="24.5" rx="8" ry="1.8" fill="var(--color-accent-soft-border)"/>
        </svg>`;
      case "food":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <path d="M5 13h18a8 8 0 0 1-16 0h-2z" fill="var(--color-status-warning)"/>
          <path d="M8 13c0-1.5 12-1.5 12 0" fill="var(--color-card)"/>
          <path d="M10 6c0 1.8 1.5 2 1.5 3.6M14 5c0 1.8 1.5 2 1.5 3.6M18 6c0 1.8 1.5 2 1.5 3.6" fill="none" stroke="var(--color-status-danger)" stroke-width="1.5" stroke-linecap="round"/>
          <rect x="9" y="21.5" width="10" height="2" rx="1" fill="var(--color-border-strong)"/>
        </svg>`;
      case "shop":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <path d="M6 10h16l1.5 13h-19L6 10z" fill="var(--color-status-info)" opacity="0.9"/>
          <path d="M10 10V7.5a4 4 0 0 1 8 0V10" fill="none" stroke="var(--color-text)" stroke-width="1.8" stroke-linecap="round"/>
          <circle cx="14" cy="16.5" r="2.2" fill="var(--color-card)"/>
        </svg>`;
      case "transit":
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <rect x="7" y="5" width="14" height="16" rx="4" fill="var(--color-status-info)"/>
          <rect x="9.5" y="8" width="9" height="5" rx="1.5" fill="var(--color-card)"/>
          <circle cx="10.5" cy="17" r="1.4" fill="var(--color-card)"/>
          <circle cx="17.5" cy="17" r="1.4" fill="var(--color-card)"/>
          <path d="M9.5 21.5 7 25M18.5 21.5 21 25" stroke="var(--color-text-muted)" stroke-width="1.8" stroke-linecap="round"/>
        </svg>`;
      default:
        return `<svg viewBox="0 0 28 28" aria-hidden="true">
          <path d="M14 4c4.4 0 8 3.4 8 7.8 0 5.3-8 12.2-8 12.2S6 17.1 6 11.8C6 7.4 9.6 4 14 4z" fill="var(--color-accent)"/>
          <circle cx="14" cy="11.5" r="3" fill="var(--color-card)"/>
        </svg>`;
    }
  }

  function shortLabel(name) {
    const s = String(name || "").trim();
    if (!s) return "";
    const first = s.split(/[（(·\s]/)[0] || s;
    return first.length > 9 ? first.slice(0, 8) + "…" : first;
  }

  function getMode() {
    try {
      return localStorage.getItem(MAP_STYLE_KEY) === "standard" ? "standard" : "cartoon";
    } catch {
      return "cartoon";
    }
  }

  function setMode(mode) {
    const m = mode === "standard" ? "standard" : "cartoon";
    try { localStorage.setItem(MAP_STYLE_KEY, m); } catch { /* 忽略 */ }
    return m;
  }

  function mount(containerEl, opts = {}) {
    if (!containerEl) return null;
    const rawPts = Array.isArray(opts.pts) ? opts.pts : [];
    const city = opts.city || "";
    const { validPts: pts, anchor } = filterMapOutliers(rawPts, city);

    if (!pts.length && !anchor) {
      containerEl.innerHTML = `<div class="cmap-empty">${App.esc(opts.emptyText || "保存或配置地图服务后可展示精确路线坐标")}</div>`;
      return null;
    }

    if (typeof window.L === "undefined") {
      containerEl.innerHTML = App.ui.renderGeoPlot(pts, city, "");
      return null;
    }

    let mode = getMode();
    const km = opts.km != null
      ? opts.km
      : (pts.length >= 2 && App.ui?.calcRouteKm ? App.ui.calcRouteKm(pts) : 0);

    containerEl.innerHTML = "";
    const shell = document.createElement("div");
    shell.className = `cmap-shell${mode === "cartoon" ? " map-theme-cartoon" : ""}`;
    if (opts.height) shell.style.height = opts.height;

    const canvas = document.createElement("div");
    canvas.className = "cmap-canvas";
    shell.appendChild(canvas);

    // 左上角路线信息胶囊
    const pillLeft = document.createElement("div");
    pillLeft.className = "cmap-pill-left num";
    const updateLeftPill = () => {
      const modeText = mode === "cartoon" ? "插画地图" : "标准地图";
      const infoText = pts.length
        ? (km > 0 ? `${modeText} · 全程 ${km} km` : `${modeText} · ${pts.length} 个点位`)
        : `${modeText} · ${city || "城市视图"}`;
      pillLeft.innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-map"/></svg><span>${App.esc(infoText)}</span>`;
    };
    updateLeftPill();
    shell.appendChild(pillLeft);

    // 右上角：标准/卡通切换 + 竖排缩放按钮
    const ctrlTr = document.createElement("div");
    ctrlTr.className = "cmap-ctrl-tr";
    ctrlTr.innerHTML = `
      <div class="cmap-mode-switch" role="tablist" aria-label="地图样式切换">
        <button class="cmap-mode-btn${mode === "standard" ? " active" : ""}" type="button" role="tab" aria-selected="${mode === "standard"}" data-cmap-mode="standard">标准</button>
        <button class="cmap-mode-btn${mode === "cartoon" ? " active" : ""}" type="button" role="tab" aria-selected="${mode === "cartoon"}" data-cmap-mode="cartoon">卡通</button>
      </div>
      <div class="cmap-zoom-stack">
        <button class="cmap-zoom-btn" type="button" data-cmap-zoom="in" aria-label="放大地图" title="放大"><svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg></button>
        <button class="cmap-zoom-btn" type="button" data-cmap-zoom="out" aria-label="缩小地图" title="缩小"><svg class="icon" aria-hidden="true"><use href="#i-minus"/></svg></button>
      </div>`;
    shell.appendChild(ctrlTr);

    // 右下角：指南针复位居中按钮
    const resetBtn = document.createElement("button");
    resetBtn.className = "cmap-reset-btn";
    resetBtn.type = "button";
    resetBtn.setAttribute("aria-label", "复位地图视野");
    resetBtn.title = "一键居中复位";
    resetBtn.innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-compass"/></svg>`;
    shell.appendChild(resetBtn);

    containerEl.appendChild(shell);

    const map = window.L.map(canvas, { zoomControl: false, attributionControl: false });
    const refPt = pts[0] || (anchor ? { lng: anchor[0], lat: anchor[1] } : null);
    addSmartTileLayer(map, refPt?.lng, refPt?.lat);

    const accent = getComputedStyle(document.documentElement).getPropertyValue("--color-accent").trim();
    const casingColor = getComputedStyle(document.documentElement).getPropertyValue("--color-card").trim();

    let routeLayerGroup = window.L.layerGroup().addTo(map);
    let markerLayerGroup = window.L.layerGroup().addTo(map);
    const markersByName = new Map();
    const markersByIndex = [];
    const latLngs = [];

    function renderOverlays() {
      routeLayerGroup.clearLayers();
      markerLayerGroup.clearLayers();
      markersByName.clear();
      markersByIndex.length = 0;
      latLngs.length = 0;

      if (!pts.length && anchor) {
        const ll = [anchor[1], anchor[0]];
        const icon = window.L.divIcon({
          className: "cmap-marker-wrap",
          html: `<div class="cmap-marker is-${mode}">
            ${mode === "cartoon" ? `<span class="cmap-ico">${cartoonSvgForKind("spot")}</span>` : ""}
            <span class="cmap-num"><svg class="icon" style="width:11px;height:11px" aria-hidden="true"><use href="#i-pin"/></svg></span>
            <span class="cmap-label">${App.esc(city || "目的地")}</span>
          </div>`,
          iconSize: [110, mode === "cartoon" ? 64 : 44],
          iconAnchor: [55, mode === "cartoon" ? 36 : 16],
        });
        window.L.marker(ll, { icon }).addTo(markerLayerGroup).bindPopup(`<b>${App.esc(city || "目的地")}</b>`);
        return;
      }

      pts.forEach((p, idx) => {
        const ll = [p.lat, p.lng];
        latLngs.push(ll);
        const kind = pickLandmarkKind(p.name, p.type);
        const label = shortLabel(p.name);
        const html = mode === "cartoon"
          ? `<div class="cmap-marker is-cartoon" data-cmap-idx="${idx}">
              <span class="cmap-ico">${cartoonSvgForKind(kind)}</span>
              <span class="cmap-num num">${idx + 1}</span>
              ${label ? `<span class="cmap-label">${App.esc(label)}</span>` : ""}
            </div>`
          : `<div class="cmap-marker is-standard" data-cmap-idx="${idx}">
              <span class="cmap-num num">${idx + 1}</span>
            </div>`;
        const icon = window.L.divIcon({
          className: "cmap-marker-wrap",
          html,
          iconSize: mode === "cartoon" ? [116, 68] : [26, 26],
          iconAnchor: mode === "cartoon" ? [58, 38] : [13, 13],
        });
        const navUrl = `https://uri.amap.com/marker?position=${p.lng},${p.lat}&name=${encodeURIComponent(p.name || city)}`;
        const marker = window.L.marker(ll, { icon }).addTo(markerLayerGroup)
          .bindPopup(`<b>${idx + 1}. ${App.esc(p.name)}</b><br><a href="${App.esc(navUrl)}" target="_blank" rel="noopener">高德导航 →</a>`);

        marker.on("click", () => {
          if (typeof opts.onPointClick === "function") opts.onPointClick(p, idx);
        });
        marker.on("mouseover", () => {
          if (typeof opts.onPointHover === "function") opts.onPointHover(p, idx);
        });

        markersByName.set(p.name, { marker, ll, idx });
        markersByIndex.push({ marker, ll, idx, point: p });
      });

      if (latLngs.length > 1) {
        window.L.polyline(latLngs, {
          color: casingColor,
          weight: mode === "cartoon" ? 6.5 : 5.5,
          opacity: 0.92,
          lineCap: "round",
          lineJoin: "round",
        }).addTo(routeLayerGroup);

        window.L.polyline(latLngs, {
          color: accent,
          weight: 3.5,
          opacity: 0.96,
          dashArray: mode === "cartoon" ? "7, 7" : null,
          lineCap: "round",
          lineJoin: "round",
        }).addTo(routeLayerGroup);
      }
    }

    function fitBounds() {
      if (latLngs.length > 1) {
        map.fitBounds(window.L.latLngBounds(latLngs), {
          padding: opts.padding || [36, 36],
          maxZoom: 14,
          animate: true,
        });
      } else if (latLngs.length === 1) {
        map.setView(latLngs[0], 13, { animate: true });
      } else if (anchor) {
        map.setView([anchor[1], anchor[0]], 12, { animate: true });
      }
    }

    renderOverlays();
    fitBounds();

    // 控件事件绑定（阻止冒泡以免误触发地图拖拽）
    [pillLeft, ctrlTr, resetBtn].forEach((el) => {
      window.L.DomEvent.disableClickPropagation(el);
      window.L.DomEvent.disableScrollPropagation(el);
    });

    ctrlTr.querySelectorAll("[data-cmap-mode]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextMode = setMode(btn.dataset.cmapMode);
        if (nextMode === mode) return;
        mode = nextMode;
        shell.classList.toggle("map-theme-cartoon", mode === "cartoon");
        ctrlTr.querySelectorAll("[data-cmap-mode]").forEach((b) => {
          const on = b.dataset.cmapMode === mode;
          b.classList.toggle("active", on);
          b.setAttribute("aria-selected", String(on));
        });
        updateLeftPill();
        renderOverlays();
        if (typeof opts.onModeChange === "function") opts.onModeChange(mode);
      });
    });

    ctrlTr.querySelector("[data-cmap-zoom='in']")?.addEventListener("click", () => map.zoomIn());
    ctrlTr.querySelector("[data-cmap-zoom='out']")?.addEventListener("click", () => map.zoomOut());
    resetBtn.addEventListener("click", fitBounds);

    setTimeout(() => { try { map.invalidateSize(); } catch { /* 忽略 */ } }, 50);

    return {
      map,
      markersByName,
      markersByIndex,
      fitBounds,
      invalidateSize: () => { try { map.invalidateSize(); } catch { /* 忽略 */ } },
      destroy: () => { try { map.remove(); } catch { /* 忽略 */ } },
    };
  }

  App.cartoonMap = {
    mount,
    filterMapOutliers,
    addSmartTileLayer,
    getMode,
    setMode,
  };
})();
