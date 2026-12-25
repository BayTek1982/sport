// Bayazit Sport – Hintergrund-Helfer: macht die App installierbar und offline nutzbar
const C='bayazit-sport-v23';
const FILES=['/','/index.html','/manifest.json','/icon-192.png','/icon-512.png','/icon-192-maskable.png','/icon-512-maskable.png','/badge-96.png','/leaflet/leaflet.css','/leaflet/leaflet.js','/fonts/inter.woff2','/fonts/mono.woff2','/foto/lauf.webp','/foto/geh.webp','/foto/rad.webp','/foto/wand.webp','/foto/ebike.webp','/foto/inline.webp','/foto/schwimm.webp','/foto/kraft.webp'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(C).then(c=>c.addAll(FILES)));self.skipWaiting()});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==C).map(x=>caches.delete(x)))));self.clients.claim()});
self.addEventListener('fetch',e=>{
  if(e.request.method!=='GET'||new URL(e.request.url).origin!==location.origin)return;
  // Erst aus dem Netz (immer neueste Version), ohne Netz aus dem Speicher
  const pf=new URL(e.request.url).pathname,seite=e.request.mode==='navigate'&&(pf==='/'||pf==='/index.html');
  // Seite immer unter „/“ merken, damit sie auch mit ?from=start ohne Netz aufgeht
  e.respondWith(fetch(e.request).then(r=>{if(r.ok){const k=r.clone();caches.open(C).then(c=>c.put(seite?'/':e.request,k))}return r})
    .catch(()=>caches.match(seite?'/':e.request,{ignoreSearch:true}).then(r=>r||Response.error())));
});

// Live-Anzeige: Tasten in der Benachrichtigung
self.addEventListener('notificationclick',e=>{
  e.notification.close();
  e.waitUntil(self.clients.matchAll({type:'window',includeUncontrolled:true}).then(cs=>{
    const c=cs[0];
    if(e.action==='pause'&&c){c.postMessage({cmd:'pause'});return}
    if(c&&'focus' in c)return c.focus();
    return self.clients.openWindow('/');
  }));
});
