#!/usr/bin/env python3
"""Erweitert das GPS-Plugin: Punkte werden nativ zwischengespeichert (auch wenn
die Oberfläche bei ausgeschaltetem Bildschirm schläft) und das Handy bleibt
während der Aufzeichnung wach. Läuft im GitHub-Bau nach 'npm install'."""
import sys
D='node_modules/@capacitor-community/background-geolocation/android/src/main/'
J=D+'java/com/equimaps/capacitor_background_geolocation/'
def patch(path,pairs):
    s=open(path,encoding='utf-8').read()
    for a,b in pairs:
        if s.count(a)!=1: sys.exit('Patch passt nicht: '+path+' :: '+a[:60])
        s=s.replace(a,b)
    open(path,'w',encoding='utf-8').write(s)

patch(J+'BackgroundGeolocationService.java',[
("    private final IBinder binder = new LocalBinder();",
"""    private final IBinder binder = new LocalBinder();

    // Zwischenspeicher fuer alle Punkte (wird von der Oberflaeche abgeholt)
    static final java.util.ArrayList<Location> BUFFER = new java.util.ArrayList<Location>();
    private android.os.PowerManager.WakeLock wakeLock;
    private void holdWake() {
        try {
            if (wakeLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "bayazitsport:gps");
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception ignore) {}
    }
    private void dropWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignore) {}
    }"""),
("        watchers = new LinkedHashSet<Watcher>();\n        stopSelf();",
 "        watchers = new LinkedHashSet<Watcher>();\n        dropWake();\n        stopSelf();"),
("            startForeground(NOTIFICATION_ID, notification);",
 "            startForeground(NOTIFICATION_ID, notification);\n            holdWake();"),
("                    Location location = locationResult.getLastLocation();",
 """                    synchronized (BUFFER) {
                        for (Location l : locationResult.getLocations()) {
                            BUFFER.add(l);
                        }
                        while (BUFFER.size() > 30000) {
                            BUFFER.remove(0);
                        }
                    }
                    Location location = locationResult.getLastLocation();"""),
("                        stopForeground(true);",
 "                        stopForeground(true);\n                        dropWake();"),
])

patch(J+'BackgroundGeolocation.java',[
("    @PluginMethod()\n    public void openSettings(PluginCall call) {",
"""    @PluginMethod()
    public void drain(PluginCall call) {
        com.getcapacitor.JSArray arr = new com.getcapacitor.JSArray();
        synchronized (BackgroundGeolocationService.BUFFER) {
            for (Location l : BackgroundGeolocationService.BUFFER) {
                arr.put(formatLocation(l));
            }
            BackgroundGeolocationService.BUFFER.clear();
        }
        JSObject ret = new JSObject();
        ret.put("locations", arr);
        call.resolve(ret);
    }

    @PluginMethod()
    public void openSettings(PluginCall call) {"""),
])

patch(D+'AndroidManifest.xml',[
('    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
 '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n    <uses-permission android:name="android.permission.WAKE_LOCK" />'),
])
print('GPS-Plugin angepasst')
