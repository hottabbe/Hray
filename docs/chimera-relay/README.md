# Шаблоны Chimera

Начните с [инструкции для Linux](../CHIMERA_SERVER_SETUP.md). Все профили
здесь используют `network: "chimera"`. В Hray импортируют заполненный
клиентский JSON, а не шаблон и не серверный конфиг.

| Схема | Hray | Xray |
| --- | --- | --- |
| A1: прямой выход с ретранслятора (`freedom`) | [клиент A1](hray-a1-chimera.json.template) | [сервер A1](relay-a1-chimera.json.template) |
| A2: REALITY без Vision на клиенте | [клиент A2](hray-a2-chimera.json.template) | [сервер A2](relay-a2-chimera.json.template) |
| [Route12](../CHIMERA_ROUTE12.md#связка-шаблонов) | [клиент Route12](hray-route12-chimera.json.template) | [один объект inbound](route12-inbound.json.template), маршрут задаётся отдельно |

## Nginx перед A1/A2

Выберите один полный конфиг. Nginx проверяет токен и убирает `Authorization`.
Серверные JSON рассчитаны на приватный h2c-вход на `127.0.0.1`.

- [nginx.conf.template](nginx.conf.template) — локальный сайт и `404`.
  [check-http.py](check-http.py) проверяет этот вариант.
- [nginx-redirect.conf.template](nginx-redirect.conf.template) — `302` на `CHIMERA_REDIRECT_URL`.
- [nginx-whitelist.conf.template](nginx-whitelist.conf.template) — [обратный прокси](../CHIMERA_SERVER_SETUP.md#обратный-прокси) с двумя портами TLS.

Все три варианта обслуживают основной путь, `16kb/` и `probe/` на одном
backend. [Как задаётся режим 16 КБ](../CHIMERA_16KB.md).

## Вход через Route12

[Пример route12d](route12d.example.json) рассчитан на
[диспетчер из текущих исходников](../CHIMERA_ROUTE12.md#сервер-route12d).
В варианте из этих шаблонов [приватный Nginx](nginx-route12.conf.template)
передаёт `Authorization` дальше: токен обязательно проверяет **Xray**.
Для этого используйте `route12-inbound.json.template` в массиве `inbounds`.
Если Nginx сам проверяет Bearer и убирает заголовок, как на рабочем входе
Hray, используйте h2c-вход без `token` из серверного шаблона A1 или A2.

- [Выдача билетов](nginx-route12-bootstrap.conf.template) — дополнительный
  `server` внутри того же `http {}` для `resume-only`.
- [Локальный fallback](nginx-route12-fallback.conf.template) — отдельный
  вариант для [`fallback_cert: 0`](../CHIMERA_ROUTE12.md#гибридный-fallback-fallback_cert-0).
  Для сквозного TLS к `target` оставьте `fallback_cert: 1`.
