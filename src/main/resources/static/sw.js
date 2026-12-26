// Offline scorecard (network first, cache as fallback) and wicket push notifications.
const CACHE = 'kb-v1';
const SHELL = ['/', '/style.css', '/app.js', '/icon.svg', '/manifest.webmanifest'];
const OFFLINE_API = /^\/api\/matches(\/[\w-]+\/(scorecard|balls|summaries))?$/;

self.addEventListener('install', e => e.waitUntil(caches.open(CACHE).then(c => c.addAll(SHELL)).then(() => self.skipWaiting())));
self.addEventListener('activate', e => e.waitUntil(self.clients.claim()));

self.addEventListener('fetch', e => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  if (!SHELL.includes(url.pathname) && !OFFLINE_API.test(url.pathname)) return;
  e.respondWith(fetch(e.request).then(res => {
    if (res.ok) { const copy = res.clone(); caches.open(CACHE).then(c => c.put(url.pathname, copy)); }
    return res;
  }).catch(() => caches.match(url.pathname).then(hit => hit || Response.error())));
});

self.addEventListener('push', e => e.waitUntil(
  fetch('/api/matches/demo/last-wicket').then(r => r.json()).catch(() => ({})).then(w =>
    self.registration.showNotification('Wicket!', {
      body: w.batter ? w.batter + ' is ' + w.wicketType + ' off ' + w.bowler : 'A wicket has fallen', icon: '/icon.svg', tag: 'wicket'
    }))));
self.addEventListener('notificationclick', e => { e.notification.close(); e.waitUntil(self.clients.openWindow('/')); });
