/* 游迹前端模块：收藏地点与侧滑抽屉 */
"use strict";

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
        <h3 style="margin:0;font-size:var(--font-size-title3);font-weight:var(--font-weight-semibold);display:flex;align-items:center;gap:8px">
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
      if (!requireLogin("管理收藏地点")) return;
      const hBtn = $("#btnFavDrawerHeart");
      if (hBtn) hBtn.disabled = true;
      try {
        if (fav._isPreviewOnly) {
          const added = await App.fav.add({
            name: fav.name,
            location: fav.location || "",
            dest: fav.dest || "",
            note: ($("#favDrawerNote")?.value || fav.note || "").trim(),
            category: fav.category || "",
            rating: fav.rating != null ? Number(fav.rating) : null,
            openingHours: fav.openingHours || "",
            ticketInfo: fav.ticketInfo || "",
            lng: resolvedLng,
            lat: resolvedLat,
          });
          if (added && App.fav._cache?.[0]?.id) {
            fav.id = App.fav._cache[0].id;
            fav._isPreviewOnly = false;
            hBtn?.classList.add("is-faved");
            hBtn?.setAttribute("aria-pressed", "true");
            hBtn?.setAttribute("aria-label", "取消收藏");
            App.toast(`已收藏「${fav.name}」`, "success");
            if (currentDestDetail && App.ui.currentRoute() === "destinations") {
              const lm = (currentDestDetail.landmarks || []).find((x) => x.name === fav.name);
              if (lm) { lm.favorited = true; lm.favoriteId = fav.id; renderDestinationDetail(); }
            }
          } else {
            App.toast("该地点已在收藏中");
          }
          return;
        }
        await App.fav.remove(fav.id);
        App.toast("已取消收藏");
        closeFavoriteDrawer();
        renderFavs();
      } catch (e) { App.toast(e.message, "error"); }
      finally { if (hBtn) hBtn.disabled = false; }
    });
    $("#btnFavDrawerSaveNote")?.addEventListener("click", async () => {
      if (fav._isPreviewOnly) {
        App.toast("请先点击右上角红心收藏该地点后再保存备注");
        return;
      }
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
        const appendTarget = await App.api.trips.detail(tripId);
        const updatedDetail = await App.api.trips.appendItem(tripId, {
          expectedVersion: appendTarget.version,
          dayIndex,
          slot,
          title: fav.name,
          type: mapFavCategoryToItemType(fav.category),
          location: fav.location || fav.dest || fav.name,
          description: (($("#favDrawerNote")?.value || fav.note || "").trim() || `${fav.category || "精选"}地点打卡`).slice(0, 500),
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
  $("#favImageInput")?.addEventListener("change", async (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const saveBtn = $("#btnFavSave");
    if (saveBtn) saveBtn.disabled = true;
    try {
      const res = await App.api.media.upload(file);
      const url = res?.url || "";
      if (url && $("#favImagePreview")) $("#favImagePreview").src = url;
      if (url && $("#favImagePreviewWrap")) $("#favImagePreviewWrap").hidden = false;
    } catch (err) {
      App.toast("图片上传失败：" + err.message, "error");
      if ($("#favImageInput")) $("#favImageInput").value = "";
    } finally {
      if (saveBtn) saveBtn.disabled = false;
    }
  });
  $("#btnFavRemoveImg")?.addEventListener("click", () => {
    if ($("#favImageInput")) $("#favImageInput").value = "";
    if ($("#favImagePreview")) $("#favImagePreview").src = "";
    if ($("#favImagePreviewWrap")) $("#favImagePreviewWrap").hidden = true;
  });
  const onFavSearch = App.debounce((val) => { favSearchQuery = val.trim(); renderFavs(); }, 200);
  $("#favSearchInput")?.addEventListener("input", (e) => onFavSearch(e.target.value));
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
    const pendingImg = $("#favImagePreview")?.getAttribute("src") || "";
    const saveBtn = $("#btnFavSave");
    if (saveBtn) saveBtn.disabled = true;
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
      if (ok && pendingImg && App.fav._cache?.[0]?.id) {
        App.covers.set("fav", App.fav._cache[0].id, pendingImg);
      }
      App.toast(ok ? "已保存地点" : "该地点已在收藏中", ok ? "success" : "default");
      $("#favDialog").close();
      renderFavs();
    } catch (err) { App.toast(err.message, "error"); }
    finally { if (saveBtn) saveBtn.disabled = false; }
  });
}

