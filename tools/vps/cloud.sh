#!/bin/bash
# Amauta 0.47.1, Ubuntu 24.04. The caller supplies the pinned gateway and voice adapter.
set +x
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID == 0 ]] || { echo 'Run as root on the VPS'; exit 1; }
cd "$(dirname "$0")/../.."
site=/etc/nginx/sites-enabled/zz-amauta.conf
snippet=/etc/nginx/snippets/amauta-gateway.conf
app=/usr/local/share/amauta-gateway.py
ctl=/usr/local/sbin/amauta-ctl
unit=/etc/systemd/system/amauta-gateway.service
key=/etc/amauta-gateway/deepseek
user=amauta-gateway
state=/var/lib/amauta-gateway
socket=amauta-voice.socket
gateway=amauta-gateway.service
exec 9>/run/amauta-https.lock
flock -n 9 || { echo 'Another Amauta installer is running'; exit 1; }
[[ -f $site && ! -L $site && -s server/gateway.py && -s tools/kokoro/serve.sh ]] &&
    grep -Fxq '# Managed Amauta HTTPS v1' "$site" || { echo 'Expected managed Amauta HTTPS site and complete installer'; exit 1; }
nginx -t
systemctl is-active --quiet nginx
if systemctl is-active --quiet kokoro-lab.service; then echo 'Kokoro benchmark busy'; exit 1; fi
if [[ ! -s /var/lib/kokoro-lab/model.onnx ]]; then echo 'Kokoro FP32 is missing'; exit 1; fi
# Never prompt for a key on standard input. The installer may itself be delivered by a pipe.
exec 8<>/dev/tty
work=$(mktemp -d /run/amauta-install.XXXXXXXX)
changed=no
files=("$site" "$snippet" "$app" "$ctl" "$unit" "$key" /etc/amauta-kokoro/token
       /usr/local/share/amauta-voice.py /etc/systemd/system/amauta-voice.{socket,service})
declare -A active enabled
for name in "$gateway" "$socket" amauta-voice.service; do
    active[$name]=$(systemctl is-active "$name" || true)
    enabled[$name]=$(systemctl is-enabled "$name" 2>/dev/null || true)
done
finish() {
    local rc=$?
    trap - EXIT INT TERM
    set +e
    if [[ $changed == yes ]]; then
        echo 'Restoring previous Amauta services and Nginx configuration' >&2
        systemctl stop "$gateway" "$socket" amauta-voice.service 2>/dev/null
        for name in "$gateway" "$socket"; do
            if [[ ${enabled[$name]} != enabled ]]; then systemctl disable "$name" 2>/dev/null; fi
        done
        for path in "${files[@]}"; do
            if [[ -f $work$path ]]; then cp -p "$work$path" "$path"; else rm -f -- "$path"; fi
        done
        systemctl daemon-reload
        for name in "$socket" amauta-voice.service "$gateway"; do
            if [[ ${active[$name]} == active ]]; then systemctl start "$name"; fi
        done
        nginx -t && systemctl reload nginx
    fi
    rm -rf -- "$work"
    exit "$rc"
}
trap finish EXIT
trap 'exit 1' INT TERM
for path in "${files[@]}"; do
    if [[ -L $path || ( -e $path && ! -f $path ) ]]; then echo "Unexpected path $path"; exit 1; fi
    if [[ -f $path ]]; then cp -p --parents "$path" "$work"; fi
done
# Replace only the known legacy direct speech block, never arbitrary locations.
python3 -I - "$site" "$work/site" "$snippet" <<'PY'
from pathlib import Path
import re,sys
site,out,snippet = sys.argv[1:]
text = Path(site).read_text()
legacy = re.compile(r"^    location = /v1/speech \{\n(?:        [^\n]*\n)+    \}\n", re.M)
match = legacy.search(text)
if match and "proxy_pass http://unix:/run/amauta-voice.sock:/v1/speech;" in match.group():
    text = text[:match.start()] + text[match.end():]
marker = "    location = /healthz {"
include = "    include "+snippet+";\n"
if text.count(marker) != 1 or "/v1/" in text or "amauta-voice.sock" in text:
    sys.exit("Unexpected Amauta routes, leaving site unchanged")
if include not in text:
    text = text.replace(marker,include+marker)
