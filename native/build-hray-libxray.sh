#!/usr/bin/env bash
set -euo pipefail

# Usage: bash native/build-hray-libxray.sh /absolute/path/to/output.aar
# Requires Go 1.27.3, JDK 21, Android SDK and ANDROID_NDK_HOME.
out="${1:?Provide the absolute output AAR path}"
[[ "$out" = /* ]]
[[ "$(go version)" = "go version go1.27.3 "* ]]
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/hray-libxray.XXXXXXXX")"
export GOTMPDIR="$work/go-tmp"
export TMPDIR="$GOTMPDIR"
export GOBIN="$work/bin"
export PATH="$GOBIN:$PATH"
mkdir -p "$work/lib" "$work/core" "$GOTMPDIR" "$GOBIN"
curl -fsSL --retry 2 \
  https://codeload.github.com/XTLS/libXray/tar.gz/5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3 |
  tar -xz --strip-components=1 -C "$work/lib"
cd "$work/lib"
go mod download
core_version=v1.260327.1-0.20261109052709-676eaf66f8f0
core_dir="$(go env GOMODCACHE)/github.com/xtls/xray-core@$core_version"
cp -a "$core_dir/." "$work/core/"
chmod -R u+w "$work/core"
patch --batch -d "$work/core" -p1 < "$root/hray-core.patch"
patch --batch -d "$work/core" -p1 < "$root/hray-tls12.patch"
patch --batch -d "$work/core" -p1 < "$root/hray-yandex-fingerprint.patch"
patch --batch -d "$work/core" -p1 < "$root/hray-tls12-http2.patch"
go mod edit -replace="github.com/xtls/xray-core=$work/core"
go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
gomobile bind -target android/arm64,android/amd64,android/arm,android/386 -androidapi 21 -trimpath \
  '-ldflags=-checklinkname=0 -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384' -o "$out" .
sha256sum "$out"
