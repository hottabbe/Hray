#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
version=v26.11.9
zip_hash=1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48
aar_hash=4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a

mkdir -p "$root/app/libs"
stage=$(mktemp -d "$root/app/libs/.libxray-download.XXXXXX")
trap 'rm -f "$stage/release.zip" "$stage/libXray.aar"; rmdir "$stage"' EXIT

curl -fsSL --retry 2 \
    "https://github.com/XTLS/libXray/releases/download/$version/libxray-android.zip" \
    -o "$stage/release.zip"
printf '%s  %s\n' "$zip_hash" "$stage/release.zip" | sha256sum --check
unzip -p "$stage/release.zip" libxray-android/libXray.aar > "$stage/libXray.aar"
printf '%s  %s\n' "$aar_hash" "$stage/libXray.aar" | sha256sum --check
mv -f -- "$stage/libXray.aar" "$root/app/libs/libXray.aar"
