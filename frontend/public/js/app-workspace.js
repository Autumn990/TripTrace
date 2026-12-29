/* 游迹前端模块：AI 智能规划双栏工作台 */
"use strict";

/* ================= AI 智能规划 · 双栏工作台 (AI智能规划.png) ================= */

let wsMapInstance = null;
let wsStreamAbortCtrl = null;
let wsActivePromptText = "";

function setWsBusyUi(busy) {
  App.state.busy = !!busy;
  const sendBtn = $("#btnWsSend");
  const stopBtn = $("#btnWsStop");
  if (sendBtn) {
    sendBtn.disabled = !!busy;
    sendBtn.hidden = !!busy;
  }
  if (stopBtn) {
    stopBtn.hidden = !busy;
    stopBtn.disabled = false;
  }
  $$("#wsQuickChips [data-ws-q]").forEach((btn) => { btn.disabled = !!busy; });
}

function pauseWorkspaceGeneration(silent = false) {
  if (!wsStreamAbortCtrl && !App.state.busy) return;
  if (wsStreamAbortCtrl) {
    wsStreamAbortCtrl.abort();
  }
  if (!silent) {
    const inp = $("#wsInput");
    if (inp && !inp.value.trim() && wsActivePromptText) {
      inp.value = wsActivePromptText;
    }
    inp?.focus();
    App.toast("已暂停本次生成，可修改输入后重新发送");
  }
}

function initWorkspaceState(resetDraft = false) {
  const ws = App.state.workspace;
  if (resetDraft) {
    pauseWorkspaceGeneration(true);
    stopWsThinkingTicker();
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = null;
    ws.sourceTripId = null;
    ws.plan = null;
    ws.diff = null;
    ws.routeStats = null;
    ws.activeDay = 0;
    ws.preferences = loadDefaultPrefs();
    localStorage.removeItem("travelWsDraftId");
    renderWsWelcome();
  }
  syncPrefInputsFromState();
  renderWsPrefSummary();
  renderWsPreview();
}

function renderWsWelcome() {
  const box = $("#wsMessages");
  if (!box) return;
  box.innerHTML = `<div class="ws-msg assistant">
    <span class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></span>
    <div class="ws-msg-bubble">您好！我是「游迹」AI 旅行规划助手。开始规划前，建议您先点击右上角「基础偏好」设定目的地、出行天数、同行人数、预算和节奏偏好（若暂未设置，我会在对话中先向您确认这些信息）：

例如：“想带家人去杭州玩 3 天，轻松慢游。第一天下午想看西湖雷峰塔落日、吃地道杭帮菜，第二天去灵隐寺，第三天逛龙井茶山和河坊街。”</div>
  </div>`;
}

function appendWsMsg(role, text) {
  const box = $("#wsMessages");
  const row = document.createElement("div");
  row.className = "ws-msg " + role;
  if (role === "assistant") {
    row.innerHTML = `<span class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></span>
      <div class="ws-msg-bubble"></div>`;
  } else {
    row.innerHTML = `<div class="ws-msg-bubble"></div>`;
  }
  const bubble = row.querySelector(".ws-msg-bubble");
  bubble.textContent = text;
  box.appendChild(row);
  box.scrollTop = box.scrollHeight;
  return bubble;
}

function normalizePaceLabel(pace) {
  if (!pace) return "轻松慢游";
  if (pace === "休闲") return "轻松慢游";
  if (pace === "适中") return "标准舒适";
  if (pace === "紧凑") return "紧凑打卡";
  return pace;
}

function diffIsoDays(startIso, endIso) {
  if (!startIso || !endIso) return 0;
  const sp = String(startIso).split("-").map(Number);
  const ep = String(endIso).split("-").map(Number);
  if (sp.length !== 3 || ep.length !== 3 || sp.some(isNaN) || ep.some(isNaN)) return 0;
  const t1 = Date.UTC(sp[0], sp[1] - 1, sp[2]);
  const t2 = Date.UTC(ep[0], ep[1] - 1, ep[2]);
  return Math.round((t2 - t1) / 86400000) + 1;
}

function updateWpDateTriggerDisplays() {
  const s = $("#wpStartDate")?.value || "";
  const e = $("#wpEndDate")?.value || "";
  const sText = $("#wpStartText");
  const eText = $("#wpEndText");
  if (sText) {
    sText.textContent = s || "年 / 月 / 日";
    sText.classList.toggle("is-placeholder", !s);
  }
  if (eText) {
    eText.textContent = e || "年 / 月 / 日";
    eText.classList.toggle("is-placeholder", !e);
  }
}

function syncPrefInputsFromState() {
  const p = App.state.workspace.preferences;
  if ($("#wpOrigin")) $("#wpOrigin").value = p.origin || "";
  if ($("#wpDest")) $("#wpDest").value = p.destination || "";
  const days = Math.max(1, Math.min(15, Number(p.days) || 3));
  if ($("#wpDays")) $("#wpDays").value = days;
  if ($("#wpTravelers")) $("#wpTravelers").value = p.travelers || "2人";
  if ($("#wpBudget")) $("#wpBudget").value = p.budget || 2500;
  if ($("#wpStartDate")) $("#wpStartDate").value = p.startDate || "";
  if ($("#wpEndDate")) {
    $("#wpEndDate").value = p.startDate ? App.ui.addDays(p.startDate, days - 1) : "";
  }
  updateWpDateTriggerDisplays();
  const paceVal = normalizePaceLabel(p.pace);
  $$("#wpPaceGroup [data-pace]").forEach((btn) => {
    btn.setAttribute("aria-checked", String(btn.dataset.pace === paceVal));
  });
  const chosen = new Set(Array.isArray(p.interests) ? p.interests : []);
  $$("#wpInterestGroup [data-interest]").forEach((btn) => {
    btn.setAttribute("aria-pressed", String(chosen.has(btn.dataset.interest)));
  });
}

function readPrefInputsToState() {
  const p = App.state.workspace.preferences;
  p.origin = $("#wpOrigin") ? $("#wpOrigin").value.trim() : "";
  p.destination = $("#wpDest").value.trim();
  p.startDate = $("#wpStartDate").value || "";
  const endDate = $("#wpEndDate")?.value || "";
  if (p.startDate && endDate) {
    const diff = diffIsoDays(p.startDate, endDate);
    p.days = Math.max(1, Math.min(15, diff || (parseInt($("#wpDays").value, 10) || 3)));
  } else {
    p.days = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
  }
  p.endDate = p.startDate ? App.ui.addDays(p.startDate, p.days - 1) : "";
  p.travelers = $("#wpTravelers").value.trim() || "2人";
  p.budget = Math.max(0, parseFloat($("#wpBudget").value) || 0) || null;
  const activePace = $("#wpPaceGroup [aria-checked='true']")?.dataset?.pace;
  p.pace = activePace || "轻松慢游";
  p.interests = $$("#wpInterestGroup [aria-pressed='true']").map((btn) => btn.dataset.interest);
  renderWsPrefSummary();
}

