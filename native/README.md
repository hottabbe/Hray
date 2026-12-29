# Hray native engine

Gradle packages **[`app/libs/libXray.aar`](../app/libs/libXray.aar)** directly.
After a native change, rebuild the AAR and update its checksum here. Android
and Linux use the same engine patches. The Linux binary includes both the
client and the server for `network: "chimera"`.

The code on `main` adds `trafficProfile`, `tls13-full` and an independent
control connection after `v1.2.4`. Both revisions use Xray-core 26.12.22.
Check the Hray revision or the AAR digest below when matching a client and
relay. [Compatibility matrix](../docs/XRAY_COMPATIBILITY.md#chimera-traffic-presets) ·
[TLS 1.3 deployment](../docs/CHIMERA_TLS13_SETUP.md).

## Interactive patch installer

Clone Hray or download **Code → Download ZIP** from GitHub and extract it.
Run from the repository root:

```sh
bash native/install-hray-patches.sh
```

In the menu, select **1** to prepare patched sources (the default), **2** or
**3** to build `xray-chimera` for Linux amd64 or arm64, or **4** to build
`libXray.aar` for Android. Enter a new output directory, or accept
`hray-patched` in the current directory, then confirm with `y` or `д`.

The installer downloads the [pinned sources](#pinned-sources-and-patches)
and applies the same patch set as the regular build. Source-only mode leaves
`core/`, `lib/` and `xnet/` in the selected directory; their Go modules use
relative paths to one another. Build modes put the artifact at the top
level and keep the build tree in a `hray-libxray.*` subdirectory.
Run as a regular user: the installer does not install a system binary or
restart any service. For a live relay, follow the
[A1/A2 setup guide](../docs/CHIMERA_SERVER_SETUP.md).

Requirements are Bash, Go **1.27.3**, `curl`, `tar`, `patch`, an internet
connection and several GiB of free space. Binary and AAR builds also use
`sha256sum`. Android needs JDK 21, the Android SDK and NDK 29.0.14206865,
with `JAVA_HOME`, `ANDROID_HOME` and
`ANDROID_NDK_HOME` set. Sources and Linux builds do not need the Android SDK.

## Builds

From the repository root, use Bash, Go **1.27.3**, `curl`, `tar`, `patch`
and a `TMPDIR` with several GiB free. For Android, set `JAVA_HOME` (JDK 21),
`ANDROID_HOME` and `ANDROID_NDK_HOME` (NDK 29.0.14206865).

```sh
# Android: rebuild the checked-in library and package the ARM64 debug APK.
bash native/build-hray-libxray.sh "$PWD/app/libs/libXray.aar"
./gradlew :app:testDebugUnitTest :app:assembleDebug

# Linux: use linux-arm64 instead on ARM64.
HRAY_BUILD_TARGET=linux-amd64 bash native/build-hray-libxray.sh "$PWD/xray"

# Patched sources only: the destination must not exist.
HRAY_BUILD_TARGET=sources bash native/build-hray-libxray.sh "$PWD/hray-patched"

# Optional Route12 dispatcher, built separately for the host.
GO111MODULE=off CGO_ENABLED=0 go build -trimpath -o "$PWD/route12d" ./tools/route12d
```

The Linux-only `HRAY_BUILD_SAME_STACK=1` option builds the loopback
[HTTPS benchmark control](../tools/tspu-bench/same-stack.go) **instead of Xray**.
For a relay, use the normal Linux build and the
[A1/A2 setup guide](../docs/CHIMERA_SERVER_SETUP.md).

The AAR targets Android API 21. It contains `libgojni.so` for `arm64-v8a`,
`x86_64`, `armeabi-v7a` and `x86`, with 16 KiB ELF `LOAD` alignment.
The app's minimum API and packaged ABI are set in [Gradle](../app/build.gradle.kts).

| Artifact | SHA-256 |
| --- | --- |
| **Hray `app/libs/libXray.aar`** | `2fcdcf7ed45486fed05c8cd68cbcaa3d94c99578f14d8f6937f5eb74c2408d05` |
| Upstream `libxray-android.zip` | `1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48` |
| Upstream `libXray.aar` | `4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a` |

These are artifact digests, not a byte-for-byte reproducibility guarantee.
[`fetch-libxray.sh`](fetch-libxray.sh) overwrites the local AAR with the
**unmodified upstream** library for comparison; that build lacks Chimera.

## Pinned sources and patches

- [libXray v26.11.9](https://github.com/XTLS/libXray/tree/5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3)
  (`5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3`, [MIT](LICENSE-libXray)).
- [Xray-core v26.12.22](https://github.com/XTLS/Xray-core/tree/cb0b20ee851d7fd68a903756b0c6ae3cd6486349)
  ([MPL-2.0](LICENSE-Xray-core)).
- `golang.org/x/net v0.65.0` ([BSD-3-Clause](LICENSE-x-net)),
  `h1:NiZK95UyWpPSIeZVsl5H2z+a8qIkbdgqW0FklA2Bpmw=`.

[`build-hray-libxray.sh`](build-hray-libxray.sh) patches local copies of the
pinned sources, leaving the Go module cache untouched.

| Patch | Scope |
| --- | --- |
| [hray-core](hray-core.patch) | TUN and VLESS: lazy dialing, optional warm sockets, flow metrics, UDP/443 handling, fast dial budget and aggregate TCP uplink pacing. |
| [hray-tls12](hray-tls12.patch) | Explicit TLS 1.2-only bounds use Go TLS by default and reject ECH and XHTTP/3. Normal version negotiation is unchanged. |
| [hray-yandex-fingerprint](hray-yandex-fingerprint.patch) | Maps `yandex` to the measured uTLS `HelloChrome_155` preset. |
| [hray-chimera-transport](hray-chimera-transport.patch) | Registers `chimera` and `chimeraSettings`. Includes traffic presets, breaker, session handling and Route12. The default uses `yandex`/`h2`. An explicit `tls13-full` route uses a dedicated TLS 1.3 `tls13Tunnel` listener without ALPN. Preset checks run on an independent TLS socket using a negotiated exporter-bound exchange or standard HTTP/2 PING for older relays. |
| [hray-chimera-h2](hray-chimera-h2.patch) | Patches a private copy under `golang.org/x/net/http2/chimera`. Go 1.27's normal HTTP/2 wrappers remain in place. |
| [hray-multiplex](hray-multiplex.patch) | Preserves explicit UDP mux opt-out and UDP/443 policy when per-protocol pools are disabled. |
| [hray-libxray-26.12.22](hray-libxray-26.12.22.patch) | Adapts the pinned Android wrapper's share conversion and validation to the new core. |

`transport/internet/splithttp` and `infra/conf/transport_method.go` come
directly from upstream. Ordinary XHTTP uses its own modes and XMUX. For
Chimera, see the [profile reference](../docs/CHIMERA.md),
[16 KiB mode](../docs/CHIMERA_16KB.md) and [Route12](../docs/CHIMERA_ROUTE12.md).
The Android binding also exposes `probeHrayRoute12`, which checks the relay
over authenticated, protected Route12 sockets using the existing probe paths.
Each probe opens a fresh socket. Neither probes nor `chimera-16kb` start the
periodic exchange.

### Connection lifetime

In `stream-one`, `max-chat` and `max-feed` start one control connection
per profile and destination after the first successful stream. The control
socket is independent of the HTTP/2 data pools. On `tls13-full` the client
and listener negotiate support in the authenticated POST response. The
separate socket then carries an application challenge and receipt inside
verified TLS 1.3. Other HTTP/2 relays use a separate PING connection.
Only application streams refresh the five-minute idle budget. Cancelling
the outbound owner stops background dials even if the profile is still
reachable. [Protocol and record sizes](../docs/CHIMERA_ROUTE12.md#служебное-соединение).

The dedicated Telegram pool holds up to three single-use sockets for 20 s.
Optional refill runs for 60 s. With debug logging armed, `hray.flow` reports
per-flow byte counters, duration and Linux `TCP_INFO` at close. The fast
dial option reduces five VLESS attempts to three and the TCP budget from
16 s to 6 s, including the RAW TLS/REALITY handshake. `hray.uplink.kibps`
paces TUN TCP payload across routes in chunks up to 8 KiB; `0` disables it.
See the [traffic settings](../docs/TRAFFIC_SETTINGS.md) and the
[historical field results](../docs/PERF_FIELD_2026-12-08.md).

## Native checks

Use an empty temporary directory for a Linux build so the patched core
and its local `x/net` replacement can be tested together:

```sh
work=$(mktemp -d)
TMPDIR="$work" HRAY_BUILD_TARGET=linux-amd64 bash native/build-hray-libxray.sh "$work/xray"
(
  cd "$work"/hray-libxray.*/core
  go test -race -count=1 -run '^TestHray' ./infra/conf
  go test -race -count=1 ./transport/internet/chimera golang.org/x/net/http2/chimera
  go test ./transport/internet/splithttp
  go vet ./transport/internet/chimera
)
(cd tools/route12d && GO111MODULE=off go test -race .)
```

`TestHrayCompanionLifetimeAndRecords` observes encrypted writes below TLS
and advances a test clock through multiple exchanges. The companion,
traffic and lifecycle tests also cover invalid credentials, stale exchanges,
concurrent opens, retirement and active data streams. The dispatcher has
separate [TLS 1.3 routing tests](../tools/route12d/tls13_test.go).
For Android import and config generation, run
`./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`.
The second task compiles device tests; use `:app:connectedDebugAndroidTest`
with a compatible device to run them.

## Android binding

The API in `classes.jar` is case-sensitive:

```text
libXray.DialerController.protectFd(long): boolean
libXray.LibXray.registerDialerController(DialerController): void
libXray.LibXray.setDNS(DialerController, String): void throws Exception
libXray.LibXray.invoke(String): String
libXray.LibXray.resetDNS(): void
```

1. Serialize lifecycle operations. Register one process-lifetime dialer callback;
   registration appends. Consult the current `VpnService` and return
   `service.protect(fd.toInt())`. Return `false` if protection fails, the
   service is absent or the descriptor does not fit an `Int`.
2. Keep Android's original `ParcelFileDescriptor` open. Set the bootstrap
   resolver with `setDNS` and an explicit `IP:53` or `[IPv6]:53` endpoint
   before starting Xray. App DNS is configured separately via `VpnService`.
3. Pass the current descriptor as a decimal string in the **inner** config,
   e.g. `"env":{"xray.tun.fd":"42"}` alongside the TUN inbound. Xray
   duplicates the fd. Do not detach it or reuse the value on the next start.
4. Call `invoke` with `{"apiVersion":3,"method":"runXray","payload":{"xrayJson":"<serialized Xray config>"}}`.
   Check `success`; a malformed or unsuccessful reply fails startup.
   `getXrayState` reports `data.running`, not connectivity. Requests and raw
   errors can contain credentials.
5. Invoke `{"apiVersion":3,"method":"stopXray"}` before closing the original
   descriptor and calling `resetDNS()`. Keep the service usable until the
   core stops. Restore DNS and close the descriptor on startup failure too.
