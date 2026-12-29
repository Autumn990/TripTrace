#!/usr/bin/env node
/**
 * 零依赖前端本地开发服务器：
 * - 托管 frontend/public/ 下的静态页面与资源（默认 http://localhost:5173）
 * - 将 /api/* 与 /share/* 透明反向代理到后端 Spring Boot（默认 http://localhost:8080），
 *   完整支持 SSE 流式无缓冲透传、文件上传与二进制导出下载。
 *
 * 环境变量：
 * - PORT：前端监听端口，默认 5173
 * - API_TARGET：后端地址，默认 http://localhost:8080
 */
import http from "node:http";
import https from "node:https";
import { createReadStream, existsSync, statSync } from "node:fs";
import { dirname, extname, normalize, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

const rootDir = dirname(fileURLToPath(import.meta.url));
const publicDir = resolve(rootDir, "public");
const port = Number(process.env.PORT || 5173);
const apiTarget = new URL(process.env.API_TARGET || "http://localhost:8080");

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".gif": "image/gif",
  ".ico": "image/x-icon",
  ".woff2": "font/woff2",
};

function proxyToBackend(req, res) {
  const client = apiTarget.protocol === "https:" ? https : http;
  const headers = { ...req.headers, host: apiTarget.host };
  const proxyReq = client.request(
    {
      protocol: apiTarget.protocol,
      hostname: apiTarget.hostname,
      port: apiTarget.port || (apiTarget.protocol === "https:" ? 443 : 80),
      method: req.method,
      path: req.url,
      headers,
    },
    (proxyRes) => {
      res.writeHead(proxyRes.statusCode || 502, proxyRes.headers);
      if (typeof res.flushHeaders === "function") {
        res.flushHeaders();
      }
      proxyRes.pipe(res);
    }
  );

  proxyReq.on("error", (err) => {
    if (!res.headersSent) {
      res.writeHead(502, { "Content-Type": "application/json; charset=utf-8" });
      res.end(
        JSON.stringify({
          code: "BACKEND_UNREACHABLE",
          message: `无法连接后端服务 ${apiTarget.origin}，请确认后端已启动`,
          error: `无法连接后端服务 ${apiTarget.origin}：${err.message}`,
        })
      );
    } else {
      res.end();
    }
  });

  req.pipe(proxyReq);
}

function serveStatic(req, res) {
  let urlPath;
  try {
    urlPath = decodeURIComponent((req.url || "/").split("?")[0]);
  } catch {
    res.writeHead(400, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Bad Request");
    return;
  }
  const relPath = urlPath === "/" ? "index.html" : urlPath.replace(/^\/+/, "");
  const safePath = normalize(resolve(publicDir, relPath));
  if (safePath !== publicDir && !safePath.startsWith(publicDir + sep)) {
    res.writeHead(403, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Forbidden");
    return;
  }

  let filePath = safePath;
  const reqExt = extname(urlPath).toLowerCase();
  const isStaticAsset = [".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ico", ".map", ".json", ".woff", ".woff2", ".webmanifest"].includes(reqExt);
  if (!existsSync(filePath) || statSync(filePath).isDirectory()) {
    if (isStaticAsset) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }
    filePath = resolve(publicDir, "index.html");
  }

  const ext = extname(filePath).toLowerCase();
  res.writeHead(200, {
    "Content-Type": MIME[ext] || "application/octet-stream",
    "Cache-Control": "no-cache",
  });
  const stream = createReadStream(filePath);
  stream.on("error", () => {
    if (!res.headersSent) {
      res.writeHead(500, { "Content-Type": "text/plain; charset=utf-8" });
    }
    res.end("Internal Server Error");
  });
  stream.pipe(res);
}

const server = http.createServer((req, res) => {
  const rawUrl = req.url || "/";
  if (rawUrl.startsWith("/api/") || rawUrl === "/api" || rawUrl.startsWith("/share/")) {
    proxyToBackend(req, res);
    return;
  }
  serveStatic(req, res);
});

server.listen(port, "0.0.0.0", () => {
  console.log(`Frontend dev server running at http://localhost:${port}`);
  console.log(`Proxying /api/* and /share/* -> ${apiTarget.origin}`);
});
