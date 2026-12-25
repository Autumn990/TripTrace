/* 游迹（TripTrace）轻量 PWA Service Worker：仅缓存静态壳与只读行程 GET（网络优先），跳过鉴权/写请求/SSE */
"use strict";

const CACHE_STATIC = "triptrace-static-v1";
const CACHE_TRIPS = "triptrace-trips-v1";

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

self.addEventListener("fetch", (event) => {
  const req = event.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  const accept = req.headers.get("accept") || "";
  if (accept.includes("text/event-stream")) return;
  if (url.pathname.startsWith("/api/auth/") || url.pathname.startsWith("/api/admin/")) return;

  // 只读行程接口：网络优先，离线回退缓存
  if (url.pathname.startsWith("/api/trips")) {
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
