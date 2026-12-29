/* 游迹（TripTrace）轻量 PWA Service Worker：仅缓存静态壳与非高敏只读行程 GET（网络优先），登出/切账号清空用户缓存 */
"use strict";

const CACHE_STATIC = "triptrace-static-v2";
const CACHE_TRIPS = "triptrace-trips-v2";

const STATIC_ASSETS = [
  "/",
  "/index.html",
  "/manifest.webmanifest",
  "/css/tokens.generated.css",
  "/css/style.css",
  "/img/favicon.svg",
  "/js/api.js",
  "/js/qr-encoder.js",
  "/js/ui.js",
  "/js/map-cartoon.js",
  "/js/admin.js",
  "/js/app-core.js",
  "/js/app-auth.js",
  "/js/app-home.js",
  "/js/app-workspace.js",
  "/js/app-plan.js",
  "/js/app-trips.js",
  "/js/app-favorites.js",
  "/js/app-community.js",
  "/js/app-share.js",
  "/js/app.js",
];

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches.open(CACHE_STATIC)
      .then((cache) => cache.addAll(STATIC_ASSETS).catch(() => {}))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys
          .filter((k) => k !== CACHE_STATIC && k !== CACHE_TRIPS)
          .map((k) => caches.delete(k))
      ))
      .then(() => self.clients.claim())
  );
});

self.addEventListener("message", (event) => {
  if (event.data?.type === "CLEAR_USER_CACHE") {
    event.waitUntil(
      Promise.all([
        caches.delete(CACHE_TRIPS),
        caches.delete("triptrace-trips-v1"),
      ])
    );
  }
});

self.addEventListener("fetch", (event) => {
  const req = event.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  const accept = req.headers.get("accept") || "";
  if (accept.includes("text/event-stream")) return;
  if (url.pathname.startsWith("/api/auth/") || url.pathname.startsWith("/api/admin/")) return;

  // 私密子接口（账单/成员/邀请/导出/分享/清单）与带认证请求绝不落盘进 SW 缓存，防止跨账号泄露
  if (url.pathname.startsWith("/api/trips")) {
    if (/\/(expenses|members|invite|export|share|checklist|revisions)\b/.test(url.pathname)) {
      return;
    }
    if (req.headers.get("authorization")) {
      return;
    }
    event.respondWith(
      fetch(req)
        .then((res) => {
          if (res.ok) {
            const copy = res.clone();
            caches.open(CACHE_TRIPS).then((c) => c.put(req, copy)).catch(() => {});
          }
          return res;
        })
        .catch(() => caches.match(req))
    );
    return;
  }

  // 其他 API 请求直接走网络
  if (url.pathname.startsWith("/api/")) return;

  // 静态资源：网络优先，离线回退缓存
  event.respondWith(
    fetch(req)
      .then((res) => {
        if (res.ok) {
          const copy = res.clone();
          caches.open(CACHE_STATIC).then((c) => c.put(req, copy)).catch(() => {});
        }
        return res;
      })
      .catch(() => caches.match(req).then((hit) => hit || caches.match("/index.html")))
  );
});
