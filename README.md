<div align="center">

<img src="docs/images/home.webp" alt="Hray: подключённый туннель" width="720">

# Hray

**Быстрый нативный VPN-клиент для Android на Xray-core.**

[![Последний релиз](https://img.shields.io/github/v/release/hottabbe/Hray?style=flat-square&label=release)](https://github.com/hottabbe/Hray/releases/latest)
[![Скачивания](https://img.shields.io/github/downloads/hottabbe/Hray/total?style=flat-square)](https://github.com/hottabbe/Hray/releases)
[![Android](https://img.shields.io/badge/Android-8%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#совместимость)
[![Xray](https://img.shields.io/badge/core-Xray%20v1.260327.1-5c6bc0?style=flat-square)](https://github.com/XTLS/Xray-core)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)](LICENSE)

[![RU](https://img.shields.io/badge/RU-Русский-2f81f7?style=flat-square)](README.md)
[![EN](https://img.shields.io/badge/EN-English-2f81f7?style=flat-square)](README.en.md)

[**Скачать APK**](https://github.com/hottabbe/Hray/releases/latest/download/Hray-arm64.apk) ·
[Все релизы](https://github.com/hottabbe/Hray/releases) ·
[Совместимость Xray](docs/XRAY_COMPATIBILITY.md) ·
[English](README.en.md)

</div>

> **Chimera** — встроенный транспорт Hray для ретранслятора TLS 1.2/HTTP/2 (A1 и A2): отдельный `network: "chimera"`, совместимый строгий режим XHTTP и L4-развилка `route12` с проверкой SID-MAC до `ServerHello`. Версии TLS, HTTP/2, `16KB-Breaker`, `resume-only`/bootstrap и параметры для слабых сетей (`openTimeoutMs`, `reuseTimeoutMs`, `tcpNotSentLowat`, `breakerPipeline`) задаются профилем подписки, а не глобальными переключателями; в приложении остаётся диагностика **«Проверка 16 КБ»**. В [эталонной конфигурации](docs/CHIMERA_SERVER_SETUP.md#эталонная-маскировка-под-сайты-из-белого-списка-maxru-vkru-vkvideoru) неавторизованный трафик проксируется на реальные сайты из белого списка (`max.ru`), а REALITY edge использует `max.ru`/`vk.ru`/`vkvideo.ru` по их IPv4. Проверено локально с Nginx, на эмуляторе Android и на физическом Android-устройстве в повседневном использовании Hray с Chimera (несколько суток). [Документация Chimera](docs/CHIMERA.md) · [Route12 и resume-only](docs/CHIMERA_ROUTE12.md) · [Установка сервера](docs/CHIMERA_SERVER_SETUP.md) · [Сравнение с HTTPS/XHTTP/REALITY](docs/CHIMERA_HTTPS_COMPARE.md) · [Активное зондирование](docs/CHIMERA_ACTIVE_PROBE.md).

> [!IMPORTANT]
> Нужен Android 8.0+ и ARM64. Hray использует системный `VpnService`, поэтому при первом подключении Android покажет запрос на создание VPN-профиля. APK из **Releases** подписан релизным ключом Hray: тестовые сборки с отладочной подписью устанавливаются только после удаления.

Hray импортирует подписку или отдельный узел одной строкой: `vless://`, `https://`, JSON Xray, YAML, ссылки `happ://add/` и `v2raytun://import/`. Формат определяется по содержимому, а не по расширению. Внутри — родной Xray-core с патчами Hray: прогрев Telegram-соединений, точные метрики потоков, ленивый dial и аккуратный ICMP для UDP/443.

## Возможности

- **Все возможности Xray.** REALITY, Vision, XHTTP, gRPC, WebSocket, HTTPUpgrade, mKCP, XUDP, Mux, фрагментация TLS и DNS настраиваются типизированными контролами — без редактора сырого JSON.
- **Chimera и route12.** TLS 1.2/HTTP/2-ретранслятор с профильной настройкой, `16KB-Breaker`, SID-MAC-развилкой до `ServerHello` (`tools/route12d`), настраиваемым гибридным fallback (`fallback_cert`), `resume-only`/bootstrap и параметрами ускорения для слабых мобильных сетей.
- **Подписки и узлы.** Автообновление, срок и остаток трафика, HWID, поиск, избранное, QR-код, сортировка по задержке внутри разделов.
- **Правила маршрутизации.** IP и домены, режимы «прокси / напрямую / блок», готовые списки РФ-доменов, рекламы, ВК, Яндекса, Госуслуг и банков.
- **Приложения.** Режимы «только эти / кроме этих», поиск, отдельный сервер и параметры TCP для каждого приложения. При необходимости список показывает все установленные пакеты, включая системные.
- **Живой статус.** Уведомление с текущим узлом, пингом и скоростью; пинг и обновление подписки работают, не разрывая туннель.
- **Обновления.** Hray проверяет GitHub-релизы раз в 12 часов, заранее скачивает APK и устанавливает его только по кнопке «Обновить». Перед первым обновлением Android один раз попросит разрешение на установку из Hray.
- **Приватность.** Нет аналитики и рекламы. Для JSON-подписок экран деталей скрыт, чтобы не показывать адрес сервера. Логи Xray и экспорт диагностики включаются только вручную.

<table>
<tr>
<td width="33%" valign="top"><img src="docs/images/settings.webp" alt="Настройки Hray"></td>
<td width="33%" valign="top"><img src="docs/images/traffic.webp" alt="Настройки трафика"></td>
<td width="33%" valign="top"><img src="docs/images/rules.webp" alt="Правила IP и доменов"></td>
</tr>
<tr>
<td align="center"><sub>Настройки и пинг</sub></td>
<td align="center"><sub>Профили сети и Xray</sub></td>
<td align="center"><sub>Правила и белые списки</sub></td>
</tr>
</table>

## Быстрый старт

1. Скачайте [последний APK](https://github.com/hottabbe/Hray/releases/latest/download/Hray-arm64.apk) и установите его.
2. Нажмите **+** и вставьте ссылку подписки, `vless://`-ссылку, JSON или YAML — либо отсканируйте QR.
3. Выберите сервер и нажмите кнопку включения. Разрешите Android создать VPN-подключение.
4. При необходимости откройте **Настройки → Настройки трафика**: пресеты «Баланс», «Анти-ТСПУ» и «Скорость» меняют только параметры ускорения.
5. При выходе новой версии откройте **Настройки → Обновления**: APK уже будет скачан, нажмите «Обновить». Android один раз спросит разрешение на установку из этого источника.

## Сборка

Нужны JDK 21, Android SDK 36 и Gradle wrapper из репозитория.

```bash
# Debug (ARM64)
./gradlew :app:assembleDebug -PfieldAbi=arm64-v8a

./gradlew :app:assembleRelease -PfieldAbi=arm64-v8a

# Unit-тесты
./gradlew :app:testDebugUnitTest --offline
```

## Ядро и происхождение

Ядро собрано из
[XTLS/libXray v26.11.9](https://github.com/XTLS/libXray/releases/tag/v26.11.9)
(коммит `5a0f7d8d1c28b34afb5727b04b26a10f6dbac7e3`) со встроенным
[XTLS/Xray-core](https://github.com/XTLS/Xray-core/tree/676eaf66f8f0)
`v1.260327.1-0.20261109052709-676eaf66f8f0` и патчами Hray
([`native/`](native/README.md), включая [`hray-core.patch`](native/hray-core.patch),
строгий TLS 1.2, Chimera/HTTP/2 и `route12`).

Патч ядра добавляет пул прогретых транспортов для Telegram, агрегированные метрики
потоков, ленивый TCP-dial, раннее отсечение Vision UDP/443, опциональный
ICMP port-unreachable и настраиваемый бюджет dial. Подробности сборки и
контрольные суммы AAR — в [`native/README.md`](native/README.md).

Сторонние компоненты и лицензии перечислены в
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Совместимость

- Android 8.0 (API 26) и новее, только `arm64-v8a`.
- Все настройки Xray, применимые к Android-клиенту, доступны в интерфейсе;
  полный список покрытия — в [`docs/XRAY_COMPATIBILITY.md`](docs/XRAY_COMPATIBILITY.md).
- Hray не заменяет системный VPN и не работает без разрешения `VpnService`.
- Расход батареи зависит от ядра, транспорта и включённых проверок пинга.

## Лицензия

Hray распространяется по лицензии [GNU GPL v3](LICENSE). Xray-core
распространяется по MPL-2.0, libXray — по MIT; тексты лицензий находятся в
[`native/`](native/).
