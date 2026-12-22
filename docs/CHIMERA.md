# Chimera в Hray

Chimera передаёт VLESS через HTTP/2 с проверкой TLS-сертификата. Внешний
узел использует `network: "chimera"` и `chimeraSettings`. На сервере нужна
[сборка Xray из Hray](../native/README.md). Параметры подключения приходят
из профиля подписки.

## Схемы подключения

| Схема | Что делает Hray | Что делает ретранслятор | Файл для импорта после подстановки переменных |
| --- | --- | --- | --- |
| A1 | Открывает один внешний узел Chimera | Выходит в интернет напрямую (`freedom`) | [hray-a1-chimera.json.template](chimera-relay/hray-a1-chimera.json.template) |
| A2 | Открывает внутренний TCP/REALITY без Vision через внешний узел `relay` | Разрешает TCP до заданного IP и порта конечного сервера | [hray-a2-chimera.json.template](chimera-relay/hray-a2-chimera.json.template) |

1. [Соберите сервер и подготовьте пару конфигов](CHIMERA_SERVER_SETUP.md).
   В Hray импортируйте клиентский `hray-…json`. Файл `relay.json` нужен Xray на сервере.
2. Для A2 можно выбрать уже добавленный TCP/REALITY-сервер без Vision:
   меню узла → **REALITY-сервер для A2**. Выбор заменяет внутренний узел
   или добавляет его к одиночному профилю. Ретранслятор должен разрешать
   этот адрес и порт. **По умолчанию** возвращает исходную схему.
3. Подключитесь. В журнале настроек ядра появится `chimera=A1` или
   `chimera=A2`. У A2 основным транспортом в журнале будет TCP:
   Chimera обслуживает внешний участок цепочки.

## Параметры профиля

Фрагмент `streamSettings` **внешнего** узла для импорта в Hray:

```json
{
  "network": "chimera",
  "security": "tls",
  "tlsSettings": {
    "serverName": "relay.example",
    "fingerprint": "yandex",
    "alpn": ["h2"],
    "enableSessionResumption": true
  },
  "chimeraSettings": {
    "host": "relay.example",
    "path": "/api/stream/",
    "token": "REPLACE_WITH_RELAY_TOKEN",
    "mode": "stream-one"
  }
}
```

- `host`, имя для проверки сертификата и путь должны соответствовать серверу.
  В `token` указывают сам токен без префикса `Bearer `. Это отдельный секрет,
  отличный от UUID VLESS. Для такого профиля используйте JSON.
- `stream-one` — режим по умолчанию: один двусторонний POST на поток.
  `chimera-16kb` использует короткие запросы на том же входе.
  [Диагностика и автоматическое переключение](CHIMERA_16KB.md).
- Hray проверяет согласованные TLS 1.2 и `h2` перед отправкой HTTP.
  `chimeraSettings.tls13: true` разрешает также TLS 1.3. Для строгого
  профиля сервер должен выбирать TLS 1.2, даже если ClientHello предлагает обе версии.
  Границы версий Hray добавляет в конфиг ядра сам. При ручном запуске
  Linux-клиента Xray задайте `tlsSettings.minVersion: "1.2"` и
  `maxVersion: "1.2"` явно; для профиля с `tls13: true` верхняя граница — `"1.3"`.
- `tlsSettings.enableSessionResumption` разрешает повторное использование
  билетов TLS и по умолчанию включён. [Route12](CHIMERA_ROUTE12.md) требует
  TLS 1.2, а его режим `resume-only` — ещё и общий набор ключей билетов
  на основном и bootstrap-входах.
- Тайм-аут TCP по умолчанию на внешнем сокете — 8 с. Положительное
  значение в настройках имеет приоритет. `openTimeoutMs`, `reuseTimeoutMs`,
  `tcpNotSentLowat` и `breakerPipeline` описаны в разделе
  [«Слабые сети»](CHIMERA_ROUTE12.md#слабые-сети).

**Обычный XHTTP** использует `xhttpSettings` и режимы `auto`, `packet-up`,
`stream-up`, `stream-one`. Импортёр Hray отклоняет XHTTP с непустыми
`headers` или режимом `chimera-16kb`. Совпадение имени режима `stream-one`,
отпечатка `yandex` или ALPN `h2` не меняет транспорт.

## Проверки и отчёты

На локальном стенде проверены A1 и A2 через Nginx 1.29.7, а также
`route12d → Xray` с TLS 1.2/h2 в обоих режимах Chimera.
Эти проверки не предсказывают поведение конкретной мобильной сети.

- [HTTP-ответы сервера](CHIMERA_ACTIVE_PROBE.md) — пути, авторизация и варианты
  обработки запросов в Nginx и Xray.
- [Сравнение с HTTPS и REALITY](CHIMERA_HTTPS_COMPARE.md) — лабораторные
  измерения самостоятельной Chimera и контрольных транспортов.
- [Раунд 2](CHIMERA_LAB.md) и [Раунд 2.5](CHIMERA_TSPU_BENCH.md) — исторические
  измерения ранней реализации. Для новой установки используйте
  [актуальные шаблоны](chimera-relay/README.md).
