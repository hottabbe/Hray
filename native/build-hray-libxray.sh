#!/usr/bin/env bash
set -euo pipefail

# Usage: bash native/build-hray-libxray.sh /absolute/path/to/output.aar
# Requires Go 1.27.3. Android also requires JDK 21, Android SDK and ANDROID_NDK_HOME.
# For a Linux relay, set HRAY_BUILD_TARGET=linux-amd64 or linux-arm64.
out="${1:?Provide the absolute output AAR path}"
[[ "$out" = /* ]]
[[ "$(go version)" = "go version go1.27.3 "* ]]
target="${HRAY_BUILD_TARGET:-android}"
case "$target" in
  android|linux-amd64|linux-arm64) ;;
  *) printf 'Unsupported HRAY_BUILD_TARGET: %s\n' "$target" >&2; exit 1 ;;
esac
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
patch --batch -d "$work/core" -p1 < "$root/hray-chimera-validation.patch"
xnet_version=v0.62.0
[[ "$(go list -m -f '{{.Version}}' golang.org/x/net)" = "$xnet_version" ]]
cp -a "$(go env GOMODCACHE)/golang.org/x/net@$xnet_version/." "$work/xnet/"
chmod -R u+w "$work/xnet"
# Keep Go 1.27's normal HTTP/2 wrappers intact. Compile the isolated legacy
# implementation under a separate import path, used only by strict Chimera.
mkdir "$work/xnet/http2/chimera"
for file in "$work/xnet/http2/"*.go; do
  case "${file##*/}" in
    *_test.go|transport_wrap.go|server_wrap.go) continue ;;
  esac
  sed '/^\/\/go:build !(go1.27 && !http2legacy)$/d' "$file" > "$work/xnet/http2/chimera/${file##*/}"
done
patch --batch -d "$work/xnet" -p1 < "$root/hray-chimera-h2.patch"
patch --batch -d "$work/core" -p1 < "$root/hray-chimera-h2-dialer.patch"
patch --batch -d "$work/core" -p1 < "$root/hray-chimera-upload.patch"
patch --batch --fuzz=0 -d "$work/core" -p1 < "$root/hray-chimera-16kb.patch"
patch --batch --fuzz=0 -d "$work/core" -p1 < "$root/hray-chimera-transport.patch"
if [[ "$target" = linux-* ]]; then
  git -C "$work/core" apply "$root/hray-chimera-server-lab.patch"
  if [[ "${HRAY_BUILD_LAB_DOWNLINK:-0}" == 1 ]]; then
    patch --batch --fuzz=0 -d "$work/core" -p1 < "$root/hray-chimera-downlink-lab.patch"
  fi
  cd "$work/core"
  go mod edit -replace="golang.org/x/net=$work/xnet"
  source=./main
  if [[ "${HRAY_BUILD_SAME_STACK:-0}" == 1 ]]; then
    source="$root/../tools/tspu-bench/same-stack.go"
  fi
  CGO_ENABLED=0 GOOS=linux GOARCH="${target#linux-}" go build -trimpath -o "$out" "$source"
  sha256sum "$out"
  exit
fi
go mod edit -replace="golang.org/x/net=$work/xnet"
go mod edit -replace="github.com/xtls/xray-core=$work/core"
go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
gomobile bind -target android/arm64,android/amd64,android/arm,android/386 -androidapi 21 -trimpath \
  '-ldflags=-checklinkname=0 -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384' -o "$out" .
sha256sum "$out"
