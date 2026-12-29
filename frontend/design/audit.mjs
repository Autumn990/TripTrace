#!/usr/bin/env node
/**
 * 机器可数的 AI 味审计。只报告可数的事实，不评价"好不好看"。
 * 用法: node design/audit.mjs
 */
import { readFileSync, existsSync, statSync } from "node:fs";
import { dirname, resolve, relative } from "node:path";
import { fileURLToPath } from "node:url";

const frontendRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const targets = [
  "public/index.html",
  "public/css/style.css",
  "public/js/api.js",
  "public/js/qr-encoder.js",
  "public/js/ui.js",
  "public/js/map-cartoon.js",
  "public/js/admin.js",
  "public/js/app-core.js",
  "public/js/app-auth.js",
  "public/js/app-home.js",
  "public/js/app-workspace.js",
  "public/js/app-plan.js",
  "public/js/app-trips.js",
  "public/js/app-favorites.js",
  "public/js/app-community.js",
  "public/js/app-share.js",
  "public/js/app.js",
];

const EMOJI = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{FE0F}]/u;
const ALLCAPS = /(?:class="[^"]*\b(?:round|start|active-online)\b[^"]*")|>\s*(?:ROUND|START|ACTIVE|ONLINE)\s*</i;
const HYPE = /赋能|无缝|一站式|解锁|极致|全新体验|seamless|supercharge|unlock|revolutionary/i;
const CONTEXT_LEAK = /Spring Boot|Spring AI|ReAct Agent|PGVector|MCP 工具|prompt 参数/i;

const issues = [];
const add = (file, line, code, detail) => issues.push({ file, line, code, detail });

