<div align="center">

<img src="docs/images/home.webp" alt="Hray connected tunnel" width="720">

# Hray

**A fast native Android VPN client powered by XRustCore, compatible with Xray-core.**
One subscription, typed Xray controls, no extra noise.

[![Latest release](https://img.shields.io/github/v/release/hottabbe/Hray?style=flat-square&label=release)](https://github.com/hottabbe/Hray/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/hottabbe/Hray/total?style=flat-square)](https://github.com/hottabbe/Hray/releases)
[![Android](https://img.shields.io/badge/Android-8%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#compatibility)
[![XRustCore](https://img.shields.io/badge/core-XRustCore%20v0.2.0-5c6bc0?style=flat-square)](https://github.com/hottabbe/Xray-core)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)](LICENSE)

[![RU](https://img.shields.io/badge/RU-Русский-2f81f7?style=flat-square)](README.md)
[![EN](https://img.shields.io/badge/EN-English-2f81f7?style=flat-square)](README.en.md)

[**Download APK**](https://github.com/hottabbe/Hray/releases/latest/download/Hray-arm64.apk) ·
[All releases](https://github.com/hottabbe/Hray/releases) ·
[Documentation](docs/README.md) ·
[Xray compatibility](docs/XRAY_COMPATIBILITY.md) ·
[Русский](README.md)

</div>

> **Chimera** is Hray's standalone VLESS transport over HTTP/2 and TLS. Set `network: "chimera"` and `chimeraSettings` on the outer relay. TLS 1.2 is the default. Ordinary XHTTP is configured separately.
>
> [A1 and A2 profiles](docs/CHIMERA.md) · [Server setup](docs/CHIMERA_SERVER_SETUP.md) · [Route12](docs/CHIMERA_ROUTE12.md) · [16 KB diagnostics](docs/CHIMERA_16KB.md) (Russian)

> [!IMPORTANT]
> Requires Android 8.0+ and ARM64. Android asks for VPN permission on the first connection. APKs from **Releases** update Hray installations with the same signing key. **Hray Preview** uses a separate package so it can be installed alongside Hray.
>
> **Hray 1.3.1** updates the engine to **XRustCore 0.2.0**, adding XRustCore v1 capability negotiation (`MUX_LIMIT` on eligible protected Mux carriers with safe fallback for Go/Hray) and Chimera zero-copy optimizations with no wire-format change. Hray 1.3.0 moved to XRustCore, ships for ARM64 only and includes [Chimera traffic presets](docs/XRAY_COMPATIBILITY.md#chimera-traffic-presets) and [Route12 over TLS 1.3 without ALPN](docs/CHIMERA_TLS13_SETUP.md). The `v1.2.4` APK and older releases do not include them.

Hray imports a subscription or a single node from one field: `vless://`, `https://`, Xray JSON, YAML using the Xray schema, and [link wrappers](docs/SUBSCRIPTION_REFRESH.md#importing-links). The response format is detected from the content, not the file extension.

## Highlights

- **Xray options.** REALITY, Vision, XHTTP, gRPC, WebSocket, HTTPUpgrade, mKCP, XUDP, Mux, TLS fragmentation and DNS. The [compatibility guide](docs/XRAY_COMPATIBILITY.md) lists what profiles and imports support.
- **Chimera and Route12.** Direct egress (A1) or a two-hop chain (A2), automatic `16KB-Breaker` and routing before `ServerHello` via `route12d`. Route policies include `full-or-resume`, `resume-only` with ticket bootstrap and a dedicated `tls13-full` listener.
- **Subscriptions and nodes.** Auto-refresh, expiry and traffic usage, HWID, search, favorites, QR, latency sorting inside sections.
- **Routing rules.** IP and domains with proxy / direct / block actions, plus ready-made lists for Russian domains, ads, VK, Yandex, government services and banks.
- **Apps.** Include/exclude modes, search, a dedicated server and TCP options per application. An auto-select button marks Russian apps from the mobile whitelists: government services, banks, marketplaces, grocery stores, delivery and other services ([package list](docs/WHITELIST_APPS.md), Russian). The list can optionally include every installed package, system apps too.
- **Live status.** Ongoing notification with the current node, ping and speed; ping and subscription refresh work without dropping the tunnel.
- **Updates.** Background GitHub checks are scheduled every 12 hours. Hray prefetches the APK only while charging on an unmetered network; you confirm installation.
- **Privacy and battery.** No analytics or ads. Server details are hidden for JSON subscriptions. Xray logs and diagnostic export are opt-in only. Background speed sampling stops while the screen is off; [other periodic checks and how to measure them](docs/BATTERY.md) (Russian).

<table>
<tr>
<td width="33%" valign="top"><img src="docs/images/settings.webp" alt="Hray settings"></td>
<td width="33%" valign="top"><img src="docs/images/traffic.webp" alt="Traffic settings"></td>
<td width="33%" valign="top"><img src="docs/images/rules.webp" alt="IP and domain rules"></td>
</tr>
<tr>
<td align="center"><sub>Settings and ping</sub></td>
<td align="center"><sub>Network profiles and Xray</sub></td>
<td align="center"><sub>Rules and allowlists</sub></td>
</tr>
</table>

## Quick start

1. Download the [latest APK](https://github.com/hottabbe/Hray/releases/latest/download/Hray-arm64.apk) and install it.
2. Tap **+** and paste a subscription URL, a `vless://` link, JSON or YAML — or scan a QR code.
3. Pick a server and tap the power button. Allow Android to create the VPN connection.
4. Use **Settings → Traffic settings** when needed: the Balanced, Anti-TSPU and Speed presets only change acceleration fields.
5. When a new version is available, open **Settings → Updates**. Download the APK there if it is not already cached. Android may ask you to allow installs from Hray.

### Chimera traffic presets

Open the server menu → **Настройки → Chimera A1/A2 → Профиль трафика**.
Choose **MAX · Чат** for one data connection or **MAX · Лента** for up to
four under concurrent load. Reconnect to apply. Both presets use a separate
TLS connection for periodic checks. **Стандартный** disables those checks.

Existing HTTP/2 relays need only a client update for separate PING checks.
The [encrypted 46/32-byte exchange every 29 seconds](docs/CHIMERA_ROUTE12.md#служебное-соединение)
requires a compatible client and Xray `tls13-full` listener. Those sizes
describe control records, not application requests or responses.

## Build

Requires JDK 21, Android SDK 36 and the Gradle wrapper from the repository.

```bash
# Debug (ARM64)
./gradlew :app:assembleDebug -PfieldAbi=arm64-v8a

# Optimized Hray Preview, installed alongside Hray
./gradlew :app:assembleDebug -PfieldAbi=arm64-v8a -PhraySideBySide=true -PhrayMinify=true

# Unsigned release (CI signs it)
./gradlew :app:assembleRelease -PfieldAbi=arm64-v8a

# Unit tests
./gradlew :app:testDebugUnitTest --offline
```

Preview output: `app/build/field-arm64-v8a/outputs/apk/debug/app-debug.apk`.
The `dev.xrayvpn.preview` package stores settings separately. Updates to an
existing Preview installation require the same signing key.
The checked-in `app/libs/libXray.aar` is built from XRustCore for `arm64-v8a`
only; other `fieldAbi` values are rejected. See
[`native/README.md`](native/README.md#build-the-arm64-aar) to rebuild the library.

The release build reads the signing key from `HRAY_KEYSTORE`,
`HRAY_KEYSTORE_PASSWORD`, `HRAY_KEY_ALIAS` and `HRAY_KEY_PASSWORD`. Without
them the APK is left unsigned.

## Core and provenance

Hray uses [XRustCore](https://github.com/hottabbe/Xray-core/tree/rust), a Rust
implementation of the Xray core with Hray extensions. The pinned core revision,
AAR checksum and build commands are in [`native/README.md`](native/README.md).
XRustCore stays compatible with Xray-core 26.12.22 configs, CLI, API and
protocols.

Hray extensions are built into XRustCore; no separate patches are required:
Chimera and Route12 with traffic presets and `tls13-full`, strict TLS 1.2 and
the `yandex` fingerprint, TLS resumption, `hrayNoUdpMux`, lazy and warm TCP
dialing, per-flow metrics, ICMP for rejected UDP/443, a configurable dial
budget, aggregate uplink pacing, TUN and the libXray v3 API with
`probeHrayRoute12`.

XRustCore 0.2.0 adds the versioned
[XRustCore v1](https://github.com/hottabbe/Xray-core/blob/rust/rust/XRUSTCORE_V1.md)
extensions: a capability marker in VLESS `Addons` is negotiated per protected
Mux carrier (raw TCP with TLS/REALITY/VLESS Encryption or outer-TLS Chimera).
The current capability is `MUX_LIMIT`, which lets the server lower the Mux
carrier's stream limit; Go Xray/Hray ignores the marker and stays on the
legacy wire. Chimera also gained local zero-copy optimizations without a
protocol change: in the paired local bulk benchmark median throughput rose
6.1% and CPU fell 7.0%, while TTFB improvement was not confirmed.

`app/libs/libXray.aar` is built from XRustCore for `arm64-v8a` only and contains
the `libXray.*` Java classes and `jni/arm64-v8a/libxrustcore_libxray.so`.
[Requirements, build and checks](native/README.md#build-the-arm64-aar).

Third-party components and licenses are listed in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Compatibility

- Android 8.0 (API 26) or newer, `arm64-v8a` only.
- Supported legacy VLESS subscriptions are still imported; XRustCore is
  compatible with Xray-core 26.12.22. Hray does not run arbitrary provider
  configs. See the [compatibility guide](docs/XRAY_COMPATIBILITY.md).
- Hray does not replace the system VPN and cannot run without `VpnService` permission.
- Battery usage depends on the core, transport and enabled ping checks.

## License

Hray is distributed under the [GNU GPL v3](LICENSE). XRustCore is licensed
under MPL-2.0 and the compatible libXray API under MIT; core, Rust dependency
and third-party license texts live in [`native/`](native/).
