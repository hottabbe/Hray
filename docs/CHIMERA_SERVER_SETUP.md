# Установка ретранслятора Chimera на Linux

Эта инструкция поднимает базовый вход Chimera без `route12d`:
**Hray → TLS 1.2/HTTP/2 → Nginx → h2c на loopback → Xray**.
Nginx проверяет Bearer-токен и убирает `Authorization` перед передачей запроса.
Xray проверяет UUID VLESS. `stream-one` и `chimera-16kb` работают на одном входе.

**Если нужен Route12**, сначала выберите вариант:

- [TLS 1.2 с `h2`](CHIMERA_ROUTE12.md#связка-шаблонов): `full-or-resume`
  или `resume-only` с отдельной выдачей билетов.
- [TLS 1.3 без ALPN](CHIMERA_TLS13_SETUP.md): отдельная пошаговая инструкция
  для A1/A2, включая обновление уже установленного Preview. Вместо Nginx
  на приватном порту TLS принимает Xray.

В текущей рабочей схеме публичный вход обслуживает `route12d`, за ним
стоит приватный Nginx с TLS 1.2/HTTP/2. Отдельный вход Nginx принимает
fallback-профили. В обоих случаях Nginx проверяет Bearer, а Xray — UUID.
См. [Route12](CHIMERA_ROUTE12.md). В его отдельных шаблонах описан и другой
вариант: Nginx передаёт `Authorization` на Xray, где проверяется Bearer.

## 1. Выберите схему

| Схема | Конфиг сервера | Профиль Hray | Куда идёт трафик |
| --- | --- | --- | --- |
| A1 | [relay-a1-chimera](chimera-relay/relay-a1-chimera.json.template) | [hray-a1-chimera](chimera-relay/hray-a1-chimera.json.template) | Ретранслятор выходит в интернет напрямую через `freedom` |
| A2 | [relay-a2-chimera](chimera-relay/relay-a2-chimera.json.template) | [hray-a2-chimera](chimera-relay/hray-a2-chimera.json.template) | Hray открывает REALITY без Vision через `dialerProxy` |

Для A1 отдельный сервер REALITY не нужен. Каскад REALITY/Vision на стороне
ретранслятора встречается в старых стендовых материалах. Для A2 укажите IP и
порт конечного узла, доступные **с ретранслятора**. Шаблон A2 разрешает только
этот адрес и порт по TCP.

Понадобятся Linux `amd64` или `arm64`, домен с DNS-записью на сервер,
действующий **ECDSA**-сертификат для этого имени и каталог сайта с `index.html`.
В базовом шаблоне разрешены ECDSA-шифры TLS 1.2. Публичный вход — TCP 443,
а вход Xray остаётся на `127.0.0.1`. Для команд ниже нужны Bash, `envsubst`
из gettext, OpenSSL, `jq` и curl с поддержкой HTTP/2.

## 2. Соберите ядро

Hray использует [XRustCore](https://github.com/hottabbe/Xray-core/tree/rust) —
Rust-ядро с встроенными расширениями Hray. Go и `protoc` не нужны. Установите
[Rust 1.101+ и системный C-компилятор/линкер](https://github.com/hottabbe/Xray-core/blob/rust/rust/README.md#сборка-и-упаковка),
затем из корня Hray выполните:

```sh
repo="$PWD"
work="$PWD/hray-xrustcore"
mkdir -p "$work"
git clone --branch rust https://github.com/hottabbe/Xray-core.git "$work/src"
git -C "$work/src" checkout 0c7f062199ce9a018f5c182747ad8c9bb35b46f9
(cd "$work/src/rust" && cargo build --locked --release -p xrustcore-cli --bin xrustcore)
sudo install -m 0755 "$work/src/rust/target/release/xrustcore" /usr/local/bin/xrustcore
XRAY=/usr/local/bin/xrustcore
```

Для Linux arm64 соберите нативной ARM64-машине или кросс-компиляцией по
[инструкции XRustCore](https://github.com/hottabbe/Xray-core/blob/rust/rust/README.md#сборка-и-упаковка).
Ревизия `0c7f0621` (XRustCore 0.2.0) соответствует AAR в [`native/README.md`](../native/README.md).
Штатный upstream Xray-core не регистрирует `network: "chimera"`.
Если `run -test` сообщает `unknown transport protocol: chimera` или похожую
ошибку, проверьте путь к бинарнику, включая путь в конфигурации службы.

Нужен Nginx с `http_ssl`, `http_v2` и **`proxy_http_version 2` для upstream**.
Обычная поддержка HTTP/2 на внешнем порту недостаточна. Проверено на 1.29.7.
Если подходящий Nginx уже установлен, задайте `NGINX` равным пути к нему.
Иначе соберите его с заголовками OpenSSL, PCRE2 и zlib:

```sh
curl -fsSL https://nginx.org/download/nginx-1.29.7.tar.gz -o "$work/nginx.tar.gz"
tar -xf "$work/nginx.tar.gz" -C "$work"
(
  cd "$work/nginx-1.29.7"
  ./configure --prefix=/usr/local/nginx-chimera --with-http_ssl_module --with-http_v2_module
  make -j2
  sudo make install
)
NGINX=/usr/local/nginx-chimera/sbin/nginx
```

[Экспериментальный патч Nginx](../tools/tspu-bench/nginx-stream-credit-lab.patch)
нужен только для отдельного теста `http2_batch_window_update`.

## 3. Сгенерируйте серверный и клиентский JSON

Продолжайте в той же оболочке. Замените данные сайта. UUID и токен
ретранслятора сгенерируйте один раз и сохраните при обновлении. Используйте
один и тот же `scheme` для обоих JSON. Параметры `CHIMERA_EDGE_*` нужны
только для A2.

```sh
cd "$repo/docs/chimera-relay"
umask 077
config="$work/config"
mkdir -p "$config"
scheme=a1  # a1 или a2

export CHIMERA_HOST=relay.example.net CHIMERA_LISTEN=0.0.0.0:443
export CHIMERA_CERT=/etc/letsencrypt/live/relay.example.net/fullchain.pem
export CHIMERA_KEY=/etc/letsencrypt/live/relay.example.net/privkey.pem
export CHIMERA_WEB_ROOT=/var/www/chimera CHIMERA_BACKEND_PORT=10080
export CHIMERA_HTTP_TOKEN="$(openssl rand -hex 32)"
export CHIMERA_RELAY_UUID="$("$XRAY" uuid)"

vars='${CHIMERA_HOST} ${CHIMERA_LISTEN} ${CHIMERA_CERT} ${CHIMERA_KEY} ${CHIMERA_WEB_ROOT} ${CHIMERA_BACKEND_PORT} ${CHIMERA_HTTP_TOKEN} ${CHIMERA_RELAY_UUID}'
if [ "$scheme" = a2 ]; then
  export CHIMERA_EDGE_IP=192.0.2.10 CHIMERA_EDGE_PORT=443
  export CHIMERA_EDGE_UUID=00000000-0000-4000-8000-000000000001
  export CHIMERA_EDGE_NAME=edge.example.net
  export CHIMERA_EDGE_PUBLIC_KEY='REPLACE_WITH_REALITY_PUBLIC_KEY'
  export CHIMERA_EDGE_SHORT_ID=0123456789abcdef
  vars+=' ${CHIMERA_EDGE_IP} ${CHIMERA_EDGE_PORT} ${CHIMERA_EDGE_UUID} ${CHIMERA_EDGE_NAME} ${CHIMERA_EDGE_PUBLIC_KEY} ${CHIMERA_EDGE_SHORT_ID}'
fi
envsubst "$vars" < nginx.conf.template > "$config/nginx.conf"
envsubst "$vars" < "relay-$scheme-chimera.json.template" > "$config/relay.json"
envsubst "$vars" < "hray-$scheme-chimera.json.template" > "$config/hray-$scheme-chimera.json"
```

`envsubst` получает список переменных, чтобы сохранить `$http_host`,
`$request_method` и другие переменные Nginx. В базовых шаблонах путь
фиксирован: `/api/stream/`. При изменении пути обновите оба JSON и все
соответствующие `location` Nginx, включая `16kb/` и `probe/`.

**A2:** адрес и порт в `firewall` должны совпадать с адресом и портом
первого узла в профиле. У него нет `flow`, а `sockopt.dialerProxy`
указывает на тег внешнего узла. Для IPv6 в `firewall.ip` укажите адрес
без квадратных скобок.

## 4. Проверьте конфиги и запустите

```sh
"$XRAY" run -test -config "$config/relay.json"
jq -e '.outbounds[] | select(.streamSettings.network == "chimera")' \
  "$config/hray-$scheme-chimera.json" >/dev/null
sudo "$NGINX" -t -c "$config/nginx.conf"
```

Для отдельного тестового экземпляра, когда порт 443 свободен:

```sh
sudo "$NGINX" -c "$config/nginx.conf" -g "pid $config/nginx.pid;"
"$XRAY" run -config "$config/relay.json"
```

Вторая команда остаётся на переднем плане. После остановки тестового Xray
завершите тестовый Nginx командой
`sudo "$NGINX" -c "$config/nginx.conf" -g "pid $config/nginx.pid;" -s quit`.
Для постоянного запуска перенесите конфиги из временного каталога в
каталоги служб с доступом только для нужных пользователей. В Hray
импортируйте **только** `hray-a1-chimera.json` или `hray-a2-chimera.json`.
Держите конфиги вне корня сайта.

При обновлении действующего ретранслятора не генерируйте профили заново.
Сохраните прежний бинарник и проверьте каждый текущий серверный JSON командой
`run -test -config` **новым** бинарником до замены. После перезапуска
проверьте передачу данных со старого и нового клиента через используемые
входы A1/A2. Обновление ядра не требует менять токены, UUID или конфиг Nginx.

[Пресеты «Чат» и «Лента»](CHIMERA.md#профили-трафика) выбираются на клиенте.
На этом входе служебное соединение использует HTTP/2 PING до Nginx. Для него
не нужен новый `location`. Замена только Xray за Nginx не включает обмен
46/32 Б: он требует завершения TLS на входе `tls13Tunnel`.

## 5. Проверьте подключение

```sh
openssl s_client -connect "$CHIMERA_HOST:443" -servername "$CHIMERA_HOST" \
  -verify_hostname "$CHIMERA_HOST" -verify_return_error -tls1_2 -alpn h2 </dev/null
python3 check-http.py "https://$CHIMERA_HOST"
```

Ожидаются TLS 1.2, `ALPN protocol: h2` и успешная проверка сертификата.
`check-http.py` проверяет базовый шаблон с локальным сайтом: `/` возвращает
`200`, неизвестный путь и запрос к пути туннеля без токена — одинаковый
`404`. Для частного CA передайте `--ca /путь/к/ca.pem`. Проверка не
предназначена для конфигураций с редиректом или обратным прокси.

Подключите профиль и проверьте передачу данных и `chimera=A1` либо
`chimera=A2` в [журнале](NETWORK_COMPATIBILITY.md#диагностика-chimera).
Если токен верный, но UUID ошибочный, поток может
закрыться уже после начала HTTP-ответа: UUID проверяет Xray после Nginx.

## Как включить аварийный режим 16KB-Breaker

В `streamSettings.chimeraSettings` внешнего узла **клиента** задайте
`"mode": "chimera-16kb"`. Базовый путь оставьте прежним. Тот же Xray
обслуживает короткие запросы, потоковый POST и диагностику. Отдельный
порт не требуется. [Автоматическая проверка и ограничения](CHIMERA_16KB.md).

## Другие варианты TLS и HTTP

- **Route12 с TLS 1.3 без ALPN.** Для `direct: "tls13-full"` направьте `local`
  прямо на [отдельный TLS-вход Xray](CHIMERA_ROUTE12.md#tls13-full).
  Обычный HTTP-вход Nginx для него не подходит.
- **TLS 1.3 с `h2` без Route12.** Для профиля с `chimeraSettings.tls13: true` разрешите на
  соответствующем порту `TLSv1.2 TLSv1.3`. Строгие профили направляйте на
  отдельный вход только с TLS 1.2. Порт внешнего узла в JSON должен совпадать
  с портом Nginx. Ограничение относится только к внешнему соединению.
- **Редирект.** Вместо локальных файлов можно использовать
  [nginx-redirect.conf.template](chimera-relay/nginx-redirect.conf.template).
  Задайте `CHIMERA_REDIRECT_URL` и добавьте `' ${CHIMERA_REDIRECT_URL}'`
  к `vars` перед подстановкой. Без авторизации сервер вернёт `302`.
- **Прямой TLS на Xray.** В этом случае TLS завершает сам Xray.
  На серверном inbound задайте `security: "tls"`, сертификат и ключ
  в `tlsSettings.certificates`, `alpn: ["h2"]`, `minVersion` и `maxVersion`
  равными `"1.2"` и **непустой `chimeraSettings.token`**. Для билетов
  включите `enableSessionResumption`. Настройте `listen` и `port` под схему.
  `webRoot`, `indexFile`, `notFoundFile`, `serverHeader` задают локальный сайт;
  `redirectUrl` имеет приоритет. Эти поля относятся к серверу.

### Обратный прокси

[nginx-whitelist.conf.template](chimera-relay/nginx-whitelist.conf.template)
задаёт два TLS-входа и отдельный HTTPS-сайт для остальных запросов. Заполните
`CHIMERA_LISTEN_TLS12`, `CHIMERA_LISTEN_TLS13`, `CHIMERA_PATH` с завершающим `/`,
`CHIMERA_COVER_IP`, `CHIMERA_COVER_HOST`, `CHIMERA_COVER_PORT` и общие поля
сертификата, токена и backend из шага 3. Добавьте эти переменные к списку `vars`.

Nginx завершает клиентский TLS и открывает второе TLS-соединение к сайту.
Он задаёт `Host` и SNI из `CHIMERA_COVER_HOST`, проверяет сертификат сайта
и удаляет `Authorization`. В [гостевой ветке Route12](CHIMERA_ROUTE12.md#гостевая-ветка)
TLS устанавливается напрямую между клиентом и `target`.
