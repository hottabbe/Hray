# HWID and subscription refresh

Hray sends `x-device-os: Android`, `x-ver-os` and `x-device-model` alongside `x-hwid` on requests for subscriptions imported with device binding. New bindings use a 36-character UUID derived from a hash of Android's `ANDROID_ID` and the exact subscription URL. The raw Android ID is never sent. Android scopes it to the device, Android user profile and app signing key. It normally survives app updates and reinstalls with the same signing key, but can change after a factory reset or a signing-key change. All device headers stay on the initial HTTPS origin, including port. No IMEI, serial, or spoofed user agent is used.

Existing saved subscriptions continue sending their original HWID on manual and scheduled refreshes. Older bindings derived from a random installation secret cannot be reconstructed from Android ID if the original data is gone. For a saved subscription in that state, manual refresh lets you recover the binding by supplying the original HWID.

The compact ID leaves more room in Telegram's 64-byte `callback_data` for bots that embed a full HWID with an action prefix. It does not fix every callback layout or remove existing device rows from the panel. Do not delete/re-add a bound subscription without first checking the provider's device quota and ability to remove the old row.

The [Remnawave extractor](https://github.com/remnawave/backend/blob/main/src/common/utils/extract-hwid-headers/extract-hwid-headers.util.ts) maps these fields to `platform`, `osVersion` and `deviceModel`. Older Hray versions sent only `x-hwid` and `User-Agent`; missing display fields may be null in device listings. A bot should tolerate nullable fields and accept the panel's HWID string format rather than require a UUID. This is a plausible failure mode, not a diagnosis without the bot's error or source. Current [Remnawave subscription code](https://github.com/remnawave/backend/blob/main/src/modules/subscription/subscription.service.ts) queues an upsert on a known HWID; an existing row may be repaired after refresh, depending on the provider build, config and queue.

**Settings → Subscription auto-refresh** («Настройки → Автообновление подписок») starts disabled, defaults to 24 hours, and accepts 15–10,080 minutes. One WorkManager periodic job uses ordinary application connectivity with a network constraint; it can be delayed by Android. The encrypted store keeps the last successful refresh time. A successful manual refresh also postpones the next eligible background fetch for that subscription. Local profiles are excluded. Failed downloads or a response without compatible profiles do not overwrite existing data and are tried on the next cycle. The worker does not start, stop, or switch the VPN; changes from background refresh are shown when the current tunnel stops.

## Importing links

The same field accepts an HTTPS subscription URL, `vless://`, compatible Xray
JSON or YAML, and Base64 node lists. YAML must use the Xray schema. An HTTPS
response is inspected regardless of its URL suffix. Links opened from other
Android apps require confirmation and keep device binding off by default.
Supported legacy VLESS JSON subscriptions can keep their existing `vnext`/`mux`
format; see [Xray compatibility](XRAY_COMPATIBILITY.md).

Supported wrappers include `happ://add/`, `v2raytun://import/`, `streisand://import/`, `hiddify://import/`, `hiddify://install-config?url=`, `v2rayng://install-config?url=` / `install-sub?url=`, `sing-box://import-remote-profile?url=`, and `exclave://subscription?url=`. Encode the entire inner URL in a `url=` parameter when it contains its own query parameters. Wrapper support does not add new configuration formats or protocols; encrypted client-specific links are not supported.

If strict import rejects a downloaded Xray JSON profile because of DNS, inbound or routing settings, the dialog offers an explicit **Import nodes only** retry. This mode replaces those sections with Hray's own behavior; provider DNS resolvers, custom routes and local listeners are not applied. Outbound and transport validation still applies, including to any chained VLESS nodes or fragmentation. The chosen mode is stored per subscription and reused on manual and background refresh.

## Chimera subscriptions

Use Xray JSON for Chimera credentials and Route12. Set
`streamSettings.chimeraSettings.trafficProfile` on the **outer** VLESS
outbound (`relay` in A2). The values are `standard`, `max-chat` and
`max-feed`. Unknown values, `null` and non-strings are rejected.

- **Mixed client versions:** keep the existing profile and omit
  `trafficProfile`. Hray `v1.2.4` rejects the new field, including an explicit
  `standard`. New clients can select presets locally. Publish a separate
  [TLS 1.3 profile](CHIMERA_TLS13_SETUP.md) for clients that support `tls13-full`.
- **Profile identity:** on new clients, an omitted field and `standard`
  produce the same identity. A provider-supplied `max-chat` or `max-feed`
  distinguishes otherwise identical nodes. Switching the preset in the UI
  retains the node ID and leaves the downloaded profile intact.
- **Local overrides:** a server can override the subscription default, use
  the imported value («Из профиля») or force `standard`. Reconnect to apply.
  These settings affect the [Chimera transport](XRAY_COMPATIBILITY.md#chimera-traffic-presets);
  they do not change the subscription request's User-Agent, HWID or refresh schedule.
