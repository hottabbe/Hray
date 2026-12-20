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
      "sni": "site.example",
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
- `direct` — `full-or-resume` (пустое значение равно ему). `resume-only` — фильтр диспетчера; у клиента нет отдельного входа для получения первого билета.
- `offer` — `browser` (по умолчанию; сохраняет текущий uTLS `HelloChrome_155`, то есть браузерный ClientHello с предложением TLS 1.3, но локальный Nginx выбирает только TLS 1.2) или `no-1.3-offer` (отдельный `HelloCustom` строго 1.2 с потерей браузерного отпечатка).

Шаблон клиентского профиля: [`chimera-relay/hray-route12-chimera.json.template`](chimera-relay/hray-route12-chimera.json.template).
Это JSON подписки Hray. Android сам выставляет в конфигурации ядра `minVersion` и
`maxVersion` равными `"1.2"`, `enableSessionResumption: true`. При запуске Xray напрямую
укажите эти поля в `tlsSettings` ядра. В саму подписку добавлять их не нужно.

Клиент строит обычный `ClientHello`, временно обнуляет 32-байтовый `SessionID`, считает
`HMAC-SHA256(Kroute, "Hray/route12/v1\x00" || uint64be(unix/30) || CH0)` и записывает тег
в `SessionID`. В `CH0` входят все байты handshake-сообщения `ClientHello`, включая заголовок,
случайные поля, расширения, GREASE/key_share и ticket. Новых TLS-расширений не добавляется;
остальные байты браузерного ClientHello не меняются. Сервер проверяет текущий и соседние
30-секундные интервалы. Хеши принятых `ClientHello` хранятся по интервалам до конца
срока приёма метки. Повтор идёт на публичный `target`. Кэш находится в памяти одного
процесса и не разделяется между экземплярами диспетчера.

`route12` требует фактического согласования TLS 1.2 и `h2`; клиент проверяет версию,
ALPN, PKIX/пин и extended master secret до HTTP/2. `tls13: true` вместе с `route12`
запрещён.

### HTTP/2 и повторные подключения

Клиент объявляет `SETTINGS` в порядке `1:65536, 2:0, 4:6291456, 6:262144`,
затем начальный `WINDOW_UPDATE` соединения `15663105`. В route12 он возвращает
кредит по мере чтения, обычно после половины окна (3 МиБ на поток, 7,5 МиБ на
соединение), раньше — если накопленный кредит уже не меньше оставшегося.
Для `Priority: u=1, i` приоритет передаётся в первом `HEADERS`, если сервер
не запретил его через `SETTINGS_NO_RFC7540_PRIORITIES`. Изолированный кодировщик
HPACK передаёт `Authorization`, `Proxy-Authorization` и `Cookie` как `never-indexed`.

В `stream-one` запросы могут использовать одно соединение HTTP/2. В `chimera-16kb`
каждый запрос открывает новое TCP-соединение. При `enableSessionResumption: true`
билет TLS 1.2 можно использовать и в следующем логическом подключении того же
профиля к тому же адресу и порту. Смена профиля создаёт отдельный кэш. Для каждого
ClientHello метка вычисляется заново. Сервер может отказать в возобновлении:
тогда `full-or-resume` допускает полное рукопожатие. При выключенном возобновлении
клиент route12 не использует билеты даже между запросами одного breaker.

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
строится.

Необязательное поле верхнего уровня `fallbackSni` задаёт имя уже настроенного
маршрута из `routes`. Для корректного ClientHello без SNI или с неизвестным именем
используется **только `target`** этой записи. Исходный SNI не подменяется; ключ
и `local` этой записи не участвуют в выборе. Пустое или отсутствующее поле сохраняет
закрытие соединения. Несуществующий маршрут отклоняется при загрузке конфигурации.
Повреждённые ClientHello, превышение лимитов и таймауты по-прежнему приводят к закрытию.

