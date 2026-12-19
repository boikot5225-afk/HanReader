#!/bin/bash
# Ubuntu 24.04, existing managed 0.47 gateway. Install once, never replace the encryption key.
set +x
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID == 0 ]] || { echo "Запусти от root на VPS"; exit 1; }
cd "$(dirname "$0")/../.."
exec 9>/run/amauta-https.lock
flock -n 9
site=/etc/nginx/sites-enabled/zz-amauta.conf
route=/etc/nginx/snippets/amauta-gateway.conf
zone=/etc/nginx/conf.d/amauta-cloud.conf
config=/etc/amauta-gateway
root=/opt/amauta-cloud
unit=/etc/systemd/system
ctl=/usr/local/sbin/amauta-cloud
host=amauta.saintjust.space
old=amauta-gateway
state=/var/lib/amauta-gateway
user=amauta-gateway
if systemctl is-active --quiet amauta-cloud; then
    echo 'Облако уже запущено. Для входа выполни amauta-cloud login'
    exit 0
fi
[[ ! -e $unit/amauta-cloud.service && ! -e $zone && ! -e $ctl ]] || { echo 'Есть предыдущая установка, проверь её вручную'; exit 1; }
grep -Fq "include $route;" "$site"
grep -Fq '127.0.0.1:18766' "$route"
systemctl is-active --quiet "$old"
systemctl is-active --quiet amauta-voice.socket
nginx -t
[[ -s $config/deepseek && -s /etc/amauta-kokoro/token && -s $state/devices.sqlite3 ]]
[[ $(df -Pm /var | awk 'END {print $4}') -gt 4096 ]] || { echo 'Нужно более 4 ГиБ свободного места'; exit 1; }
exec 8<>/dev/tty
read -rp 'Почта владельца Amauta: ' email <&8
[[ $email =~ ^[A-Za-z0-9._+%-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,63}$ ]]
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l
apt-get update -qq
apt-get install -y --no-install-recommends postgresql python3-venv
systemctl start postgresql
install -d -m755 "$root"
install -m644 server/{gateway.py,cloud.py,cloud.sql,admin.html,cloud-requirements.txt} "$root/"
(
    umask 022
    python3 -m venv "$root/venv"
    "$root/venv/bin/pip" install --disable-pip-version-check --no-cache-dir --only-binary=:all: -r "$root/cloud-requirements.txt"
    "$root/venv/bin/pip" check
)
cd /
pg() { runuser -u postgres -- psql -XAt -v ON_ERROR_STOP=1 -d postgres -c "$1"; }
if [[ $(pg "select 1 from pg_roles where rolname='amauta-gateway'") != 1 ]]; then
    runuser -u postgres -- createuser -S -D -R "$user"
fi
if [[ $(pg "select 1 from pg_database where datname='amauta'") == 1 ]]; then
    [[ -s $config/cloud-key && $(pg "select pg_get_userbyid(datdba) from pg_database where datname='amauta'") == "$user" ]] || exit 1
else
    if [[ ! -e $config/cloud-key ]]; then openssl rand -hex 32 >"$config/cloud-key"; fi
    runuser -u postgres -- createdb -O "$user" amauta
fi
grep -Eq '^[0-9a-f]{64}$' "$config/cloud-key"
chmod 600 "$config/cloud-key"
sql() { runuser -u "$user" -- psql -XAt -v ON_ERROR_STOP=1 -d amauta -c "$1"; }
[[ $(sql 'select current_user') == "$user" ]]
if [[ ! -e $config/cloud.env ]]; then
    printf 'GOOGLE_CLIENT_ID=\nSMTP_HOST=\nSMTP_FROM=\nSMTP_USER=\nSMTP_PORT=465\n' >"$config/cloud.env"
fi
for name in smtp-password cf-token cf-account; do
    if [[ ! -e $config/$name ]]; then touch "$config/$name"; fi
