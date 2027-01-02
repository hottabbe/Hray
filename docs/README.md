# Документация Hray

Эти инструкции относятся к `main`. Начиная с Hray **1.3.0** приложение
использует ядро XRustCore; в Hray **1.3.1** — XRustCore 0.2.0 с
расширениями [XRustCore v1](XRAY_COMPATIBILITY.md#xrustcore-v1-on-mux-carriers)
и zero-copy оптимизациями Chimera. Для APK **v1.2.4** откройте
[документацию тега](https://github.com/hottabbe/Hray/tree/v1.2.4/docs).
Профили трафика Chimera и `tls13-full` добавлены после этого выпуска.

| Задача | С чего начать |
| --- | --- |
| Попробовать новый клиент рядом с обычным Hray | [Сборка Preview](../README.md#сборка) |
| Выбрать «Чат» или «Лента» на имеющемся сервере | [Настройки сервера и подписки](CHIMERA.md#профили-трафика) |
| Развернуть обычный A1 или A2 с Nginx | [Базовая установка](CHIMERA_SERVER_SETUP.md) |
| Включить отдельный обмен 46/32 Б | [Установка и обновление `tls13-full`](CHIMERA_TLS13_SETUP.md) |
| Понять, почему нет служебного обмена | [Журнал и диагностика](NETWORK_COMPATIBILITY.md#диагностика-chimera) |

## Клиент Android

- [Установка и быстрый старт](../README.md#быстрый-старт)
- [Подписки, ссылки, HWID и обновление](SUBSCRIPTION_REFRESH.md) (англ.)
- [Совместимость импорта Xray](XRAY_COMPATIBILITY.md) (англ.)
- [Настройки трафика](TRAFFIC_SETTINGS.md), [настройки для Telegram](MTPROTO_TUNING.md)
- [Авто-выбор российских приложений из белых списков](WHITELIST_APPS.md)
- [Батарея и фоновая активность](BATTERY.md)
- [Сетевые ограничения и диагностика](NETWORK_COMPATIBILITY.md)

## Chimera и сервер

- [Профили A1 и A2](CHIMERA.md) и [установка ретранслятора](CHIMERA_SERVER_SETUP.md)
- [Route12: `full-or-resume`, `resume-only` и `tls13-full`](CHIMERA_ROUTE12.md)
- [Служебное соединение](CHIMERA_ROUTE12.md#служебное-соединение) и [результаты проверок A1/A2](CHIMERA.md#проверки-и-отчёты)
- [Серверные и клиентские шаблоны](chimera-relay/README.md)
- [16KB-Breaker](CHIMERA_16KB.md) и [проверка HTTP-ответов](CHIMERA_ACTIVE_PROBE.md)
- [Ядро XRustCore, сборка AAR и проверки](../native/README.md) (англ.)

## Архив проверок

Измерения относятся к указанным версиям и стендам. Их результаты не заменяют
проверку текущей сборки, маршрута или мобильной сети.

- Chimera: [первые лабораторные серии](CHIMERA_LAB.md),
  [первые TLS-записи Раунда 2](chimera-relay/round2-first-records.md),
  [локальный стенд](CHIMERA_TSPU_BENCH.md),
  [сравнение с HTTPS, XHTTP и REALITY](CHIMERA_HTTPS_COMPARE.md).
- Выпуски до 1.2.4: [аудит](PERF_AUDIT_2026-12-07.md),
  [замеры](PERF_RESULTS_2026-12-07.md), [анализ исходников и трасс](PERF_RESEARCH_2026-12-08.md),
  [полевые проверки](PERF_FIELD_2026-12-08.md).
