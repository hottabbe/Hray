# Chimera route12: SID-MAC-развилка до ServerHello (TLS 1.2)

`route12` добавляет к самостоятельному транспорту `network: "chimera"` выбор ветки **до первого ответа TLS**:

```text
TCP :443 → route12d (L4) → ClientHello
                            ├─ нет/неверный SID-MAC → TCP-форвард на target по SNI
                            └─ верный SID-MAC      → локальный Nginx TLS 1.2 → Chimera
```

Диспетчер не завершает TLS и не отвечает клиенту, пока не прочитает полный `ClientHello`.
Для неавторизованного клиента он открывает исходящее TCP-соединение к фиксированному
`target` из серверной карты SNI и пересылает исходные байты как есть: `Certificate`,
`ServerHello` и HTTP-ответы приходят от настоящего сайта. Для авторизованного —
передаёт тот же поток локальному Nginx с TLS 1.2.

## Клиентская метка

В подписке задаётся `chimeraSettings.route12`:

```json
{
  "network": "chimera",
  "security": "tls",
  "tlsSettings": {
    "serverName": "entry.example",
    "fingerprint": "yandex",
    "alpn": ["h2"]
  },
  "chimeraSettings": {
    "host": "entry.example",
    "path": "/api/stream/",
    "token": "<HTTP_TOKEN>",
    "route12": {
      "version": 1,
      "sni": "max.ru",
      "key": "<BASE64URL_32_RANDOM_BYTES>",
      "spkiSha256": ["<CURRENT_PIN>", "<NEXT_PIN>"],
      "direct": "full-or-resume",
      "offer": "browser"
    }
  }
}
```

- `sni` — открытый DNS SNI, по которому L4 выбирает маршрут и target. Он не заменяет проверяемое имя входа: `tlsSettings.serverName` / `chimeraSettings.host` остаются собственной личностью входа (домен или IP SAN), а `route12.sni` используется только как SNI.
- `key` — отдельный от Bearer/UUID 32-байтовый ключ маршрута (base64url/base64/hex), выдаваемый только в аутентифицированной подписке.
- `spkiSha256` — необязательные пины SHA-256 SubjectPublicKeyInfo leaf-сертификата входа (hex/base64url); проверяются на полном и возобновлённом handshake. Без пинов остаётся стандартная проверка PKIX.
- `direct` — `full-or-resume` (пустое значение равно ему). Серверный фильтр `resume-only` и bootstrap-клиент пока не реализованы в клиентском профиле.
- `offer` — `browser` (по умолчанию; сохраняет текущий uTLS `HelloChrome_155`, то есть браузерный ClientHello с предложением TLS 1.3, но локальный Nginx выбирает только TLS 1.2) или `no-1.3-offer` (отдельный `HelloCustom` строго 1.2 с потерей браузерного отпечатка).

Шаблон клиентского профиля: [`chimera-relay/hray-route12-chimera.json.template`](chimera-relay/hray-route12-chimera.json.template).

Клиент строит обычный `ClientHello`, временно обнуляет 32-байтовый `SessionID`, считает
`HMAC-SHA256(Kroute, "Hray/route12/v1\x00" || uint64be(unix/30) || CH0)` и записывает тег
в `SessionID`. В `CH0` входят все байты handshake-сообщения `ClientHello`, включая заголовок,
случайные поля, расширения, GREASE/key_share и ticket. Новых TLS-расширений не добавляется;
остальные байты браузерного ClientHello не меняются. Сервер проверяет текущий и соседние
30-секундные интервалы и хранит хеш полного `ClientHello` для защиты от повтора.

`route12` требует фактического согласования TLS 1.2 и `h2`; клиент проверяет версию,
ALPN, PKIX/пин и extended master secret до HTTP/2. `tls13: true` вместе с `route12`
запрещён.

## Сервер: route12d

Сборка и проверка (Go 1.27, без внешних зависимостей):

```bash
cd tools/route12d
GO111MODULE=off go test -count=1 .
GO111MODULE=off go build -trimpath -o /usr/local/bin/route12d .
route12d -check -config /etc/hray/route12d.json
```