function renderWsPrefSummary() {
  const el = $("#wsPrefSummary");
  if (!el) return;
  const ws = App.state.workspace;
  const p = ws.preferences;
  const dest = p.destination || ws.plan?.destination || "待定目的地";
  const days = p.days || ws.plan?.days || 3;
  const startDate = p.startDate || ws.plan?.startDate || "";
  const daysLabel = days > 1 ? `${days}天${days - 1}晚` : "1日游";
  const dateLabel = startDate
    ? (days > 1 ? `${startDate.slice(5)}~${App.ui.addDays(startDate, days - 1).slice(5)} · ${daysLabel}` : `${startDate.slice(5)} · ${daysLabel}`)
    : daysLabel;
  const travelers = p.travelers || ws.plan?.travelers || "2人";
  const budget = p.budget ?? ws.plan?.budgetLimit ?? ws.plan?.budgetEstimate;
  const pace = normalizePaceLabel(p.pace || ws.plan?.pace || "轻松慢游");
  const interests = (Array.isArray(p.interests) && p.interests.length)
    ? p.interests
    : (Array.isArray(ws.plan?.interests) ? ws.plan.interests : []);

  el.innerHTML = `
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-pin"/></svg>${App.esc(dest)}</span>
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-calendar"/></svg>${App.esc(dateLabel)}</span>
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-user"/></svg>${App.esc(travelers)}</span>
    ${budget ? `<span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-wallet"/></svg>预算 ¥${App.esc(Math.round(budget))}/人</span>` : ""}
    <span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-compass"/></svg>${App.esc(pace)}</span>
    ${interests.length ? `<span class="ws-pref-item"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg>${App.esc(interests.join(" · "))}</span>` : ""}
  `;
}

function setWsStatus(text, busy = null) {
  const el = $("#wsStatusText");
  if (el) el.textContent = text;
  const dot = $("#wsStatusLine .ws-status-dot");
  if (dot && busy !== null) dot.classList.toggle("busy", !!busy);
}

let wsActiveTicker = null;

function stopWsThinkingTicker() {
  if (wsActiveTicker) {
    wsActiveTicker.stop();
    wsActiveTicker = null;
  }
}

function startWsThinkingTicker(bubble, destHint, isRevise) {
  stopWsThinkingTicker();
  const destLabel = destHint ? `「${destHint}」` : "目的地";
  const createLines = [
    `正在翻箱倒柜搜罗${destLabel}私藏攻略…`,
    "先替你在脑海里走一遍路线，顺便避开冤枉路…",
    "正在对比景点开放时间与顺路动线，别让腿替钱包受累…",
    "顺手打听当地人常去的老馆子，可不能只逛游客区…",
    "正在掐指算预算，争取把钱花在真正好玩的刀刃上…",
    "把早晚节奏再揉松一点，留出慢慢逛和喝杯茶的空档…",
    "快写好啦，正在把灵感整理成每日路线与预算…",
  ];
  const reviseLines = [
    "收到你的微调想法，正在重新梳理这版日程…",
    "正在比对前后站点顺路度，看看怎么改更省心…",
    "调整时段衔接与体力分配，保留原先喜欢的亮点…",
    "同步重算分项预算与转场时间，确保节奏舒适…",
    "马上就好，修改后的新版路线很快呈现在右侧…",
  ];
  const enrichLines = [
    "文字思路已写好，正在生成右侧时间轴与预算卡片…",
    "正在逐站匹配高德地图坐标与路线串联…",
    "正在校准相邻景点距离与换乘合理性…",
    "最后核对一次总预算，马上为你呈现完整方案…",
  ];

  const thinkLines = isRevise ? reviseLines : createLines;
  let phase = "thinking"; // thinking -> enriching -> done
  let idx = 0;

  const setEmptyHint = (msg, active) => {
    const emptyTitle = $("#wsPreviewEmpty .empty-title");
    const emptyDesc = $("#wsPreviewEmpty .hint");
    if (!emptyTitle || !emptyDesc) return;
    if (active) {
      emptyTitle.textContent = "正在为你编织专属行程草案";
      emptyDesc.textContent = msg;
    } else {
      emptyTitle.textContent = "右侧将实时同步你的专属行程与路线图";
      emptyDesc.textContent = "在左侧用自然语言描述目的地与偏好，生成后可继续多轮微调，满意再点击「保存至我的行程」。";
    }
  };

  const renderBubblePhrase = (line) => {
    if (!bubble || phase !== "thinking") return;
    bubble.innerHTML = `<span class="ws-thinking-row"><span class="spin" aria-hidden="true"></span><span class="ws-thinking-text">${App.esc(line)}</span></span>`;
    $("#wsMessages").scrollTop = $("#wsMessages").scrollHeight;
  };

  renderBubblePhrase(thinkLines[0]);
  setWsStatus(thinkLines[0], true);
  setEmptyHint(thinkLines[0], true);

  const timer = setInterval(() => {
    idx += 1;
    if (phase === "thinking") {
      const line = thinkLines[idx % thinkLines.length];
      renderBubblePhrase(line);
      setWsStatus(line, true);
      setEmptyHint(line, true);
    } else if (phase === "enriching") {
      const line = enrichLines[idx % enrichLines.length];
      setWsStatus(line, true);
      setEmptyHint(line, true);
    }
  }, 3500);

  const ctrl = {
    stopBubble() {
      if (phase === "thinking") phase = "streaming";
    },
    switchToEnriching() {
      phase = "enriching";
      idx = 0;
      setWsStatus(enrichLines[0], true);
      setEmptyHint(enrichLines[0], true);
    },
    stop() {
      phase = "done";
      clearInterval(timer);
      setWsStatus($("#wsStatusText")?.textContent || "待命", false);
      setEmptyHint("", false);
    },
  };
  wsActiveTicker = ctrl;
  return ctrl;
}

function renderWsPreview() {
  const ws = App.state.workspace;
  const plan = ws.plan;
  const empty = $("#wsPreviewEmpty");
  const scroll = $("#wsPreviewScroll");
  const foot = $("#wsPreviewFoot");
  const pillsEl = $("#wsDayPills");

  const shareBtn = $("#btnWsShare");
  if (!plan || !(plan.dayPlans || []).length) {
    if (empty) empty.hidden = false;
    if (scroll) scroll.hidden = true;
    if (foot) foot.hidden = true;
    if (shareBtn) shareBtn.hidden = true;
    if (pillsEl) pillsEl.innerHTML = "";
    $("#wsPreviewTitle").textContent = "专属行程实时预览";
    setWsStatus(ws.statusText || "等待输入需求后自动生成");
    return;
  }

  if (empty) empty.hidden = true;
  if (scroll) scroll.hidden = false;
  if (foot) foot.hidden = false;
  if (shareBtn) shareBtn.hidden = false;
  $("#wsPreviewTitle").textContent = plan.title || `${plan.destination || ""} ${plan.days || plan.dayPlans.length}日游方案`;
  setWsStatus(ws.statusText || (ws.diff ? "实时生成 · 已更新" : "实时生成 · 草案已就绪"));

  const days = plan.dayPlans || [];
  pillsEl.innerHTML = `<button class="ws-day-pill num${ws.activeDay === 0 ? " active" : ""}" type="button" data-ws-day="0">全部</button>` +
    days.map((d, i) => {
      const idx = d.dayIndex ?? (i + 1);
      return `<button class="ws-day-pill num${ws.activeDay === idx ? " active" : ""}" type="button" data-ws-day="${idx}">Day ${idx}</button>`;
    }).join("");
  pillsEl.querySelectorAll("[data-ws-day]").forEach((btn) => {
    btn.addEventListener("click", () => {
      ws.activeDay = parseInt(btn.dataset.wsDay, 10) || 0;
      renderWsPreview();
    });
  });

  // 风险提示（默认折叠的单行轻提示条）
  const warnHost = $("#wsWarningsHost");
  if (warnHost) {
    if (plan.warnings && plan.warnings.length) {
      const firstWarn = String(plan.warnings[0] || "").trim();
      const summaryText = plan.warnings.length > 1
        ? `可行性提醒：${firstWarn}（共 ${plan.warnings.length} 条建议）`
        : `可行性提醒：${firstWarn}`;
      warnHost.innerHTML = `<details class="ws-warn-collapse" role="alert">
        <summary class="ws-warn-bar">
          <span class="ws-warn-bar-left"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg><span class="ws-warn-bar-text">${App.esc(summaryText)}</span></span>
          <span class="ws-warn-toggle-hint">点击展开 ▾</span>
        </summary>
        <ul class="ws-warn-list">${plan.warnings.map((w) => `<li>${App.esc(w)}</li>`).join("")}</ul>
      </details>`;
    } else {
      warnHost.innerHTML = "";
    }
  }

  // 右侧绿点时间轴（带编号与地图双向联动）
  const shownDays = ws.activeDay ? days.filter((d, i) => (d.dayIndex ?? (i + 1)) === ws.activeDay) : days;
  let stopSeq = 0;
  $("#wsTimelineHost").innerHTML = shownDays.map((day, idx) => {
    const dNum = day.dayIndex ?? (idx + 1);
    const items = day.items || [];
    return `<div class="ws-day-section">
      <span class="ws-day-dot" aria-hidden="true"></span>
      <div class="ws-day-title num">Day ${App.esc(dNum)}${day.theme ? " · " + App.esc(day.theme) : ""}</div>
      <div class="ws-stop-list">
        ${items.map((it) => {
          const hasCoords = it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat));
          const seqNum = hasCoords ? ++stopSeq : null;
          return `<div class="ws-stop-row" data-ws-stop-name="${App.esc(it.title || "")}">
            <span class="ws-stop-time num">${App.esc(it.time || "时段待定")}</span>
            ${seqNum ? `<span class="ws-stop-badge num">${seqNum}</span>` : ""}
            <span class="ws-stop-text"><strong>${App.esc(it.title || "")}</strong>${it.description ? "，" + App.esc(it.description) : ""}</span>
            ${it.cost != null && Number(it.cost) > 0 ? `<span class="ws-stop-cost num">¥${App.esc(it.cost)}</span>` : ""}
          </div>`;
        }).join("")}
      </div>
    </div>`;
  }).join("");

  // 底部摘要与保存按钮文案
  const metaBits = [
    App.esc(plan.travelers || ws.preferences.travelers || "2人同行"),
    plan.budgetEstimate != null ? `预计总花费 <strong>¥${App.esc(plan.budgetEstimate)}</strong>` : "",
    App.esc(plan.pace || ws.preferences.pace || "轻松慢游"),
  ].filter(Boolean);
  $("#wsFootMeta").innerHTML = metaBits.join(" · ");
  const saveLabel = ws.sourceTripId ? "更新保存至我的行程" : "保存至我的行程";
  $("#btnWsSaveBottom").innerHTML = `<svg class="icon" aria-hidden="true"><use href="#i-save"/></svg> ${saveLabel} →`;

  renderWsPrefSummary();
  renderWorkspaceMap(plan, ws.activeDay, ws.routeStats);
}

function highlightWsStopByName(name, shouldScroll = false) {
  const rows = $$("#wsTimelineHost .ws-stop-row");
  rows.forEach((r) => r.classList.remove("is-active"));
  if (!name) return;
  const hit = rows.find((r) => r.dataset.wsStopName === name || (r.dataset.wsStopName && name.includes(r.dataset.wsStopName)));
  if (hit) {
    hit.classList.add("is-active");
    if (shouldScroll) hit.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }
}

function renderWorkspaceMap(plan, filterDay, routeStats) {
  const canvas = $("#wsMapCanvas");
  if (!canvas) return;
  const rawPts = [];
  (plan.dayPlans || []).forEach((d, idx) => {
    const dNum = d.dayIndex ?? (idx + 1);
    if (filterDay && dNum !== filterDay) return;
    (d.items || []).forEach((it) => {
      if (it.lng != null && it.lat != null && !isNaN(Number(it.lng)) && !isNaN(Number(it.lat))) {
        rawPts.push({ dayIndex: dNum, name: it.title || it.location || "", type: it.type || "", lng: Number(it.lng), lat: Number(it.lat) });
      }
    });
  });

  if (wsMapInstance) {
    try {
      if (typeof wsMapInstance.destroy === "function") wsMapInstance.destroy();
      else wsMapInstance.remove();
    } catch { /* 忽略 */ }
    wsMapInstance = null;
  }

  wsMapInstance = App.cartoonMap.mount(canvas, {
    pts: rawPts,
    city: plan.destination || "",
    km: rawPts.length < 2 ? (routeStats?.estimatedKm || 0) : null,
    height: "248px",
    padding: [36, 36],
    onPointClick: (p) => highlightWsStopByName(p.name, true),
    onPointHover: (p) => highlightWsStopByName(p.name, false),
  });
}

function syncWorkspaceAuthGate() {
  const authed = !!App.state.token;
  const gate = $("#wsAuthGate");
  const grid = $("#wsGrid");
  const headActions = document.querySelector('.view[data-view="workspace"] .head-actions');
  if (gate) gate.hidden = authed;
  if (grid) grid.hidden = !authed;
  if (headActions) headActions.hidden = !authed;
}

async function sendWorkspaceMessage(customText) {
  if (!requireLogin("使用 AI 智能规划")) return;
  const input = $("#wsInput");
  const text = (customText ?? input.value).trim();
  if (!text || App.state.busy) return;
  wsActivePromptText = text;

  const curPrefs = App.state.workspace?.preferences || {};
  if (!curPrefs.destination && !App.state.workspace?.plan) {
    if (!customText && input) input.value = "";
    const list = $("#wsMessages");
    if (list) {
      const userDiv = document.createElement("div");
      userDiv.className = "ws-msg user";
      userDiv.innerHTML = `<div class="ws-msg-bubble">${App.esc(text)}</div>`;
      list.appendChild(userDiv);
      const aiDiv = document.createElement("div");
      aiDiv.className = "ws-msg assistant";
      aiDiv.innerHTML = `<div class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></div>
        <div class="ws-msg-bubble">在为您规划行程之前，请先确认「基础行程偏好」中的以下信息：<br>
        1. <strong>目的地</strong>（如：庐山、杭州、成都）<br>
        2. <strong>出行日期与天数</strong><br>
        3. <strong>出行人数</strong><br>
        4. <strong>人均预算</strong><br>
        5. <strong>行程节奏</strong>（轻松慢游 / 标准舒适 / 紧凑打卡）<br>
        6. <strong>旅行偏好</strong>（自然风光 / 地道美食 / 历史人文 / 亲子游乐 / 拍照打卡 / 购物休闲 / 户外徒步）<br><br>
        已为您打开右上角「基础行程偏好」设置面板，填写并点击「应用偏好并更新」后，我再为您生成专属行程。</div>`;
      list.appendChild(aiDiv);
      list.scrollTop = list.scrollHeight;
    }
    $("#btnTogglePref")?.click();
    return;
  }

  // 深度查证模式：修复 abortCtrl TDZ 必崩问题，并完整对齐后端 AgentService SSE 事件契约
  if ($("#wsDeepMode")?.checked) {
    if (!customText && input) input.value = "";
    const abortCtrl = new AbortController();
    wsStreamAbortCtrl = abortCtrl;
    appendWsMsg("user", text);
    const aiDiv = document.createElement("div");
    aiDiv.className = "ws-msg assistant";
    aiDiv.innerHTML = `<div class="ws-msg-avatar"><svg class="icon" aria-hidden="true"><use href="#i-spark"/></svg></div>
      <div class="ws-msg-bubble"><div class="ws-deep-status hint">正在深度查证攻略与景点信息…</div><div class="ws-deep-text" style="white-space:pre-wrap;margin-top:6px"></div></div>`;
    $("#wsMessages")?.appendChild(aiDiv);
    const statusEl = aiDiv.querySelector(".ws-deep-status");
    const bodyEl = aiDiv.querySelector(".ws-deep-text");
    let fullText = "";
    setWsBusyUi(true);
    try {
      await App.api.agent.stream(
        { goal: text, sessionId: App.state.conversationId, model: "auto" },
        (evt, data) => {
          if (evt === "round") {
            const r = typeof data === "object" ? (data?.round ?? "") : data;
            if (statusEl) statusEl.textContent = `正在执行第 ${r} 轮查证…`;
          } else if (evt === "thought") {
            const msg = typeof data === "string" ? data : (data?.content || data?.text || "");
            if (statusEl && msg) statusEl.textContent = "思考：" + String(msg).slice(0, 120);
          } else if (evt === "action") {
            const calls = Array.isArray(data?.calls) ? data.calls.map((c) => c?.name).filter(Boolean).join("、") : "";
            if (statusEl) statusEl.textContent = calls ? `调用工具：${calls}` : "正在调用查询工具…";
          } else if (evt === "observation") {
            const msg = typeof data === "string" ? data : (data?.content || "");
            if (statusEl && msg) statusEl.textContent = "已获取结果：" + String(msg).slice(0, 100);
          } else if (evt === "clarify") {
            if (data?.sessionId) App.state.conversationId = data.sessionId;
            fullText = String(data?.question || data?.content || "请补充更多偏好信息");
            if (bodyEl) bodyEl.textContent = fullText;
            if (statusEl) statusEl.textContent = "需要您补充信息";
          } else if (evt === "final" || evt === "token" || evt === "answer") {
            const chunk = typeof data === "string" ? data : (data?.content || data?.text || "");
            fullText = evt === "final" ? String(chunk) : (fullText + chunk);
            if (bodyEl) bodyEl.textContent = fullText;
          } else if (evt === "done" && data?.content && !fullText) {
            fullText = String(data.content);
            if (bodyEl) bodyEl.textContent = fullText;
          } else if (evt === "error") {
            const errMsg = typeof data === "string" ? data : (data?.message || "深度查证失败");
            if (statusEl) statusEl.textContent = "深度查证出错：" + errMsg;
          }
        },
        abortCtrl.signal
      );
      if (statusEl && !statusEl.textContent.startsWith("深度查证出错") && !statusEl.textContent.startsWith("需要您补充")) {
        statusEl.textContent = "深度查证已完成";
      }
      if (fullText.trim()) {
        const convertBtn = document.createElement("button");
        convertBtn.type = "button";
        convertBtn.className = "btn small primary";
        convertBtn.style.marginTop = "10px";
        convertBtn.textContent = "一键生成结构化行程";
        convertBtn.addEventListener("click", async () => {
          convertBtn.disabled = true;
          try {
            const res = await App.api.agent.toTrip({ goal: text, content: fullText, model: "auto" });
            if (res?.id && res?.plan) {
              App.state.workspace.sourceTripId = res.id;
              App.state.workspace.plan = res.plan;
              App.state.workspace.statusText = "已从深度查证结果生成行程";
              renderWsPreview();
              App.toast("已生成并保存至「我的行程」", "success");
            }
          } catch (err) {
            App.toast("转换失败：" + err.message, "error");
            convertBtn.disabled = false;
          }
        });
        aiDiv.querySelector(".ws-msg-bubble")?.appendChild(convertBtn);
      }
    } catch (err) {
      if (statusEl) statusEl.textContent = err?.name === "AbortError" ? "已停止深度查证" : ("深度查证中断：" + err.message);
    } finally {
      if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
      setWsBusyUi(false);
    }
    return;
  }

  // 若用户在对话中明确表达“收藏某地点”的意图，自动提取地点并同步写入「收藏地点」
  if (/(收藏|加入收藏|帮我存一下|存到收藏)/.test(text) && App.state.token) {
    const destCtx = App.state.workspace?.preferences?.destination || App.state.workspace?.plan?.destination || extractPreferencesFromText(text).destination || "";
    const cleaned = text.replace(/[，。！？、,.!?]*(请|麻烦|帮我)?(收藏|加入收藏|帮我存一下|存到收藏)(一下|吧)?/g, "").trim();
    const mSpot = cleaned.match(/(?:想去|去|到|在)(?:[\u4e00-\u9fa5]{2,6}的)?([\u4e00-\u9fa5A-Za-z0-9·]{2,16})$/)
      || cleaned.match(/([\u4e00-\u9fa5A-Za-z0-9·]{2,16})$/);
    let spotName = (mSpot && mSpot[1] ? mSpot[1] : "").replace(/^(这个地方|这里|它|一下)$/g, "").trim();
    if (destCtx && spotName.startsWith(`${destCtx}的`)) spotName = spotName.slice(destCtx.length + 1);
    if (spotName) {
      const cat = /(寺|庙|塔|宫|故居|古迹|博物馆|城|陵)/.test(spotName) ? "人文古迹"
        : /(食|菜|面|馆|餐厅|小吃|咖啡|夜市)/.test(spotName) ? "特色美食"
        : /(湖|山|公园|海|岛|湿地|峡谷|花)/.test(spotName) ? "自然风光" : "休闲娱乐";
      App.api.favorites.add({
        name: spotName,
        dest: destCtx,
        location: destCtx ? `${destCtx} · ${spotName}` : spotName,
        category: cat,
        note: "通过 AI 规划助手对话收藏",
      }).then(async (created) => {
        const createdId = created?.item?.id || created?.id;
        if (createdId) {
          try {
            const q = destCtx ? `${destCtx} ${spotName}` : spotName;
            const res = await fetch(`/api/info/poi-image?keyword=${encodeURIComponent(q)}`);
            if (res.ok) {
              const data = await res.json();
              if (data?.url) App.covers.set("fav", createdId, data.url);
            }
          } catch {}
        }
        App.fav.sync(true).catch(() => {});
        App.toast(`已将「${spotName}」自动加入我的收藏`, "success");
      }).catch(() => {});
    }
  }
  const abortCtrl = new AbortController();
  const signal = abortCtrl.signal;
  wsStreamAbortCtrl = abortCtrl;
  setWsBusyUi(true);
  input.value = "";
  appendWsMsg("user", text);

  const bubble = appendWsMsg("assistant", "");
  let acc = "";
  let shownLen = 0;
  let typeTimer = null;
  const startTypewriter = () => {
    if (typeTimer) return;
    typeTimer = setInterval(() => {
      if (signal.aborted) { clearInterval(typeTimer); typeTimer = null; return; }
      if (shownLen < acc.length) {
        shownLen += 1;
        bubble.textContent = acc.slice(0, shownLen);
        const box = $("#wsMessages");
        if (box) box.scrollTop = box.scrollHeight;
      } else {
        clearInterval(typeTimer);
        typeTimer = null;
      }
    }, 18);
  };
  const stopTypewriter = () => {
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; }
  };
  const ws = App.state.workspace;
  const destHint = ws.preferences?.destination || ws.plan?.destination || extractPreferencesFromText(text).destination || "";
  const ticker = startWsThinkingTicker(bubble, destHint, !!(ws.plan || ws.sourceTripId));

  try {
    await App.api.workspace.planStream({
      conversationId: App.state.conversationId,
      draftId: ws.draftId,
      sourceTripId: ws.sourceTripId,
      message: text,
      preferences: ws.preferences,
    }, (event, data) => {
      if (signal.aborted) return;
      if (event === "meta") {
        if (data?.conversationId) App.state.conversationId = data.conversationId;
        if (data?.draftId) {
          ws.draftId = data.draftId;
          localStorage.setItem("travelWsDraftId", data.draftId);
        }
      } else if (event === "status" && data?.text) {
        if (data.stage === "enriching") {
          ticker.switchToEnriching();
        } else {
          setWsStatus(data.text, true);
        }
      } else if (event === "token") {
        if (!acc) ticker.stopBubble();
        acc += typeof data === "string" ? data : JSON.stringify(data);
        startTypewriter();
      } else if (event === "plan" && data?.plan) {
        ticker.stop();
        ws.draftId = data.draftId || ws.draftId;
        ws.plan = data.plan;
        ws.diff = data.diff || null;
        ws.routeStats = data.routeStats || null;
        ws.statusText = data.diff ? "实时生成 · 已更新" : "实时生成 · 草案已就绪";
        ws.activeDay = 0;
        if (data.plan.destination) ws.preferences.destination = data.plan.destination;
        if (data.plan.days) ws.preferences.days = data.plan.days;
        if (data.plan.travelers) ws.preferences.travelers = data.plan.travelers;
        if (data.plan.startDate) ws.preferences.startDate = data.plan.startDate;
        if (data.plan.pace) ws.preferences.pace = normalizePaceLabel(data.plan.pace);
        if (Array.isArray(data.plan.interests) && data.plan.interests.length) ws.preferences.interests = data.plan.interests;
        if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
        syncPrefInputsFromState();
        renderWsPreview();
      } else if (event === "error") {
        stopTypewriter();
        ticker.stop();
        stopWsThinkingTicker();
        bubble.parentElement.className = "ws-msg error";
        bubble.textContent = typeof data === "string" ? data : (data?.message || "规划出现异常，请重试");
        setWsStatus("生成中断，可重试", false);
        setWsBusyUi(false);
        if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
      } else if (event === "done") {
        stopTypewriter();
        ticker.stop();
        stopWsThinkingTicker();
        if (acc) bubble.textContent = acc;
        else bubble.textContent = "已为你同步最新行程方案，可在右侧查看细节。";
        if (data?.hasPlan || ws.plan) setWsStatus(ws.statusText || "实时生成 · 草案已就绪", false);
        else setWsStatus("等待补充目的地或天数", false);
        setWsBusyUi(false);
        if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
      }
    }, signal);
  } catch (e) {
    if ((e && e.name === "AbortError") || signal.aborted) {
      stopTypewriter();
      ticker.stop();
      bubble.parentElement.className = "ws-msg paused";
      bubble.textContent = acc ? `${acc}\n\n（已暂停生成）` : "已暂停本次生成，你可以直接修改输入内容后重新发送。";
      setWsStatus(ws.plan ? "已暂停更新 · 可修改后重发" : "已暂停生成 · 可修改后重新发送", false);
    } else if (e && (e.status === 404 || e.status === 405 || e.status === 500)) {
      await runWorkspaceFallbackStream(text, bubble, ticker, signal);
    } else {
      stopTypewriter();
      ticker.stop();
      bubble.parentElement.className = "ws-msg error";
      bubble.textContent = `请求失败：${e.message}`;
      setWsStatus("连接异常", false);
    }
  } finally {
    stopTypewriter();
    if (wsStreamAbortCtrl === abortCtrl) wsStreamAbortCtrl = null;
    stopWsThinkingTicker();
    setWsBusyUi(false);
    $("#wsInput")?.focus();
  }
}

async function runWorkspaceFallbackStream(text, bubble, ticker, signal) {
  const ws = App.state.workspace;
  let acc = "";
  let hadError = false;
  try {
    await App.api.chat.stream({
      conversationId: App.state.conversationId,
      message: text,
      model: "auto",
      useRag: true,
      useTools: true,
    }, (event, data) => {
      if (signal?.aborted) return;
      if (event === "meta" && data?.conversationId) App.state.conversationId = data.conversationId;
      else if (event === "token") {
        if (!acc && ticker) ticker.stopBubble();
        acc += typeof data === "string" ? data : JSON.stringify(data);
        bubble.textContent = acc;
        $("#wsMessages").scrollTop = $("#wsMessages").scrollHeight;
      } else if (event === "error") {
        hadError = true;
        if (ticker) ticker.stop();
        bubble.parentElement.className = "ws-msg error";
        const msg = typeof data === "string" ? data : (data?.message || JSON.stringify(data));
        bubble.textContent = acc ? acc + "\n" + msg : msg;
        setWsStatus("模型服务暂不可用，请重试", false);
      }
    }, signal);
    if (signal?.aborted) return;
    if (!hadError && acc && acc.length > 40) {
      if (ticker) ticker.switchToEnriching();
      const res = await App.api.agent.toTrip({ goal: text, content: acc, model: "auto" });
      if (signal?.aborted) return;
      if (ticker) ticker.stop();
      if (res && res.plan && (res.plan.dayPlans || []).length) {
        ws.draftId = null;
        ws.fallbackTripId = res.id;
        ws.plan = res.plan;
        ws.statusText = "实时生成 · 草案已就绪";
        ws.activeDay = 0;
        if (res.plan.destination) ws.preferences.destination = res.plan.destination;
        if (res.plan.days) ws.preferences.days = res.plan.days;
        syncPrefInputsFromState();
        renderWsPreview();
      }
    } else if (!hadError && !ws.plan) {
      if (ticker) ticker.stop();
      setWsStatus("等待补充目的地或天数", false);
    }
  } catch (err) {
    if (ticker) ticker.stop();
    if ((err && err.name === "AbortError") || signal?.aborted) {
      bubble.parentElement.className = "ws-msg paused";
      bubble.textContent = acc ? `${acc}\n\n（已暂停生成）` : "已暂停本次生成，你可以直接修改输入内容后重新发送。";
      setWsStatus(ws.plan ? "已暂停更新 · 可修改后重发" : "已暂停生成 · 可修改后重新发送", false);
      return;
    }
    bubble.parentElement.className = "ws-msg error";
    bubble.textContent = `请求失败：${err.message}`;
    setWsStatus("生成中断，请重试", false);
  }
}

async function saveWorkspaceDraft() {
  const ws = App.state.workspace;
  if (!ws.plan || (!ws.draftId && !ws.fallbackTripId && !ws.sourceTripId)) {
    App.toast("请先在左侧输入需求生成行程草案", "error");
    return;
  }
  if (!App.state.token) {
    pendingWorkspaceSave = true;
    App.toast("登录后即可保存至「我的行程」");
    openAuthDialog("login");
    return;
  }
  const btn = $("#btnWsSaveBottom");
  if (btn) btn.disabled = true;
  try {
    let detail;
    if (ws.draftId) {
      detail = await App.api.workspace.saveDraft(ws.draftId, { saveAsNew: false });
    } else if (ws.fallbackTripId) {
      detail = await App.api.trips.claim(ws.fallbackTripId).catch(() => App.api.trips.detail(ws.fallbackTripId));
    } else if (ws.sourceTripId) {
      detail = await App.api.trips.update(ws.sourceTripId, { plan: ws.plan, note: "工作台同步保存", recalculateBudget: true, expectedVersion: ws.sourceTripVersion });
    }
    ws.sourceTripId = detail.id;
    ws.sourceTripVersion = detail.version;
    const coverDest = detail.plan?.destination || ws.preferences?.destination || "";
    if (coverDest && !App.covers.get("trip", detail.id)) {
      try {
        const imgRes = await fetch(`/api/info/poi-image?keyword=${encodeURIComponent(coverDest)}`);
        if (imgRes.ok) {
          const imgData = await imgRes.json();
          if (imgData?.url) App.covers.set("trip", detail.id, imgData.url);
        }
      } catch {}
    }
    setCurrentTrip(detail.id, detail.plan, null, detail);
    App.toast(`已正式保存至「我的行程」（v${detail.version || 1}）`, "success");
    App.ui.renderPlanPage(detail.plan, detail.id);
    App.ui.navigate("plan");
  } catch (e) {
    App.toast("保存失败：" + e.message, "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}

function launchWorkspaceWithPrompt(promptText, prefPatch = null) {
  if (!App.state.token) {
    pendingLoginPrompt = { promptText, prefPatch };
    requireLogin("使用 AI 智能规划");
    return;
  }
  const parsed = extractPreferencesFromText(promptText);
  const mergedPatch = { ...parsed, ...(prefPatch || {}) };
  const ws = App.state.workspace;
  const hasExisting = !!ws.plan;
  const switchingDest = !!(mergedPatch.destination && ws.plan?.destination && mergedPatch.destination !== ws.plan.destination);
  // 若尚无草案，或首页明确输入了新的目的地，则开启新会话；否则无缝承接当前工作台上下文继续微调
  if (!hasExisting || switchingDest || prefPatch) {
    initWorkspaceState(true);
  }
  Object.assign(App.state.workspace.preferences, mergedPatch);
  syncPrefInputsFromState();
  renderWsPrefSummary();
  App.state.pendingWorkspacePrompt = promptText;
  App.ui.navigate("workspace");
}

async function openTripInWorkspace(tripId) {
  if (!tripId) return;
  if (!App.state.token) { openAuthDialog("login"); return; }
  try {
    let data;
    try {
      data = await App.api.workspace.fromTrip(tripId);
    } catch (err) {
      if (err && (err.status === 404 || err.status === 405 || err.status === 500)) {
        const detail = await App.api.trips.detail(tripId);
        data = { draftId: null, plan: detail.plan, routeStats: null };
      } else {
        throw err;
      }
    }
    const ws = App.state.workspace;
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = data.draftId || null;
    ws.fallbackTripId = null;
    ws.sourceTripId = tripId;
    ws.sourceTripVersion = App.state.tripDetail?.id === tripId ? App.state.tripDetail.version : (await App.api.trips.detail(tripId)).version;
    ws.plan = data.plan;
    ws.diff = null;
    ws.routeStats = data.routeStats || null;
    ws.activeDay = 0;
    ws.statusText = "已载入现有行程 · 可对话微调";
    ws.preferences = {
      ...loadDefaultPrefs(),
      destination: data.plan.destination || "",
      days: data.plan.days || (data.plan.dayPlans || []).length || 3,
      travelers: data.plan.travelers || "2人",
      budget: data.plan.budgetLimit || data.plan.budgetEstimate || 2500,
      startDate: data.plan.startDate || "",
      pace: normalizePaceLabel(data.plan.pace || "轻松慢游"),
      interests: Array.isArray(data.plan.interests) ? [...data.plan.interests] : [],
    };
    if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
    renderWsWelcome();
    appendWsMsg("assistant", `已为您载入【${data.plan.title || data.plan.destination + "行程"}】。请直接告诉我您想怎么调整（如增减景点、放慢节奏或压缩预算），右侧将实时同步变更。`);
    syncPrefInputsFromState();
    App.ui.navigate("workspace");
  } catch (e) {
    App.toast("载入行程失败：" + e.message, "error");
  }
}

async function applyTemplateInWorkspace(templateId, cityHint = "") {
  if (!templateId) return;
  if (!App.state.token) {
    pendingPostLoginRoute = `#/planner?city=${encodeURIComponent(cityHint)}&templateId=${encodeURIComponent(templateId)}`;
    requireLogin("套用参考路线");
    return;
  }
  const ws = App.state.workspace;
  setWsStatus("正在载入参考路线草案…", true);
  try {
    const data = await App.api.workspace.fromTemplate(templateId);
    App.state.conversationId = "ws-" + Math.random().toString(36).slice(2, 12);
    ws.draftId = data.draftId || null;
    ws.fallbackTripId = null;
    ws.sourceTripId = null;
    ws.plan = data.plan;
    ws.diff = null;
    ws.routeStats = data.routeStats || null;
    ws.activeDay = 0;
    ws.statusText = "已载入参考路线 · 可对话微调";
    ws.preferences = {
      ...loadDefaultPrefs(),
      destination: data.plan?.destination || cityHint || "",
      days: data.plan?.days || (data.plan?.dayPlans || []).length || 3,
      travelers: data.plan?.travelers || "2人",
      budget: data.plan?.budgetLimit || data.plan?.budgetEstimate || 2200,
      startDate: data.plan?.startDate || "",
      pace: normalizePaceLabel(data.plan?.pace || "轻松慢游"),
      interests: Array.isArray(data.plan?.interests) ? [...data.plan.interests] : [],
    };
    if (ws.draftId) localStorage.setItem("travelWsDraftId", ws.draftId);
    renderWsWelcome();
    appendWsMsg(
      "assistant",
      `已为您载入【${data.plan?.title || (cityHint + "参考路线")}】作为右侧初始草案。您可以直接在左侧继续对话微调（如调整节奏、替换景点或控制预算），满意后点击右下角「保存至我的行程」。`
    );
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
    setWsStatus("已载入参考路线 · 可对话微调", false);
    if (location.hash.includes("templateId=")) {
      history.replaceState(null, "", "#/workspace");
    }
  } catch (e) {
    setWsStatus("载入参考路线失败", false);
    App.toast("载入参考路线失败：" + e.message, "error");
  }
}

