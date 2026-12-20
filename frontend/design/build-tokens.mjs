#!/usr/bin/env node
/**
 * 把 design/tokens.json (W3C DTCG) 编译成 static/css/tokens.generated.css。
 * 这是设计系统的唯一编译入口：改颜色/字阶/间距只改 tokens.json，然后重跑本脚本。
 * 用法: node design/build-tokens.mjs
 */
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const frontendRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const src = resolve(frontendRoot, "design/tokens.json");
const dest = resolve(frontendRoot, "public/css/tokens.generated.css");

const tokens = JSON.parse(readFileSync(src, "utf8"));
const lines = [
  "/* 由 design/tokens.json 自动生成 — 请勿手改。修改后运行 node design/build-tokens.mjs */",
  ":root {",
];

const kebab = (s) => s.replace(/([a-z0-9])([A-Z])/g, "$1-$2").toLowerCase();

function walk(node, path = []) {
  if (!node || typeof node !== "object") return;
  if (Object.prototype.hasOwnProperty.call(node, "$value")) {
    let v = node.$value;
    if (Array.isArray(v) && node.$type === "cubicBezier") v = `cubic-bezier(${v.join(", ")})`;
    if (typeof v === "number") v = String(v);
    lines.push(`  --${kebab(path.join("-"))}: ${v};`);
    return;
  }
  for (const [key, value] of Object.entries(node)) {
    if (key.startsWith("$")) continue;
    walk(value, [...path, key]);
  }
}

for (const [group, value] of Object.entries(tokens)) {
  if (group.startsWith("$")) continue;
  walk(value, [group]);
}

lines.push("}", "");
mkdirSync(dirname(dest), { recursive: true });
writeFileSync(dest, lines.join("\n"), "utf8");
console.log(`已生成 ${dest} (${lines.length - 3} 个变量)`);
