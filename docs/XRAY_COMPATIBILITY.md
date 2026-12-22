# Xray compatibility on Android

## Backlog: subscription section headers

Three non-connectable entries in the supplied subscription are intentional section
descriptions, not broken servers. Preserve their order on import and render recognized
descriptions as non-selectable headers. List the subsequent servers beneath each header
until the next one (or the end of the list). Keep genuinely invalid profiles separate
from recognized headers. Implemented: an incomplete VLESS record (`VLESS_PARAMS`) is treated
as a section title only when a connectable profile follows it; the title is copied to the
following profiles and is not counted as rejected. The list renders it as a non-selectable
header, keeps the following nodes beneath it, and sorts probes only inside each section.
A standalone incomplete record remains a visible rejection.

Target the Xray-core revision embedded in `app/libs/libXray.aar` (see [native build](../native/README.md)), not a moving upstream schema. A core feature, a supported subscription field, and an editable Hray setting are three separate capabilities.

With Xray-core 26.12.22, Hray generates flat VLESS `settings` and, when needed,
`settings.multiplex`. Existing subscriptions may still use `settings.vnext`
and the supported subset of the old top-level `mux`. Hray normalizes either
format after import; the client config change does not require the remote
server to change its format or upgrade its core.

| Area | Hray today | Expansion to validate |
|---|---|---|
| Profiles and transports | Typed VLESS; RAW/TCP, WebSocket, XHTTP, gRPC, HTTPUpgrade, mKCP and Hray's [Chimera](CHIMERA.md); security modes depend on the transport | Add remaining applicable transports and outbound protocols |
| DNS and routing | App-owned DNS with A/AAAA selection and cache controls; bounded provider rules; explicit nodes-only fallback | Preserve validated upstreams and selectors, then routing/balancers and optional GeoData. Test traffic and DNS through Android TUN; do not silently substitute the provider's policy |
| Advanced parameters | Imported gRPC fields; typed XHTTP client settings (mode, padding, uplink/session/sequence placement, POST limits and xmux) with separate controls; bounded chains/fragmentation, per-protocol sniffing, level-0 timeouts/buffer, and app-level gRPC/HTTP overrides | Add separate typed controls (field, switch, choice, or list) in each section. Do not require users to edit raw JSON |
| Platform/lifecycle | Hray owns the TUN, DNS bootstrap, protected sockets, and tunnel startup/switch/rollback | Keep Android-owned values out of provider configs. Desktop listeners, process environment, filesystem paths, and system routing are not portable subscription settings |

For every new section, include a synthetic import fixture and coverage of the generated native config. Reject unsupported semantics or offer an explicit simplification with a warning. Never pass raw downloaded JSON to `runXray` or `testXray`; the latter constructs native objects and may alter process state, read files or allocate resources even without starting a tunnel. Count APK size using the existing ARM64 packaging baseline; keep large optional data outside the base APK.

Chimera uses `network: "chimera"` and `chimeraSettings` on the outer hop.
The Android importer accepts `auto`, `packet-up`, `stream-up` and `stream-one`
for `xhttp` / `splithttp`. It rejects nonempty XHTTP headers and the
`chimera-16kb` mode rather than importing a profile without its credentials.

## Android client work remaining

| Section | Work remaining before claiming coverage |
|---|---|
| Outbounds and transports | Inventory every client-side protocol and transport registered in the pinned build. Model credentials and transport fields separately for each, with matching import and connection tests. |
| TLS / REALITY | SNI, ALPN, and fingerprints are supported where the transport implements them. The pinned core rejects `allowInsecure: true`; use verified certificate names and SHA-256 pins once their typed controls are implemented. Evaluate each Go TLS option for the actual dial path, since uTLS does not copy all of them. |
| DNS | Handle multiple upstreams and selectors, split DNS, and validated host overrides. Keep upstream traffic inside the tunnel and distinguish DNS query family from Android TUN address-family support. |
| Routing and GeoData | Add ordered rules, chain and balancer editors, and an explicit optional GeoData workflow. Preserve TUN interception and verify node-switch behavior. |
| Socket options and masks | Map only options supported by protected Android sockets. Test physical sockets separately from chained or HTTP/3 transports. |
| Observability | Add local stats controls and a reader before exposing flags for counters. Do not start a network management listener for local counters. |

Settings that change Xray configuration apply on the next connection. New settings do not add support for the corresponding provider-supplied JSON fields unless explicitly listed in the import capabilities.

### Pinned inventory and completion gate

Use `main/distro/all/all.go` for the registration inventory and `infra/conf` for JSON fields. A registered component is not necessarily a usable Android client feature. In particular, check the dialer, not just its JSON schema: the pinned TLS `copyConfig` for uTLS does not copy all Go TLS fields, so emitting those keys alone does not implement their behavior.