function prepareCityPlanner(city) {
  const cleanCity = String(city || "").trim();
  if (!cleanCity) return;
  const matchedHot = hotDestsCache.find((d) => d.name === cleanCity || d.cityCode === cleanCity);
  const resolvedCity = matchedHot?.name || cleanCity;
  initWorkspaceState(true);
  Object.assign(App.state.workspace.preferences, {
    destination: resolvedCity,
    days: matchedHot?.days || App.state.workspace.preferences.days || 3,
    budget: matchedHot?.budgetPerPerson || App.state.workspace.preferences.budget || 2500,
  });
  syncPrefInputsFromState();
  renderWsPrefSummary();
  renderWsWelcome();
  appendWsMsg(
    "assistant",
    `已为您锁定目的地「${resolvedCity}」（可在上方「基础偏好」调整天数、人数与预算）。请直接告诉我您期待的玩法、必去景点或餐饮偏好，我马上为您定制专属行程！`
  );
  renderWsPreview();
  setWsStatus(`已预设「${resolvedCity}」· 等待输入定制需求`, false);
  const inp = $("#wsInput");
  if (inp) {
    inp.placeholder = `例如：帮我定制一套${resolvedCity} ${App.state.workspace.preferences.days || 3}日轻松慢游，偏爱经典风光和地道美食…`;
    inp.focus();
  }
  if (location.hash.includes("city=")) {
    history.replaceState(null, "", "#/workspace");
  }
}

