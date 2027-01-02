# Xray compatibility on Android

This guide covers the Android importer and the XRustCore engine embedded in
`app/libs/libXray.aar` on `main` (see the [native build](../native/README.md)).
Hray 1.3.1 embeds XRustCore 0.2.0, which targets compatibility with Xray-core
26.12.22. Chimera traffic presets and Route12 `tls13-full` were added **after**
[v1.2.4](https://github.com/hottabbe/Hray/blob/v1.2.4/docs/XRAY_COMPATIBILITY.md). A
feature in Xray-core is not automatically an Hray setting or an importable field.

With the Xray-core 26.12.22 compatibility target, Hray generates flat VLESS
`settings` and, when needed, `settings.multiplex`. Existing subscriptions may still use `settings.vnext`
and the supported subset of the old top-level `mux`. Hray normalizes either
format after import; the client config change does not require the remote
server to change its format or upgrade its core.

## Tested interoperability

The earlier Go-core 26.12.22 migration was checked in both directions with
26.11.9 for Chimera A1 and A2, Route12 and REALITY. Additional Linux tests
covered TCP, TCP Mux, XUDP, TLS Vision, WebSocket, gRPC, HTTPUpgrade, mKCP,
XHTTP and Route12 `resume-only`. XRustCore 0.2.0 keeps the 26.12.22 target and
adds XRustCore v1 negotiation on eligible Mux carriers; its compatibility
corpus and boundaries are documented in
[XRustCore COMPATIBILITY.md](https://github.com/hottabbe/Xray-core/blob/rust/rust/COMPATIBILITY.md)
and the wire contract in
[XRUSTCORE_V1.md](https://github.com/hottabbe/Xray-core/blob/rust/rust/XRUSTCORE_V1.md).
These results cover the tested configurations, not every older kernel or
server deployment.

## XRustCore v1 on Mux carriers

XRustCore 0.2.0 can negotiate a versioned capability marker as an unknown
VLESS `Addons` protobuf field (`50001`) inside an already protected stream.
Hray needs no new setting: the existing `settings.multiplex` enables it when
the connection carries a forward Mux pool and uses an eligible transport.

- Allowed: `raw` TCP with TLS/REALITY or VLESS Encryption (no custom RAW
  header or PROXY protocol) and `chimera` with outer TLS (`stream-one`,
  including TLS 1.2/1.3 and Route12/route12d). FinalMask must be empty, IP
  `filter` only, or a single `tlshello` `fragment` plan.
- Legacy wire: XHTTP, WebSocket, gRPC, mKCP, Hysteria, XDrive, MASQUE,
  plaintext RAW/Chimera, Vision, reverse/fallback, `chimera-16kb` breaker,
  probe and companion paths, and other transforming FinalMask chains.
- The implemented capability is `MUX_LIMIT`. Hray keeps offering
  `maxInnerConns: 128` for TCP Mux; an XRustCore 0.2.0 server accepts the
  minimum of that offer and its local Mux limit and applies it to future
  streams on that carrier. Existing streams are not closed.
- Go Xray/Hray servers ignore field `50001` and return the legacy empty
  response; absent, malformed or mismatched replies keep the legacy path.
  The marker adds no round trip and never changes routing, firewall,
  TLS/REALITY or authentication.
- On Chimera TLS the marker is part of the VLESS header inside the existing
  HTTP/2 POST body. HTTP headers, HPACK, SETTINGS, ClientHello, Fragment/Vision
  boundaries and Route12 routing are unchanged, but the first VLESS
  request/response and its first DATA/TLS record grow by several tens of bytes.

## What Hray can import

| Area | Supported scope |
|---|---|
| Profiles and transports | VLESS over RAW/TCP, WebSocket, XHTTP, gRPC, HTTPUpgrade, mKCP and Hray's [Chimera](CHIMERA.md). Security modes depend on the transport. |
| JSON / YAML | An Xray object or array of objects, including YAML with the same Xray schema. In each object the first outbound is VLESS, with up to 48 outbound entries including auxiliary exits. A `dialerProxy` chain may contain up to three VLESS nodes with no cycles. YAML is not a Clash or sing-box config importer. |
| DNS and routing | App-owned DNS with A/AAAA selection and cache controls; validated subscription DNS, ordered rules, bounded balancers and `burstObservatory`. |
| Advanced parameters | Imported gRPC and XHTTP settings, bounded TCP fragmentation and transport chains, limited route-only sniffing, and per-node overrides for supported fields. |
| Android | Hray owns TUN, DNS bootstrap, socket protection and tunnel lifecycle. Provider listeners, environment variables, filesystem paths and system routes are not run. |

An incomplete VLESS record with a title can act as a section header when
a connectable profile follows. Headers are not selectable and latency
sorting stays within each section. Other incomplete records remain visible
as rejected profiles. If strict import fails, supported cases offer an
explicit [Import nodes only retry](SUBSCRIPTION_REFRESH.md#importing-links).

The Android importer accepts `auto`, `packet-up`, `stream-up` and `stream-one`
for `xhttp` / `splithttp`. It rejects nonempty XHTTP headers and the
`chimera-16kb` mode rather than importing a profile without its credentials.

## Chimera traffic presets

Set `network: "chimera"` on the outer hop. The optional
`chimeraSettings.trafficProfile` selects a connection policy in `stream-one`.
See [subscription compatibility and identity](SUBSCRIPTION_REFRESH.md#chimera-subscriptions)
before adding the field to a feed shared with older clients.

| Preset | Data connections | Periodic checks |
| --- | --- | --- |
| Omitted or `standard` | Normal HTTP/2 pooling | Off |
| `max-chat` | One shared data connection | One separate TLS connection |
| `max-feed` | One primary and up to three more as demand grows; extras expire after 5 s idle | One separate TLS connection for the entire pool |

After the first successful stream, a check runs immediately and every 29 s.
When the control connection fails, the client leaves active streams alone and
retries after 29 s. Five minutes without streams or stopping the outbound
ends the checks. `chimera-16kb` suspends the policy, including when activated
automatically. Returning to `stream-one` restores the selection.

| Outer route | TLS and ALPN | Check with a MAX preset |
| --- | --- | --- |
| No Route12 | TLS 1.2, or 1.2–1.3 with `chimeraSettings.tls13: true`; `h2` | HTTP/2 PING |
| Route12 `full-or-resume` or `resume-only` | TLS 1.2, `h2` | HTTP/2 PING |
| Route12 `tls13-full` | Verified TLS 1.3 only, no ALPN, no resumption | Encrypted challenge and receipt (46/32-byte TLS records) when negotiated; separate HTTP/2 PING on earlier `tls13-full` listeners |

For `tls13-full`, set `chimeraSettings.route12.direct` on the client and
`routes[].direct` on the dispatcher. The server uses `chimeraSettings.tls13Tunnel: true`
on its dedicated inbound. Keep the SNI, verified DNS name and authority host
identical. Supply a Bearer token. Omit `fingerprint`, `alpn`, the TLS 1.2
`offer` and bootstrap/ticket fields. Hray infers TLS 1.3 and disables
resumption; if supplied, both version bounds must be `"1.3"` and
`enableSessionResumption` must be `false`. A failed TLS check never triggers
a downgrade. [Client template](chimera-relay/hray-route12-tls13.json.template) ·
[Setup and upgrades](CHIMERA_TLS13_SETUP.md).

## Import details and limits

TLS and REALITY: SNI, ALPN and fingerprints are accepted where the transport
supports them. `allowInsecure: true` is rejected. Explicit `security: none`
is accepted only on compatible transports and does not add TLS options.

Subscription DNS: up to 16 numeric IPv4 UDP resolvers, optional split rules, query strategy, and fallback/cache flags are carried into the app-owned DNS configuration when the built-in resolver is disabled. The built-in resolver takes precedence when enabled and queries its configured IPv4 upstream over DNS-over-TCP through the selected proxy; subscription resolvers keep their original UDP transport. Resolver traffic stays inside the tunnel. Local resolver transports, custom tags, scripts, GeoData selectors, and other unimplemented DNS fields are rejected rather than silently changed. JSON import shows skipped profile counts by validation section; those counts do not include duplicates removed by identity.

Portable inbound sniffing: matching `routeOnly` policies from loopback HTTP/SOCKS listeners can be represented on the app's existing TUN without opening any of the provider's listeners. The supported sniff targets are `http`, `tls`, and `quic`. Conflicting inbound policies, destination rewrites, and transparent HTTP are not imported.

Provider routing import supports `AsIs`, `IPIfNonMatch`, and `IPOnDemand`, bounded plain/keyword selectors, literal anchored RE2 patterns (for example `\.test$`), and sniffed protocol matches. Legacy `domainMatcher: hybrid` and `linear` are accepted but are not emitted: the pinned core router no longer exposes that selector. Android DNS interception rules remain first; input rules preserve their order. `geosite:category-ru` uses the bundled, documented category data; arbitrary GeoData groups and filenames are not accepted.

Imported `freedom` routes are applied automatically; they use protected sockets and apply only to the provider's matching rules. Balancers target only validated VLESS nodes, not direct/block/DNS endpoints. Burst probing is limited to scoped targets, bounded intervals and sample counts, and the probe destination is dialed through the selected outbound. The supported least-load fields are expected count, baselines, maximum RTT, and tolerance; unsupported fields are rejected.

TCP FinalMask import recognizes the older `interval` spelling as an explicit compatibility alias for `delay`; providing both is rejected. The native output uses only `delay`. Missing REALITY credentials are not synthesized. `sockopt.domainStrategy` uses a dedicated protected DNS route scoped to exact proxy server names so the proxy does not recursively depend on itself; unrelated DNS still uses the configured proxy.

XHTTP note: `extra` is a full replacement for the top-level `xhttpSettings` object in the pinned core, while `host`, `path`, and `mode` are restored from the top level afterwards. Hray models that rule, rejects unknown keys instead of dropping them, and never forwards `headers`, `serverMaxHeaderBytes`, `downloadSettings`, or `h2Params`. XHTTP padding, session/sequence placement, POST pacing, and `xmux` limits are supported fields, not arbitrary pass-through. `maxConcurrency` and `maxConnections` are mutually exclusive; the app clears the imported value when the other limit is overridden.

mKCP source support: six effective fields from the pinned `KCPConfig.Build` have typed imports and individual primary-node overrides. The Android dial path uses protected UDP; TCP keepalive and fragmentation do not apply. The pinned dialer supports plaintext and TLS, not REALITY or fingerprint overrides. Legacy `header` and `seed` are rejected instead of being silently ignored; UDP FinalMask is separate work. Advanced fields cannot be exported in a standard VLESS link.

Settings that change the core configuration apply on the next connection.
For contributors, check the pinned XRustCore config schema and the actual dial
path, then verify import and generated native config with synthetic fixtures.
Hray never passes downloaded provider JSON directly to `runXray` or `testXray`.
