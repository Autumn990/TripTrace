# 真实参照 — 取什么，不取什么

不用"现代 / 简洁 / 高级"。以下是 4 个**具体**来源，以及每个来源明确要拿走和明确不要拿走的东西。
Agent 在做界面决策时，先读这里，再读 `tokens.json`。

---

## 参照 1 · Apple Human Interface Guidelines — Typography
https://developer.apple.com/design/human-interface-guidelines/typography

**取：**
- 字阶按样式定义，不靠感觉：Body 14pt/19pt leading，Headline 14pt/19pt Semibold，Caption 11pt/13pt，Title 19pt/24pt。
- 避免 Light / Thin / Ultralight 字重；只用 Regular / Medium / Semibold / Bold。本项目收窄到 400 / 500 两档。
- 系统字体优先；正文用系统无衬线，让内容而不是字体本身抢戏。
- 3 行以上文本禁止 tight leading（本项目统一 1.5+）。
- 字号变大时图标一起变大；水平空间不足时从并排改为堆叠，而不是截断文本。

**不取：**
- 不照搬 iOS 的 pt 数值到 Web（已按 14px→22px 做 Web 换算）。
- 不引入第二套字体族做正文。

---

## 参照 2 · Material Design 3 — Buttons specs
https://m3.material.io/components/buttons/specs

**取：**
- 每个可交互组件必须有 5 个状态：enabled / disabled / hovered / focused / pressed。只做默认态的按钮不合格。
- 容器与文字至少 3:1 对比度。
- 最小点击目标 48dp（Web 取 44px）。
- 圆角按尺寸分档，不做全站统一大圆角。
- 按下时形状/尺寸有反馈，但不用弹性动画。

**不取：**
- 不取 M3 的五种按钮配色风格（elevated / filled / tonal / outlined / text 并用会让强调色变多）。本项目只用 filled + text 两种。
- 不取 shape morph 的动画表现。

---

## 参照 3 · Lonely Planet 首页（编辑式旅游内容）
https://www.lonelyplanet.com/

**取：**
- 模块化编辑网格：不同内容用不同密度——详情流低密度、目的地入口高密度、行程卡横向排列。
- 色彩 70% 中性 / 20% 排版层级 / 10% 强调色；照片承担情绪，UI 不抢内容。
- 卡片靠图片与留白分隔，不靠边框和阴影堆叠。
- 模块间距 48–72px，卡片间距 16–24px。
- Section 标题用短名词短语；日期、价格等 meta 层字号明显小于标题。

**不取：**
- **不取全大写 letter-spaced eyebrow 标签**（`12 PLACES TO VISIT` 这类）。这是审计清单明确点名的 AI 味特征，即使权威站点在用。
- 不取大图 Banner 压标题的做法（本应用是工具，不是旅游杂志首页）。

---

## 参照 4 · UIArchives — Why AI-Generated Websites All Look The Same
https://uiarchives.com/blog/why-ai-generated-websites-look-the-same

**取（作为写法约束）：**
- "Start from references, not adjectives"：给 3–5 个截图并指明各取什么。
- "Decide type first"：先定字阶再定颜色。
- 小而有意的色板，写成 OKLCH token；W3C DTCG 格式给 Agent 使用。
- 每屏最多一个强调色；文字后面不加渐变；不做 icon + title + text 三卡网格。
- "Edit like a designer"：AI 做前 80%，最后 20% 人工删减。

**不取：**
- 不把它的禁词清单整段塞进生成提示词（禁令会迁移到下一个默认值）。禁令放在独立审计步骤里执行。

---

## 换名测试（最终判据）

把 logo、文案、截图换成另一家公司的产品，这个界面还说得通吗？
- 说得通 → 只有风格，没有作者性，仍需修改。
- 说不通 → 设计已经和这个产品的具体内容绑定。