`route12d` занимает публичный `0.0.0.0:443` (вместо Nginx). Пример конфигурации:
[`chimera-relay/route12d.example.json`](chimera-relay/route12d.example.json).
Каждая запись `routes` содержит точный `sni`, фиксированный `target`, локальный `local`
(loopback TLS 1.2 listener Nginx) и `key`. `direct` на сервере может быть
`full-or-resume` или `resume-only`; `resume-only` пропускает локальную ветку только с
непустым session ticket и требует сокращённого TLS 1.2 handshake (фильтр не выпускает
наружу `Certificate`/`ServerKeyExchange` и закрывает соединение до первого байта при
отказе). Целевые адреса задаются только конфигом сервера; произвольный адрес из SNI не
строится. Неизвестный SNI, битый ClientHello, превышение лимитов или таймаут закрываются.

Nginx слушает только закрытый loopback-адрес (`127.0.0.1:18443` и т. д.), только
`TLSv1.2`, `http2 on`, и передаёт валидный трафик в существующий standalone Chimera
backend. Шаблон: [`chimera-relay/nginx-route12.conf.template`](chimera-relay/nginx-route12.conf.template).
Токен Bearer проверяет backend (`chimeraSettings.token`); Nginx не обнуляет заголовок.
`route12d` дополнительно проверяет у локального ServerHello: версию TLS 1.2, отсутствие
`supported_versions`, `h2` ALPN и extended master secret. Авторизованные probe/16kb
пути обслуживаются существующим listener'ом Chimera.

Порядок внедрения на сервере: сначала поднять локальный Nginx на отдельном порту и
убедиться, что прямой TLS 1.2 доступен только с loopback; затем переключить публичный
443 на `route12d` и проверить обе ветки на тестовом SNI. Порт 80 и ICMP-политику это не
меняет.

## Что видит наблюдатель и ограничения

- Неавторизованный ClientHello с известным SNI уходит на настоящий сайт байт-в-байт:
  сканер/браузер получает подлинный TLS-сертификат, `ServerHello` и HTTP сайта. Меняются
  IP-источник у сайта (наш сервер), TCP-параметры и задержки.
- Авторизованный ClientHello выглядит как браузерный (режим `browser`): `supported_versions`
  содержит TLS 1.3, но локальный Nginx выбирает TLS 1.2 и `h2`. Пассивно видны SNI и
  собственный сертификат входа при полном handshake; при возобновлении TLS 1.2
  (`session ticket`) в открытой части остаётся только `ServerHello` без `Certificate`.
- В режиме `browser` пассивный наблюдатель видит предложение TLS 1.3 в ClientHello; это
  совпадает с текущим строгим профилем Hray (`yandex`). Если требуется запретить даже
  предложение 1.3, используйте `offer: "no-1.3-offer"`, но браузерный отпечаток
  `HelloChrome_155` при этом теряется.
- Для скрытия собственного сертификата на прямых подключениях нужен отдельный
  bootstrap-вход TLS 1.2 с тем же внутренним SNI и выдача session ticket, после чего
  прямые входы работают только как resumption. Клиентский bootstrap в этой ветке не
  реализован (серверный фильтр `resume-only` уже есть).
- Прозрачный форвард неаутентифицированного современного браузера не гарантирует, что
  сам внешний сайт выберет TLS 1.2: если браузер предлагает TLS 1.3, сайт может выбрать
  его. Политика «только 1.2» для чужой ветки зависит от target.

## Изменения и проверки

- `native/hray-chimera-transport.patch`: `Route12` в `config.proto`/`config.pb.go`,
  `chimera.Route12`, `route12.go` (SID-MAC, браузерный и `no-1.3-offer` ClientHello,
  SPKI-пиннинг), передача `mode` в `infra/conf/transport_chimera.go`, тесты
  `route12_test.go` и `TestHrayChimeraRoute12AndModeBuild`.
- `tools/route12d`: L4-диспетчер с разбором фрагментированного ClientHello, replay-cache,
  SNI-картой, raw TCP-форвардом и фильтром локального TLS 1.2 ServerHello; тесты
  `GO111MODULE=off go test .`.
- Android: `Route12Settings`/`ChimeraSettings`, импорт `route12` из JSON-подписки,
  генерация `chimeraSettings.route12` в `XrayConfig`, отключение авто-16KB-пробы для
  route12-профиля; JVM-тест `Route12SettingsTest`.
- Живой сервер и `/etc/hray` в этой ветке не изменялись.
