/* 游迹（TripTrace）管理员后台模块：运营总览 / 热门目的地 / 攻略知识库 / 社区治理 / 用户台账 */
"use strict";

(function () {
  window.App = window.App || {};
  const $ = (sel) => document.querySelector(sel);

  function authHeaders(extra = {}) {
    const h = { ...extra };
    if (App.state?.token) h.Authorization = `Bearer ${App.state.token}`;
    return h;
  }

  async function adminFetch(url, opts = {}) {
    const res = await fetch(url, { ...opts, headers: authHeaders(opts.headers || {}) });
    if (!res.ok) {
      let msg = `请求失败（HTTP ${res.status}）`;
      try {
        const err = await res.json();
        if (err?.message) msg = err.message;
      } catch {}
      throw new Error(msg);
    }
    const ct = res.headers.get("content-type") || "";
    return ct.includes("application/json") ? res.json() : res.text();
  }

  function isAdminUser() {
    return !!(App.state?.token && (App.state.username === "admin" || App.state.role === "ADMIN"));
  }

  function setHeader(title, sub, actionsHtml = "") {
    const t = $("#adminPageTitle");
    const s = $("#adminPageSub");
    const a = $("#adminHeadActions");
    if (t) t.textContent = title;
    if (s) s.textContent = sub;
    if (a) a.innerHTML = actionsHtml;
  }

  function renderError(host, msg, retryFn) {
    host.innerHTML = App.ui.errorState(msg, "btnAdminRetry");
    $("#btnAdminRetry")?.addEventListener("click", retryFn);
  }

  /* ---------- 1. 运营总览 ---------- */
  async function renderOverview() {
    setHeader("运营总览", "实时掌握平台用户规模、行程规划、社区活跃度与知识库索引状态",
      `<button id="btnAdminOverviewRefresh" class="btn small" type="button">刷新数据</button>`);
    $("#btnAdminOverviewRefresh")?.addEventListener("click", renderOverview);
    const host = $("#adminHost");
    host.innerHTML = App.ui.skeletonCards(4);
    try {
      const d = await adminFetch("/api/admin/overview");
      const kpis = [
        { label: "注册用户总数", val: d.userCount ?? 0, sub: "含管理员与普通旅友" },
        { label: "累计规划行程", val: d.tripCount ?? 0, sub: "已持久化入库行程" },
        { label: "旅行社区帖子", val: d.postCount ?? 0, sub: `累计评论 ${d.commentCount ?? 0} 条` },
        { label: "热门目的地", val: `${d.activeDestinationCount ?? 0} / ${d.totalDestinationCount ?? 0}`, sub: "当前上架 / 城市总库" },
        { label: "地点收藏总数", val: d.favoriteCount ?? 0, sub: "全站用户心愿地标" },
        { label: "知识库文档数", val: d.knowledgeDocs ?? 0, sub: `向量切片 ${d.knowledgeChunks ?? 0} 条` },
      ];
      const topList = d.topDestinations || [];
      const maxHeat = Math.max(1, ...topList.map((c) => Number(c.heatScore || 0)));
      const topRows = topList.map((c, i) => {
        const score = Number(c.heatScore || 0);
        const pct = Math.max(8, Math.round((score / maxHeat) * 100));
        const cover = App.ui.destCover(c.name);
        return `
        <div class="admin-bar-row">
          <div class="admin-bar-head">
            <div class="admin-row-main">
              <span class="admin-rank num">${i + 1}</span>
              <img class="admin-thumb" src="${App.esc(cover)}" alt="${App.esc(c.name)}" loading="lazy">
              <span class="admin-row-title">${App.esc(c.name)}</span>
              <span class="fav-cat-pill">${App.esc(c.region || "国内")}</span>
              ${c.isPinned ? `<span class="admin-badge-accent">已置顶</span>` : ""}
            </div>
            <span class="admin-bar-val num">${App.esc(score)} 热度</span>
          </div>
          <div class="admin-bar-track"><div class="admin-bar-fill" style="width:${pct}%"></div></div>
        </div>`;
      }).join("");

      const distItems = [
        { label: "规划行程", val: Number(d.tripCount || 0), cls: "c1" },
        { label: "社区帖子", val: Number(d.postCount || 0), cls: "c2" },
        { label: "地点收藏", val: Number(d.favoriteCount || 0), cls: "c3" },
        { label: "知识切片", val: Number(d.knowledgeChunks || 0), cls: "c4" },
      ];
      const distTotal = Math.max(1, distItems.reduce((s, x) => s + x.val, 0));
      const r = 52;
      const circ = 2 * Math.PI * r;
      let offset = 0;
      const donutSegs = distItems.map((it) => {
        const frac = it.val / distTotal;
        const dash = frac * circ;
        const seg = `<circle class="admin-donut-seg ${it.cls}" cx="68" cy="68" r="${r}" stroke-dasharray="${dash.toFixed(2)} ${(circ - dash).toFixed(2)}" stroke-dashoffset="${(-offset).toFixed(2)}" />`;
        offset += dash;
        return seg;
      }).join("");

      host.innerHTML = `
        <div class="admin-kpi-grid">
          ${kpis.map((k) => `
            <div class="card admin-kpi-card">
              <div class="admin-kpi-label">${App.esc(k.label)}</div>
              <div class="admin-kpi-val num">${App.esc(k.val)}</div>
              <div class="admin-kpi-sub num">${App.esc(k.sub)}</div>
            </div>
          `).join("")}
        </div>
        <div class="admin-charts-grid">
          <div class="card admin-panel">
            <div class="admin-panel-head">
              <h2 class="admin-panel-title">热门城市实时热度 Top 5</h2>
              <a class="btn small" href="#/admin/destinations">管理全部城市</a>
            </div>
            <div class="admin-bar-list">${topRows || `<p class="hint">暂无热门城市数据</p>`}</div>
          </div>
          <div class="card admin-panel">
            <div class="admin-panel-head">
              <h2 class="admin-panel-title">平台核心资产结构占比</h2>
              <span class="hint num">合计 ${distTotal} 项</span>
            </div>
            <div class="admin-donut-wrap">
              <svg class="admin-donut-svg" viewBox="0 0 136 136" aria-label="平台核心资产结构占比图">
                <circle class="admin-donut-bg" cx="68" cy="68" r="${r}" />
                ${donutSegs}
              </svg>
              <div class="admin-donut-center">
                <span class="admin-donut-num num">${distTotal}</span>
                <span class="hint">总计条目</span>
              </div>
            </div>
            <div class="admin-legend">
              ${distItems.map((it) => {
                const p = Math.round((it.val / distTotal) * 100);
                return `<div class="admin-legend-item">
                  <span class="admin-legend-dot ${it.cls}"></span>
                  <span class="admin-legend-label">${App.esc(it.label)}</span>
                  <span class="admin-legend-val num">${it.val} (${p}%)</span>
                </div>`;
              }).join("")}
            </div>
          </div>
        </div>
      `;
    } catch (e) {
      renderError(host, e.message, renderOverview);
    }
  }

  /* ---------- 2. 热门目的地运营 ---------- */
  async function renderDestinations() {
    setHeader("热门目的地运营", "管理首页「热门推荐」城市上下架、置顶排序与站内实时热度计算", `
      <button id="btnAdminDestHeat" class="btn small" type="button">刷新实时热度</button>
      <button id="btnAdminDestAdd" class="btn primary small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg> 新增城市</button>
    `);
    $("#btnAdminDestAdd")?.addEventListener("click", openAddDestDialog);
    $("#btnAdminDestHeat")?.addEventListener("click", async () => {
      const btn = $("#btnAdminDestHeat");
      if (btn) btn.disabled = true;
      try {
        await adminFetch("/api/admin/destinations/refresh-heat", { method: "POST" });
        App.toast("已根据站内行程、社区与收藏数据刷新实时热度", "success");
        await renderDestinations();
      } catch (e) { App.toast(e.message, "error"); }
      finally { if (btn) btn.disabled = false; }
    });

    const host = $("#adminHost");
    host.innerHTML = App.ui.skeletonCards(3);
    try {
      const list = await adminFetch("/api/admin/destinations");
      if (!list || !list.length) {
        host.innerHTML = App.ui.emptyState({ icon: "i-map", title: "暂无热门城市", desc: "点击右上角「新增城市」创建首个目的地。" });
        return;
      }
      host.innerHTML = `<div class="card admin-panel"><div class="admin-list">
        ${list.map((d) => `
          <div class="admin-list-row">
            <div class="admin-row-info">
              <div class="admin-row-main">
                <span class="admin-row-title">${App.esc(d.name)}</span>
                <span class="hint num">(${App.esc(d.cityCode)})</span>
                <span class="fav-cat-pill">${App.esc(d.region || "国内")}</span>
                ${d.isPinned ? `<span class="admin-badge-accent">已置顶</span>` : ""}
                ${!d.isActive ? `<span class="admin-badge-muted">已下架</span>` : ""}
              </div>
              <div class="hint num">${App.esc(d.subtitle || "暂无简介")} · 建议 ${App.esc(d.recommendedDays || "3-4天")} · 人均 ¥${App.esc(d.budgetPerPerson || 2000)} · 热度 ${App.esc(d.heatScore ?? 0)}</div>
            </div>
            <div class="admin-row-actions">
              <button class="btn small" type="button" data-pin="${App.esc(d.cityCode)}" data-val="${d.isPinned ? "false" : "true"}">${d.isPinned ? "取消置顶" : "置顶"}</button>
              <button class="btn small" type="button" data-active="${App.esc(d.cityCode)}" data-val="${d.isActive ? "false" : "true"}">${d.isActive ? "下架" : "上架"}</button>
              <button class="btn small danger-text" type="button" data-del-city="${App.esc(d.cityCode)}" data-name="${App.esc(d.name)}">删除</button>
            </div>
          </div>
        `).join("")}
      </div></div>`;

      host.querySelectorAll("[data-pin]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          btn.disabled = true;
          try {
            await adminFetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.pin)}`, {
              method: "PATCH",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ isPinned: btn.dataset.val === "true" }),
            });
            App.toast("置顶状态已更新", "success");
            renderDestinations();
          } catch (e) { App.toast(e.message, "error"); btn.disabled = false; }
        });
      });
      host.querySelectorAll("[data-active]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          btn.disabled = true;
          try {
            await adminFetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.active)}`, {
              method: "PATCH",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ isActive: btn.dataset.val === "true" }),
            });
            App.toast("上下架状态已更新", "success");
            renderDestinations();
          } catch (e) { App.toast(e.message, "error"); btn.disabled = false; }
        });
      });
      host.querySelectorAll("[data-del-city]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          if (!window.confirm(`确认删除城市「${btn.dataset.name}」吗？`)) return;
          btn.disabled = true;
          try {
            await adminFetch(`/api/admin/destinations/${encodeURIComponent(btn.dataset.delCity)}`, { method: "DELETE" });
            App.toast("城市已删除", "success");
            renderDestinations();
          } catch (e) { App.toast(e.message, "error"); btn.disabled = false; }
        });
      });
    } catch (e) {
      renderError(host, e.message, renderDestinations);
    }
  }

  function openAddDestDialog() {
    $("#adCityCode").value = "";
    $("#adCityName").value = "";
    $("#adRegion").value = "国内";
    $("#adBudget").value = "2200";
    $("#adDays").value = "3-4天";
    $("#adSubtitle").value = "";
    if ($("#adCoverInput")) $("#adCoverInput").value = "";
    if ($("#adCoverPreview")) $("#adCoverPreview").src = "";
    if ($("#adCoverPreviewWrap")) $("#adCoverPreviewWrap").hidden = true;
    App.setHint($("#adHint"), "", null);
    $("#adminAddDestDialog")?.showModal();
  }

  /* ---------- 3. 攻略知识库管理（RAG） ---------- */
  async function renderKnowledge() {
    setHeader("攻略知识库（RAG）", "仅管理员可见：上传与维护旅游攻略文档，为 AI 规划提供真实上下文依据", `
      <input id="adminKbFileInput" type="file" accept=".md,.txt,.pdf,.docx" hidden>
      <button id="btnAdminKbUpload" class="btn primary small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-plus"/></svg> 上传攻略文档</button>
    `);
    const fileInput = $("#adminKbFileInput");
    $("#btnAdminKbUpload")?.addEventListener("click", () => fileInput?.click());
    fileInput?.addEventListener("change", async (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      const btn = $("#btnAdminKbUpload");
      if (btn) btn.disabled = true;
      try {
        const fd = new FormData();
        fd.append("file", file);
        await adminFetch("/api/knowledge/upload", { method: "POST", body: fd });
        App.toast(`已导入攻略文档「${file.name}」`, "success");
        await renderKnowledge();
      } catch (err) { App.toast("导入失败：" + err.message, "error"); }
      finally {
        if (btn) btn.disabled = false;
        e.target.value = "";
      }
    });

    const host = $("#adminHost");
    host.innerHTML = App.ui.skeletonCards(3);
    try {
      const ov = await adminFetch("/api/knowledge/overview");
      const docs = ov?.documents || [];
      host.innerHTML = `
        <div class="admin-kpi-grid" style="grid-template-columns:repeat(2,minmax(0,1fr));margin-bottom:var(--space-4)">
          <div class="card admin-kpi-card">
            <div class="admin-kpi-label">已入库攻略文档</div>
            <div class="admin-kpi-val num">${docs.length}</div>
            <div class="admin-kpi-sub">支持 MD / TXT / PDF / DOCX 格式</div>
          </div>
          <div class="card admin-kpi-card">
            <div class="admin-kpi-label">向量索引总切片数</div>
            <div class="admin-kpi-val num">${ov?.totalChunks ?? 0}</div>
            <div class="admin-kpi-sub">由 pgvector 实时检索召回</div>
          </div>
        </div>
        <div class="card admin-panel">
          <div class="admin-panel-head"><h2 class="admin-panel-title">文档切片分布清单</h2></div>
          <div class="admin-list">
            ${docs.length ? (() => {
              const maxChunks = Math.max(1, ...docs.map((x) => Number(x.chunks || 0)));
              return docs.map((doc) => {
                const pct = Math.max(10, Math.round((Number(doc.chunks || 0) / maxChunks) * 100));
                return `
              <div class="admin-list-row">
                <div class="admin-row-info" style="flex:1">
                  <div class="admin-row-main">
                    <span class="admin-row-title">${App.esc(doc.source)}</span>
                    <span class="fav-cat-pill num">${App.esc(doc.chunks)} 切片</span>
                  </div>
                  <div class="admin-bar-track" style="max-width:360px"><div class="admin-bar-fill" style="width:${pct}%"></div></div>
                </div>
                <div class="admin-row-actions">
                  <button class="btn small" type="button" data-view-doc="${App.esc(doc.source)}">查看内容</button>
                  <button class="btn small danger-text" type="button" data-del-doc="${App.esc(doc.source)}">移除文档</button>
                </div>
              </div>`;
              }).join("");
            })() : `<p class="hint">当前知识库为空，请点击右上角「上传攻略文档」。</p>`}
          </div>
        </div>
      `;
      host.querySelectorAll("[data-view-doc]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          const src = btn.dataset.viewDoc;
          const dlg = $("#adminKbViewDialog");
          const body = $("#adminKbViewBody");
          if ($("#adminKbViewTitle")) $("#adminKbViewTitle").textContent = src;
          if ($("#adminKbViewSub")) $("#adminKbViewSub").textContent = "正在加载文档切片内容…";
          if (body) body.innerHTML = `<p class="hint">加载中…</p>`;
          dlg?.showModal();
          try {
            const data = await adminFetch(`/api/admin/knowledge/content?source=${encodeURIComponent(src)}`);
            const chunks = data?.chunks || [];
            if ($("#adminKbViewSub")) $("#adminKbViewSub").textContent = `共 ${chunks.length} 个向量切片`;
            if (body) {
              body.innerHTML = chunks.length ? chunks.map((txt, i) => `
                <div style="padding:12px;border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-bg)">
                  <div class="fav-cat-pill num" style="margin-bottom:8px;display:inline-block">切片 #${i + 1}</div>
                  <pre style="margin:0;white-space:pre-wrap;word-break:break-word;font-family:inherit;font-size:var(--font-size-body);line-height:1.6;color:var(--color-text)">${App.esc(txt)}</pre>
                </div>
              `).join("") : `<p class="hint">未找到该文档的切片内容</p>`;
            }
          } catch (e) {
            if (body) body.innerHTML = `<p class="hint">加载失败：${App.esc(e.message)}</p>`;
          }
        });
      });
      host.querySelectorAll("[data-del-doc]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          const src = btn.dataset.delDoc;
          if (!window.confirm(`确认从知识库移除「${src}」及其全部向量切片吗？`)) return;
          btn.disabled = true;
          try {
            await adminFetch(`/api/knowledge/documents?source=${encodeURIComponent(src)}`, { method: "DELETE" });
            App.toast("文档已移除", "success");
            renderKnowledge();
          } catch (e) { App.toast(e.message, "error"); btn.disabled = false; }
        });
      });
    } catch (e) {
      renderError(host, e.message, renderKnowledge);
    }
  }

  /* ---------- 4. AI 社区治理（合并 AI 敏感词扫描 + 帖子隐藏/下架 + 封禁作者 + 评论治理） ---------- */
  let aiAuditCustomWords = "";
  let pendingBanTarget = null; // { userId?, username, onDone }

  function openBanDialog(target) {
    pendingBanTarget = target;
    const sub = $("#adminBanSub");
    if (sub) sub.textContent = `即将对违规账号「@${target.username}」执行封禁操作，请选择封禁时长`;
    if ($("#adminBanDuration")) $("#adminBanDuration").value = "7";
    App.setHint($("#adminBanHint"), "", null);
    $("#adminBanDialog")?.showModal();
  }

  async function renderCommunity() {
    setHeader("AI 社区治理", "一键 AI 扫描全站帖子敏感词，支持快速隐藏、下架帖子、封禁违规作者与清理评论", `
      <input id="adminAiCustomWords" class="input" type="text" value="${App.esc(aiAuditCustomWords)}" placeholder="追加自定义敏感词（逗号分隔）…" style="width:240px;height:36px">
      <button id="btnAdminAiScan" class="btn primary small" type="button"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg> 一键 AI 扫描</button>
    `);
    const runScan = async () => {
      aiAuditCustomWords = ($("#adminAiCustomWords")?.value || "").trim();
      const btn = $("#btnAdminAiScan");
      if (btn) btn.disabled = true;
      const host = $("#adminHost");
      host.innerHTML = App.ui.skeletonCards(3);
      try {
        const [res, comments] = await Promise.all([
          adminFetch("/api/admin/ai-audit/scan", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ customWords: aiAuditCustomWords }),
          }),
          adminFetch("/api/admin/comments"),
        ]);
        const items = res.items || [];
        host.innerHTML = `
          <div class="admin-kpi-grid" style="grid-template-columns:repeat(4,minmax(0,1fr))">
            <div class="card admin-kpi-card"><div class="admin-kpi-label">已扫描帖子</div><div class="admin-kpi-val num">${res.total ?? 0}</div><div class="admin-kpi-sub">覆盖全站社区内容</div></div>
            <div class="card admin-kpi-card"><div class="admin-kpi-label">高风险帖子</div><div class="admin-kpi-val num danger-text">${res.highCount ?? 0}</div><div class="admin-kpi-sub">建议下架并封禁作者</div></div>
            <div class="card admin-kpi-card"><div class="admin-kpi-label">疑似营销/中风险</div><div class="admin-kpi-val num">${res.mediumCount ?? 0}</div><div class="admin-kpi-sub">建议先设为隐藏</div></div>
            <div class="card admin-kpi-card"><div class="admin-kpi-label">安全通过</div><div class="admin-kpi-val num">${res.safeCount ?? 0}</div><div class="admin-kpi-sub">未检出违规敏感词</div></div>
          </div>
          <div class="card admin-panel">
            <div class="admin-panel-head">
              <h2 class="admin-panel-title">社区帖子 AI 风险扫描清单（<span id="adminPostCount" class="num">${items.length}</span>）</h2>
              <input id="adminPostSearch" class="input" type="search" placeholder="搜索帖子标题、目的地、作者…" style="width:240px">
            </div>
            <div class="admin-list" id="adminPostList">
              ${items.length ? items.map((it) => {
                const badge = it.riskLevel === "HIGH"
                  ? `<span class="admin-badge-muted danger-text">高风险</span>`
                  : it.riskLevel === "MEDIUM"
                    ? `<span class="admin-badge-muted">中风险</span>`
                    : `<span class="admin-badge-accent">安全</span>`;
                const hitsHtml = (it.hitWords || []).map((w) => `<span class="fav-cat-pill danger-text">${App.esc(w)}</span>`).join("");
                const canBan = it.authorUsername && it.authorUsername !== "admin";
                const searchKey = `${it.title || ""} ${it.destination || ""} ${it.authorName || ""} ${it.authorUsername || ""}`.toLowerCase();
                const rowImgs = Array.isArray(it.images) && it.images.length
                  ? it.images.filter(Boolean)
                  : (App.covers.get("post", it.id) ? [App.covers.get("post", it.id)] : []);
                return `
                  <div class="admin-list-row" data-post-search="${App.esc(searchKey)}">
                    <div class="admin-row-info">
                      <div class="admin-row-main">
                        ${badge}
                        <span class="admin-row-title">${App.esc(it.title)}</span>
                        ${it.destination ? `<span class="fav-cat-pill">${App.esc(it.destination)}</span>` : ""}
                        <span class="admin-badge-muted">${it.visibility === "PUBLIC" ? "公开" : "已隐藏"}</span>
                        ${hitsHtml}
                      </div>
                      <div class="hint">作者：${App.esc(it.authorName)} (@${App.esc(it.authorUsername)}) · AI 建议：${App.esc(it.suggestion)}</div>
                      ${rowImgs.length ? `<div style="display:flex;gap:6px;flex-wrap:wrap;margin-top:6px">${rowImgs.slice(0, 9).map((src, idx) => `<img src="${App.esc(src)}" alt="配图 ${idx + 1}" style="width:48px;height:48px;object-fit:cover;border-radius:var(--radius-xs);border:1px solid var(--color-border)">`).join("")}</div>` : ""}
                    </div>
                    <div class="admin-row-actions">
                      <button class="btn small" type="button" data-ai-view="${App.esc(it.id)}">查看详情</button>
                      ${it.visibility === "PUBLIC"
                        ? `<button class="btn small" type="button" data-ai-hide="${App.esc(it.id)}">隐藏</button>`
                        : `<button class="btn small" type="button" data-ai-restore="${App.esc(it.id)}">恢复公开</button>`}
                      <button class="btn small danger-text" type="button" data-ai-del="${App.esc(it.id)}" data-title="${App.esc(it.title)}">下架</button>
                      ${canBan ? (String(it.authorStatus || "ACTIVE").toUpperCase() === "BANNED"
                        ? `<button class="btn small" type="button" data-ai-unban="${App.esc(it.authorUsername)}">解除封禁</button>`
                        : `<button class="btn small danger-text" type="button" data-ai-ban="${App.esc(it.authorUsername)}">封禁作者</button>`) : ""}
                    </div>
                  </div>`;
              }).join("") : `<p class="hint">暂无帖子可扫描</p>`}
            </div>
          </div>
          <div class="card admin-panel">
            <div class="admin-panel-head">
              <h2 class="admin-panel-title">最新评论治理（<span class="num">${(comments || []).length}</span>）</h2>
            </div>
            <div class="admin-list">
              ${(comments || []).length ? comments.map((c) => `
                <div class="admin-list-row">
                  <div class="admin-row-info">
                    <div class="admin-row-main">
                      <span class="admin-row-title">${App.esc(c.authorName)}</span>
                      <span class="hint">评论于《${App.esc(c.postTitle)}》</span>
                    </div>
                    <div class="hint">${App.esc(c.content)}</div>
                  </div>
                  <div class="admin-row-actions">
                    <button class="btn small danger-text" type="button" data-del-comment="${App.esc(c.id)}">删除评论</button>
                  </div>
                </div>
              `).join("") : `<p class="hint">暂无评论记录</p>`}
            </div>
          </div>
        `;
        host.querySelectorAll("[data-ai-view]").forEach((b) => {
          b.addEventListener("click", () => {
            const postItem = items.find((x) => String(x.id) === String(b.dataset.aiView));
            if (!postItem) return;
            let dlg = $("#adminPostDetailDialog");
            if (!dlg) {
              dlg = document.createElement("dialog");
              dlg.id = "adminPostDetailDialog";
              dlg.className = "post-lightbox";
              dlg.style.width = "min(640px, 92vw)";
              document.body.appendChild(dlg);
              dlg.addEventListener("click", (ev) => { if (ev.target === dlg) dlg.close(); });
            }
            const imgs = Array.isArray(postItem.images) ? postItem.images.filter(Boolean) : [];
            dlg.innerHTML = `<div class="post-lightbox-head">
              <strong style="font-size:var(--font-size-title3)">${App.esc(postItem.title)}</strong>
              <button type="button" class="icon-btn" data-close-admin-post aria-label="关闭">×</button>
            </div>
            <div class="hint" style="margin-bottom:var(--space-3)">作者：${App.esc(postItem.authorName)} (@${App.esc(postItem.authorUsername)})${postItem.destination ? ` · ${App.esc(postItem.destination)}` : ""}</div>
            ${imgs.length ? `<div class="post-gallery-thumbs" style="margin-bottom:var(--space-3)">${imgs.map((src, idx) => `<img src="${App.esc(src)}" alt="配图 ${idx + 1}" style="width:96px;height:72px;object-fit:cover;border-radius:var(--radius-xs);border:1px solid var(--color-border)">`).join("")}</div>` : ""}
            <div style="max-height:48vh;overflow-y:auto;white-space:pre-wrap;line-height:1.6;font-size:var(--font-size-body)">${App.esc(postItem.content || "（无正文内容）")}</div>`;
            dlg.querySelector("[data-close-admin-post]")?.addEventListener("click", () => dlg.close());
            dlg.showModal();
          });
        });
        host.querySelectorAll("[data-ai-hide]").forEach((b) => {
          b.addEventListener("click", async () => {
            b.disabled = true;
            try {
              await adminFetch(`/api/admin/posts/${encodeURIComponent(b.dataset.aiHide)}/hide`, { method: "PATCH" });
              App.toast("帖子已隐藏（转为仅作者可见）", "success");
              runScan();
            } catch (e) { App.toast(e.message, "error"); b.disabled = false; }
          });
        });
        host.querySelectorAll("[data-ai-restore]").forEach((b) => {
          b.addEventListener("click", async () => {
            b.disabled = true;
            try {
              await adminFetch(`/api/admin/posts/${encodeURIComponent(b.dataset.aiRestore)}/restore`, { method: "PATCH" });
              App.toast("帖子已恢复公开展示", "success");
              runScan();
            } catch (e) { App.toast(e.message, "error"); b.disabled = false; }
          });
        });
        host.querySelectorAll("[data-ai-del]").forEach((b) => {
          b.addEventListener("click", async () => {
            if (!window.confirm(`确认下架并删除帖子「${b.dataset.title}」吗？`)) return;
            b.disabled = true;
            try {
              await adminFetch(`/api/admin/posts/${encodeURIComponent(b.dataset.aiDel)}`, { method: "DELETE" });
              App.toast("帖子已下架删除", "success");
              runScan();
            } catch (e) { App.toast(e.message, "error"); b.disabled = false; }
          });
        });
        host.querySelectorAll("[data-ai-ban]").forEach((b) => {
          b.addEventListener("click", () => {
            openBanDialog({ username: b.dataset.aiBan, onDone: runScan });
          });
        });
        host.querySelectorAll("[data-ai-unban]").forEach((b) => {
          b.addEventListener("click", async () => {
            const uname = b.dataset.aiUnban;
            if (!window.confirm(`确定要解除对「@${uname}」的封禁吗？`)) return;
            b.disabled = true;
            try {
              await adminFetch("/api/admin/users/unban-by-username", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ username: uname }),
              });
              App.toast(`已解除「@${uname}」的封禁`, "success");
              await runScan();
            } catch (e) { App.toast(e.message, "error"); b.disabled = false; }
          });
        });
        $("#adminPostSearch")?.addEventListener("input", (e) => {
          const kw = String(e.target.value || "").trim().toLowerCase();
          let visible = 0;
          host.querySelectorAll("[data-post-search]").forEach((row) => {
            const match = !kw || (row.dataset.postSearch || "").includes(kw);
            row.hidden = !match;
            if (match) visible += 1;
          });
          const cnt = $("#adminPostCount");
          if (cnt) cnt.textContent = String(visible);
        });
        host.querySelectorAll("[data-del-comment]").forEach((b) => {
          b.addEventListener("click", async () => {
            if (!window.confirm("确认删除该条评论吗？")) return;
            b.disabled = true;
            try {
              await adminFetch(`/api/admin/comments/${encodeURIComponent(b.dataset.delComment)}`, { method: "DELETE" });
              App.toast("评论已删除", "success");
              runScan();
            } catch (e) { App.toast(e.message, "error"); b.disabled = false; }
          });
        });
      } catch (e) {
        renderError(host, e.message, runScan);
      } finally {
        if (btn) btn.disabled = false;
      }
    };
    $("#btnAdminAiScan")?.addEventListener("click", runScan);
    $("#adminAiCustomWords")?.addEventListener("keydown", (e) => { if (e.key === "Enter") runScan(); });
    runScan();
  }

  /* ---------- 5. 用户台账（含限时/永久封禁与解封） ---------- */
  async function renderUsers() {
    setHeader("用户台账", "查看平台注册用户、角色权限、活跃统计及账号封禁状态",
      `<input id="adminUserSearch" class="input" type="search" placeholder="搜索用户名、昵称、状态…" style="width:220px">
       <button id="btnAdminUsersRefresh" class="btn small" type="button">刷新列表</button>`);
    $("#btnAdminUsersRefresh")?.addEventListener("click", renderUsers);

    const host = $("#adminHost");
    host.innerHTML = App.ui.skeletonCards(3);
    try {
      const users = await adminFetch("/api/admin/users");
      host.innerHTML = `<div class="card admin-panel"><div class="admin-list">
        ${(users || []).map((u) => {
          const banned = String(u.status || "ACTIVE").toUpperCase() === "BANNED";
          const isAdmin = String(u.role || "").toUpperCase() === "ADMIN";
          const untilText = banned
            ? (u.bannedUntil ? `封禁至 ${String(u.bannedUntil).slice(0, 10)}` : "永久封禁")
            : "正常";
          const searchKey = `${u.nickname || ""} ${u.username || ""} ${isAdmin ? "系统管理员 admin" : "普通用户 user"} ${banned ? "封禁 banned" : "正常 active"}`.toLowerCase();
          return `
          <div class="admin-list-row" data-user-search="${App.esc(searchKey)}">
            <div class="admin-row-info">
              <div class="admin-row-main">
                <span class="admin-row-title">${App.esc(u.nickname)}</span>
                <span class="hint">@${App.esc(u.username)}</span>
                <span class="${isAdmin ? "admin-badge-accent" : "fav-cat-pill"}">${isAdmin ? "系统管理员" : "普通用户"}</span>
                ${banned ? `<span class="admin-badge-muted danger-text">${App.esc(untilText)}</span>` : `<span class="admin-badge-accent">正常</span>`}
                ${u.hasSecurity ? `<span class="fav-cat-pill">已设密保</span>` : `<span class="admin-badge-muted">未设密保</span>`}
              </div>
              <div class="hint num">行程 ${u.tripCount ?? 0} · 发帖 ${u.postCount ?? 0} · 收藏 ${u.favoriteCount ?? 0}</div>
            </div>
            <div class="admin-row-actions">
              ${!isAdmin ? (banned
                ? `<button class="btn small" type="button" data-unban-uid="${App.esc(u.id)}" data-uname="${App.esc(u.username)}">解除封禁</button>`
                : `<button class="btn small danger-text" type="button" data-ban-uid="${App.esc(u.id)}" data-uname="${App.esc(u.username)}">封禁账号</button>`)
                : `<span class="hint">系统保护</span>`}
            </div>
          </div>`;
        }).join("")}
      </div></div>`;

      $("#adminUserSearch")?.addEventListener("input", (e) => {
        const kw = String(e.target.value || "").trim().toLowerCase();
        host.querySelectorAll("[data-user-search]").forEach((row) => {
          const match = !kw || (row.dataset.userSearch || "").includes(kw);
          row.hidden = !match;
        });
      });

      host.querySelectorAll("[data-ban-uid]").forEach((btn) => {
        btn.addEventListener("click", () => {
          openBanDialog({ userId: btn.dataset.banUid, username: btn.dataset.uname, onDone: renderUsers });
        });
      });
      host.querySelectorAll("[data-unban-uid]").forEach((btn) => {
        btn.addEventListener("click", async () => {
          if (!window.confirm(`确认解除账号「@${btn.dataset.uname}」的封禁吗？`)) return;
          btn.disabled = true;
          try {
            await adminFetch(`/api/admin/users/${encodeURIComponent(btn.dataset.unbanUid)}/status`, {
              method: "PATCH",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ status: "ACTIVE" }),
            });
            App.toast("已解除封禁", "success");
            renderUsers();
          } catch (e) { App.toast(e.message, "error"); btn.disabled = false; }
        });
      });
    } catch (e) {
      renderError(host, e.message, renderUsers);
    }
  }

  /* ---------- 入口路由与弹窗绑定 ---------- */
  function enter(tab) {
    if (App.state?.token && !App.state?.username) {
      return; // 登录态正在异步恢复中，等待 restoreAuth 完成后再渲染
    }
    if (!isAdminUser()) {
      const host = $("#adminHost");
      if (host) host.innerHTML = "";
      App.ui.navigate("home");
      return;
    }
    const key = tab === "ai-audit" ? "community"
      : (["overview", "destinations", "knowledge", "community", "users"].includes(tab) ? tab : "overview");
    if (key === "overview") renderOverview();
    else if (key === "destinations") renderDestinations();
    else if (key === "knowledge") renderKnowledge();
    else if (key === "community") renderCommunity();
    else if (key === "users") renderUsers();
  }

  function bindDialogs() {
    $("#btnAdminBanCloseX")?.addEventListener("click", () => $("#adminBanDialog")?.close());
    $("#btnAdminBanCancel")?.addEventListener("click", () => $("#adminBanDialog")?.close());
    $("#adminBanForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      if (!pendingBanTarget) return;
      const days = Number($("#adminBanDuration")?.value || 0);
      const btn = $("#btnAdminBanConfirm");
      if (btn) btn.disabled = true;
      try {
        if (pendingBanTarget.userId) {
          await adminFetch(`/api/admin/users/${encodeURIComponent(pendingBanTarget.userId)}/status`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ status: "BANNED", durationDays: days }),
          });
        } else {
          await adminFetch("/api/admin/users/ban-by-username", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ username: pendingBanTarget.username, durationDays: days }),
          });
        }
        $("#adminBanDialog")?.close();
        App.toast(days > 0 ? `已封禁「@${pendingBanTarget.username}」${days} 天` : `已永久封禁「@${pendingBanTarget.username}」`, "success");
        const cb = pendingBanTarget.onDone;
        pendingBanTarget = null;
        if (typeof cb === "function") cb();
      } catch (err) {
        App.setHint($("#adminBanHint"), err.message, "error");
      } finally {
        if (btn) btn.disabled = false;
      }
    });
    $("#btnAdminKbViewCloseX")?.addEventListener("click", () => $("#adminKbViewDialog")?.close());
    $("#btnAdminKbViewCloseOk")?.addEventListener("click", () => $("#adminKbViewDialog")?.close());
    $("#btnAdminAddDestCloseX")?.addEventListener("click", () => $("#adminAddDestDialog")?.close());
    $("#btnAdminAddDestCancel")?.addEventListener("click", () => $("#adminAddDestDialog")?.close());
    $("#btnAdUploadCover")?.addEventListener("click", () => $("#adCoverInput")?.click());
    $("#adCoverInput")?.addEventListener("change", (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => {
        if ($("#adCoverPreview")) $("#adCoverPreview").src = String(reader.result || "");
        if ($("#adCoverPreviewWrap")) $("#adCoverPreviewWrap").hidden = false;
      };
      reader.readAsDataURL(file);
    });
    $("#btnAdRemoveCover")?.addEventListener("click", () => {
      if ($("#adCoverInput")) $("#adCoverInput").value = "";
      if ($("#adCoverPreview")) $("#adCoverPreview").src = "";
      if ($("#adCoverPreviewWrap")) $("#adCoverPreviewWrap").hidden = true;
    });
    $("#adminAddDestForm")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const cityCode = ($("#adCityCode")?.value || "").trim().toLowerCase();
      const name = ($("#adCityName")?.value || "").trim();
      const hint = $("#adHint");
      if (!cityCode || !name) { App.setHint(hint, "请填写城市代码和城市名称", "error"); return; }
      const btn = $("#btnAdminAddDestSave");
      if (btn) btn.disabled = true;
      const uploadedCover = $("#adCoverPreview")?.getAttribute("src") || "";
      try {
        await adminFetch("/api/admin/destinations", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            cityCode,
            name,
            region: $("#adRegion")?.value || "国内",
            budgetPerPerson: Number($("#adBudget")?.value || 2000),
            recommendedDays: ($("#adDays")?.value || "3-4天").trim(),
            coverUrl: uploadedCover.startsWith("data:") ? "" : uploadedCover,
            subtitle: ($("#adSubtitle")?.value || "").trim(),
          }),
        });
        if (uploadedCover) App.covers.set("dest", cityCode, uploadedCover);
        $("#adminAddDestDialog")?.close();
        App.toast(`已上架热门城市「${name}」`, "success");
        renderDestinations();
      } catch (err) {
        App.setHint(hint, err.message, "error");
      } finally {
        if (btn) btn.disabled = false;
      }
    });
  }

  document.addEventListener("DOMContentLoaded", bindDialogs);
  App.admin = { enter, isAdminUser };
})();
