# Установка ретранслятора Chimera на Linux

Chimera — транспорт Hray на TLS 1.2/HTTP/2. Схемы ниже проверены на локальном стенде с Nginx 1.29.7; Hray с Chimera используется на физическом Android-устройстве в повседневном режиме несколько суток.

Для публичного L4-диспетчера с развилкой по SNI до `ServerHello`, `resume-only`/bootstrap, `fallbackMalformed`, гибридным fallback (`fallback_cert`) и отдельным Nginx-входом используйте [руководство route12](CHIMERA_ROUTE12.md): сборку `tools/route12d`, шаблоны `nginx-route12*.conf.template` (включая `nginx-route12-fallback.conf.template`), `route12-inbound.json.template` и `route12d.example.json`. Обычная схема ниже описывает базовый Nginx + Xray relay A1/A2.

Рабочий шаблон использует фиксированный серверный буфер и поддерживает сборку Nginx с пакетным возвратом HTTP/2-кредита. На стенде эта сборка снизила медиану потоковых `WINDOW_UPDATE` при отдаче 2 МиБ с 84 до 3 в Clean и со 141 до 3 в LTE (по три прогона); входящие TLS-записи — 16–17. [Полный отчёт Раунда 2.5](CHIMERA_TSPU_BENCH.md#раунд-25-диагностика-http2-flow-control). S1 и S2 в этом шаблоне не используются. В шаблоне заданы явные `types` для HTML/CSS/JS, `map_hash_bucket_size 1024` (нужен для длинных Bearer-токенов) и TLS session cache/tickets.

## 1. Выберите схему и подготовьте сервер

| Схема | Соединения | Когда выбрать |
|---|---|---|
| **A1** | Hray → TLS 1.2/HTTP/2 → Nginx + Xray → REALITY/Vision → конечный узел | Рекомендуемый вариант: меньше исходящих байт на локальном стенде. Если сервер один, Xray может выходить в интернет напрямую. |
| **A2** | Hray → TLS 1.2/HTTP/2 → Nginx + Xray → конечный узел. Внутренний REALITY без Vision начинается в Hray (`dialerProxy`). | Если ретранслятору не следует доверять содержимое внутреннего соединения. Ему по-прежнему видны адрес конечного узла, объём и время передачи. |

Понадобятся Linux `amd64` или `arm64`, домен с DNS-записью `A` на адрес сервера и Nginx **1.29.7 или совместимый**, собранный с HTTP/2, SSL и поддержкой `proxy_http_version 2` для upstream. Откройте TCP/443; локальный порт Xray не публикуйте. Установите `curl` с HTTP/2, `openssl`, `jq`, `envsubst` (пакет `gettext-base` на Debian/Ubuntu), `git` и Go 1.27.3. Создайте HTTPS-сертификат для домена, например `certbot certonly --standalone --key-type ecdsa -d relay.example.net` при доступном TCP/80. Для Nginx нужны полный PEM chain и закрытый ключ. Не запускайте standalone Certbot на уже занятом порту.

## 2. Соберите Nginx и серверный Xray

Для воспроизведения результата W3 используйте отдельный экземпляр Nginx: патч меняет возврат кредита для потоковой обработки HTTP/2-запросов во всём процессе. В штатном Nginx нет директивы, включающей этот порог. Непатченный Nginx совместим с шаблоном, но сокращение `WINDOW_UPDATE` для него не подтверждено.

Шаблон задаёт `http2_body_preread_size` и `client_body_buffer_size` по 1 МиБ; учитывайте этот объём при выборе допустимого числа одновременных запросов.

Из корня Hray, с установленными компилятором C, `make`, заголовками OpenSSL и PCRE2:

```sh
repo="$(pwd)"
work="$(mktemp -d)"
curl -fLS https://nginx.org/download/nginx-1.29.7.tar.gz -o "$work/nginx.tar.gz"
tar -xf "$work/nginx.tar.gz" -C "$work"
(
  cd "$work/nginx-1.29.7"
  patch --batch --fuzz=0 -p1 < "$repo/tools/tspu-bench/nginx-stream-credit-lab.patch"
  ./configure --with-http_v2_module --with-http_ssl_module --without-http_gzip_module
  make -j"$(getconf _NPROCESSORS_ONLN)"
  sudo install -m 0755 objs/nginx /usr/local/bin/nginx-chimera
)
NGINX=/usr/local/bin/nginx-chimera # или путь к непатченному nginx
```

Выполните из корня репозитория Hray на соответствующей платформе (`GOARCH=arm64` для ARM64, `GOARCH=amd64` для x86‑64):

```sh
repo="$(pwd)"
version=v1.260327.1-0.20261109052709-676eaf66f8f0
src="$(go mod download -json "github.com/xtls/xray-core@$version" | jq -er .Dir)"
work="$(mktemp -d)"
cp -a "$src/." "$work/"
chmod -R u+w "$work"
git -C "$work" apply --check "$repo/native/hray-chimera-server-lab.patch"
git -C "$work" apply "$repo/native/hray-chimera-server-lab.patch"
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go -C "$work" build -trimpath -o "$repo/xray-chimera" ./main
sudo install -m 0755 "$repo/xray-chimera" /usr/local/bin/xray-chimera
```

Для однослойного A1 с прямым выходом или роли ретранслятора A2 этой же сборки достаточно. Серверный патч не зависит от приватного HTTP/2-клиента Android. В самостоятельном транспорте `network: "chimera"` сервер сам объединяет крупные ответы в блоки по 16 375 Б с таймером 1 мс, поэтому полные TLS-записи 16 КиБ сохраняются и без переменной окружения; небольшие интерактивные записи проходят сразу. Переменная `HRAY_LAB_COALESCE=1` относится только к устаревшему пути XHTTP (`splithttp`). Xray без патча может обслуживать тот же XHTTP; ориентир без буфера — около 265–267 записей вниз на 2 МиБ в отдельной серии с TLS непосредственно в Xray. Это не парное сравнение под Nginx.

## 3. Сгенерируйте полные конфиги

Ниже используются файлы из [`docs/chimera-relay/`](chimera-relay/): [полный Nginx](chimera-relay/nginx.conf.template), [Xray A1](chimera-relay/relay-a1.json.template) и [Xray A2](chimera-relay/relay-a2.json.template). Подставьте реальный домен и параметры конечного узла. Генерируйте токен и UUID один раз; сохраняйте их при обновлении сервера.

```sh
cd "$repo/docs/chimera-relay"
umask 077
export CHIMERA_HOST=relay.example.net CHIMERA_LISTEN=0.0.0.0:443
export CHIMERA_CERT="/etc/letsencrypt/live/$CHIMERA_HOST/fullchain.pem"
export CHIMERA_KEY="/etc/letsencrypt/live/$CHIMERA_HOST/privkey.pem"
export CHIMERA_WEB_ROOT=/var/www/chimera CHIMERA_BACKEND_PORT=10080
export CHIMERA_HTTP_TOKEN="$(openssl rand -hex 32)"
export CHIMERA_RELAY_UUID="$(/usr/local/bin/xray-chimera uuid)"
export CHIMERA_EDGE_IP=203.0.113.1 CHIMERA_EDGE_PORT=443
export CHIMERA_EDGE_UUID='00000000-0000-4000-8000-000000000001'
export CHIMERA_EDGE_NAME=cover.example.net
export CHIMERA_EDGE_PUBLIC_KEY='REPLACE_WITH_REALITY_PUBLIC_KEY'
export CHIMERA_EDGE_SHORT_ID='0123456789abcdef'

config="$(mktemp -d)"
vars='${CHIMERA_HOST} ${CHIMERA_LISTEN} ${CHIMERA_CERT} ${CHIMERA_KEY} ${CHIMERA_WEB_ROOT} ${CHIMERA_BACKEND_PORT} ${CHIMERA_HTTP_TOKEN} ${CHIMERA_RELAY_UUID} ${CHIMERA_EDGE_IP} ${CHIMERA_EDGE_PORT} ${CHIMERA_EDGE_UUID} ${CHIMERA_EDGE_NAME} ${CHIMERA_EDGE_PUBLIC_KEY} ${CHIMERA_EDGE_SHORT_ID}'
envsubst "$vars" < nginx.conf.template > "$config/nginx.conf"
envsubst "$vars" < relay-a1.json.template > "$config/relay.json" # для A2: relay-a2.json.template
```

Чтобы не отдавать локальные файлы, а редиректить невалидные запросы на страницу указанного сайта (например, `https://max.ru/`), используйте вместо `nginx.conf.template` файл `nginx-redirect.conf.template` и добавьте в список переменных `CHIMERA_REDIRECT_URL`:

```sh
export CHIMERA_REDIRECT_URL=https://max.ru/
vars="${vars} \${CHIMERA_REDIRECT_URL}"
envsubst "$vars" < nginx-redirect.conf.template > "$config/nginx.conf"
```

Для прямого TLS без Nginx то же поведение задаётся полем `chimeraSettings.redirectUrl` в JSON Xray.

Для одного сервера с прямым выходом после генерации A1 замените исходящий узел:

```sh
jq '.outbounds = [{"protocol":"freedom","settings":{}}]' \
  "$config/relay.json" > "$config/direct.json"
mv "$config/direct.json" "$config/relay.json"
```

Разместите `index.html` своего сайта в `$CHIMERA_WEB_ROOT`, доступный на чтение Nginx. Конфиг использует TLS 1.2 с ECDSA AES-128-GCM/ChaCha20, HTTP/2 upstream без буферизации и HTTP/2 DATA на 16 375 Б. TLS, DNS и HTTP authority используют одно имя. Nginx пропускает на loopback только `POST /api/stream/` с ожидаемым Bearer-токеном и удаляет заголовок `Authorization` перед передачей Xray. В A2 Xray ограничивает назначения заданными TCP IP и портом.

Для отдельного тестового экземпляра проверьте и запустите процессы в разных терминалах (либо настройте их в существующем менеджере служб):

```sh
/usr/local/bin/xray-chimera run -test -config "$config/relay.json"
sudo "$NGINX" -t -c "$config/nginx.conf"
HRAY_LAB_COALESCE=1 /usr/local/bin/xray-chimera run -config "$config/relay.json"
```

```sh
sudo "$NGINX" -c /absolute/path/to/generated/nginx.conf
```

Если на TCP/443 уже работает Nginx, добавьте `map` и блок `server` в его секцию `http` и используйте штатный reload вместо запуска второго процесса. Для длительного запуска Xray используйте отдельного непривилегированного пользователя и предоставьте ему доступ только к его конфигу. При обновлении сертификата перезагрузите Nginx.

## 4. Импортируйте клиентский JSON в Hray

Эти команды используют те же переменные, что и при генерации сервера. Полученные файлы содержат учётные данные.

```sh
jq -n --arg name "$CHIMERA_HOST" --arg id "$CHIMERA_RELAY_UUID" \
  --arg token "$CHIMERA_HTTP_TOKEN" '
  {outbounds:[{tag:"relay",protocol:"vless",
    settings:{address:$name,port:443,id:$id,encryption:"none"},
    streamSettings:{network:"xhttp",security:"tls",
      tlsSettings:{serverName:$name,alpn:["h2"]},
      xhttpSettings:{path:"/api/stream/",mode:"stream-one",
        headers:{Authorization:("Bearer "+$token)},
        xmux:{maxConcurrency:"8-16",hMaxRequestTimes:"100-300",hMaxReusableSecs:"300-600"}}}}]}' \
  > "$config/hray-a1.json"
jq --arg ip "$CHIMERA_EDGE_IP" --argjson port "$CHIMERA_EDGE_PORT" \
  --arg id "$CHIMERA_EDGE_UUID" --arg name "$CHIMERA_EDGE_NAME" \
  --arg key "$CHIMERA_EDGE_PUBLIC_KEY" --arg sid "$CHIMERA_EDGE_SHORT_ID" '
  .outbounds |= ([{tag:"edge",protocol:"vless",
    settings:{address:$ip,port:$port,id:$id,encryption:"none"},
    streamSettings:{network:"tcp",security:"reality",
      realitySettings:{serverName:$name,fingerprint:"chrome",password:$key,shortId:$sid},
      sockopt:{dialerProxy:"relay"}}}] + .)' \
  "$config/hray-a1.json" > "$config/hray-a2.json"
```

Импортируйте файл выбранной схемы и переподключитесь. Для legacy XHTTP-профиля с `Authorization: Bearer …` Hray автоматически распознаёт строгий Chimera-ретранслятор и включает TLS 1.2, отпечаток `yandex`, HTTP/2 и `stream-one` — глобальных переключателей в настройках трафика нет. Оставьте TCP-таймаут на `0` для автоматически выбранных 8 с на внешнем сокете Chimera. В A2 не добавляйте `flow` во внутренний узел.

### Отдельный транспорт `chimera` (новый)

Начиная с `1.2.0-chimera.3` в ядре есть самостоятельный транспорт `network: "chimera"`; в `1.2.0-chimera.4` добавлен выбор REALITY-сервера для A2 из уже добавленных узлов через кнопку **REALITY-сервер для A2** в контекстном меню сервера. Он использует те же Nginx-шаблоны; шаблоны `relay-a*-chimera` по умолчанию используют путь `/api/stream/`, а в эталонной публичной конфигурации A2 вынесен на `/api/a2/stream/` (путь должен совпадать в `chimeraSettings.path`, backend и locations Nginx). Транспорт не зависит от `xhttpSettings`: клиент отправляет один потоковый `POST` поверх строгого TLS 1.2 + HTTP/2, а токен передаётся в `chimeraSettings.token` (заголовок `Authorization: Bearer …` добавляет ядро). Для него используйте отдельные шаблоны:

```sh
cd /repo/docs/chimera-relay
# После экспорта переменных CHIMERA_* из шагов выше:
render='${CHIMERA_HOST} ${CHIMERA_HTTP_TOKEN} ${CHIMERA_RELAY_UUID} ${CHIMERA_EDGE_IP} ${CHIMERA_EDGE_PORT} ${CHIMERA_EDGE_UUID} ${CHIMERA_EDGE_NAME} ${CHIMERA_EDGE_PUBLIC_KEY} ${CHIMERA_EDGE_SHORT_ID}'
envsubst "$render" < relay-a1-chimera.json.template > "$config/relay.json" # для A2: relay-a2-chimera.json.template
envsubst "$render" < hray-a1-chimera.json.template > "$config/hray-a1-chimera.json" # для A2: hray-a2-chimera.json.template
```

Импортируйте `hray-a1-chimera.json` или `hray-a2-chimera.json` в Hray. Глобальных переключателей TLS/Chimera/16 КБ в настройках трафика нет: транспорт сам требует `fingerprint: "yandex"`, TLS 1.2 (или TLS 1.3 при `"tls13": true` в `chimeraSettings`) и ALPN `h2`. Для одного сервера с прямым выходом замените в `relay-a1-chimera.json.template` исходящий REALITY-узел на `{"protocol":"freedom","settings":{}}` так же, как показано выше. В A2 внешний `relay` — это `chimera`, а внутренний `edge` остаётся TCP/REALITY без `flow`. Имена в шаблонах клиентских профилей (`Основной`, `Защищённый`) не содержат адреса или технических меток.

Если Xray слушает TLS напрямую (без Nginx), в `tlsSettings` сервера укажите `alpn: ["h2"]`, `minVersion: "1.2"`, `maxVersion: "1.2"` и при необходимости `chimeraSettings.token`: сервер возвращает для HTTP/1.1 и любого другого пути тот же ответ сайта-прикрытия (`404` или настроенный `302` по `redirectUrl`). Тот же listener автоматически обслуживает путь `<path>/16kb/` для `16KB-Breaker` и диагностические `GET <path>/probe/204` и `<path>/probe/64k` (64 КиБ) — только с правильным Bearer-токеном; без токена возвращается обычный ответ сайта. Если перед Xray стоит Nginx, проксируйте эти пути на тот же backend с той же проверкой токена (location уже есть в `nginx.conf.template`). Для максимального сходства с чистым HTTPS предпочтителен шаблон Nginx + Xray: TLS завершает Nginx, поэтому ServerHello, JA4S и порядок шифров совпадают с обычным HTTPS на том же Nginx. Прямой TLS в Xray тоже получает объединение ответа в 16 375 Б, но его TLS/HTTP/2-стек отличается от Nginx. Проверка и выводы — в [сравнении с чистым HTTPS](CHIMERA_HTTPS_COMPARE.md).

Сайт-прикрытие настраивается на конкретном сервере, а не в протоколе. Для прямого TLS на Xray добавьте в `chimeraSettings`:

```json
"webRoot": "/var/www/chimera-cover",
"indexFile": "index.html",
"notFoundFile": "404.html",
"serverHeader": "nginx",
"redirectUrl": "https://max.ru/"
```

`redirectUrl` — необязательный абсолютный `http://`/`https://` URL. Если он задан, вместо локальных файлов и `404` **все** запросы без валидного ключа (`/`, `robots.txt`, неизвестные пути, неверный `Host`, probe/breaker без токена, неверный метод) получают одинаковый `302` с `Location: redirectUrl` и телом Nginx `302 Found`; валидные туннель, probe и breaker продолжают работать. Адрес сайта-прикрытия задаётся только конфигом сервера и не захардкожен в протоколе; `https://max.ru/` в примере можно заменить на любой свой URL. Если `redirectUrl` пуст, работает локальный сайт: `webRoot` — каталог статического сайта, `indexFile` отдаётся на `/` и для каталогов, `notFoundFile` — с кодом 404 для неизвестных путей и отклонённых запросов к `/api/...`, `serverHeader` опционален. Безопасность путей проверяется: выход за `webRoot` и символические ссылки наружу отклоняются, кодированный обход каталогов возвращает `400`. За Nginx локальные поля не нужны — для редиректа используйте [`nginx-redirect.conf.template`](chimera-relay/nginx-redirect.conf.template) с переменной `CHIMERA_REDIRECT_URL`, иначе обычный `nginx.conf.template`. Активное зондирование и проверка ответов описаны в [отдельном отчёте](CHIMERA_ACTIVE_PROBE.md).

По умолчанию для обхода ТСПУ Chimera использует только TLS 1.2 (`"minVersion": "1.2", "maxVersion": "1.2"`). Для «чистого HTTPS» TLS 1.3 включается опционально: на сервере включите `"enableSessionResumption": true` в `tlsSettings`, а в Hray импортируйте профиль с `"chimeraSettings": {..., "tls13": true}` и переподключитесь. Глобального переключателя TLS 1.3 в настройках трафика нет — версия TLS задаётся только профилем подписки. Клиент при этом по-прежнему предлагает TLS 1.2 как fallback и требует `h2`.

Важно для серверной части: строгий TLS 1.2-профиль отправляет браузерный ClientHello, который предлагает TLS 1.3, но клиент затем требует, чтобы сервер выбрал именно TLS 1.2. Поэтому держите для таких профилей **отдельный TLS 1.2-only listener** (в эталонной схеме — порт `443`), а TLS 1.3-профили подключайте к **другому listener** с `ssl_protocols TLSv1.2 TLSv1.3` (в эталонной схеме — `4443`): он принимает оба протокола и выбирает TLS 1.3 для профиля с `"tls13": true`, оставаясь похожим на сайт из белого списка. Для legacy XHTTP-ретранслятора с Bearer-токеном Hray оставляет строгий TLS 1.2.

### Эталонная маскировка под сайты из белого списка (max.ru, vk.ru, vkvideo.ru)

Это конфигурация публичного тестового сервера Hray. Протокол и клиент не содержат адресов сайтов: все домены, их IP и параметры listener задаются только конфигами сервера и профилями подписки.

1. **IP сайтов из белого списка, а не подмена сервера.** Получите IPv4 whitelist-сайтов (`getent ahostsv4 max.ru vk.ru vkvideo.ru`) и используйте их в двух местах: как `target` REALITY edge-сервера и как upstream для Nginx-прикрытия. В SNI и `Host` при этом остаётся доменное имя сайта, которому принадлежит его сертификат. Нельзя подставить чужой IP как адрес VPN-сервера: пакеты уйдут на серверы сайта, а не на ваш; нельзя получить и сертификат на чужой домен. Поэтому эталонная схема использует **свой IP-сертификат Let's Encrypt RSA2048** (`lego --key-type RSA2048 --http --http.webroot /var/www/lego`) и отдельный REALITY-слой, где TLS-рукопожатие заимствуется у реального whitelist-сайта.
2. **Nginx-фронт с реальным сайтом-прикрытием.** Используйте [`nginx-whitelist.conf.template`](chimera-relay/nginx-whitelist.conf.template): порт `443` — строгий TLS 1.2, порт `4443` — `TLSv1.2 TLSv1.3`; для TLS 1.2 включены `ECDHE-RSA-AES128-GCM-SHA256` и `ssl_prefer_server_ciphers on` как у `max.ru`. Все запросы без валидного Bearer-токена (включая неизвестные пути, неверные методы, `Host`, probe/breaker без ключа) **проксируются без изменений** на `https://<IP max.ru>:443` с `Host: max.ru`, `proxy_ssl_name max.ru` и HTTP/2 к upstream. Nginx передаёт upstream-заголовок `Server: kittenx`, поэтому ответы `/`, `robots.txt`, ошибок и тел совпадают с настоящим `max.ru`; локальные файлы-заглушки и `302` не участвуют. Порт `80` снаружи закрыт: HTTP-01 продление сертификата занимает несколько секунд, скрипт продления останавливает `hray-nginx`, запускает `lego` с `--no-random-sleep` и сразу поднимает Nginx обратно. Для долгоживущих Chimera-туннелей обязательно задайте `proxy_read_timeout 86400s`, `proxy_send_timeout 86400s` и `send_timeout 86400s` (уже есть в шаблоне): стандартный тайм-аут Nginx 60 с рвёт idle-поток `POST /api/stream/` и вызывает переподключения/задержки. Для защищённых потоковых locations увеличьте также `client_body_timeout` (в шаблонах установлено `5m` вместо неявных `60s`): он ограничивает паузы между чтениями тела долгого POST независимо от proxy-таймаутов. Закройте старые нестандартные порты (`8443`/`8444` и т.п.), чтобы снаружи оставались только `443`/`4443`.

   ```sh
   cd "$repo/docs/chimera-relay"
   export CHIMERA_HOST='83.141.76.165' CHIMERA_CERT=/etc/lego/certificates/83.141.76.165.crt
   export CHIMERA_KEY=/etc/lego/certificates/83.141.76.165.key
   export CHIMERA_LISTEN_TLS12='0.0.0.0:443' CHIMERA_LISTEN_TLS13='0.0.0.0:4443'
   export CHIMERA_PATH='/api/stream/' CHIMERA_HTTP_TOKEN="$(openssl rand -hex 32)" CHIMERA_BACKEND_PORT=18080
   export CHIMERA_COVER_IP=155.212.204.5 CHIMERA_COVER_HOST=max.ru CHIMERA_COVER_PORT=443
   vars='${CHIMERA_HOST} ${CHIMERA_CERT} ${CHIMERA_KEY} ${CHIMERA_LISTEN_TLS12} ${CHIMERA_LISTEN_TLS13} ${CHIMERA_PATH} ${CHIMERA_HTTP_TOKEN} ${CHIMERA_BACKEND_PORT} ${CHIMERA_COVER_IP} ${CHIMERA_COVER_HOST} ${CHIMERA_COVER_PORT}'
   envsubst "$vars" < nginx-whitelist.conf.template > "$config/nginx.conf"
   ```

   Для A2 укажите `CHIMERA_PATH=/api/a2/stream/` и отдельный `CHIMERA_HTTP_TOKEN`/backend; публичный сервер обслуживает оба пути `/api/stream/` и `/api/a2/stream/` на `443` и `4443` с отдельными токенами.

3. **REALITY edge только на loopback и с целями из белого списка.** Публичный edge-сервер слушает `127.0.0.1:9443` (`max.ru`, target `155.212.204.5:443`), `127.0.0.1:9444` (`vk.ru`, target `87.240.132.72:443`) и `127.0.0.1:9445` (`vkvideo.ru`, target `87.240.129.133:443`). Для каждого входа `serverNames` — домен сайта, `target` — его IPv4:443, ключ/Short ID общие; порт `9443+` больше не публикуется наружу. Убедитесь, что `target` меняется при смене DNS-адресов whitelist-сайта. Исходящий `freedom` A2-ретранслятора (`a2-backend.json`) разрешает только `127.0.0.1` и порты `9443-9445`, всё остальное блокирует. Пример одного входа:

   ```json
   {
     "tag": "edge-vk-in",
     "listen": "127.0.0.1",
     "port": 9444,
     "protocol": "vless",
     "settings": {"clients": [{"id": "<EDGE_UUID>"}], "decryption": "none"},
     "streamSettings": {
       "network": "tcp",
       "security": "reality",
       "realitySettings": {
         "show": false,
         "target": "87.240.132.72:443",
         "xver": 0,
         "serverNames": ["vk.ru"],
         "privateKey": "<EDGE_PRIVATE_KEY>",
         "shortIds": ["<EDGE_SHORT_ID>"]
       }
     }
   }
   ```

   В клиентском A2-профиле внутренний узел указывает `address: "127.0.0.1"`, `port: 9444` (или `9445`) и `realitySettings.serverName: "vk.ru"` (`vkvideo.ru`); трафик к нему идёт через `dialerProxy: "relay"` внутри Chimera-туннеля. Внешний `relay` подключается к `443` для TLS 1.2-профиля или к `4443` для профиля с `"tls13": true`.

4. **Клиентские профили и имена.** В тестовой подписке используются имена `Основной`, `Основной · TLS 1.3`, `Защищённый`, `Защищённый · TLS 1.3` — без IP и технических меток `A1`/`A2`/`Chimera`. Обычные `A1`-профили идут на `443` (TLS 1.2) или `4443` (TLS 1.3); `A2` использует пути `/api/a2/stream/` на тех же портах и внутренний REALITY edge на `127.0.0.1:9444` (`vk.ru`) или `127.0.0.1:9445` (`vkvideo.ru`). Проверка: тело ответа fallback на `443` и `4443` совпадает с `https://max.ru/`, заголовок `Server: kittenx`; `openssl` на `9444`/`9445` через loopback показывает сертификаты `*.vk.ru`/`*.vkvideo.ru`; авторизованные probe `204`/`64k` и breaker `204` работают на обоих портах, все четыре профиля дают `200` через SOCKS.

5. **ICMP и проверка «двусторонний пинг».** Сервисы вроде 2ip.io/privacy определяют туннель, сравнивая RTT из браузера с ICMP-пингом внешнего IP клиента со стороны своего сервера. Чтобы этот тест не видел лишний «прыжок», отключите ответы на ICMP echo на публичном IP:

   ```sh
   cat >/etc/sysctl.d/99-hray-icmp.conf <<'EOF'
   net.ipv4.icmp_echo_ignore_all = 1
   net.ipv6.icmp.echo_ignore_all = 1
   EOF
   sysctl --system
   ```

   После этого `ping` до публичного IP не получает ответа, а тест 2ip «Определение туннеля (двусторонний пинг)» становится зелёным. Это не меняет VPN-протокол и не влияет на TCP-туннели `443`/`4443`, но ломает внешний ping-мониторинг — при необходимости разрешите ICMP только с доверенных адресов через firewall вместо полного `ignore_all`.

Ограничение: без собственного домена и сертификата на него внешний SNI и SAN сертификата на `443`/`4443` всё ещё относятся к IP `83.141.76.165`; это видно пассивному наблюдателю TLS 1.2, хотя HTTP-ответы, порт, версии TLS, набор шифров, ключ сертификата и заголовки приведены к `max.ru`. Чтобы SNI и сертификат тоже были доменом из белого списка, нужен либо собственный домен, указывающий на сервер, либо отдельный транспорт с внешним REALITY-рукопожатием.


## 5. Проверьте установку

```sh
# Должны появиться TLSv1.2, ALPN protocol: h2 и успешная проверка сертификата.
openssl s_client -connect "$CHIMERA_HOST:443" -servername "$CHIMERA_HOST" \
  -verify_hostname "$CHIMERA_HOST" -verify_return_error -tls1_2 -alpn h2 </dev/null

# Принудительное TLS 1.3 на строгом порту 443 должно завершиться ошибкой рукопожатия.
openssl s_client -connect "$CHIMERA_HOST:443" -servername "$CHIMERA_HOST" \
  -tls1_3 -alpn h2 </dev/null

# Для профиля с "tls13": true используйте отдельный порт 4443 (TLS 1.2 + 1.3);
# браузерный ClientHello согласует TLS 1.3.
openssl s_client -connect "$CHIMERA_HOST:4443" -servername "$CHIMERA_HOST" \
  -tls1_3 -alpn h2 </dev/null

curl --http2 --tlsv1.2 --tls-max 1.2 -fsS -o /dev/null \
  -w '%{http_version} %{http_code}\n' "https://$CHIMERA_HOST/"
python3 check-http.py "https://$CHIMERA_HOST"
```

Ожидается `2 200` для `/` и одинаковый `404` для неизвестного пути и `GET`/`POST` к `/api/stream` и `/api/stream/` без токена (при настроенном `redirectUrl` вместо `404` — одинаковый `302` на `Location: redirectUrl`, пример проверки — в [отчёте об активном зондировании](CHIMERA_ACTIVE_PROBE.md)). Скрипт проверяет статус, тело и заголовки (учитывая секундную точность `Date`) и выводит медианы TTFB для сравнения. Если внешний токен верен, но внутренний UUID неверен, VLESS обнаружит это уже после начала двустороннего стрима: идентичный `404` для этого случая не гарантируется.

С активным Hray скачайте через браузер файл 2 МиБ с независимого HTTPS-источника, хеш которого вы знаете. Сравните SHA‑256 сохранённого файла с исходным, например `adb shell sha256sum /sdcard/Download/bench-2m.bin`. Замеры локального стенда см. в [итогах Раунда 2](CHIMERA_LAB.md#итоги-раунда-2).

## Как включить аварийный режим 16KB-Breaker

Для самостоятельного транспорта `network: "chimera"` отдельный backend и отдельный конфиг не нужны: тот же listener уже обслуживает `<path>/16kb/` и диагностические `/probe/*` (см. `relay-a?`-chimera). Включите режим в профиле подписки: `"mode": "chimera-16kb"` в `chimeraSettings`. Для legacy XHTTP-ретранслятора, который использует отдельный loopback-вход, выполните шаги ниже и укажите `"mode": "chimera-16kb"` в `xhttpSettings` профиля. При включённом в профиле режиме Hray сразу обращается к `/16kb/`; без него в standalone-транспорте автоматическая проверка может включить режим только для этого профиля на время сеанса.

1. Из корня репозитория соберите совместимую версию Xray. Для ARM64 замените `linux-amd64` на `linux-arm64`.

   ```sh
   HRAY_BUILD_TARGET=linux-amd64 bash native/build-hray-libxray.sh "$repo/xray-chimera-16kb"
   sudo install -m 0755 "$repo/xray-chimera-16kb" /usr/local/bin/xray-chimera-16kb
   ```

2. Добавьте второй loopback-вход, сохранив исходящий маршрут вашей схемы A1 или A2. Выберите свободный порт, отличный от `CHIMERA_BACKEND_PORT`.

   ```sh
   export CHIMERA_BREAKER_PORT=10081
   jq --argjson port "$CHIMERA_BREAKER_PORT" '
     .inbounds[0] as $base |
     .inbounds += [($base | .port = $port |
       .streamSettings.xhttpSettings.path = "/api/stream/16kb/" |
       .streamSettings.xhttpSettings.mode = "chimera-16kb")]
   ' "$config/relay.json" > "$config/relay-16kb.json"
   /usr/local/bin/xray-chimera-16kb run -test -config "$config/relay-16kb.json"
   ```

3. Из каталога `docs/chimera-relay` подставьте порт в [фрагмент Nginx](chimera-relay/nginx-16kb.conf.template). Вставьте результат в существующий TLS-блок `server`. Фрагмент включает TLS 1.2 Session Tickets и кеш сессий; если соответствующие директивы уже есть в этом блоке, оставьте по одной. Нужны существующий `map $http_authorization` и обработчик `@not_found` из основного шаблона.

   ```sh
   envsubst '${CHIMERA_BREAKER_PORT}' < nginx-16kb.conf.template > "$config/nginx-16kb.snippet"
   sudo "$NGINX" -t -c "$config/nginx.conf"
   ```

4. Перезапустите Xray с новым бинарником и `relay-16kb.json` (с `HRAY_LAB_COALESCE=1` для обычного входа) и перезагрузите Nginx. В профиле подписки legacy XHTTP-ретранслятора укажите `"mode": "chimera-16kb"` в `xhttpSettings` (для standalone `chimera` — в `chimeraSettings`; если Hray уже включил режим автоматически для этого профиля, переподключения через настройки не требуется). Глобального тумблера в настройках трафика нет. При подключении Hray сам добавит `/16kb/` к пути. Проверьте скачивание с известным SHA‑256 сначала с этим профилем, затем с обычным. [Результаты и издержки лабораторного режима](CHIMERA_16KB.md).
