#!/usr/bin/env bash
set -euo pipefail

# Usage: bash native/build-hray-libxray.sh /absolute/path/to/output
# Requires Go 1.27.3. Android also requires JDK 21, Android SDK and ANDROID_NDK_HOME.
# For a Linux relay, set HRAY_BUILD_TARGET=linux-amd64 or linux-arm64.
# For patched sources only, set HRAY_BUILD_TARGET=sources and pass a new directory.
out="${1:?Provide the absolute output path}"
if [[ "$out" != /* ]]; then
  printf 'Output path must be absolute: %s\n' "$out" >&2
  exit 1
fi
for command in go curl tar patch; do
  if ! command -v "$command" >/dev/null; then
    printf 'Missing required command: %s\n' "$command" >&2
    exit 1
  fi
done
if [[ "$(go version)" != "go version go1.27.3 "* ]]; then
  printf 'Go 1.27.3 is required. Found: %s\n' "$(go version)" >&2
  exit 1
fi
target="${HRAY_BUILD_TARGET:-android}"
case "$target" in
  sources|android|linux-amd64|linux-arm64) ;;
  *) printf 'Unsupported HRAY_BUILD_TARGET: %s\n' "$target" >&2; exit 1 ;;
esac
if [[ "$target" != sources ]] && ! command -v sha256sum >/dev/null; then
  printf 'Missing required command: sha256sum\n' >&2
  exit 1
fi
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "$target" = sources ]]; then
  mkdir -- "$out"
  work="$(cd "$out" && pwd -P)"
else
  work="$(mktemp -d "${TMPDIR:-/tmp}/hray-libxray.XXXXXXXX")"
fi
export GOTMPDIR="$work/go-tmp"
export TMPDIR="$GOTMPDIR"
export GOBIN="$work/bin"
export PATH="$GOBIN:$PATH"
mkdir -p "$work/lib" "$work/core" "$GOTMPDIR" "$GOBIN"
curl -fsSL --retry 2 \
  https://codeload.github.com/XTLS/libXray/tar.gz/5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3 |
  tar -xz --strip-components=1 -C "$work/lib"
core_revision=cb0b20ee851d7fd68a903756b0c6ae3cd6486349
curl -fsSL --retry 2 "https://codeload.github.com/XTLS/Xray-core/tar.gz/$core_revision" |
  tar -xz --strip-components=1 -C "$work/core"
for name in core tls12 yandex-fingerprint chimera-transport multiplex; do
  patch --batch --fuzz=0 -d "$work/core" -p1 < "$root/hray-$name.patch"
done
cp "$root/hray-chimera-probe.go" "$work/core/transport/internet/chimera/hray_probe.go"
cp "$root/hray-chimera-probe_test.go" "$work/core/transport/internet/chimera/hray_probe_test.go"
xnet_version=v0.65.0
cd "$work/core"
[[ "$(go list -m -f '{{.Version}}' golang.org/x/net)" = "$xnet_version" ]]
go mod download "golang.org/x/net@$xnet_version"
cp -a "$(go env GOMODCACHE)/golang.org/x/net@$xnet_version/." "$work/xnet/"
chmod -R u+w "$work/xnet"
# Leave Go 1.27's HTTP/2 wrappers intact. Only Chimera imports this private copy.
mkdir "$work/xnet/http2/chimera"
for file in "$work/xnet/http2/"*.go; do
  case "${file##*/}" in
    *_test.go|transport_wrap.go|server_wrap.go) continue ;;
  esac
  sed '/^\/\/go:build !(go1.27 && !http2legacy)$/d' "$file" > "$work/xnet/http2/chimera/${file##*/}"
done
patch --batch --fuzz=0 -d "$work/xnet" -p1 < "$root/hray-chimera-h2.patch"
core_path="$work/core"
xnet_path="$work/xnet"
if [[ "$target" = sources ]]; then
  core_path=../core
  xnet_path=../xnet
fi
if [[ "$target" = sources || "$target" = linux-* ]]; then
  cd "$work/core"
  go mod edit -replace="golang.org/x/net=$xnet_path"
fi
if [[ "$target" = linux-* ]]; then
  source=./main
  if [[ "${HRAY_BUILD_SAME_STACK:-0}" == 1 ]]; then
    source="$root/../tools/tspu-bench/same-stack.go"
  fi
  CGO_ENABLED=0 GOOS=linux GOARCH="${target#linux-}" go build -trimpath -o "$out" "$source"
  sha256sum "$out"
  exit
fi
cd "$work/lib"
patch --batch --fuzz=0 -p1 < "$root/hray-libxray-26.12.22.patch"
cp "$root/hray-route12-probe.go" "$work/lib/hray_route12_probe_android.go"
go mod edit -replace="golang.org/x/net=$xnet_path"
go mod edit -replace="github.com/xtls/xray-core=$core_path"
go mod tidy
if [[ "$target" = sources ]]; then
  printf 'Patched sources: %s/{core,lib,xnet}\n' "$work"
  exit
fi
go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
gomobile bind -target android/arm64,android/amd64,android/arm,android/386 -androidapi 21 -trimpath \
  '-ldflags=-checklinkname=0 -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384' -o "$out" .
sha256sum "$out"
