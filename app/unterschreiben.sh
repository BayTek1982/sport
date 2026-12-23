#!/usr/bin/env bash
# Wechsel vom alten (öffentlichen) auf den neuen, geheimen Schlüssel.
# Das GitHub-Geheimnis SPORT_SCHLUESSEL hat die Form  passwort:keystore-in-base64
# Android akzeptiert das Update ohne Neuinstallation, weil der alte Schlüssel
# den neuen in der "Lineage" bestätigt. Ohne Geheimnis bleibt der alte Schlüssel.
set -euo pipefail
APK="$1"
AS=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner
if [ -z "${SPORT_SCHLUESSEL:-}" ]; then
  echo "::warning::Geheimnis SPORT_SCHLUESSEL fehlt – noch mit dem alten Schlüssel unterschrieben"
  "$AS" verify --print-certs "$APK"
  # Probe mit einem Wegwerf-Schlüssel an einer Kopie: klappt der Wechsel?
  T=$(mktemp -d); cp "$APK" "$T/probe.apk"
  keytool -genkeypair -keystore "$T/k" -storetype PKCS12 -alias sport -storepass probe123 -keyalg RSA -keysize 3072 -validity 30 -dname "CN=Probe" >/dev/null 2>&1
  SPORT_SCHLUESSEL="probe123:$(base64 -w0 "$T/k")" bash "$0" "$T/probe.apk" && echo "PROBE OK"
  exit 0
fi
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT
SPORT_SCHLUESSEL=$(printf %s "$SPORT_SCHLUESSEL" | tr -d ' \r\n')
export NEU_PW="${SPORT_SCHLUESSEL%%:*}" ALT_PW=kompass-sport
printf %s "${SPORT_SCHLUESSEL#*:}" | base64 -d > "$D/neu.keystore"
ALT=(--ks app/bayazit-sport.keystore --ks-key-alias sport --ks-pass env:ALT_PW)
NEU=(--ks "$D/neu.keystore" --ks-key-alias sport --ks-pass env:NEU_PW)
"$AS" rotate --out "$D/lineage" --old-signer "${ALT[@]}" --set-rollback false --new-signer "${NEU[@]}"
"$AS" sign --lineage "$D/lineage" --rotation-min-sdk-version 28 "${ALT[@]}" --next-signer "${NEU[@]}" "$APK"
rm -f "$APK.idsig"
"$AS" verify --verbose --print-certs "$APK"
echo "Mit dem neuen Schlüssel unterschrieben"