Path(out).write_text(text)
PY
for endpoint in pair unpair speech chat/completions; do
    echo "    location = /v1/$endpoint {"
    cat <<'NGINX'
        limit_except POST { deny all; }
        access_log off;
        client_max_body_size 256k;
        client_body_buffer_size 256k;
        client_body_timeout 12s;
        proxy_pass http://127.0.0.1:18766;
        proxy_pass_request_headers off;
        proxy_set_header Host localhost;
        proxy_set_header Authorization $http_authorization;
        proxy_set_header Content-Type application/json;
        proxy_connect_timeout 3s;
        proxy_read_timeout 165s;
        proxy_next_upstream off;
        proxy_cache off;
        proxy_buffering off;
        add_header Cache-Control "no-store" always;
    }
NGINX
done > "$work/routes"

bash tools/kokoro/prepare-voices.sh
unset api_key
if [[ -s $key ]]; then
    printf 'DeepSeek API key (Enter to keep current key): ' >&8
else
    printf 'Paste DeepSeek API key (input hidden): ' >&8
fi
IFS= read -rs api_key <&8
printf '\n' >&8
if [[ -n $api_key ]]; then
    [[ $api_key =~ ^sk-[a-zA-Z0-9_-]{16,200}$ ]] || { echo 'Invalid DeepSeek key format'; exit 1; }
    printf '%s\n' "$api_key" > "$work/new-key"
elif [[ ! -s $key ]]; then
    echo 'DeepSeek key is required on first install'; exit 1
fi
unset api_key

if ! getent group "$user" >/dev/null; then groupadd --system "$user"; fi
if ! id "$user" >/dev/null 2>&1; then
    useradd --system --gid "$user" --home-dir "$state" --no-create-home --shell /usr/sbin/nologin "$user"
fi
[[ $(id -u "$user") != 0 && $(id -gn "$user") == "$user" && ! -L $state ]]
install -d -m700 -o "$user" -g "$user" "$state"
install -d -m700 /etc/amauta-gateway
install -d -m755 /etc/nginx/snippets
changed=yes
if [[ -s $work/new-key ]]; then install -m600 "$work/new-key" "$key"; fi
AMAUTA_GATEWAY=1 bash tools/kokoro/serve.sh >/dev/null
[[ -S /run/amauta-voice.sock && -s /etc/amauta-kokoro/token ]]
runuser -u "$user" -- test -w /run/amauta-voice.sock
install -m644 server/gateway.py "$app"
cat > "$ctl" <<'CTL'
#!/bin/bash
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Use sudo amauta-ctl'; exit 1; }
cd /var/lib/amauta-gateway
case ${1:-} in
    pair|list|revoke) exec /usr/sbin/runuser -u amauta-gateway -- /usr/bin/env -i PATH=/usr/bin:/bin /usr/bin/python3 -I -B /usr/local/share/amauta-gateway.py "$@" ;;
    *) echo "Usage: amauta-ctl pair | list | revoke ID"; exit 1 ;;
esac
CTL
chmod 700 "$ctl"
cat > "$unit" <<'UNIT'
[Unit]
Description=Amauta device gateway
After=network.target amauta-voice.socket
Wants=amauta-voice.socket
[Service]
User=amauta-gateway
Group=amauta-gateway
WorkingDirectory=/var/lib/amauta-gateway
StateDirectory=amauta-gateway
StateDirectoryMode=0700
LoadCredential=deepseek:/etc/amauta-gateway/deepseek
LoadCredential=voice:/etc/amauta-kokoro/token
ExecStart=/usr/bin/python3 -I -Bu /usr/local/share/amauta-gateway.py serve
Restart=on-failure
RestartSec=4s
UMask=0077
LimitCORE=0
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
MemoryMax=192M
TasksMax=48
[Install]
WantedBy=multi-user.target
UNIT
chmod 644 "$unit"
systemctl daemon-reload
systemctl enable "$gateway"
systemctl restart "$gateway"
ready=no
for attempt in {1..12}; do
    if curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:18766/healthz 2>/dev/null |
        python3 -I -c 'import json,sys; sys.exit(json.load(sys.stdin).get("service")!="amauta-gateway")' 2>/dev/null &&
        systemctl is-active --quiet "$gateway"; then ready=yes; break; fi
    sleep 1
done
[[ $ready == yes ]] || { echo 'Gateway startup failed. Inspect journalctl -u amauta-gateway'; exit 1; }
install -m644 "$work/routes" "$snippet"
install -m644 "$work/site" "$site"
nginx -t
systemctl reload nginx
changed=no
echo 'Amauta 0.47.1 ready. Keep this pairing code private. Valid for 10 minutes.' >&8
"$ctl" pair >&8
echo 'New code: amauta-ctl pair' >&8