- Outbound protocol candidates: VLESS, VMess, Trojan, Shadowsocks, SOCKS, HTTP, WireGuard, MASQUE. Also inventory Freedom, Blackhole, DNS, and Loopback as routing targets, not ordinary credentials-based nodes.
- Transport candidates: RAW/TCP, WebSocket, HTTPUpgrade, XHTTP, gRPC, mKCP, MASQUE, XDrive, and UDP where it is a client dialing option. Validate supported combinations against the pinned core and protected sockets.
- Core modules to review field by field: TLS/REALITY, DNS/FakeDNS, router/balancers, GeoData, policy/stats, observatory, logs, and socket options and masks. Classify each as Android client setting, app-managed integration, or not applicable, with a reason. Inbound/listener, reverse-proxy and management modules need a separate applicability decision; being registered is not grounds to expose a listener.
- For each applicable field, track the data model, dedicated control and persistence, generated configuration, import support where portable, and test coverage independently. For example, WebSocket `heartbeatPeriod` now has an import path and an override control; inbound `acceptProxyProtocol` is not a dialing setting.

Plaintext note: explicit `security: none` is accepted on compatible transports only; the app never adds TLS objects to such a profile.

Subscription DNS: a bounded list of numeric IPv4 UDP resolvers, optional `domain:`/`full:` split rules, query strategy, and fallback/cache flags is carried into the app-owned DNS configuration when the built-in resolver is disabled. The built-in resolver takes precedence when enabled and queries its configured IPv4 upstream over DNS-over-TCP through the selected proxy, because UDP/53 is commonly filtered; subscription resolvers keep their original UDP transport. Resolver traffic stays inside the tunnel. Local resolver transports, custom tags, scripts, GeoData selectors, and other unimplemented DNS fields are rejected rather than silently changed. JSON import shows skipped profile counts by validation section; those counts do not include duplicates removed by identity.

Portable inbound sniffing: matching `routeOnly` policies from loopback HTTP/SOCKS listeners can be represented on the app's existing TUN without opening any of the provider's listeners. The supported sniff targets are `http`, `tls`, and `quic`. Conflicting inbound policies, destination rewrites, and transparent HTTP are not imported.

Provider routing import supports `AsIs`, `IPIfNonMatch`, and `IPOnDemand`, bounded plain/keyword selectors, literal anchored RE2 patterns (for example `\.test$`), and sniffed protocol matches. Legacy `domainMatcher: hybrid` and `linear` are accepted but are not emitted: the pinned router no longer exposes that selector. Android DNS interception rules remain first; input rules preserve their order. `geosite:category-ru` uses the bundled, documented category data; arbitrary GeoData groups and filenames are not accepted.

Imported `freedom` routes are applied automatically; they use protected sockets and apply only to the provider's matching rules. Balancers target only validated VLESS nodes, not direct/block/DNS endpoints. Burst probing is limited to scoped targets, bounded intervals and sample counts, and the probe destination is dialed through the selected outbound. The supported least-load fields are expected count, baselines, maximum RTT, and tolerance; unsupported fields are rejected.

TCP FinalMask import recognizes the older `interval` spelling as an explicit compatibility alias for `delay`; providing both is rejected. The native output uses only `delay`. Missing REALITY credentials are not synthesized. `sockopt.domainStrategy` uses a dedicated protected DNS route scoped to exact proxy server names so the proxy does not recursively depend on itself; unrelated DNS still uses the configured proxy.

XHTTP note: `extra` is a full replacement for the top-level `xhttpSettings` object in the pinned core, while `host`, `path`, and `mode` are restored from the top level afterwards. Hray models that rule, rejects unknown keys instead of dropping them, and never forwards `headers`, `serverMaxHeaderBytes`, `downloadSettings`, or `h2Params`. XHTTP padding, session/sequence placement, POST pacing, and `xmux` limits are supported fields, not arbitrary pass-through. `maxConcurrency` and `maxConnections` are mutually exclusive; the app clears the imported value when the other limit is overridden.

mKCP source support: six effective fields from the pinned `KCPConfig.Build` have typed imports and individual primary-node overrides. The Android dial path uses protected UDP; TCP keepalive and fragmentation do not apply. The pinned dialer supports plaintext and Go TLS, not REALITY or fingerprint overrides. Legacy `header` and `seed` are rejected instead of being silently ignored; UDP FinalMask is separate work. Advanced fields cannot be exported in a standard VLESS link.

Do not produce an APK or release until applicable implementation work is complete. Until then, track pending work and test cases in source rather than bumping the version or replacing artifacts.