done
backup=$(mktemp -d /root/amauta-pre48.XXXXXXXX)
cp -a "$route" "$backup/route"
cp -a /usr/local/sbin/amauta-ctl "$backup/legacy-ctl"
runuser -u "$user" -- pg_dump -Fc amauta >"$backup/before.dump"
printf 'До установки: %s\n' "$backup"
rollback() {
    result=$?
    trap - EXIT
    set +e
    systemctl disable --now amauta-maintenance.timer amauta-cloud.service
    cp -a "$backup/route" "$route"
    cp -a "$backup/legacy-ctl" /usr/local/sbin/amauta-ctl
    rm -f "$zone" "$unit/amauta-cloud.service" "$unit"/amauta-maintenance.{service,timer} "$ctl"
    systemctl daemon-reload
    systemctl enable --now "$old"
    nginx -t && systemctl reload nginx
    echo 'Возвращён предыдущий шлюз. PostgreSQL и ключ сохранены. Проверь состояние nginx и amauta-gateway.'
    exit "$result"
}
trap rollback EXIT
cat >"$ctl" <<'CLI'
#!/bin/bash
set -euo pipefail
[[ $EUID == 0 ]]
if [[ ${1:-} == providers ]]; then
    set +x
    umask 077
    cd /etc/amauta-gateway
    read -rp 'Cloudflare Account ID (Enter — оставить как есть): ' account
    if [[ -n $account ]]; then
        [[ $account =~ ^[A-Za-z0-9]{16,64}$ ]]
        read -rsp 'Токен Cloudflare Workers AI: ' value
        echo
        [[ -n $value ]]
        printf '%s' "$value" >cf-token
        printf '%s' "$account" >cf-account
        unset value
    fi
    read -rsp 'Пароль SMTP (Enter — оставить как есть): ' password
    echo
    if [[ -n $password ]]; then printf '%s' "$password" >smtp-password; fi
    unset password
    systemctl restart amauta-cloud
    echo 'Проверь /v1/cloud. Адрес почтового сервера и Google Client ID задаются в cloud.env.'
    exit
fi
case ${1:-} in init|owner|migrate|reset|login|prune) ;; *) echo 'amauta-cloud login | reset EMAIL | prune | providers'; exit 1 ;; esac
exec systemd-run --pipe --quiet --wait --collect -p User=amauta-gateway -p WorkingDirectory=/opt/amauta-cloud \
    -p LoadCredential=cloud-key:/etc/amauta-gateway/cloud-key -p NoNewPrivileges=yes \
    /opt/amauta-cloud/venv/bin/python -B /opt/amauta-cloud/cloud.py "$@"
CLI
chmod 700 "$ctl"
"$ctl" init
if [[ $(sql "select count(*) from profiles where role='owner'") == 0 ]]; then
    echo 'Сохрани следующий секрет в аутентификаторе. Не присылай код или снимок экрана.'
    "$ctl" owner "$email" >&8
else
    [[ $(sql "select email from profiles where role='owner'") == "${email,,}" ]]
