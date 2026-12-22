<div align="center">

<img src="docs/images/home.webp" alt="Hray connected tunnel" width="720">

# Hray

**A fast native Android VPN client built on Xray-core.**
One subscription, typed Xray controls, no extra noise.

[![Latest release](https://img.shields.io/github/v/release/hottabbe/Hray?style=flat-square&label=release)](https://github.com/hottabbe/Hray/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/hottabbe/Hray/total?style=flat-square)](https://github.com/hottabbe/Hray/releases)
[![Android](https://img.shields.io/badge/Android-8%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#compatibility)
[![Xray](https://img.shields.io/badge/core-Xray%20v1.260327.1-5c6bc0?style=flat-square)](https://github.com/XTLS/Xray-core)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)](LICENSE)

[![RU](https://img.shields.io/badge/RU-Русский-2f81f7?style=flat-square)](README.md)
[![EN](https://img.shields.io/badge/EN-English-2f81f7?style=flat-square)](README.en.md)

[**Download APK**](https://github.com/hottabbe/Hray/releases/latest/download/Hray-arm64.apk) ·
[All releases](https://github.com/hottabbe/Hray/releases) ·
[Xray compatibility](docs/XRAY_COMPATIBILITY.md) ·
[Русский](README.md)

</div>

> **Chimera** is Hray's built-in transport for TLS 1.2/HTTP/2 relays (A1 and A2): a standalone `network: "chimera"`, a compatible strict XHTTP mode and the `route12` L4 fork with SID-MAC verification before `ServerHello`. TLS versions, HTTP/2, `16KB-Breaker`, `resume-only`/bootstrap and weak-network options (`openTimeoutMs`, `reuseTimeoutMs`, `tcpNotSentLowat`, `breakerPipeline`) are driven by the subscription profile instead of global toggles; Hray still includes a **16 KB diagnostic**. The [reference setup](docs/CHIMERA_SERVER_SETUP.md#эталонная-маскировка-под-сайты-из-белого-списка-maxru-vkru-vkvideoru) reverse-proxies unauthenticated traffic to a real whitelist site (`max.ru`) and points REALITY edges at `max.ru`/`vk.ru`/`vkvideo.ru` by their IPv4. Tested locally with Nginx, on the Android emulator, and on a physical Android device during several days of daily Hray + Chimera use. [Documentation](docs/CHIMERA.md) · [Route12 and resume-only](docs/CHIMERA_ROUTE12.md) · [Server setup](docs/CHIMERA_SERVER_SETUP.md) · [Comparison with HTTPS/XHTTP/REALITY](docs/CHIMERA_HTTPS_COMPARE.md) · [Active probing](docs/CHIMERA_ACTIVE_PROBE.md) (Russian).

> [!IMPORTANT]
> Requires Android 8.0+ and ARM64. Hray uses Android's `VpnService`, so the system asks for VPN permission on the first connection. APKs from **Releases** are signed with the Hray release key; debug builds must be uninstalled before installing a release build.

Hray imports a subscription or a single node from one field: `vless://`, `https://`, Xray JSON, YAML, `happ://add/` and `v2raytun://import/`. The format is detected from the content, not the file extension. The engine is a native Xray-core build with Hray patches: warm Telegram transports, accurate flow metrics, lazy dialing and careful ICMP handling for UDP/443.

## Highlights

- **Xray without dumbing it down.** REALITY, Vision, XHTTP, gRPC, WebSocket, HTTPUpgrade, mKCP, XUDP, Mux, TLS fragmentation and DNS are exposed as typed controls — no raw JSON editor.
- **Chimera and route12.** A profile-driven TLS 1.2/HTTP/2 relay transport with `16KB-Breaker`, the SID-MAC `ServerHello` fork (`tools/route12d`), configurable hybrid fallback (`fallback_cert`), `resume-only`/bootstrap and weak-mobile-network tuning.
- **Subscriptions and nodes.** Auto-refresh, expiry and traffic usage, HWID, search, favorites, QR, latency sorting inside sections.
- **Routing rules.** IP and domains with proxy / direct / block actions, plus ready-made lists for Russian domains, ads, VK, Yandex, government services and banks.
- **Apps.** Include/exclude modes, search, a dedicated server and TCP options per application. The list can optionally include every installed package, system apps too.
- **Live status.** Ongoing notification with the current node, ping and speed; ping and subscription refresh work without dropping the tunnel.
- **Updates.** Hray checks GitHub releases every 12 hours, downloads the APK in advance and installs it only when you press “Update”. Android asks once to allow installs from Hray.
- **Privacy.** No analytics or ads. Server details are hidden for JSON subscriptions. Xray logs and diagnostic export are opt-in only.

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
5. When a new version is available, open **Settings → Updates**: the APK is already downloaded, press “Update”. Android asks once to allow installs from this source.

## Build

Requires JDK 21, Android SDK 36 and the Gradle wrapper from the repository.

```bash
# Debug (ARM64)
./gradlew :app:assembleDebug -PfieldAbi=arm64-v8a

# Unsigned release (CI signs it)
./gradlew :app:assembleRelease -PfieldAbi=arm64-v8a

# Unit tests
./gradlew :app:testDebugUnitTest --offline
```

The release build reads the signing key from `HRAY_KEYSTORE`,
`HRAY_KEYSTORE_PASSWORD`, `HRAY_KEY_ALIAS` and `HRAY_KEY_PASSWORD`. Without
them the APK is left unsigned.

## Core and provenance

Hray is a standalone application. The engine is built from [XTLS/libXray v26.11.9](https://github.com/XTLS/libXray/releases/tag/v26.11.9)
(commit `5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3`) with embedded
[XTLS/Xray-core](https://github.com/XTLS/Xray-core/tree/676eaf66f8f0)
`v1.260327.1-0.20261109052709-676eaf66f8f0` and the Hray patches
([`native/`](native/README.md), including [`hray-core.patch`](native/hray-core.patch),
strict TLS 1.2, Chimera/HTTP/2 and `route12`).

The core patch adds a warm transport pool for Telegram, aggregated per-flow metrics,
lazy TCP dialing, early rejection of Vision UDP/443, optional ICMP
port-unreachable and a configurable dial budget. Build details and AAR
checksums are in [`native/README.md`](native/README.md).

Third-party components and licenses are listed in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Compatibility

- Android 8.0 (API 26) or newer, `arm64-v8a` only.
- Every Xray option applicable to an Android client is available in the UI;
  the full coverage matrix is in [`docs/XRAY_COMPATIBILITY.md`](docs/XRAY_COMPATIBILITY.md).
- Hray does not replace the system VPN and cannot run without `VpnService` permission.
- Battery usage depends on the core, transport and enabled ping checks.

## License

Hray is distributed under the [GNU GPL v3](LICENSE). Xray-core is licensed under
MPL-2.0 and libXray under MIT; the license texts live in [`native/`](native/).
