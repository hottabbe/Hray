# Android Xray engine

Since Hray 0.8.7-test, `app/libs/libXray.aar` uses the pinned libXray and Xray-core sources below with [the Hray core patch](hray-core.patch). Build with `bash native/build-hray-libxray.sh /absolute/path/to/libXray.aar`; use a `TMPDIR` with several GiB of free space. The patch adds (a) a small pool (3) of single-use warm transport sockets with a 20 s TTL for the dedicated Telegram outbound and (b) one aggregate `hray.flow` line per proxied flow at close with rx/tx bytes, duration and Linux `TCP_INFO` counters, (c) lazy TCP dialing after the first payload, (d) pre-dial rejection of Vision UDP/443, (e) an optional 60 s warm-pool refill window, including on-demand recovery of an empty pool, (f) optional IPv4 ICMP port-unreachable for UDP/443, and (g) an optional reduction from five VLESS dial attempts to three and from 16 s to 6 s for standard TCP connect. On RAW/TCP with TLS or REALITY, TCP connect and the handshake share the six-second budget. Warming is inert unless the app generates its dedicated Telegram outbound; flow lines appear only when debug logging is armed.

The upstream baseline is [XTLS/libXray v26.11.9 for Android](https://github.com/XTLS/libXray/releases/tag/v26.11.9), from commit `5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3`. The embedded Xray-core module is `v1.260327.1-0.20261109052709-676eaf66f8f0`. The AAR's minSdk is 21. It ships `libgojni.so` for `arm64-v8a`, `x86_64`, `armeabi-v7a` and `x86`; all four ELFs have 16 KiB-aligned `LOAD` segments. The app's final APK alignment must be checked separately.

The optional `hray.uplink.kibps` setting paces TCP payload read from the TUN before outbound routing. All TUN TCP flows share one budget, including direct routes, and reads wait in chunks of at most 8 KiB. UDP and transport overhead are outside this budget. The setting is off at `0`; the app supplies it on every core start. See the [field results](../docs/PERF_FIELD_2026-12-08.md).

The build also applies [the strict TLS 1.2 patch](hray-tls12.patch). When a TLS config explicitly sets both `minVersion` and `maxVersion` to `1.2`, it uses Go TLS rather than a uTLS browser preset, which would otherwise supply its own advertised versions. Certificate validation stays enabled according to the original config. The patch also rejects ECH and XHTTP with HTTP/3 in this mode. It leaves normal negotiation unchanged. To exercise the version bounds against local servers in the patched core, run `go test ./infra/conf -run '^TestHrayTLS12'`.

[The XHTTP/2 patch](hray-tls12-http2.patch) makes an exception for strict XHTTP with `yandex` and HTTP/2: it retains that uTLS ClientHello and requires the actual connection to negotiate TLS 1.2 and `h2` before sending HTTP. Certificate verification remains in place. Separate download settings and the external browser dialer are rejected for that path. The client does not follow HTTP redirects in this mode.

[The Chimera validation patch](hray-chimera-validation.patch) binds the HTTP authority to the TLS verification hostname and requires standard certificate verification for this path. Its loopback tests cover a valid TLS 1.2/H2 connection and reject TLS 1.3, HTTP/1.1, and hostname or authority mismatches before HTTP reaches the relay.

The [isolated HTTP/2 patch](hray-chimera-h2.patch) is based on `golang.org/x/net v0.62.0` (`h1:18ELalfM5+XNRwzM2nYqXsZQ9ByS1uhj2O/U7+5jqRY=`). The build copies the pre-wrapper HTTP/2 implementation into a separate package so that the ordinary Go 1.27 HTTP/2 wrapper remains intact. The [dialer patch](hray-chimera-h2-dialer.patch) selects the separate package only for strict Chimera. Its settings, initial connection credit, pseudo-header order and flow-control threshold are scoped to that package. Run `go test golang.org/x/net/http2/chimera -run '^TestHray'` from the generated build workspace to check the initial frames.

The isolated package caps outgoing HTTP/2 DATA at 16,375 bytes, reserving 9 bytes for the frame header in a 16 KiB TLS plaintext record. [The upload patch](hray-chimera-upload.patch) coalesces streaming request bodies only for strict Chimera. Initial writes smaller than 4 KiB pass through; after the first large write a partially filled batch waits at most 1 ms. Ordinary XHTTP still uses its existing pipe.

For the relay experiment, apply [the separate server patch](hray-chimera-server-lab.patch) directly to the pinned upstream Xray-core module and build `./main`. The other Hray patches and the private `x/net` package are not required for this server build. Set `HRAY_LAB_COALESCE=1` on the relay process to enable its 16,375-byte/1 ms response buffer. See the [Linux build commands and Nginx setup](../docs/CHIMERA_SERVER_SETUP.md).

For the Round 2.5 experiment, append `HRAY_BUILD_LAB_DOWNLINK=1` to the environment for a Linux build. The [server-only downlink patch](hray-chimera-downlink-lab.patch) requires the preceding server buffer patch. With `HRAY_LAB_COALESCE=1`, select `HRAY_LAB_DOWNLINK=s1` or `s2` on the lab relay; leaving it unset retains the fixed buffer. The Android branch does not apply the new patch. `HRAY_BUILD_SAME_STACK=1` builds the loopback HTTPS reference instead of `xray` using the same pinned TLS and HTTP/2 code. See the [benchmark report](../docs/CHIMERA_TSPU_BENCH.md#раунд-25-диагностика-http2-flow-control).

On Android, `XrayConfig` sets the default `tcpUserTimeout` to 8,000 ms on the outer Chimera socket, using Xray's existing socket option, and sets `hKeepAlivePeriod=-1` only for strict Chimera. The Android configuration and its instrumentation tests are the source of these defaults.

[The Round 3 patch](hray-chimera-16kb.patch) is applied after the upload patch. Its separate `chimera-16kb` mode uses fresh outer connections and TLS 1.2 session resumption only when explicitly selected. For a compatible Linux relay, use `HRAY_BUILD_TARGET=linux-amd64 bash native/build-hray-libxray.sh /absolute/path/to/xray` (or `linux-arm64`). This build also includes the Round 2 server buffer patch. See the [Round 3 lab report](../docs/CHIMERA_16KB.md).

[The standalone Chimera transport patch](hray-chimera-transport.patch) applies after the patches above and is also applied by `native/build-hray-libxray.sh`. It adds `transport/internet/chimera` (`network: "chimera"`, `chimeraSettings` with `host`, `path`, `headers`, `token`, `maxHeaderBytes`, `mode`, `webRoot`, `indexFile`, `notFoundFile`, `serverHeader`, `redirectUrl`) and `infra/conf` support, reusing the strict Yandex ClientHello, TLS 1.2 (default) or optional TLS 1.2–1.3/H2 check, authority validation, isolated HTTP/2 transport, TLS session-resumption cache and upload batching. One HTTPS/HTTP/2 `POST` maps to one full-duplex stream; unknown path, wrong token, wrong Host, non-POST or non-HTTP/2 requests get the server-configured site response: when `redirectUrl` is set, every unauthenticated/fallback request returns the same Nginx-compatible `302` to that configured URL without exposing local files; otherwise it serves the configured cover site 404 (or Go 404 without `webRoot`). Optional server-side static cover site (`webRoot`, `indexFile`, `notFoundFile`, optional `serverHeader`) is per-server configuration and is never hardcoded in the protocol. The direct TLS listener also offers ALPN `http/1.1` after `h2`, serves cover files independently of Host, emits Nginx-style `ETag`/`Content-Type`/`405`/`400`/`TRACE` responses, and rejects encoded traversal; `redirectUrl` is validated. Active probing checks and the Nginx redirect template are documented in `docs/CHIMERA_ACTIVE_PROBE.md`. Client defaults use the measured Yandex Browser Android 26.12.1.118 headers (UA, mobile `Sec-CH-UA`, Android, `Origin`/`Referer`, `Accept-Encoding`) and every path/token can be overridden in `headers`. It also includes the standalone `chimera-16kb` breaker mode: the same listener handles both normal `POST <path>` and breaker requests under `<path>/16kb/` (query `hray16`, `op`) and serves token-protected diagnostic `GET <path>/probe/204` (204) and `<path>/probe/64k` (64 KiB) for automatic Hray probing; without the Bearer token those paths fall through to the cover site/404. No separate breaker relay config is required. The Android client exposes no global TLS/Chimera/16 KB toggles: strict TLS, `tls13` and `mode` come from the `network: "chimera"` profile or from a legacy XHTTP relay profile carrying its Bearer token; automatic 16 KB fallback is scoped to the selected profile at runtime and is not persisted in traffic settings. On the server side, bulk response writes are batched into 16,375-byte HTTP/2 DATA payloads (bounded by a 1 ms timer) so standalone Chimera keeps full 16 KiB TLS records after either a direct Go TLS listener or the Nginx template; small interactive writes pass through immediately. The standalone server buffer is enabled by default, while `HRAY_LAB_COALESCE=1` remains for the legacy XHTTP/splithttp lab path. The patch has no dependency on `splithttp.Config`; keep existing patches in order so the required `yandex` fingerprint and isolated H2 package are present, then apply `hray-chimera-transport.patch` last. Rebuild the AAR after applying it. The same patch now preserves `chimeraSettings.mode` in `infra/conf` (the previous JSON→protobuf layer dropped it) and adds `route12` SID-MAC routing: a 32-byte SessionID HMAC over the exact browser ClientHello, verified before `ServerHello` by the standalone `tools/route12d` L4 dispatcher. `route12` keeps `HelloChrome_155` by default (`offer:"browser"`), supports an optional `no-1.3-offer` ClientHello, SPKI pins, and requires actual TLS 1.2/h2 with extended master secret. See `docs/CHIMERA_ROUTE12.md`.

[The Yandex fingerprint patch](hray-yandex-fingerprint.patch) pins `fp=yandex` to uTLS `HelloChrome_155`. All 20 initial TCP ClientHellos from Yandex Browser Android 26.12.1.118, installed from Google Play and captured at a local endpoint, matched the normalized preset. The comparison covered ordered ciphers and signature algorithms, key-share groups and lengths, ALPN, ALPS, Trust Anchor IDs and GREASE ECH. The browser randomized extension order in every sample. The older `HelloChrome_133` preset did not match. This covers the measured initial TCP handshake; it does not describe QUIC or session resumption.

The route12 `resume-only` profile uses the same verified name on the ticket
listener and the direct TLS 1.2 connection. It requires a paired server
configuration; see [bootstrap and session policy](../docs/CHIMERA_ROUTE12.md#первый-билет-и-resume-only).
Terminal route12 resumption errors and exhausted profile open budgets opt out of Xray's outer dial retries.

The standalone client accepts per-profile `openTimeoutMs`, `reuseTimeoutMs`,
`tcpNotSentLowat` and `breakerPipeline`. All default to disabled. The isolated
HTTP/2 transport can retire a silent connection while opening a new POST,
before any application payload is available. See the [limits and trade-offs](../docs/CHIMERA_ROUTE12.md#слабые-сети).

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
| Hray patched `libXray.aar` with strict TLS 1.2, XHTTP/2 and Yandex fingerprint (NDK 29.0.14206865) | `e3a23c2a605a995b4f0dc3eab598cb1371f758981def72b4677ce1becc0aa0cd` |
| Hray patched `libXray.aar` with Chimera TLS and authority validation (NDK 29.0.14206865) | `c9ee94f010c10ea586cac76608dfee6454b9239e645f5dc5a70919d065610f36` |
| Hray patched `libXray.aar` with isolated Chimera HTTP/2 (NDK 29.0.14206865) | `99569e2b0ee48b60f9321087fd28f44ff97d549058b8fd6b438255b1b89b11f5` |
| Hray patched `libXray.aar` with Chimera upload batching (NDK 29.0.14206865) | `61c8d36362e086b361a4b6bf583f2be523316a8d98e2345a7d800cc6bd7b5a4e` |
| Hray patched `libXray.aar` with opt-in Chimera `16KB-Breaker` (Go 1.27.3, NDK 29.0.14206865) | `cd02a03018f7092fd0376c77fdfecc2fee1838bf3cf6594359513c72deceda75` |
| Hray patched `libXray.aar` with standalone `chimera` transport (Go 1.27.3, NDK 29.0.14206865) | `a52bd6ca99a5f6fb679155bb7126aa561c193804e2e55d03752e6097b6a87d37` |
| Hray patched `libXray.aar` with automatic `chimera` 16KB-Breaker and probe endpoints (Go 1.27.3, NDK 29.0.14206865) | `9221d0e2c0265314f12ab2d9d11b61e8a6160408b04458f6b6b03dc5793aaf5d` |
| Hray patched `libXray.aar` with standalone `chimera` TLS 1.2 mimicry: configurable cover site, protected probes and browser headers (Go 1.27.3, NDK 29.0.14206865) | `781694e7907dfb83e4e9eddad1aab6f7a251f6f06a51b8c416ebfa0d18613b28` |
| Hray patched `libXray.aar` with optional `chimera` TLS 1.3/H2 and session resumption (Go 1.27.3, NDK 29.0.14206865) | `815f531e79f2c4c00c3645fdbeb1763f4307b0217f94ee8290908f7d038be821` |
| Hray patched `libXray.aar` with standalone `chimera` server-side 16 KiB downlink batching (Go 1.27.3, NDK 29.0.14206865) | `570f45bae226b627898b982439a9bfebfcdf2a9edca9c5bdb1ee7fdbd25ffe38` |
| Hray patched `libXray.aar` with active-probe hardening and server-side `redirectUrl` fallback (Go 1.27.3, NDK 29.0.14206865) | `ea3b8cbd07f7f36a7a2276d4798e8b908eaace20c41064babfc963c2138e44a6` |
| Hray patched `libXray.aar` with route12 single-name verification and TLS 1.2 ticket bootstrap (Go 1.27.3, NDK 29.0.14206865) | `8cbff6b89fca01d2ca67e1067a2a83dd825f57fdbfd9af6fcbffab318e6b3de4` |
| Hray patched `libXray.aar` with Chimera open budgets, TCP queue control and breaker upload pipelining (Go 1.27.3, NDK 29.0.14206865) | `cc00e5ecb9558225e916e486acaf1fbce639b7103b2f1d656f3d0d3a9e861a40` |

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
