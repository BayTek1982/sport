#!/usr/bin/env bash
# Passt das von Capacitor erzeugte Android-Projekt an (läuft im GitHub-Bau)
set -euo pipefail
cd "$(dirname "$0")/android"
RES=app/src/main/res
# Kleines weißes Symbol für die Benachrichtigungen
mkdir -p $RES/drawable
cp ../../badge-96.png $RES/drawable/ic_stat_sport.png
# Texte für die Hintergrund-Benachrichtigung
python3 - <<'PY'
import re
p='app/src/main/res/values/strings.xml'
s=open(p,encoding='utf-8').read()
add='''    <string name="capacitor_background_geolocation_notification_channel_name">Training-Aufzeichnung</string>
    <string name="capacitor_background_geolocation_notification_icon">drawable/ic_stat_sport</string>
'''
if 'capacitor_background_geolocation' not in s:
    s=s.replace('</resources>',add+'</resources>')
open(p,'w',encoding='utf-8').write(s)
# Fester Schlüssel, damit Updates sich über die alte App installieren lassen
g='app/build.gradle'
b=open(g,encoding='utf-8').read()
if 'signingConfigs' not in b:
    b=b.replace('    buildTypes {','''    signingConfigs {
        sport {
            storeFile file('../../bayazit-sport.keystore')
            storePassword 'kompass-sport'
            keyAlias 'sport'
            keyPassword 'kompass-sport'
        }
    }
    buildTypes {
        debug { signingConfig signingConfigs.sport }''',1)
    b=re.sub(r'(release \{)',r'\1\n            signingConfig signingConfigs.sport',b,1)
# Versionsnummer = Baunummer, damit Android das Update erkennt
import os
n=os.environ.get('GITHUB_RUN_NUMBER','1')
b=re.sub(r'versionCode \d+','versionCode '+n,b)
b=re.sub(r'versionName "[^"]*"','versionName "1.0.'+n+'"',b)
open(g,'w',encoding='utf-8').write(b)
PY
echo "Android-Projekt angepasst"
