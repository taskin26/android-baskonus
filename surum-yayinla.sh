#!/bin/bash
# İmzalı APK'yı davet sayfasına koyar: ./surum-yayinla.sh imzali.apk versionCode versionName
set -euo pipefail
cd "$(dirname "$0")/server/public"
install -m 644 "$1" bas-konus.apk
printf '{"versionCode":%d,"versionName":"%s","sha256":"%s"}\n' "$2" "$3" "$(sha256sum bas-konus.apk | cut -d' ' -f1)" > version.json
cat version.json