Nginx слушает только закрытый loopback-адрес (`127.0.0.1:18443` и т. д.), только
`TLSv1.2`, `http2 on`, и передаёт валидный трафик в существующий standalone Chimera
backend по h2c (`proxy_http_version 2`, проверено на Nginx 1.29.7).
Шаблон: [`chimera-relay/nginx-route12.conf.template`](chimera-relay/nginx-route12.conf.template).
`route12d` дополнительно проверяет у локального ServerHello: версию TLS 1.2, отсутствие
`supported_versions`, `h2` ALPN и extended master secret. Авторизованные probe/16kb
пути обслуживаются существующим listener'ом Chimera.

### Связка шаблонов

Для `inbounds` Xray используйте объект
[`route12-inbound.json.template`](chimera-relay/route12-inbound.json.template).
Это один элемент массива: `outbounds` и ограничения назначения задаются отдельно.
В обычных шаблонах A1/A2 Bearer проверяет фронт. Здесь Nginx передаёт `Authorization`
дальше, поэтому **обязателен непустой `chimeraSettings.token` на backend**.
Пустой токен у общего listener означает отключённую проверку Bearer. SID-MAC,
Bearer и VLESS UUID — три разные проверки.

- У клиента и backend должны совпадать `CHIMERA_HOST`, `CHIMERA_PATH` (включая
  завершающий `/`), `CHIMERA_HTTP_TOKEN` и `CHIMERA_RELAY_UUID`. При генерации
  из нового клиентского шаблона укажите `CHIMERA_PATH` явно; прежний путь — `/api/stream/`.
- `CHIMERA_ROUTE_SNI` соответствует `routes[].sni` и имени в конфигурации Nginx;
  `CHIMERA_ROUTE_KEY` соответствует `routes[].key`. `CHIMERA_ROUTE_PINS` — список
  JSON-строк без внешних `[]`, либо пустая подстановка при использовании только PKIX.
- `CHIMERA_LOCAL_LISTEN` соответствует `routes[].local`, а `CHIMERA_BACKEND_PORT` —
  локальному порту Xray. Сертификат `CHIMERA_CERT` с ключом `CHIMERA_KEY` должен
  подтверждать `CHIMERA_HOST`. При подстановке переменных в Nginx сохраните
  `$server_protocol`, `$ssl_server_name`, `$http_host` и `$http_authorization`.

Шаблон использует `http2_chunk_size 6k`, `proxy_buffer_size 32k` и
`ssl_buffer_size 16k`. При двух полных входных DATA по 16 375 Б шесть внешних
заголовков по 9 Б дают `2 × 16375 + 6 × 9 = 32768 + 36` Б. Это соответствует
четырём файловым чанкам Nginx по 8 КиБ с четырьмя заголовками. Частичные чтения,
другие окна и другой источник меняют результат. Необязательная директива
`http2_batch_window_update` закомментирована: она требует
[лабораторного патча Nginx](CHIMERA_TSPU_BENCH.md#раунд-25-диагностика-http2-flow-control).

Порядок внедрения на сервере: сначала поднять локальный Nginx на отдельном порту и
убедиться, что прямой TLS 1.2 доступен только с loopback; затем переключить публичный
443 на `route12d` и проверить обе ветки на тестовом SNI. Порт 80 и ICMP-политику это не
меняет.

## Что видит наблюдатель и ограничения

- Неавторизованный ClientHello с известным SNI уходит на настоящий сайт байт-в-байт:
  сканер/браузер получает подлинный TLS-сертификат, `ServerHello` и HTTP сайта. Меняются
  IP-источник у сайта (наш сервер), TCP-параметры и задержки.
- В режиме `browser` клиент предлагает браузерный набор параметров: `supported_versions`
  содержит TLS 1.3, но локальный Nginx выбирает TLS 1.2 и `h2`. Пассивно видны SNI и
  собственный сертификат входа при полном handshake, в том числе возможное расхождение
  SNI и SAN. В сокращённом handshake нет `Certificate`, но повторное предъявление
  одного `session ticket` позволяет связать соединения.
- Сходство параметров `ClientHello` не гарантирует сходства трафика. Видны версия,
  шифр, адрес, размеры и интервалы TLS-записей. Постоянный двусторонний POST и серия
  коротких TCP-соединений breaker отличаются от загрузки страницы. Заголовки и
  управляющие кадры HTTP/2 можно проверить на своём TLS-терминаторе; из одного только
  размера шифрованной записи их тип достоверно не следует.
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
