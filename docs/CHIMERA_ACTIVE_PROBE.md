# HTTP-ответы сервера Chimera

Поведение HTTPS-входа определяет компонент, который завершает TLS.
В базовых схемах A1/A2 это Nginx, при прямом подключении — Xray.
В [Route12](CHIMERA_ROUTE12.md) выбор TCP-адреса происходит до HTTP:
для известного SNI без действительной метки TLS завершается на `target`.
Настройки HTTP-сервера Chimera на эту ветку не влияют.

## Пути и проверка доступа

Для базового пути `/api/stream/` один вход обслуживает все режимы:

| Запрос | Назначение | Результат при успешной проверке |
| --- | --- | --- |
| `POST /api/stream/` | `stream-one` | `200`, двусторонний поток HTTP/2 |
| `GET /api/stream/probe/204` | Проверка доступности | `204`, без тела |
| `GET /api/stream/probe/64k` | Проверка передачи | `200`, 65 536 байт |
| `/api/stream/16kb/` | [Режим 16 КБ](CHIMERA_16KB.md) | Короткие запросы одной сессии |

В [шаблонах A1/A2](chimera-relay/README.md#nginx-перед-a1a2) и на рабочем
входе Hray Nginx проверяет
`Authorization: Bearer …` и удаляет заголовок перед передачей на loopback.
В [шаблоне Route12](chimera-relay/nginx-route12.conf.template) Nginx сохраняет
заголовок. В этом случае и при прямом TLS на Xray проверку выполняет
`chimeraSettings.token` на сервере. Пустое значение на обычном h2c-входе отключает эту проверку:
такой h2c-backend должен оставаться приватным и принимать трафик только от
входа, который уже проверил токен.
UUID внутри потока проверяет VLESS.

## Варианты Nginx

| Шаблон | Обработка запроса без токена |
| --- | --- |
| [Локальный сайт](chimera-relay/nginx.conf.template) | Файлы из `CHIMERA_WEB_ROOT`; неизвестный путь и закрытые пути Chimera возвращают `404` |
| [Редирект](chimera-relay/nginx-redirect.conf.template) | `302` с `Location: ${CHIMERA_REDIRECT_URL}` |
| [Обратный прокси](chimera-relay/nginx-whitelist.conf.template) | Отдельное HTTPS-соединение с сервером `CHIMERA_COVER_IP:CHIMERA_COVER_PORT`; его SNI и `Host` задаёт `CHIMERA_COVER_HOST` |

Ошибки синтаксиса HTTP могут обрабатываться самим Nginx до выбора `location`.
Для потокового POST нужны HTTP/2 к Xray, `proxy_request_buffering off` и
`proxy_buffering off`. [Сборка и настройка Nginx](CHIMERA_SERVER_SETUP.md).

## Прямой TLS на Xray

Фрагмент серверного `streamSettings` с редиректом. Сертификат и ключ
задаются в [`tlsSettings`](CHIMERA_SERVER_SETUP.md#другие-варианты-tls-и-http).

```json
{
  "network": "chimera",
  "security": "tls",
  "chimeraSettings": {
    "host": "relay.example",
    "path": "/api/stream/",
    "token": "REPLACE_WITH_RELAY_TOKEN",
    "redirectUrl": "https://www.example.org/"
  }
}
```

`redirectUrl` принимает абсолютный URL с `http` или `https` без учётных
данных и управляющих символов. При заданном URL обработчик возвращает `302`
вместо локальных файлов. При пустом URL используются `webRoot`, `indexFile`
и `notFoundFile`. Без `webRoot` неизвестные пути возвращают `404`.
`serverHeader` задаёт заголовок `Server` в ответах обработчика.
Эти поля относятся к серверному входу и не входят в профиль Hray.

На обычном TLS-входе туннель требует ALPN `h2`. Для HTTPS этот вход поддерживает
также `http/1.1`. Ошибки разбора запроса до входа в обработчик формирует
`net/http`; их статус и заголовки могут отличаться от ответов Nginx.

## Отдельный вход `tls13-full`

На [входе `tls13Tunnel`](CHIMERA_TLS13_SETUP.md) Xray требует заданные
SNI, сертификат и непустой токен. После TLS 1.3 без ALPN Xray передаёт
`Chimera/1\n`. На соединениях данных за этим следует префикс HTTP/2,
после которого доступны перечисленные выше пути. Служебный канал
использует другой TCP-сокет и не имеет HTTP-пути.

Для [пресетов MAX](CHIMERA.md#профили-трафика) Xray подтверждает
`Chimera-Companion: 1` в ответе на авторизованный потоковый POST.
Запросы `probe/` и `16kb/` не согласуют эту возможность. На обычном
входе проверка выполняется кадром HTTP/2 PING и не требует отдельного URL.

## Проверки на локальном стенде

- [check-http.py](chimera-relay/check-http.py) проверяет базовый шаблон:
  HTTP/2 поверх TLS 1.2, `200` для `/` и одинаковые `404` для неизвестного
  и закрытых путей. Сравниваются тело и заголовки, `Date` учитывается отдельно.
  На публичном порту Route12 обычный HTTPS-клиент без метки проверит только
  `target`. Для приватной ветки используйте профиль Hray, соответствующий
  выбранному маршруту: [TLS 1.2](CHIMERA_ROUTE12.md#клиентская-метка)
  или [TLS 1.3](CHIMERA_TLS13_SETUP.md#4-проверьте-и-запустите).
- [Тесты ядра](../native/README.md#native-checks) в `transport/internet/chimera`
  проверяют статические файлы, редирект, ALPN, авторизацию и совместную работу
  основного пути, диагностики и режима 16 КБ.
- Гостевую ветку Route12 проверяет [TestGuestHTTPSPassthrough](../tools/route12d/guest_test.go)
  на локальном HTTPS-сервере с HTTP/1.1 и HTTP/2.
