# Xray compatibility on Android

This guide covers Hray 1.2.4 and the Xray-core revision embedded in
`app/libs/libXray.aar` (see the [native build](../native/README.md)). A
feature in Xray-core is not automatically an Hray setting or an importable field.

With Xray-core 26.12.22, Hray generates flat VLESS `settings` and, when needed,
`settings.multiplex`. Existing subscriptions may still use `settings.vnext`
and the supported subset of the old top-level `mux`. Hray normalizes either
format after import; the client config change does not require the remote
server to change its format or upgrade its core.

## Tested interoperability

The 26.12.22 migration was checked in both directions with 26.11.9 for
Chimera A1 and A2, Route12 and REALITY. Additional Linux tests covered TCP,
TCP Mux, XUDP, TLS Vision, WebSocket, gRPC, HTTPUpgrade, mKCP, XHTTP
and Route12 `resume-only`. These results cover the tested configurations,
not every older kernel or server deployment.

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

Chimera uses `network: "chimera"` and `chimeraSettings` on the outer hop.
The Android importer accepts `auto`, `packet-up`, `stream-up` and `stream-one`
for `xhttp` / `splithttp`. It rejects nonempty XHTTP headers and the
`chimera-16kb` mode rather than importing a profile without its credentials.

## Import details and limits

TLS and REALITY: SNI, ALPN and fingerprints are accepted where the transport
supports them. `allowInsecure: true` is rejected. Explicit `security: none`
is accepted only on compatible transports and does not add TLS options.

Subscription DNS: up to 16 numeric IPv4 UDP resolvers, optional split rules, query strategy, and fallback/cache flags are carried into the app-owned DNS configuration when the built-in resolver is disabled. The built-in resolver takes precedence when enabled and queries its configured IPv4 upstream over DNS-over-TCP through the selected proxy; subscription resolvers keep their original UDP transport. Resolver traffic stays inside the tunnel. Local resolver transports, custom tags, scripts, GeoData selectors, and other unimplemented DNS fields are rejected rather than silently changed. JSON import shows skipped profile counts by validation section; those counts do not include duplicates removed by identity.

Portable inbound sniffing: matching `routeOnly` policies from loopback HTTP/SOCKS listeners can be represented on the app's existing TUN without opening any of the provider's listeners. The supported sniff targets are `http`, `tls`, and `quic`. Conflicting inbound policies, destination rewrites, and transparent HTTP are not imported.

Provider routing import supports `AsIs`, `IPIfNonMatch`, and `IPOnDemand`, bounded plain/keyword selectors, literal anchored RE2 patterns (for example `\.test$`), and sniffed protocol matches. Legacy `domainMatcher: hybrid` and `linear` are accepted but are not emitted: the pinned router no longer exposes that selector. Android DNS interception rules remain first; input rules preserve their order. `geosite:category-ru` uses the bundled, documented category data; arbitrary GeoData groups and filenames are not accepted.

Imported `freedom` routes are applied automatically; they use protected sockets and apply only to the provider's matching rules. Balancers target only validated VLESS nodes, not direct/block/DNS endpoints. Burst probing is limited to scoped targets, bounded intervals and sample counts, and the probe destination is dialed through the selected outbound. The supported least-load fields are expected count, baselines, maximum RTT, and tolerance; unsupported fields are rejected.

TCP FinalMask import recognizes the older `interval` spelling as an explicit compatibility alias for `delay`; providing both is rejected. The native output uses only `delay`. Missing REALITY credentials are not synthesized. `sockopt.domainStrategy` uses a dedicated protected DNS route scoped to exact proxy server names so the proxy does not recursively depend on itself; unrelated DNS still uses the configured proxy.

XHTTP note: `extra` is a full replacement for the top-level `xhttpSettings` object in the pinned core, while `host`, `path`, and `mode` are restored from the top level afterwards. Hray models that rule, rejects unknown keys instead of dropping them, and never forwards `headers`, `serverMaxHeaderBytes`, `downloadSettings`, or `h2Params`. XHTTP padding, session/sequence placement, POST pacing, and `xmux` limits are supported fields, not arbitrary pass-through. `maxConcurrency` and `maxConnections` are mutually exclusive; the app clears the imported value when the other limit is overridden.

mKCP source support: six effective fields from the pinned `KCPConfig.Build` have typed imports and individual primary-node overrides. The Android dial path uses protected UDP; TCP keepalive and fragmentation do not apply. The pinned dialer supports plaintext and Go TLS, not REALITY or fingerprint overrides. Legacy `header` and `seed` are rejected instead of being silently ignored; UDP FinalMask is separate work. Advanced fields cannot be exported in a standard VLESS link.

Settings that change the core configuration apply on the next connection.
For contributors, check the pinned config schema and the actual dial path,
then verify import and generated native config with synthetic fixtures.
Hray never passes downloaded provider JSON directly to `runXray` or `testXray`.
