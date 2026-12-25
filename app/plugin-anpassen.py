#!/usr/bin/env python3
"""Ersetzt die Java-Dateien des GPS-Plugins durch unsere erweiterte Fassung (app/gps)
und ergänzt die nötigen Rechte. Läuft im GitHub-Bau nach 'npm install'."""
import json, shutil, sys
P='node_modules/@capacitor-community/background-geolocation/'
if json.load(open(P+'package.json'))['version']!='2.0.1': sys.exit('GPS-Plugin hat eine andere Version – app/gps prüfen')
D=P+'android/src/main/'
J=D+'java/com/equimaps/capacitor_background_geolocation/'
for f in ('BackgroundGeolocation','BackgroundGeolocationService','TrainingsKern','PulsMesser'):
    shutil.copy('gps/'+f+'.java',J+f+'.java')
m=D+'AndroidManifest.xml'
s=open(m,encoding='utf-8').read()
def ers(a,b):
    global s
    if s.count(a)!=1: sys.exit('Manifest passt nicht: '+a)
    s=s.replace(a,b)
ers('</manifest>','''    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
    <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
    <queries>
        <intent><action android:name="android.intent.action.TTS_SERVICE" /></intent>
    </queries>
</manifest>''')
ers('android:exported="true"','android:exported="false"')
open(m,'w',encoding='utf-8').write(s)
print('GPS-Plugin angepasst')
