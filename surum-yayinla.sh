#!/bin/bash
# İmzalı APK'yı davet sayfasına koyar: ./surum-yayinla.sh imzali.apk
# Sürüm bilgisi APK'nın içinden okunur ki dosya ile duyurulan sürüm hiç ayrışmasın.
set -euo pipefail
info=$(aapt dump badging "$1" 2>/dev/null | grep '^package:')
code=$(sed -E "s/.*versionCode='([0-9]+)'.*/\1/" <<< "$info")
name=$(sed -E "s/.*versionName='([^']+)'.*/\1/" <<< "$info")
apk=$(realpath "$1")
cd "$(dirname "$0")/server/public"
install -m 644 "$apk" bas-konus.apk
printf '{"versionCode":%d,"versionName":"%s","sha256":"%s"}\n' "$code" "$name" "$(sha256sum bas-konus.apk | cut -d' ' -f1)" > version.json
cat version.json