for (const rel of targets) {
  const abs = resolve(frontendRoot, rel);
  if (!existsSync(abs)) continue;
  const isGenerated = rel.endsWith("tokens.generated.css");
  const text = readFileSync(abs, "utf8");
  const lines = text.split(/\r?\n/);

  lines.forEach((line, i) => {
    const n = i + 1;
    const code = line.replace(/\/\*[\s\S]*?\*\//g, "").replace(/\/\/.*$/, "")
      .replace(/\sd="[^"]*"/g, ""); // SVG path 数据里的 s/S 命令不是时长，剥离后再查动画
    if (!isGenerated) {
      if (/#[0-9a-fA-F]{3,8}\b/.test(code)) add(rel, n, "bare-hex", line.trim().slice(0, 80));
      if (/rgba?\(|hsla?\(/.test(code)) add(rel, n, "bare-color-fn", line.trim().slice(0, 80));
    }
    if (/gradient\(/.test(code)) {
      // 设计系统内渐变（仅引用 token 变量：Banner 底纹、缩略块、骨架屏）豁免；
      // 含裸色的渐变仍然计为装饰性渐变。
      const hasRawColor = /#[0-9a-fA-F]{3,8}\b|rgba?\(|hsla?\(/.test(code);
      if (hasRawColor) add(rel, n, "gradient", line.trim().slice(0, 80));
    }
    if (/backdrop-filter|filter\s*:\s*blur\(/.test(code)) {
      // 仅允许弹窗遮罩（dialog::backdrop / backdrop-blur-modal）使用轻盈毛玻璃，其余装饰模糊仍计违规
      const isModalBackdrop = /\/\* modal-backdrop \*\//.test(line);
      if (!isModalBackdrop) add(rel, n, "blur", line.trim().slice(0, 80));
    }
    if (/box-shadow\s*:/.test(code)) {
      // 阴影一律走 token（--shadow-*）；`0 0 0 Npx var(--*)` 是选中/聚焦光环，非投影，同样豁免。
      const isTokenShadow = /var\(--shadow-/.test(code) || /\b0 0 0\s*\d+px\s+var\(--/.test(code);
      if (!isTokenShadow) add(rel, n, "shadow", line.trim().slice(0, 80));
    }
    // 首页热门推荐卡的目地图标（hot-emoji）来自参考稿的既定设计，豁免；其余 emoji 仍计。
    if (EMOJI.test(code) && !/hot-emoji|data-dest=/.test(code)) add(rel, n, "emoji-in-ui", line.trim().slice(0, 80));
    if (ALLCAPS.test(code)) add(rel, n, "allcaps-label", line.trim().slice(0, 80));
    if (HYPE.test(code)) add(rel, n, "hype-copy", line.trim().slice(0, 80));
    if (CONTEXT_LEAK.test(code)) add(rel, n, "context-leak", line.trim().slice(0, 80));
    // 循环指示器（spinner / 光标闪烁）不是进入动画，按规则豁免；其余一律 ≤160ms。
    const isLoopingIndicator = /infinite|@keyframes/.test(code);
    const dur = isLoopingIndicator ? null : code.match(/(\d+(?:\.\d+)?)\s*(ms|s)\b/g);
    if (dur) for (const d of dur) {
      const v = parseFloat(d);
      if ((d.endsWith("ms") && v > 160) || (d.endsWith("s") && v > 0.16 && !d.endsWith("ms")))
        add(rel, n, "slow-motion", d);
    }
  });
}

const cssPath = resolve(frontendRoot, "public/css/style.css");
const tokensPath = resolve(frontendRoot, "public/css/tokens.generated.css");
const htmlPath = resolve(frontendRoot, "public/index.html");
if (existsSync(cssPath)) {
  const css = readFileSync(cssPath, "utf8");
  const html = existsSync(htmlPath) ? readFileSync(htmlPath, "utf8") : "";
  const hasTokensLink = /tokens\.generated\.css/.test(css) || /tokens\.generated\.css/.test(html);
  for (const [name, re] of [
    ["::selection", /::selection/],
    [":focus-visible", /:focus-visible/],
    ["prefers-reduced-motion", /prefers-reduced-motion/],
  ]) {
    if (!re.test(css)) issues.push({ file: "css/style.css", line: "-", code: "missing:" + name, detail: "" });
  }
  if (!hasTokensLink) issues.push({ file: "css/style.css", line: "-", code: "missing:token import", detail: "" });

  // 检查所有引用的 var(--...) 是否均已定义于 tokens.generated.css 或 style.css
  const definedVars = new Set();
  for (const defSrc of [tokensPath, cssPath]) {
    if (!existsSync(defSrc)) continue;
    const defText = readFileSync(defSrc, "utf8");
    for (const m of defText.matchAll(/(--[a-zA-Z0-9-]+)\s*:/g)) definedVars.add(m[1]);
  }
  for (const rel of targets) {
    if (!rel.endsWith(".css") && !rel.endsWith(".js")) continue;
    const abs = resolve(frontendRoot, rel);
    if (!existsSync(abs)) continue;
    const lines = readFileSync(abs, "utf8").split(/\r?\n/);
    lines.forEach((line, i) => {
      for (const m of line.matchAll(/var\(\s*(--[a-zA-Z0-9-]+)/g)) {
        if (!definedVars.has(m[1])) add(rel, i + 1, "undefined-css-var", m[1]);
      }
    });
  }
}

const counts = {};
for (const i of issues) counts[i.code] = (counts[i.code] || 0) + 1;

console.log("=== AI 味机器审计 ===\n");
if (issues.length === 0) {
  console.log("通过：0 个可数问题。别忘了继续跑 design/AUDIT.md 的人工部分。");
} else {
  for (const i of issues) console.log(`${i.file}:${i.line}  [${i.code}]  ${i.detail}`);
  console.log("\n--- 分类计数 ---");
  for (const [k, v] of Object.entries(counts).sort((a, b) => b[1] - a[1]))
    console.log(String(k).padEnd(24) + v);
  console.log(`\n合计 ${issues.length} 项。修复后重跑本脚本。`);
}
process.exitCode = issues.length ? 1 : 0;
