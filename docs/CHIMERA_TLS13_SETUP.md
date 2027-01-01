# Route12 с TLS 1.3 без ALPN: установка и обновление

`tls13-full` — отдельный вход для [Chimera A1 или A2](CHIMERA.md#схемы-подключения).
Клиент проверяет сертификат Xray. Диспетчер `route12d` передаёт TCP на
приватный TLS-порт Xray или на отдельный HTTPS-сервис `target`.
На приватном участке Nginx не нужен.

## Что обновлять

| Что уже работает | Действия |
| --- | --- |
| Chimera с `h2`, в том числе Route12 с TLS 1.2 | Для выбора «Чат» и «Лента» достаточно нового клиента. Служебная проверка — HTTP/2 PING на отдельном соединении. |
| Нужны TLS 1.3 без ALPN и обмен 46/32 Б | Поднимите вход по инструкции ниже и импортируйте новый клиентский JSON. Существующий вход можно оставить для старых клиентов. |
| Уже развёрнут `tls13-full` из предыдущего Preview | Обновите Xray на ретрансляторе и клиент. Совместимый `route12d`, конфиги, сертификаты и порт подходят прежние. Повторно генерировать секреты не нужно. |

Проверяйте ревизию ядра: XRustCore сохраняет совместимость с
**Xray-core 26.12.22**, но одинаковый номер совместимости у разных сборок
ещё не означает одинаковую поддержку Chimera. Используйте XRustCore из ветки
`rust` (закреплённая ревизия — в [`native/README.md`](../native/README.md)).
APK `v1.2.4` и более ранние предшествуют этим изменениям;
[как собрать текущую версию](../README.md#сборка).

## 1. Подготовьте новый вход

Пример создаёт **отдельный экземпляр** на свободном публичном порту `8443`
и приватном `127.0.0.1:18443`. Для добавления маршрута в уже работающий
диспетчер вместо второго процесса используйте [отдельный SNI](CHIMERA_ROUTE12.md#tls13-full)
и перенесите в `routes` только новую запись. В профиле Hray укажите реальный
публичный порт диспетчера.

Нужны DNS-имя, сертификат с полной цепочкой и доступный Xray файл ключа.
`CHIMERA_PUBLIC_TARGET` — адрес вашего HTTPS-сервиса, который принимает это
SNI. Он должен отличаться от адреса, на котором слушает диспетчер.

Выполните из корня репозитория в Bash на Linux `amd64` или `arm64`.
Нужны Rust 1.101+ с системным C-компилятором/линкером (см.
[сборку XRustCore](https://github.com/hottabbe/Xray-core/blob/rust/rust/README.md#сборка-и-упаковка)),
`jq`, `envsubst` из gettext и OpenSSL. Если оба бинарника уже собраны,
положите их в `$work` под именами `xrustcore` и `route12d` и пропустите
блок сборки.

```bash
set -euo pipefail
umask 077
work=$(mktemp -d "$HOME/hray-tls13.XXXXXXXX")
config="$work/config"
mkdir "$config"
git clone --branch rust https://github.com/hottabbe/Xray-core.git "$work/src"
git -C "$work/src" checkout aaea6f26b544dfd565297df45ad4db09eb2f85d2
(cd "$work/src/rust" && cargo build --locked --release -p xrustcore-cli --bin xrustcore)
(cd "$work/src/rust" && cargo build --locked --release -p xrustcore-route12d --bin route12d)
install -m 0755 "$work/src/rust/target/release/xrustcore" "$work/xrustcore"
install -m 0755 "$work/src/rust/target/release/route12d" "$work/route12d"
```

## 2. Заполните переменные

Продолжайте в той же оболочке. Замените примеры адресов и путей.
`CHIMERA_HOST` задаёт SNI, имя сертификата и HTTP-имя. Для нового входа
ключ Route12, Bearer и UUID создаются независимо. Пустой список пинов
оставляет обычную проверку цепочки и имени. Если нужны дополнительные
пины, [укажите их как JSON-строки](CHIMERA_ROUTE12.md#связка-шаблонов).

```bash
scheme=a1  # a1 или a2
export CHIMERA_HOST=relay.example.net CHIMERA_PUBLIC_PORT=8443
export CHIMERA_PUBLIC_TARGET=192.0.2.20:443 CHIMERA_BACKEND_PORT=18443
export CHIMERA_CERT=/etc/letsencrypt/live/relay.example.net/fullchain.pem
export CHIMERA_KEY=/etc/letsencrypt/live/relay.example.net/privkey.pem
export CHIMERA_PATH=/api/stream/ CHIMERA_ROUTE_PINS=''
export CHIMERA_ROUTE_KEY="$(openssl rand -hex 32)"
export CHIMERA_HTTP_TOKEN="$(openssl rand -hex 32)"
export CHIMERA_RELAY_UUID="$("$work/xrustcore" uuid)"
```

Для **A2** задайте также параметры уже работающего TCP/REALITY без Vision.
Укажите его настоящий UUID, публичный ключ и Short ID. В A1 этот шаг пропустите.

```bash
export CHIMERA_EDGE_IP=192.0.2.10 CHIMERA_EDGE_PORT=443
export CHIMERA_EDGE_NAME=edge.example.net
export CHIMERA_EDGE_UUID='REPLACE_WITH_EDGE_UUID'
export CHIMERA_EDGE_PUBLIC_KEY='REPLACE_WITH_REALITY_PUBLIC_KEY'
export CHIMERA_EDGE_SHORT_ID='REPLACE_WITH_SHORT_ID'
```

## 3. Соберите конфиги из шаблонов

Команды заменяют вход в [серверном шаблоне A1 или A2](chimera-relay/README.md).
В A1 сохраняется прямой выход, в A2 — разрешение только на TCP к конечному
узлу. На клиенте A2 заменяется только `relay`, на который ссылается `dialerProxy`.

```bash
cd docs/chimera-relay
envsubst < route12d-tls13.json.template > "$config/route12d.json"
envsubst < route12-tls13-inbound.json.template > "$config/inbound.json"
envsubst < hray-route12-tls13.json.template > "$config/outer.json"
envsubst < "relay-$scheme-chimera.json.template" |
  jq --slurpfile inbound "$config/inbound.json" '.inbounds = $inbound' > "$config/relay.json"
if [ "$scheme" = a2 ]; then
  envsubst < hray-a2-chimera.json.template |
    jq --slurpfile outer "$config/outer.json" \
      '(.outbounds[] | select(.tag == "relay")) = ($outer[0].outbounds[0] + {tag:"relay"})' \
      > "$config/hray.json"
else
  cp "$config/outer.json" "$config/hray.json"
fi
```

## 4. Проверьте и запустите

```bash
"$work/route12d" -check -config "$config/route12d.json"
"$work/xrustcore" run -test -config "$config/relay.json"
jq -e '.outbounds[] | select(.streamSettings.network == "chimera") |
  .streamSettings.chimeraSettings.route12.direct == "tls13-full"' "$config/hray.json" >/dev/null
printf 'Каталог запуска: %s\n' "$work"
```

Из выведенного каталога запустите в двух терминалах сначала
`./xrustcore run -config config/relay.json`, затем `./route12d -config config/route12d.json`.
В Hray передайте по защищённому каналу **только `config/hray.json`**.
`outer.json` и `inbound.json` — промежуточные файлы. Все JSON содержат секреты.

Шаблон выбирает `max-chat`. Для проверки подключитесь, откройте сайт через
туннель и проверьте передачу данных. В [журнале](NETWORK_COMPATIBILITY.md#диагностика-chimera)
должны быть нужный режим A1/A2, `chimera_tls13_full=true` и выбранный пресет.
При `chimera_breaker=false` совместимые сборки выполняют
[служебный обмен](CHIMERA_ROUTE12.md#служебное-соединение) сразу и каждые 29 с.
Обычный HTTPS-запрос к публичному порту проверяет гостевую ветку `target`.

При обновлении существующего входа проверьте **его текущие** конфиги новыми
бинарниками до перезапуска. Сохраните прежние бинарники и конфиги для отката.
Смена пресета на «Стандартный» отключает служебный обмен, но оставляет тот же
TLS-маршрут. Для возврата к TLS 1.2 выберите профиль прежнего входа.
