/* 游迹前端模块：旅行社区、帖子详情与个人主页 */
"use strict";

/* ================= 个人主页 / 设置 / 我的帖子 ================= */

let activeProfileTab = "posts";
let myPostFilter = "all";
let myPostsPage = 1;
let profDraftAvatarUrl = "";
let profPendingAvatarFile = null;
let editingPostId = null;
let pendingReportTarget = null;

function openReportDialog(type, id) {
  pendingReportTarget = { type, id };
  if ($("#rptDetail")) $("#rptDetail").value = "";
  App.setHint($("#rptHint"), "", null);
  $("#reportDialog")?.showModal();
}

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

async function loadMyPosts(page = myPostsPage) {
  myPostsPage = Math.max(1, page);
  const stateBox = $("#myPostsState");
  const grid = $("#myPostsGrid");
  const pager = $("#myPostsPager");
  const filterTabs = $("#myPostsTabs");
  if (!stateBox || !grid) return;
  if (!App.state.token) {
    if (filterTabs) filterTabs.hidden = true;
    if (pager) pager.hidden = true;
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
  if (pager) pager.hidden = true;
  stateBox.innerHTML = App.ui.skeletonCards(3);
  grid.innerHTML = "";
  try {
    const res = await App.api.posts.minePaged(myPostFilter, myPostsPage, 12);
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
    const totalPages = res.totalPages || Math.max(1, Math.ceil((res.total || 0) / (res.size || 12)));
    if (pager) {
      if (totalPages > 1) {
        pager.hidden = false;
        pager.innerHTML = App.ui.pagerHtml(res.page || myPostsPage, totalPages, res.total || posts.length);
        pager.querySelectorAll("[data-page]").forEach((btn) => {
          btn.addEventListener("click", () => loadMyPosts(Number(btn.dataset.page)));
        });
      } else {
        pager.hidden = true;
      }
    }
  } catch (e) {
    stateBox.innerHTML = App.ui.errorState(e.message, "btnMyPostsRetry");
    $("#btnMyPostsRetry")?.addEventListener("click", () => loadMyPosts(myPostsPage));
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
          const img = card?.querySelector(".comm-card-cover img");
          if (img) img.src = d.url;
        })
        .catch(() => {});
    });
    const totalPages = res.totalPages || Math.ceil((res.total || 0) / (res.size || 12));
    if (pager && totalPages > 1) {
      pager.hidden = false;
      pager.innerHTML = App.ui.pagerHtml(res.page, totalPages, res.total);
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
    const safeSrc = App.safeUrl ? App.safeUrl(src) : src;
    return `<div style="position:relative;width:64px;height:48px;border-radius:var(--radius-sm);overflow:hidden;border:2px solid ${isCover ? "var(--color-accent)" : "var(--color-border)"};cursor:pointer" data-post-img-idx="${idx}" title="${isCover ? "当前封面" : "点击设为封面"}">
      <img src="${App.esc(safeSrc)}" alt="配图 ${idx + 1}" style="width:100%;height:100%;object-fit:cover;display:block">
      ${isCover ? `<span style="position:absolute;left:2px;bottom:2px;font-size:10px;line-height:1;padding:2px 4px;border-radius:var(--radius-sm);background:var(--color-accent);color:var(--color-accent-on)">封面</span>` : ""}
      <button type="button" data-post-img-del="${idx}" aria-label="移除图片" style="position:absolute;right:2px;top:2px;width:16px;height:16px;border-radius:999px;border:none;background:var(--color-card);color:var(--color-text);font-size:11px;line-height:1;cursor:pointer;display:flex;align-items:center;justify-content:center">×</button>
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
  if (typeof populateTripSelect === "function") {
    populateTripSelect(targetTripId, post?.tripPlan?.title || "");
  } else if ($("#postTripId")) {
    $("#postTripId").value = targetTripId;
  }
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
    const reportBtn = e.target.closest("[data-cmt-report]");
    if (reportBtn) {
      if (!requireLogin("举报评论")) return;
      openReportDialog("COMMENT", reportBtn.dataset.cmtReport);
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

  $("#btnPostPageReport")?.addEventListener("click", () => {
    if (!requireLogin("举报帖子")) return;
    openReportDialog("POST", post.id);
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
    ["travelCurrentTrip", "travelFavorites", "travelWsDraftId", "travelCustomCoversV1"].forEach((k) => localStorage.removeItem(k));
    App.state.tripId = null; App.state.tripPlan = null; App.state.tripDetail = null;
    if ("caches" in window) {
      caches.keys().then((keys) => Promise.all(keys.map((k) => caches.delete(k)))).catch(() => {});
    }
    try { navigator.serviceWorker?.controller?.postMessage({ type: "CLEAR_USER_CACHE" }); } catch {}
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
    myPostsPage = 1;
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
      if (!file.type || !file.type.startsWith("image/")) return;
      uploadMediaImage(file)
        .then((url) => {
          if (url && postDraftImages.length < 9) { postDraftImages.push(url); renderPostImageGallery(); }
        })
        .catch(() => App.toast("图片上传失败，请换一张图片", "error"));
    });
    e.target.value = "";
  });

  $("#btnRptCloseX")?.addEventListener("click", () => $("#reportDialog")?.close());
  $("#btnRptCancel")?.addEventListener("click", () => $("#reportDialog")?.close());
  $("#reportForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!pendingReportTarget) return;
    const reason = $("#rptReason")?.value || "";
    const detail = ($("#rptDetail")?.value || "").trim();
    const btn = $("#btnRptSubmit");
    if (btn) btn.disabled = true;
    try {
      const res = pendingReportTarget.type === "COMMENT"
        ? await App.api.posts.reportComment(pendingReportTarget.id, { reason, detail })
        : await App.api.posts.report(pendingReportTarget.id, { reason, detail });
      $("#reportDialog")?.close();
      pendingReportTarget = null;
      App.toast(res?.message || "举报已提交", "success");
    } catch (err) {
      App.setHint($("#rptHint"), err.message, "error");
    } finally {
      if (btn) btn.disabled = false;
    }
  });

  $("#myPostsGrid")?.addEventListener("click", handlePostContainerClick);
  $("#commGrid")?.addEventListener("click", handlePostContainerClick);
  $("#authorDialogBody")?.addEventListener("click", handlePostContainerClick);
}

