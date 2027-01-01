# Hray native engine

Gradle packages **[`app/libs/libXray.aar`](../app/libs/libXray.aar)** directly.
Starting with Hray 1.3.0 the engine is **XRustCore**, a Rust implementation of
the Xray core with Hray extensions built in. Android and Linux use the same
engine, and the Linux binary serves both client and server roles for
`network: "chimera"`. Separate Hray patches are no longer needed.

The checked-in AAR contains only the `arm64-v8a` native library. The app's
minimum API and packaged ABI are set in [Gradle](../app/build.gradle.kts).

## XRustCore

- Source: [hottabbe/Xray-core](https://github.com/hottabbe/Xray-core/tree/rust),
  branch `rust`, pinned revision
  `aaea6f26b544dfd565297df45ad4db09eb2f85d2`.
- Compatibility target: Xray-core 26.12.22, including its configs, CLI, gRPC
  API, protocols and the Hray extensions. Compatibility boundaries and the
  verification corpus live in
  [rust/COMPATIBILITY.md](https://github.com/hottabbe/Xray-core/blob/rust/rust/COMPATIBILITY.md).
- libXray: the Rust `xrustcore-libxray` and `xrustcore-libxray-ffi` crates
  provide the Java API v3 surface used by Hray. Method names, parameter types
  and the structured `invoke` JSON contract match the previous Go libXray
  v26.11.9 + Hray patch build.
- Java API: `libXray.LibXray`, `libXray.DialerController`,
  `libXray.ProcessFinder`.
- Native library: `jni/arm64-v8a/libxrustcore_libxray.so`. The AAR contains no
  Go runtime, no `libgojni.so` and no other ABI directories.

## Build the arm64 AAR

Requirements: a full Xray-core checkout of the `rust` branch, Rust 1.101.0
(MSRV 1.100.0) with the `aarch64-linux-android` target, Android NDK
29.0.14206865, JDK 21 (`javac`/`jar`) and Python 3. Go, `gomobile` and
`protoc` are not required.

```sh
git clone --branch rust https://github.com/hottabbe/Xray-core.git /path/to/Xray-core
cd /path/to/Xray-core
git checkout aaea6f26b544dfd565297df45ad4db09eb2f85d2
rustup target add aarch64-linux-android

export ANDROID_NDK_HOME=/path/to/android-ndk/29.0.14206865
LIBXRAY_ABIS=arm64-v8a LIBXRAY_ANDROID_API=21 \
  scripts/build-libxray-android.sh /tmp/libXray.aar
```

The XRustCore script defaults to all four ABIs. Set `LIBXRAY_ABIS=arm64-v8a`
explicitly: Hray packs and ships only `arm64-v8a`. The script builds
`xrustcore-libxray-ffi` with the NDK linker and
`-Wl,-z,max-page-size=16384`, compiles the Java API classes, assembles the AAR
and prints its size and SHA-256. To update the checked-in library:

```sh
cp /tmp/libXray.aar /path/to/Hray/app/libs/libXray.aar
sha256sum /path/to/Hray/app/libs/libXray.aar
```

Refresh the checksum table and the pinned revision here when the AAR changes.
The release APK is built from this checked-in AAR with
`-PfieldAbi=arm64-v8a`; Gradle packages only `arm64-v8a`.

| Artifact | Value |
| --- | --- |
| XRustCore source revision | `aaea6f26b544dfd565297df45ad4db09eb2f85d2` |
| **Hray `app/libs/libXray.aar` SHA-256** | `eab34f8c1b33ac26c5c030354c2fe3db021f6c4efc1fbc8c4c88836500782f41` |
| Hray `app/libs/libXray.aar` size | `12976023` bytes |
| AAR `minSdk` | 21 |
| AAR ABIs | `arm64-v8a` only |

## Hray extensions

The following Hray extensions are implemented inside XRustCore; there is no
patch step:

| Area | What is built in |
| --- | --- |
| TUN and VLESS | Lazy dialing, optional warm sockets (Telegram and media; timed refill), per-flow metrics (`hray.flow`), early Vision UDP/443 handling with optional ICMP port-unreachable, fast dial budget and aggregate TCP uplink pacing. |
| Transport defaults | Quieter 120/60 s TCP keepalive default unless explicitly configured, reuse of up to four idle TCP DNS connections for 30 s, and no default XHTTP HTTP/2 or QUIC keepalive probes. |
| TLS | Explicit TLS 1.2-only bounds, the measured `yandex` uTLS `HelloChrome_155` preset and TLS session-ticket reuse for normal TLS resumption. |
| Chimera and Route12 | `network: "chimera"` and `chimeraSettings`: traffic presets (`standard`, `max-chat`, `max-feed`), breaker / `chimera-16kb`, session handling, Route12 (`full-or-resume`, `resume-only`, `tls13-full`) and the dedicated `tls13Tunnel` listener without ALPN. Preset checks use an independent TLS socket with a negotiated exporter-bound exchange or HTTP/2 PING. Under Route12, FinalMask `fragment` caps the ClientHello at 16 TLS records (route12d default `maxRecords`) even when `maxSplit` is larger; outside Route12 `maxSplit` is preserved. |
| Multiplex | Preserves explicit UDP mux opt-out (`hrayNoUdpMux`) and UDP/443 policy, and starts the XUDP cleanup timer only after an XUDP route is registered. |
| libXray | API v3 JSON methods, dialer/listener/process callbacks, `setDNS`/`resetDNS`, `xray.tun.fd`, `hray.*` environment flags and `probeHrayRoute12`. Bounded debug diagnostics cover resolve, protectFd, socket options, connect, TLS/REALITY, Chimera/Route12, VLESS and retry stages without credentials or headers. |
| Server | `xrustcore` serves the same Chimera and Route12 listeners; `route12d` is built from the `xrustcore-route12d` crate. |

The [Chimera profile reference](../docs/CHIMERA.md),
[16 KiB mode](../docs/CHIMERA_16KB.md) and
[Route12](../docs/CHIMERA_ROUTE12.md) describe the client and server behavior.

### Connection lifetime

In `stream-one`, `max-chat` and `max-feed` start one control connection per
profile and destination after the first successful stream. The control socket
is independent of the HTTP/2 data pools. On `tls13-full` the client and
listener negotiate support in the authenticated POST response. The separate
socket then carries an application challenge and receipt inside verified TLS
1.3. Other HTTP/2 relays use a separate PING connection. Only application
streams refresh the five-minute idle budget. Cancelling the outbound owner
stops background dials even if the profile is still reachable.
[Protocol and record sizes](../docs/CHIMERA_ROUTE12.md#служебное-соединение).

The dedicated Telegram pool holds up to three single-use sockets for 20 s.
Optional refill runs for 60 s. With debug logging armed, `hray.flow` reports
per-flow byte counters, duration and Linux `TCP_INFO` at close. The fast dial
option reduces five VLESS attempts to three and the TCP budget from 16 s to
6 s, including the RAW TLS/REALITY handshake. `hray.uplink.kibps` paces TUN
TCP payload across routes in chunks up to 8 KiB; `0` disables it.
See the [traffic settings](../docs/TRAFFIC_SETTINGS.md) and the
[historical field results](../docs/PERF_FIELD_2026-12-08.md).

## Checks

Run the host JNI/Java API smoke test and the relevant core tests from the
XRustCore checkout:

```sh
cd /path/to/Xray-core
scripts/test-libxray-jni.sh
(
  cd rust
  cargo test --locked -p xrustcore-libxray
  cargo test --locked -p xrustcore-libxray-ffi
  cargo test --locked -p xrustcore-transport chimera
  cargo test --locked -p xrustcore-route12d --all-targets
)
```

Run the Android checks from the Hray repository root:

```sh
./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin
./gradlew :app:assembleDebug -PfieldAbi=arm64-v8a
```

The second Gradle task compiles device tests; use
`:app:connectedDebugAndroidTest` with a compatible ARM64 device to run them.
`scripts/test-libxray-jni.sh` validates Java API v3, callbacks and SOCKS
against the host JNI library.

## Android binding

The API in `classes.jar` is case-sensitive:

```text
libXray.DialerController.protectFd(long): boolean
libXray.ProcessFinder.findProcessByConnection(String, String, long, String, long): long
libXray.LibXray.LibXrayAPIVersion: long (3)
libXray.LibXray.registerDialerController(DialerController): void
libXray.LibXray.registerListenerController(DialerController): void
libXray.LibXray.registerProcessFinder(ProcessFinder, long): void
libXray.LibXray.setDNS(DialerController, String): void throws Exception
libXray.LibXray.invoke(String): String
libXray.LibXray.probeHrayRoute12(String, long, String): boolean
libXray.LibXray.resetDNS(): void
```

1. Serialize lifecycle operations. Register one process-lifetime dialer callback;
   registration replaces the previous callback. Consult the current `VpnService`
   and return `service.protect(fd.toInt())`. Return `false` if protection fails,
   the service is absent or the descriptor does not fit an `Int`.
2. Keep Android's original `ParcelFileDescriptor` open. Set the bootstrap
   resolver with `setDNS` and an explicit `IP:53` or `[IPv6]:53` endpoint
   before starting Xray. App DNS is configured separately via `VpnService`.
3. Pass the current descriptor as a decimal string in the **inner** config,
   e.g. `"env":{"xray.tun.fd":"42"}` alongside the TUN inbound. XRustCore
   duplicates the fd. Do not detach it or reuse the value on the next start.
4. Call `invoke` with `{"apiVersion":3,"method":"runXray","payload":{"xrayJson":"<serialized Xray config>"}}`.
   Check `success`; a malformed or unsuccessful reply fails startup.
   `getXrayState` reports `data.running`, not connectivity. Requests and raw
   errors can contain credentials.
5. Invoke `{"apiVersion":3,"method":"stopXray"}` before closing the original
   descriptor and calling `resetDNS()`. Keep the service usable until the
   core stops. Restore DNS and close the descriptor on startup failure too.

## Licenses

- [`LICENSE-XRustCore`](LICENSE-XRustCore) — XRustCore, MPL-2.0.
- [`LICENSE-Crates`](LICENSE-Crates) — supplemental license texts for Rust
  crates used by XRustCore.
- [`LICENSE-Go`](LICENSE-Go) — BSD-3-Clause notice for Go-derived tables.
- [`LICENSE-libXray`](LICENSE-libXray) — MIT notice for libXray API
  compatibility.
- [`LICENSE-Inter`](LICENSE-Inter) — SIL Open Font License 1.1 for the
  bundled Inter font.