fi
cat > "$unit/amauta-cloud.service" <<'UNIT'
[Unit]
Description=Amauta private cloud
After=network.target postgresql.service amauta-voice.socket
Wants=postgresql.service amauta-voice.socket
[Service]
User=amauta-gateway
WorkingDirectory=/opt/amauta-cloud
EnvironmentFile=/etc/amauta-gateway/cloud.env
LoadCredential=deepseek:/etc/amauta-gateway/deepseek
LoadCredential=voice:/etc/amauta-kokoro/token
LoadCredential=cloud-key:/etc/amauta-gateway/cloud-key
LoadCredential=smtp-password:/etc/amauta-gateway/smtp-password
LoadCredential=cf-token:/etc/amauta-gateway/cf-token
LoadCredential=cf-account:/etc/amauta-gateway/cf-account
ExecStart=/opt/amauta-cloud/venv/bin/python -B -m uvicorn cloud:app --host 127.0.0.1 --port 18767 --workers 1 --no-access-log --no-proxy-headers --limit-concurrency 24
Restart=on-failure
RestartSec=4s
LimitCORE=0
UMask=0077
MemoryMax=384M
TasksMax=64
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
[Install]
WantedBy=multi-user.target
UNIT
install -d -m700 /var/backups/amauta
cat > "$root/dump.sh" <<'DUMP'
#!/bin/bash
set -euo pipefail
umask 077
cd /var/backups/amauta
dbsize=$(runuser -u amauta-gateway -- psql -XAt -d amauta -c 'select pg_database_size(current_database())')
free=$(df -B1 . | awk 'END {print $4}')
(( free > dbsize + 2147483648 )) || { echo 'Not enough space for local Amauta dump'; exit 1; }
tmp=$(mktemp .pg-XXXXXXXX)
trap 'rm -f -- "$tmp"' EXIT
runuser -u amauta-gateway -- pg_dump --no-owner -Fc -Z0 amauta >"$tmp"
pg_restore -l "$tmp" >/dev/null
mv "$tmp" "amauta-$(date -u +%F).dump"
find . -maxdepth 1 -name 'amauta-????-??-??.dump' -type f -mtime +1 -delete
DUMP
chmod 700 "$root/dump.sh"
cat > "$unit/amauta-maintenance.service" <<'UNIT'
[Unit]
Description=Amauta cloud daily retention
After=postgresql.service
[Service]
Type=oneshot
User=amauta-gateway
WorkingDirectory=/opt/amauta-cloud
LoadCredential=cloud-key:/etc/amauta-gateway/cloud-key
ExecStart=/opt/amauta-cloud/venv/bin/python -B cloud.py prune
ExecStart=+/bin/bash /opt/amauta-cloud/dump.sh
ReadWritePaths=/var/backups/amauta
UMask=0077
NoNewPrivileges=yes
ProtectSystem=strict
UNIT
cat > "$unit/amauta-maintenance.timer" <<'UNIT'
[Timer]
OnCalendar=*-*-* 03:30:00
Persistent=true
[Install]
WantedBy=timers.target
UNIT
chmod 644 "$unit"/amauta-{cloud.service,maintenance.service,maintenance.timer}
cat >"$zone" <<'NGINX'
limit_req_zone $binary_remote_addr zone=amauta_login:1m rate=10r/m;
NGINX
cat >"$route" <<'NGINX'
    location ~ ^/(admin|v1/[a-z0-9/_-]+)$ {
        location ~ ^/v1/(email|login|pair)$ {
            limit_req zone=amauta_login burst=6 nodelay;
            limit_req_status 429;
            proxy_pass http://127.0.0.1:18767;
        }
        access_log off;
        client_max_body_size 2m;
        client_body_buffer_size 2m;
        client_body_timeout 30s;
        proxy_pass http://127.0.0.1:18767;
        proxy_pass_request_headers off;
        proxy_set_header Host localhost;
        proxy_set_header Authorization $http_authorization;
        proxy_set_header Content-Type $http_content_type;
        proxy_connect_timeout 3s;
        proxy_read_timeout 165s;
        proxy_next_upstream off;
        proxy_cache off;
        proxy_buffering off;
    }
NGINX
nginx -t
systemctl daemon-reload
systemctl stop "$old"
cp -a "$state"/devices.sqlite3* "$backup/"
"$ctl" migrate
systemctl enable --now amauta-cloud.service amauta-maintenance.timer
for attempt in {1..20}; do
    if curl -fsS --max-time 3 http://127.0.0.1:18767/v1/cloud 2>/dev/null | grep -q '0.48.0'; then break; fi
    sleep 1
done
curl -fsS --max-time 5 http://127.0.0.1:18767/v1/cloud | grep -q '0.48.0'
systemctl reload nginx
sleep 1
probe() { curl --noproxy '*' --resolve "$host:443:127.0.0.1" --max-time 8 -sS "$@"; }
probe -f "https://$host/v1/cloud" | grep -q '0.48.0'
probe -f "https://$host/admin" | grep -q 'Amauta'
[[ $(probe -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -d '{}' "https://$host/v1/pair") == 401 ]]
systemctl disable "$old"
printf '#!/bin/bash\necho "Use https://amauta.saintjust.space/admin and amauta-cloud login"\n' >/usr/local/sbin/amauta-ctl
trap - EXIT
echo 'Amauta Cloud 0.48.0 работает. Открой https://amauta.saintjust.space/admin'
echo 'Введи почту, следующий код и текущий код аутентификатора. Не показывай их в чате.'
"$ctl" login >&8
