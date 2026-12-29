/* 游迹前端模块：免登录富媒体只读分享页 (#/share/:token) 与协作行程加入 (#/join/:token) */
"use strict";

let shareMapInstance = null;

async function loadPublicSharePage(token) {
  const host = $("#sharePageHost");
  if (!host) return;
  if (!token) {
    host.innerHTML = App.ui.emptyState({
      icon: "i-share",
      title: "分享链接无效",
      desc: "请检查链接是否完整或已被创建者撤销。",
      actionText: "返回首页",
      actionRoute: "home",
    });
    return;
  }
  host.innerHTML = App.ui.loadingState("正在加载只读分享行程…");
  try {
    const data = await App.api.share.get(token);
    const plan = data.plan || data;
    const days = Array.isArray(plan.dayPlans) ? plan.dayPlans : [];
    const warnings = Array.isArray(data.warnings) ? data.warnings : (Array.isArray(plan.warnings) ? plan.warnings : []);
    const shareUrl = `${location.origin}/#/share/${encodeURIComponent(token)}`;
    const destCover = App.ui.destCover(plan.destination || plan.title || "");

    const daysHtml = days.map((d, di) => {
      const items = Array.isArray(d.items) ? d.items : [];
      return `<section class="card" style="padding:var(--space-5);margin-bottom:var(--space-4)">
        <h2 class="card-title num">第 ${App.esc(d.dayIndex ?? (di + 1))} 天${d.theme ? " · " + App.esc(d.theme) : ""}</h2>
        <ol class="timeline" style="margin-top:var(--space-3);padding-left:0;list-style:none;display:flex;flex-direction:column;gap:var(--space-3)">
          ${items.map((it) => `<li style="padding:var(--space-3);border:1px solid var(--color-border);border-radius:var(--radius-sm)">
            <div style="display:flex;justify-content:space-between;gap:8px;align-items:baseline">
              <strong>${App.esc(it.title || "")}</strong>
              <time class="hint num">${App.esc(it.time || "")}</time>
            </div>
            ${it.location ? `<div class="hint" style="margin-top:2px">${App.esc(it.location)}</div>` : ""}
            ${it.description ? `<p style="margin:6px 0 0;font-size:var(--font-size-body);line-height:1.57">${App.esc(it.description)}</p>` : ""}
            ${it.tip ? `<div class="hint" style="margin-top:4px">贴士：${App.esc(it.tip)}</div>` : ""}
          </li>`).join("")}
        </ol>
      </section>`;
    }).join("");

    host.innerHTML = `
      <div class="card" style="overflow:hidden;margin-bottom:var(--space-4)">
        <img src="${App.esc(App.safeUrl(destCover))}" alt="${App.esc(plan.destination || "")}" style="width:100%;height:200px;object-fit:cover;display:block">
        <div style="padding:var(--space-5)">
          <div style="display:flex;justify-content:space-between;gap:var(--space-4);flex-wrap:wrap;align-items:flex-start">
            <div>
              <h1 class="view-title" style="margin:0">${App.esc(data.title || plan.title || "旅行行程分享")}</h1>
              <p class="hint num" style="margin-top:6px">${App.esc(plan.destination || "")}${plan.days ? ` · ${plan.days} 天` : ""}${plan.travelers ? ` · ${App.esc(plan.travelers)}` : ""}${plan.budgetEstimate ? ` · 预估总预算 ¥${App.esc(Math.round(plan.budgetEstimate))}` : ""}</p>
            </div>
            <div style="display:flex;gap:var(--space-2);flex-wrap:wrap">
              <button id="btnShareCloneMine" class="btn primary small" type="button">登录后复刻为我的行程</button>
              <a class="btn small" href="#/home">返回首页</a>
            </div>
          </div>
          ${plan.summary ? `<p style="margin-top:var(--space-3);line-height:1.6">${App.esc(plan.summary)}</p>` : ""}
          <p class="hint" style="margin-top:var(--space-2)" role="note">提示：行程中的时间、票价与营业信息可能由 AI 辅助生成，仅供参考，出行前请以官方实时信息为准。</p>
          ${warnings.length ? `<div style="margin-top:var(--space-3);padding:var(--space-3);border:1px solid var(--color-border);border-radius:var(--radius-sm);background:var(--color-page)">
            ${warnings.map((w) => `<div class="hint">${App.esc(w)}</div>`).join("")}
          </div>` : ""}
        </div>
      </div>
      <div class="plan-layout">
        <div class="plan-main">${daysHtml || App.ui.emptyState({ icon: "i-calendar", title: "暂无日程明细" })}</div>
        <aside class="plan-side">
          <div class="card" style="padding:var(--space-4)">
            <h2 class="card-title">路线地图</h2>
            <div id="shareMapCanvas" style="height:260px;border-radius:var(--radius-sm);overflow:hidden;border:1px solid var(--color-border);margin-top:var(--space-2)"></div>
          </div>
          <div class="card" style="padding:var(--space-4);display:flex;align-items:center;gap:var(--space-3)">
            <canvas id="sharePageQr" width="84" height="84" aria-label="分享二维码"></canvas>
            <div>
              <div style="font-weight:var(--font-weight-medium);font-size:var(--font-size-body)">扫码用手机查看</div>
              <div class="hint">此页为只读分享快照</div>
            </div>
          </div>
        </aside>
      </div>`;

    const qrCanvas = $("#sharePageQr");
    if (qrCanvas && App.ui.drawQrCanvas) App.ui.drawQrCanvas(qrCanvas, shareUrl);

    $("#btnShareCloneMine")?.addEventListener("click", async () => {
      if (!App.state.token) {
        pendingPostLoginRoute = `share/${encodeURIComponent(token)}`;
        openAuthDialog("login");
        return;
      }
      const btn = $("#btnShareCloneMine");
      if (btn) btn.disabled = true;
      try {
        const created = await App.api.trips.createManual({ plan, note: "从分享链接复刻" });
        App.toast("已复刻至「我的行程」", "success");
        setCurrentTrip(created.id, created.plan, null, created);
        App.ui.navigate("plan");
      } catch (e) {
        App.toast("复刻失败：" + e.message, "error");
        if (btn) btn.disabled = false;
      }
    });

    const mapEl = $("#shareMapCanvas");
    const pts = [];
    days.forEach((d, di) => {
      (d.items || []).forEach((it) => {
        if (it.lat != null && it.lng != null) {
          pts.push({ lat: Number(it.lat), lng: Number(it.lng), title: it.title || "", day: d.dayIndex ?? (di + 1) });
        }
      });
    });
    if (mapEl && pts.length && window.L) {
      if (shareMapInstance) { try { shareMapInstance.remove(); } catch {} shareMapInstance = null; }
      shareMapInstance = L.map(mapEl).setView([pts[0].lat, pts[0].lng], 12);
      // 使用与后端高德 GCJ-02 坐标同源的高德底图瓦片（避免 OSM 被墙及 300-600m 偏移）
      L.tileLayer("https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}", {
        subdomains: ["1", "2", "3", "4"],
        maxZoom: 18,
        attribution: "&copy; 高德地图",
      }).addTo(shareMapInstance);
      const latlngs = pts.map((p) => [p.lat, p.lng]);
      pts.forEach((p, idx) => L.marker([p.lat, p.lng]).addTo(shareMapInstance).bindPopup(`${idx + 1}. ${App.esc(p.title)}`));
      L.polyline(latlngs).addTo(shareMapInstance);
      shareMapInstance.fitBounds(latlngs, { padding: [24, 24] });
    } else if (mapEl) {
      mapEl.innerHTML = `<div class="empty-state" style="height:100%;padding:var(--space-4)"><span class="hint">该分享行程暂无坐标点</span></div>`;
    }
  } catch (e) {
    host.innerHTML = App.ui.errorState(e.message || "分享链接不存在或已失效", "btnShareRetry");
    $("#btnShareRetry")?.addEventListener("click", () => loadPublicSharePage(token));
  }
}

async function handleJoinTripRoute(inviteToken) {
  if (!inviteToken) {
    App.toast("协作邀请链接无效", "error");
    App.ui.navigate("trips");
    return;
  }
  if (!App.state.token) {
    pendingPostLoginRoute = `join/${encodeURIComponent(inviteToken)}`;
    App.toast("请先登录后加入协作行程", "default");
    openAuthDialog("login");
    return;
  }
  try {
    const res = await App.api.trips.collab.join(inviteToken);
    App.toast(res.alreadyMember ? "你已在协作行程中" : `已加入协作行程「${res.title || res.destination || ""}」`, "success");
    const detail = await App.api.trips.detail(res.tripId);
    setCurrentTrip(detail.id, detail.plan, null, detail);
    App.ui.navigate("plan");
  } catch (e) {
    App.toast("加入协作行程失败：" + e.message, "error");
    App.ui.navigate("trips");
  }
}
