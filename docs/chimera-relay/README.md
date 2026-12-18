# Ретранслятор Chimera за Nginx

Локальный стенд использовал Nginx **1.29.7**: нужен Nginx с поддержкой `proxy_http_version 2` для обычного HTTP/2 к upstream. Nginx завершает TLS 1.2 с ECDSA-сертификатом и передаёт поток по h2c на локальный Xray. Прокси с HTTP/1.1 upstream не является эквивалентной заменой.

1. Задайте переменные шаблонов: `CHIMERA_HOST` — имя в сертификате; `CHIMERA_LISTEN` — адрес и порт Nginx; `CHIMERA_CERT`, `CHIMERA_KEY`, `CHIMERA_WEB_ROOT` — абсолютные пути к сертификату, ключу и каталогу сайта с `index.html`; `CHIMERA_BACKEND_PORT` — свободный локальный порт. `CHIMERA_HTTP_TOKEN` — отдельный случайный токен, например `openssl rand -hex 32`. Не используйте в качестве токена VLESS UUID. Для редиректа вместо локального сайта используйте `nginx-redirect.conf.template` и переменную `CHIMERA_REDIRECT_URL` (например, `https://max.ru/`); локальный `CHIMERA_WEB_ROOT` тогда не нужен.
2. Задайте `CHIMERA_RELAY_UUID` и `CHIMERA_EDGE_IP`/`CHIMERA_EDGE_PORT`. Для A1 также нужны `CHIMERA_EDGE_UUID`, `CHIMERA_EDGE_NAME`, `CHIMERA_EDGE_PUBLIC_KEY`, `CHIMERA_EDGE_SHORT_ID` от своего узла REALITY/Vision. A2 пересылает TCP только на указанный конечный IP/порт; настройка REALITY находится у клиента, без `flow`. Для A2 IPv6-адрес задайте в списке `ip` без квадратных скобок.
3. Из этого каталога сгенерируйте конфиги. Ограничьте доступ к файлам с учётными данными. Выберите один из двух JSON.

   ```sh
   umask 077
   vars='${CHIMERA_HOST} ${CHIMERA_LISTEN} ${CHIMERA_CERT} ${CHIMERA_KEY} ${CHIMERA_WEB_ROOT} ${CHIMERA_BACKEND_PORT} ${CHIMERA_HTTP_TOKEN} ${CHIMERA_RELAY_UUID} ${CHIMERA_EDGE_IP} ${CHIMERA_EDGE_PORT} ${CHIMERA_EDGE_UUID} ${CHIMERA_EDGE_NAME} ${CHIMERA_EDGE_PUBLIC_KEY} ${CHIMERA_EDGE_SHORT_ID}'
   envsubst "$vars" < nginx.conf.template > nginx.conf
   # Для редиректа на внешнюю страницу:
   # CHIMERA_REDIRECT_URL=https://max.ru/ envsubst "$vars \${CHIMERA_REDIRECT_URL}" < nginx-redirect.conf.template > nginx.conf
   envsubst "$vars" < relay-a1.json.template > relay.json # или relay-a2.json.template
   nginx -t -c "$PWD/nginx.conf"
   xray run -test -config relay.json
   ```

4. Для замеров используйте Xray из [описанной сборки](../../native/README.md) с отдельным серверным патчем. Самостоятельный транспорт `network: "chimera"` уже объединяет крупные ответы в блоки по 16 375 Б с таймером 1 мс, поэтому для него `HRAY_LAB_COALESCE` не нужен; переменная остаётся для устаревшего пути XHTTP (`splithttp`). Для XHTTP-профилей запустите `HRAY_LAB_COALESCE=1 xray run -config relay.json`. Подключите Nginx к этому процессу.
5. Во внешнем узле Hray используйте `stream-one`, путь `/api/stream/`, UUID ретранслятора и `xhttpSettings.headers: {"Authorization":"Bearer <CHIMERA_HTTP_TOKEN>"}`. Hray автоматически распознаёт такой legacy XHTTP-профиль как строгий Chimera-ретранслятор (TLS 1.2, `yandex`, HTTP/2, `stream-one`); глобальных переключателей TLS/Chimera/16 КБ в настройках трафика нет. Для самостоятельного транспорта `network: "chimera"` параметры задаются в `chimeraSettings` (`token`, `tls13`, `mode`). Используйте одно имя для TLS и HTTP authority. A1: внешний узел — единственный узел клиента; REALITY/Vision настроен на ретрансляторе. A2: импортируйте пару узлов, выставьте `dialerProxy` на внешний узел, оставьте `flow` внутреннего REALITY пустым. Для тёплого воспроизведения: `xmux.maxConcurrency="8-16"`, `hMaxRequestTimes="100-300"`, `hMaxReusableSecs="300-600"`.

Проверка сайта: `python3 check-http.py https://relay.example` (для стендового CA добавьте `--ca /path/to/ca.pem`). Запрос без правильного внешнего токена не доходит до Xray. Запрос с **правильным внешним токеном и неверным внутренним UUID** может получить уже начатый ответ или сброс потока: VLESS проверяет UUID после начала двустороннего стрима, и Nginx не может заменить отправленный статус. Совпадение `404` проверено для запросов без внешней авторизации.
