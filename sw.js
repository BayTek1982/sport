// Bayazit Sport – Hintergrund-Helfer: macht die App installierbar und offline nutzbar
const C='bayazit-sport-v14-k22';
const FILES=['/','/index.html','/manifest.json','/icon-192.png','/icon-512.png'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(C).then(c=>c.addAll(FILES)));self.skipWaiting()});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==C).map(x=>caches.delete(x)))));self.clients.claim()});
self.addEventListener('fetch',e=>{
  if(e.request.method!=='GET'||new URL(e.request.url).origin!==location.origin)return;
  // Erst aus dem Netz (immer neueste Version), ohne Netz aus dem Speicher
  e.respondWith(fetch(e.request).then(r=>{const k=r.clone();caches.open(C).then(c=>c.put(e.request,k));return r}).catch(()=>caches.match(e.request)));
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