function bindWorkspace() {
  App.state.workspace.preferences = loadDefaultPrefs();
  renderWsWelcome();
  syncPrefInputsFromState();
  renderWsPrefSummary();

  const now = new Date();
  const drpState = {
    open: false,
    focusField: "start",
    viewYear: now.getFullYear(),
    viewMonth: now.getMonth(),
    draftStart: "",
    draftEnd: "",
    hoverDate: "",
  };

  const todayIso = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-${String(now.getDate()).padStart(2, "0")}`;

  const fmtDrpDate = (iso, withYear = false) => {
    const parts = String(iso || "").split("-").map(Number);
    if (parts.length !== 3 || parts.some(isNaN)) return "";
    return withYear ? `${parts[0]}年${parts[1]}月${parts[2]}日` : `${parts[1]}月${parts[2]}日`;
  };

  const positionDrpCaret = () => {
    const anchor = $("#wpDateAnchor");
    const trigger = drpState.focusField === "end" ? $("#wpEndTrigger") : $("#wpStartTrigger");
    const caret = $("#wpDateCaret");
    if (!anchor || !trigger || !caret) return;
    const aRect = anchor.getBoundingClientRect();
    const tRect = trigger.getBoundingClientRect();
    if (aRect.width > 0 && tRect.width > 0) {
      const left = Math.max(24, Math.min(aRect.width - 24, tRect.left - aRect.left + tRect.width / 2 - 4));
      caret.style.left = `${Math.round(left)}px`;
    }
  };

  const updateDrpTriggerUI = () => {
    const sBtn = $("#wpStartTrigger");
    const eBtn = $("#wpEndTrigger");
    sBtn?.classList.toggle("is-active", drpState.open && drpState.focusField === "start");
    eBtn?.classList.toggle("is-active", drpState.open && drpState.focusField === "end");
    sBtn?.setAttribute("aria-expanded", String(drpState.open && drpState.focusField === "start"));
    eBtn?.setAttribute("aria-expanded", String(drpState.open && drpState.focusField === "end"));
    if (drpState.open) positionDrpCaret();
  };

  const updateDrpSummary = () => {
    const el = $("#wpDrpSummary");
    if (!el) return;
    const s = drpState.draftStart;
    const e = drpState.draftEnd;
    if (s && e) {
      const crossYear = s.slice(0, 4) !== e.slice(0, 4);
      const count = Math.max(1, diffIsoDays(s, e));
      el.textContent = `已选：${fmtDrpDate(s, crossYear)} - ${fmtDrpDate(e, crossYear)} · 共 ${count} 天`;
    } else if (s) {
      el.textContent = `已选开始：${fmtDrpDate(s)}，请选择返程日期`;
    } else {
      el.textContent = "请选择出发与返程日期";
    }
  };

  const updateDrpCellHighlights = () => {
    const s = drpState.draftStart;
    const candidateEnd = drpState.draftEnd || (s && drpState.hoverDate && drpState.hoverDate >= s ? drpState.hoverDate : "");
    const hasRange = Boolean(s && candidateEnd && candidateEnd >= s);
    const isSingle = Boolean(hasRange && s === candidateEnd);
    $$("#wpDrpMonths .drp-day-cell[data-date]").forEach((cell) => {
      const iso = cell.dataset.date;
      const inRange = hasRange && iso >= s && iso <= candidateEnd;
      const isStart = Boolean(s && iso === s);
      const isEnd = Boolean(hasRange && iso === candidateEnd);
      cell.classList.toggle("in-range", inRange);
      cell.classList.toggle("is-range-start", isStart);
      cell.classList.toggle("is-range-end", isEnd);
      cell.classList.toggle("is-single", isSingle || !hasRange);
      const btn = cell.querySelector(".drp-day");
      if (btn) btn.classList.toggle("is-edge", isStart || isEnd);
    });
  };

  const buildDrpMonthHtml = (year, monthIndex, panelIdx) => {
    const daysInMonth = new Date(year, monthIndex + 1, 0).getDate();
    const firstDow = new Date(year, monthIndex, 1).getDay();
    const weekdays = ["日", "一", "二", "三", "四", "五", "六"];
    const headLeft = panelIdx === 0
      ? `<button class="drp-nav-btn" type="button" data-drp-nav="-1" aria-label="上一月"><svg class="icon" aria-hidden="true"><use href="#i-left"/></svg></button>`
      : `<span></span>`;
    const headRight = panelIdx === 1
      ? `<button class="drp-nav-btn" type="button" data-drp-nav="1" aria-label="下一月"><svg class="icon" aria-hidden="true"><use href="#i-right"/></svg></button>`
      : `<button class="drp-nav-btn mobile-only-next" type="button" data-drp-nav="1" aria-label="下一月"><svg class="icon" aria-hidden="true"><use href="#i-right"/></svg></button>`;

    const cells = [];
    for (let i = 0; i < firstDow; i++) {
      cells.push(`<div class="drp-day-cell" aria-hidden="true"></div>`);
    }
    for (let d = 1; d <= daysInMonth; d++) {
      const col = (firstDow + d - 1) % 7;
      const iso = `${year}-${String(monthIndex + 1).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
      const cls = ["drp-day-cell"];
      if (col === 0 || d === 1) cls.push("is-row-start");
      if (col === 6 || d === daysInMonth) cls.push("is-row-end");
      const todayCls = iso === todayIso ? " is-today" : "";
      cells.push(
        `<div class="${cls.join(" ")}" data-date="${iso}">`
        + `<button class="drp-day num${todayCls}" type="button" data-date="${iso}" aria-label="${year}年${monthIndex + 1}月${d}日">${d}</button>`
        + `</div>`
      );
    }

    return `
      <div class="drp-month">
        <div class="drp-month-head">
          ${headLeft}
          <div class="drp-month-title num">${year}年 ${monthIndex + 1}月</div>
          ${headRight}
        </div>
        <div class="drp-weekdays">${weekdays.map((w) => `<span class="drp-weekday">${w}</span>`).join("")}</div>
        <div class="drp-days">${cells.join("")}</div>
      </div>`;
  };

  const renderDrp = () => {
    const container = $("#wpDrpMonths");
    if (!container) return;
    const d1 = new Date(drpState.viewYear, drpState.viewMonth, 1);
    const d2 = new Date(drpState.viewYear, drpState.viewMonth + 1, 1);
    container.innerHTML = buildDrpMonthHtml(d1.getFullYear(), d1.getMonth(), 0)
      + buildDrpMonthHtml(d2.getFullYear(), d2.getMonth(), 1);
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  };

  const closeDrp = () => {
    if (!drpState.open && $("#wpDatePopover")?.hidden) return;
    drpState.open = false;
    drpState.hoverDate = "";
    const pop = $("#wpDatePopover");
    if (pop) pop.hidden = true;
    updateDrpTriggerUI();
  };

  const openDrp = (field) => {
    if (drpState.open && drpState.focusField === field) {
      closeDrp();
      return;
    }
    drpState.open = true;
    drpState.focusField = field;
    drpState.draftStart = $("#wpStartDate")?.value || "";
    drpState.draftEnd = $("#wpEndDate")?.value || "";
    drpState.hoverDate = "";
    const baseIso = drpState.draftStart || todayIso;
    const bp = baseIso.split("-").map(Number);
    if (bp.length === 3 && !bp.some(isNaN)) {
      drpState.viewYear = bp[0];
      drpState.viewMonth = bp[1] - 1;
    }
    const pop = $("#wpDatePopover");
    if (pop) pop.hidden = false;
    renderDrp();
    requestAnimationFrame(positionDrpCaret);
  };

  $("#btnWsLoginGate")?.addEventListener("click", () => openAuthDialog("login"));
  $("#btnTogglePref").addEventListener("click", () => {
    if (!requireLogin("调整规划偏好")) return;
    closeDrp();
    syncPrefInputsFromState();
    $("#wsPrefDialog").showModal();
  });
  $("#btnWpCloseX")?.addEventListener("click", () => { closeDrp(); $("#wsPrefDialog").close(); });
  $("#btnWpCancel")?.addEventListener("click", () => { closeDrp(); $("#wsPrefDialog").close(); });
  $("#wsPrefDialog")?.addEventListener("cancel", (e) => {
    if (drpState.open) {
      e.preventDefault();
      closeDrp();
    }
  });
  $("#wsPrefDialog")?.addEventListener("click", (e) => {
    if (drpState.open && e.target?.isConnected && !$("#wpDateAnchor")?.contains(e.target)) closeDrp();
  });
  $("#btnWpClearDest")?.addEventListener("click", () => {
    $("#wpDest").value = "";
    $("#wpDest").focus();
  });

  $("#wpStartTrigger")?.addEventListener("click", () => openDrp("start"));
  $("#wpEndTrigger")?.addEventListener("click", () => openDrp("end"));

  $("#wpDrpMonths")?.addEventListener("click", (e) => {
    const navBtn = e.target.closest("[data-drp-nav]");
    if (navBtn) {
      const delta = parseInt(navBtn.dataset.drpNav, 10) || 0;
      const d = new Date(drpState.viewYear, drpState.viewMonth + delta, 1);
      drpState.viewYear = d.getFullYear();
      drpState.viewMonth = d.getMonth();
      renderDrp();
      return;
    }
    const dayBtn = e.target.closest("button.drp-day[data-date]");
    if (!dayBtn) return;
    const clicked = dayBtn.dataset.date;
    if (!drpState.draftStart || (drpState.draftStart && drpState.draftEnd && drpState.focusField === "start")) {
      drpState.draftStart = clicked;
      drpState.draftEnd = "";
      drpState.hoverDate = "";
      drpState.focusField = "end";
    } else if (drpState.draftStart && drpState.draftEnd && drpState.focusField === "end") {
      if (clicked < drpState.draftStart) {
        drpState.draftStart = clicked;
        drpState.draftEnd = "";
        drpState.hoverDate = "";
        drpState.focusField = "end";
      } else {
        const diff = diffIsoDays(drpState.draftStart, clicked);
        if (diff > 15) {
          drpState.draftEnd = App.ui.addDays(drpState.draftStart, 14);
          App.toast("单次行程最多规划 15 天");
        } else {
          drpState.draftEnd = clicked;
        }
      }
    } else {
      if (clicked < drpState.draftStart) {
        drpState.draftStart = clicked;
        drpState.draftEnd = "";
        drpState.hoverDate = "";
        drpState.focusField = "end";
      } else {
        const diff = diffIsoDays(drpState.draftStart, clicked);
        if (diff > 15) {
          drpState.draftEnd = App.ui.addDays(drpState.draftStart, 14);
          App.toast("单次行程最多规划 15 天");
        } else {
          drpState.draftEnd = clicked;
        }
      }
    }
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  });

  $("#wpDrpMonths")?.addEventListener("mouseover", (e) => {
    if (!drpState.open || !drpState.draftStart || drpState.draftEnd) return;
    const dayBtn = e.target.closest("button.drp-day[data-date]");
    const nextHover = dayBtn ? dayBtn.dataset.date : "";
    if (nextHover !== drpState.hoverDate) {
      drpState.hoverDate = nextHover;
      updateDrpCellHighlights();
    }
  });

  $("#btnWpDrpClear")?.addEventListener("click", () => {
    drpState.draftStart = "";
    drpState.draftEnd = "";
    drpState.hoverDate = "";
    drpState.focusField = "start";
    updateDrpCellHighlights();
    updateDrpSummary();
    updateDrpTriggerUI();
  });

  $("#btnWpDrpConfirm")?.addEventListener("click", () => {
    const start = drpState.draftStart;
    let end = drpState.draftEnd;
    if (start && !end) {
      const days = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
      end = App.ui.addDays(start, days - 1);
    }
    if (start && end) {
      const diff = Math.max(1, Math.min(15, diffIsoDays(start, end) || 1));
      $("#wpStartDate").value = start;
      $("#wpEndDate").value = App.ui.addDays(start, diff - 1);
      $("#wpDays").value = diff;
    } else {
      $("#wpStartDate").value = "";
      $("#wpEndDate").value = "";
    }
    updateWpDateTriggerDisplays();
    closeDrp();
  });

  // 天数输入框与返程日期同步
  $("#wpDays")?.addEventListener("input", () => {
    const s = $("#wpStartDate").value;
    const d = Math.max(1, Math.min(15, parseInt($("#wpDays").value, 10) || 3));
    if (s) {
      const nextEnd = App.ui.addDays(s, d - 1);
      $("#wpEndDate").value = nextEnd;
      updateWpDateTriggerDisplays();
      if (drpState.open) {
        drpState.draftStart = s;
        drpState.draftEnd = nextEnd;
        updateDrpCellHighlights();
        updateDrpSummary();
      }
    }
  });

  // 人数步进器
  const stepTravelers = (delta) => {
    const inp = $("#wpTravelers");
    const m = String(inp.value || "").match(/(\d+)/);
    const cur = m ? parseInt(m[1], 10) : 2;
    const next = Math.max(1, Math.min(20, cur + delta));
    inp.value = `${next}人`;
  };
  $("#btnWpTravMinus")?.addEventListener("click", () => stepTravelers(-1));
  $("#btnWpTravPlus")?.addEventListener("click", () => stepTravelers(1));

  // 行程节奏单选
  $$("#wpPaceGroup [data-pace]").forEach((btn) => {
    btn.addEventListener("click", () => {
      $$("#wpPaceGroup [data-pace]").forEach((b) => b.setAttribute("aria-checked", String(b === btn)));
    });
  });

  // 旅行偏好（多选）
  $$("#wpInterestGroup [data-interest]").forEach((btn) => {
    btn.addEventListener("click", () => {
      btn.setAttribute("aria-pressed", String(btn.getAttribute("aria-pressed") !== "true"));
    });
  });

  $("#wsPrefForm")?.addEventListener("submit", (e) => {
    e.preventDefault();
    if (!requireLogin("调整规划偏好")) return;
    closeDrp();
    readPrefInputsToState();
    $("#wsPrefDialog").close();
    App.toast("基础行程偏好已更新", "success");
    const ws = App.state.workspace;
    const p = ws.preferences;
    if ((ws.plan || p.destination) && !App.state.busy) {
      const parts = [
        p.origin ? `出发地：${p.origin}` : "",
        p.destination ? `目的地：${p.destination}` : "",
        p.startDate ? `出行日期：${p.startDate} 至 ${p.endDate || App.ui.addDays(p.startDate, (p.days || 3) - 1)}（共${p.days}天）` : `出行天数：${p.days}天`,
        `出行人数：${p.travelers}`,
        p.budget ? `人均预算：¥${Math.round(p.budget)}` : "",
        `行程节奏：${p.pace}`,
        p.interests && p.interests.length ? `旅行偏好：${p.interests.join("、")}` : "",
      ].filter(Boolean);
      const transitHint = p.origin && p.destination
        ? `请从${p.origin}出发开始规划，明确给出从${p.origin}前往${p.destination}及返程的大交通建议（高铁/动车/航班/自驾或接驳车等）。`
        : "";
      const budgetModeHint = p.pace === "穷游省钱"
        ? `【穷游省钱模式】请务必联网搜索省钱攻略，重点对比从${p.origin || "出发地"}直达与经国内其他低价中转城市（如上海、青岛、宁波、广州、香港等廉航/特价机票枢纽）中转前往${p.destination || "目的地"}的往返方案，怎么便宜怎么来；住宿优先青旅/胶囊/高性价比民宿，景点优先免费打卡点，餐饮与市内交通给足省钱避坑与通票攻略。`
        : "";
      const prefix = ws.plan ? "请按我最新调整的基础行程偏好同步更新当前规划方案" : "请按我的基础行程偏好为我生成专属旅行规划方案";
      sendWorkspaceMessage(`${prefix}（${parts.join("，")}）。${transitHint}${budgetModeHint}`);
    }
  });
  $("#btnWsHistory")?.addEventListener("click", async () => {
    if (!requireLogin("查看历史对话")) return;
    const dlg = $("#wsHistoryDialog");
    const listEl = $("#wsHistoryList");
    if (!dlg || !listEl) return;
    listEl.innerHTML = `<p class="hint">正在加载历史对话…</p>`;
    dlg.showModal();
    try {
      const res = await App.api.chat.conversations(1, 30);
      const items = res?.items || [];
      if (!items.length) {
        listEl.innerHTML = `<p class="hint">暂无历史规划对话记录</p>`;
        return;
      }
      listEl.innerHTML = items.map((c) => {
        const cid = c.id || c.conversationId || "";
        return `
        <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:10px 12px;border:1px solid var(--color-border);border-radius:var(--radius-sm)">
          <div style="min-width:0;flex:1">
            <div style="font-weight:var(--font-weight-medium);overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${App.esc(c.title || c.lastMessage || cid)}</div>
            <div class="hint num">${App.esc(App.ui.fmtDate(c.updatedAt || c.createdAt))} · ${App.esc(c.messageCount ?? 0)} 条消息</div>
          </div>
          <div style="display:flex;gap:8px;flex-shrink:0">
            <button class="btn small primary" type="button" data-hist-open="${App.esc(cid)}">恢复</button>
            <button class="btn small danger-text" type="button" data-hist-del="${App.esc(cid)}">删除</button>
          </div>
        </div>`;
      }).join("");
      listEl.querySelectorAll("[data-hist-open]").forEach((b) => {
        b.addEventListener("click", async () => {
          const cid = b.dataset.histOpen;
          b.disabled = true;
          try {
            const msgs = await App.api.chat.messages(cid);
            App.state.conversationId = cid;
            const host = $("#wsMessages");
            if (host) {
              host.innerHTML = "";
              (msgs || []).forEach((m) => appendWsMsg(m.role === "user" ? "user" : "assistant", m.content || m.text || ""));
            }
            try {
              const draft = await App.api.workspace.getDraftByConversation(cid);
              if (draft?.plan) {
                App.state.workspace.draftId = draft.draftId;
                App.state.workspace.sourceTripId = draft.sourceTripId || null;
                App.state.workspace.sourceTripVersion = draft.sourceTripVersion ?? null;
                App.state.workspace.plan = draft.plan;
                App.state.workspace.routeStats = draft.routeStats || null;
                App.state.workspace.statusText = "已恢复关联行程草案";
                renderWsPreview();
              }
            } catch {}
            dlg.close();
            App.toast("已恢复历史规划对话", "success");
          } catch (err) {
            App.toast("恢复失败：" + err.message, "error");
            b.disabled = false;
          }
        });
      });
      listEl.querySelectorAll("[data-hist-del]").forEach((b) => {
        b.addEventListener("click", async () => {
          const cid = b.dataset.histDel;
          if (!window.confirm("确认删除该条历史对话记录吗？")) return;
          b.disabled = true;
          try {
            await App.api.chat.deleteConversation(cid);
            b.closest("div[style]")?.remove();
            App.toast("已删除历史对话", "success");
          } catch (err) {
            App.toast("删除失败：" + err.message, "error");
            b.disabled = false;
          }
        });
      });
    } catch (err) {
      listEl.innerHTML = `<p class="hint">加载失败：${App.esc(err.message)}</p>`;
    }
  });
  $("#btnWsHistCloseX")?.addEventListener("click", () => $("#wsHistoryDialog")?.close());
  $("#btnWsHistCloseOk")?.addEventListener("click", () => $("#wsHistoryDialog")?.close());

  $("#btnWsNew").addEventListener("click", () => {
    if (!requireLogin("新建规划")) return;
    initWorkspaceState(true);
    const lbl = $("#wsTripPickerLabel");
    if (lbl) lbl.textContent = "载入已有行程";
    App.toast("已开启全新规划工作台");
    $("#btnTogglePref")?.click();
  });
  $("#btnWsTripPicker")?.addEventListener("click", (e) => {
    e.stopPropagation();
    const menu = $("#wsTripMenu");
    if (!menu) return;
    const willOpen = menu.hidden;
    menu.hidden = !willOpen;
    $("#btnWsTripPicker")?.setAttribute("aria-expanded", willOpen ? "true" : "false");
  });
  document.addEventListener("click", (e) => {
    const picker = $("#wsTripPicker");
    const menu = $("#wsTripMenu");
    if (menu && !menu.hidden && picker && !picker.contains(e.target)) {
      menu.hidden = true;
      $("#btnWsTripPicker")?.setAttribute("aria-expanded", "false");
    }
  });
  $("#btnWsSaveBottom").addEventListener("click", saveWorkspaceDraft);
  $("#btnWsShare").addEventListener("click", () => {
    const ws = App.state.workspace;
    if (!ws.plan) {
      App.toast("请先生成或载入行程后再分享");
      return;
    }
    openShareExportDialog({
      plan: ws.plan,
      tripId: ws.sourceTripId || null,
      draftId: ws.draftId || null,
      shareToken: (ws.sourceTripId && App.state.tripId === ws.sourceTripId) ? App.state.tripDetail?.shareToken : null,
      onTripSaved: (savedDetail) => {
        ws.sourceTripId = savedDetail.id;
        ws.sourceTripVersion = savedDetail.version ?? ws.sourceTripVersion;
        setCurrentTrip(savedDetail.id, savedDetail.plan, null, savedDetail);
      },
    });
  });

  $$("#wsQuickChips [data-ws-q]").forEach((btn) => {
    btn.addEventListener("click", () => sendWorkspaceMessage(btn.dataset.wsQ));
  });
  $("#btnWsStop")?.addEventListener("click", () => pauseWorkspaceGeneration(false));
  $("#wsForm").addEventListener("submit", (e) => { e.preventDefault(); sendWorkspaceMessage(); });
  $("#wsInput").addEventListener("keydown", (e) => {
    if (e.key === "Escape" && App.state.busy) {
      e.preventDefault();
      pauseWorkspaceGeneration(false);
      return;
    }
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      if (!App.state.busy) sendWorkspaceMessage();
    }
  });
}

