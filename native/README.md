# Android Xray engine

Since Hray 0.8.7-test, `app/libs/libXray.aar` uses the pinned libXray and Xray-core sources below with [the Hray core patch](hray-core.patch). Build with `bash native/build-hray-libxray.sh /absolute/path/to/libXray.aar`; use a `TMPDIR` with several GiB of free space. The patch adds (a) a small pool (3) of single-use warm transport sockets with a 20 s TTL for the dedicated Telegram outbound and (b) one aggregate `hray.flow` line per proxied flow at close with rx/tx bytes, duration and Linux `TCP_INFO` counters, (c) lazy TCP dialing after the first payload, (d) pre-dial rejection of Vision UDP/443, (e) an optional 60 s warm-pool refill window, including on-demand recovery of an empty pool, (f) optional IPv4 ICMP port-unreachable for UDP/443, and (g) an optional reduction from five VLESS dial attempts to three and from 16 s to 6 s for standard TCP connect. On RAW/TCP with TLS or REALITY, TCP connect and the handshake share the six-second budget. Warming is inert unless the app generates its dedicated Telegram outbound; flow lines appear only when debug logging is armed.

The upstream baseline is [XTLS/libXray v26.11.9 for Android](https://github.com/XTLS/libXray/releases/tag/v26.11.9), from commit `5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3`. The embedded Xray-core module is `v1.260327.1-0.20261109052709-676eaf66f8f0`. The AAR's minSdk is 21. It ships `libgojni.so` for `arm64-v8a`, `x86_64`, `armeabi-v7a` and `x86`; all four ELFs have 16 KiB-aligned `LOAD` segments. The app's final APK alignment must be checked separately.

The optional `hray.uplink.kibps` setting paces TCP payload read from the TUN before outbound routing. All TUN TCP flows share one budget, including direct routes, and reads wait in chunks of at most 8 KiB. UDP and transport overhead are outside this budget. The setting is off at `0`; the app supplies it on every core start. See the [field results](../docs/PERF_FIELD_2026-12-08.md).

The build also applies [the strict TLS 1.2 patch](hray-tls12.patch). When a TLS config explicitly sets both `minVersion` and `maxVersion` to `1.2`, it uses Go TLS rather than a uTLS browser preset, which would otherwise supply its own advertised versions. Certificate validation stays enabled according to the original config. The patch also rejects ECH and XHTTP with HTTP/3 in this mode. It leaves normal negotiation unchanged. To exercise the version bounds against local servers in the patched core, run `go test ./infra/conf -run '^TestHrayTLS12'`.

[The XHTTP/2 patch](hray-tls12-http2.patch) makes an exception for strict XHTTP with `yandex` and HTTP/2: it retains that uTLS ClientHello and requires the actual connection to negotiate TLS 1.2 and `h2` before sending HTTP. Certificate verification remains in place. Separate download settings and the external browser dialer are rejected for that path.

[The Yandex fingerprint patch](hray-yandex-fingerprint.patch) pins `fp=yandex` to uTLS `HelloChrome_155`. All 20 initial TCP ClientHellos from Yandex Browser Android 26.12.1.118, installed from Google Play and captured at a local endpoint, matched the normalized preset. The comparison covered ordered ciphers and signature algorithms, key-share groups and lengths, ALPN, ALPS, Trust Anchor IDs and GREASE ECH. The browser randomized extension order in every sample. The older `HelloChrome_133` preset did not match. This covers the measured initial TCP handshake; it does not describe QUIC or session resumption.

| File | SHA-256 |
| --- | --- |
| `libxray-android.zip` (matches GitHub release digest) | `1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48` |
| Extracted `libXray.aar` | `4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a` |
| Hray patched `libXray.aar` (0.8.3-test, NDK 29.0.14206865) | `c0ab27d2fd04bcc9e90c269b4cc9a3111ff62fb6e0716aabc98202853815da24` |
| Hray patched `libXray.aar` with flow metrics (0.8.4-test, NDK 29.0.14206865) | `75e13c4ac6c12e74ad0c4c70252e59d4ec64707b263ecfdcc6af311dbe9bd211` |
| Hray patched `libXray.aar` with lazy dial and pre-dial UDP/443 (0.8.5-test, NDK 29.0.14206865) | `21f7afc32020b497ba413907e61e1ede0adcc31bf0bb586c556cade3951f79e6` |
| Hray patched `libXray.aar` with warm pool, accurate flow tx (0.8.6-test, NDK 29.0.14206865) | `bb22b70a01c6bcf3a21caacebf11b401b66c8a6f32c834ad145fb71e77365c61` |
| Hray patched `libXray.aar` with warm refill, ICMP UDP/443, fast dial budget (0.8.7-test, NDK 29.0.14206865) | `ec07f377ee72aad0fefb7e930521d7f38d9bc55e14dc1cf875a9f4c7cca4d2f0` |
| Hray patched `libXray.aar` with uplink pacing, warm-pool recovery and RAW handshake deadline (NDK 29.0.14206865) | `a23c2a75213d0c700992a60fa468ef266dbca8293a4bb783af9834264e48d0b2` |
| Hray patched `libXray.aar` with strict TLS 1.2, XHTTP/2 and Yandex fingerprint (NDK 29.0.14206865) | `441d5fa4b341a46c545d86780169406666ea2df5758165501f9675acfc214608` |

Restore the **unmodified** baseline with `bash native/fetch-libxray.sh`. A byte-for-byte reproducible build is not claimed. See the [upstream recipe](https://github.com/XTLS/libXray/blob/v26.11.9/README.md#build). libXray is MIT; Xray-core is MPL-2.0. See the corresponding licenses in this directory and the [exact Xray-core source](https://github.com/XTLS/Xray-core/tree/676eaf66f8f0).

## Android binding

The API in `classes.jar` is case-sensitive:

```text
libXray.DialerController.protectFd(long): boolean
libXray.LibXray.registerDialerController(DialerController): void
libXray.LibXray.setDNS(DialerController, String): void throws Exception
libXray.LibXray.invoke(String): String
libXray.LibXray.resetDNS(): void
```

1. Serialize engine lifecycle operations. Register **one** process-lifetime dialer callback before running the core; registration appends rather than replaces. It should consult a thread-safe reference to the current `VpnService` and return `service.protect(fd.toInt())`, or `false` if the service is absent, fd does not fit an `Int`, or protection fails. Do not register `null` to unregister. Returning `false` fails the corresponding core dial; it must not be turned into `true`. No listener controller is needed for a direct TUN inbound.
2. Establish Android's TUN and keep the original `ParcelFileDescriptor` open. Before starting Xray, call `setDNS` with the same callback and an explicit IP endpoint (`IP:53` or `[IPv6]:53`). An invalid resolver or failed setup must abort startup. This is for **engine/bootstrap hostname resolution**, which uses protected sockets on the underlying network. It is not the DNS setting for Android apps. App DNS must enter the VPN through `VpnService.Builder.addDnsServer` plus the corresponding VPN routes, and be dispatched only through the chosen proxy. Configure or block IPv6 explicitly; do not enable bypass.
3. Put the current fd as a **decimal string** in the root `env` of the inner Xray config. Minimal inbound fragment, with the app's configured MTU:

   ```json
   {
     "env": { "xray.tun.fd": "42" },
     "inbounds": [
       { "tag": "tun-in", "protocol": "tun", "settings": { "name": "vpn-tun", "mtu": 1500 } }
     ]
   }
   ```

   Add the selected proxy outbound and disable native access/error logging for this prototype; do not add `autoOutboundsInterface`, `autoSystemRoutingTable`, or direct fallback. Xray uses the descriptor already established by Android, not the `name` as a device selector. There is no `setTunFd` binding, and `env` on the outer Invoke request is ignored. The core duplicates the fd when it initializes TUN and owns that duplicate; do not call `detachFd()` on the Android descriptor. Supply a new current fd on every start, since Xray applies the env entry in-process.
4. Encode an outer JSON request `{"apiVersion":3,"method":"runXray","payload":{"xrayJson":"<serialized Xray config>"}}`. Parse `success` from the returned `{"success":true,"data":{},"error":""}` envelope, treating failure or malformed responses as startup failure. `getXrayState` returns `data.running`, not proof of connectivity. Do not log requests or raw native errors, which can include configuration data.
5. Invoke `{"apiVersion":3,"method":"stopXray"}` before closing the app-owned TUN fd and calling `resetDNS()`. Keep the service reference usable for the callback until the core stops. Restore DNS and release the TUN on startup failure too. Do not validate a stale or missing TUN fd by starting the core; the pinned core reads the fd during TUN startup.

Verified without a device: AAR integrity, exported Java signatures, embedded dependency versions, all four ABIs, and ELF alignment. Actual TCP/UDP traffic, app DNS routing, IPv6 behavior, callback behavior on a live VPN, and stop/restart still need the APK tunnel test.
