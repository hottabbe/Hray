# Документация Hray

## Клиент Android

- [Установка и быстрый старт](../README.md#быстрый-старт)
- [Подписки, ссылки, HWID и обновление](SUBSCRIPTION_REFRESH.md) (англ.)
- [Совместимость импорта Xray](XRAY_COMPATIBILITY.md) (англ.)
- [Настройки трафика](TRAFFIC_SETTINGS.md), [настройки для Telegram](MTPROTO_TUNING.md)
- [Сетевые ограничения и диагностика](NETWORK_COMPATIBILITY.md)

## Chimera и сервер

- [Профили A1 и A2](CHIMERA.md) и [установка ретранслятора](CHIMERA_SERVER_SETUP.md)
- [Route12 и `resume-only`](CHIMERA_ROUTE12.md)
- [Серверные и клиентские шаблоны](chimera-relay/README.md)
- [16KB-Breaker](CHIMERA_16KB.md) и [проверка HTTP-ответов](CHIMERA_ACTIVE_PROBE.md)
- [Установщик патчей, сборка и состав ядра](../native/README.md) (англ.)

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
