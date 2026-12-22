# AGENTS.md — 本项目前端决策规则

> 任何 Agent 在修改 `frontend/public/` 下的 HTML / CSS / JS 之前，必须先读完本文件、
> `frontend/design/REFERENCES.md` 和 `frontend/design/tokens.json`。这不是建议，是项目约定。

## 1. 决策来源（不要重新发明）

- **真实参照**：见 `frontend/design/REFERENCES.md`。四条来源各自指明"取什么 / 不取什么"。
- **唯一数值源**：`frontend/design/tokens.json`（W3C DTCG）。改数值只改这里，然后运行
  `node frontend/design/build-tokens.mjs` 重新生成 `frontend/public/css/tokens.generated.css`。
- **禁止裸值**：组件 CSS 里不得出现 hex、`rgb()`、`hsl()`、任意 px 字号、任意 duration。
  全部用 `var(--font-size-*)`, `var(--space-*)`, `var(--color-*)`, `var(--radius-*)` 等。
  唯一允许裸值的地方是 `tokens.generated.css`。

## 2. 硬禁令（可被 `node frontend/design/audit.mjs` 检出）

- 无 `linear-gradient` / `radial-gradient` / `conic-gradient`，包括按钮和背景。
- 无 `backdrop-filter` / `blur()` / `box-shadow` 作为装饰；阴影只允许出现在真正浮起的层（如弹出菜单）。
- 无 emoji 当功能图标。用 `static/img/icons.svg` 里的 symbol + `<use>`。
- 无全大写标签、无 letter-spaced eyebrow、无 `ROUND` / `START` / `ACTIVE` 这类伪状态标签。
- 无 `fade-in-up` / 滚动揭示 / 统一 0.1s stagger / spring overshoot / bounce。
- 进入动画 ≤ 160ms，退出 ≤ 100ms（退出必须比进入快），缓动 `var(--motion-ease)`。
- 圆角只允许 0 / 4 / 8 / 12px；999px 仅用于状态圆点。
- 强调色只有一个：`--color-accent`。其余颜色来自中性灰阶和 `--color-status-*`。
- 禁止"✅ / ❌ / ⚠️"作为状态前缀；状态用文字 + 图标 + 颜色三者表达。
- 禁止把后端实现细节写给用户看（如 "Spring Boot + Spring AI · RAG · MCP · ReAct Agent" 出现在页面副标题）。
- 每个按钮必须有 5 态：enabled / disabled / hover / focus-visible / pressed。
- 每个异步区域必须有 loading / empty / error / retry 四态，不允许只有 happy path。
- 必须有 `::selection` 和 `@media (prefers-reduced-motion: reduce)`。

## 3. 数值规范（写进代码时精确到 ms / px）

| 项目 | 值 |
|---|---|
| 进入动画 | 160ms，`var(--motion-ease)` |
| 退出动画 | 100ms |
| 按下反馈 | `transform: scale(0.97)`，无 hover 放大 |
| 焦点 | `outline: 2px solid var(--color-accent); outline-offset: 2px` |
| 最小点击区 | 44 × 44px |
| 输入框高度 | 36px |
| 卡片圆角 | 8px；面板上限 12px |
| 卡片间距 | 16px；模块间距 48px |
| 正文字号 / 行高 | 14px / 1.57 |
| 最小字号 | 11px |
| 字重 | 400 或 500，无其它 |

## 4. 组件命名（说名字，不说"弹窗"）

- 激活指示条用 `tablist` / `tab` / `aria-selected`，不是"高亮按钮"。
- 消息流用 `log` 角色，追加用 `aria-live="polite"`。
- 状态提示用 `status`（ polite ）或 `alert`（ assertive ），不是"绿点"。
- 行程时间线用有序列表 `<ol>` + 时间 `<time>`，不是"卡片流"。

## 5. 流程（生成与审计必须分两步）

1. **生成**：只给正面参照和 token，不给一整段禁令提示词。
2. **渲染**：用浏览器在桌面宽度和手机宽度各看一次，包括空状态和错误状态。
3. **审计**：新开一轮，运行 `node frontend/design/audit.mjs`，再按 `frontend/design/AUDIT.md` 人工逐项检查。
4. **编辑**：做减法——删掉重复副标题、没人要的徽章、第二层阴影，而不是继续加效果。
5. **换名测试**：见 `design/REFERENCES.md` 末尾。

## 6. 方向选择

`frontend/design/directions/` 下有 3 个基于同一份内容的不同方向。
**由人选择一个**，Agent 不得自行判定哪个"更有品味"。选中的方向才允许合并进主应用。
