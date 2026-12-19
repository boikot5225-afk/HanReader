#!/bin/bash
# Ubuntu 24.04. Run inside an interactive root session. Never print this key to a log.
set +x
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID == 0 && ${1:-} =~ ^[0-9a-f]{40}$ && -t 1 ]] || { echo 'Use root terminal and full revision'; exit 1; }
host=${2:?Expected public IPv4}
python3 -I -c 'import ipaddress,sys;assert ipaddress.IPv4Address(sys.argv[1]).is_global' "$host"
exec 9>/run/amauta-https.lock
flock -n 9
user=amauta-ops
home=/var/lib/amauta-ops-login
state=/var/lib/amauta-ops
rule=/etc/sudoers.d/amauta-ops
keyfile=$home/.ssh/authorized_keys
cmd=/usr/local/sbin/amauta-ops
gate=/usr/local/sbin/amauta-ops-gate
for program in ssh ssh-keygen curl sudo visudo openssl psql; do command -v "$program" >/dev/null; done
systemctl is-active --quiet amauta-cloud
[[ -s /etc/ssh/ssh_host_ed25519_key.pub ]]
for path in /opt/amauta-cloud /opt/amauta-cloud/{cloud.py,gateway.py,admin.html}; do
    [[ ! -L "$path" && $(stat -c %u "$path") == 0 ]]
    runuser -u amauta-gateway -- test ! -w "$path"
done
if id "$user" >/dev/null 2>&1; then
    [[ -f $state/managed && $(getent passwd "$user"|cut -d: -f6) == "$home" ]] || exit 1
else
    for path in "$home" "$state" "$cmd" "$gate" "$rule"; do [[ ! -e $path && ! -L $path ]]; done
fi
tmp=$(mktemp -d /run/amauta-ops.XXXXXXXX)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
cat >checks <<'HASH'
aa011fb4ace5f1e53ee3ab7271ac9635d19f1c17820114d7534df4f75fbd1a82  tools/vps/ops.py
5bf499e231dfaee35771c8470a9fdbe4eb5227e74d14f4caaa8b524975462184  tools/vps/ops-report.pub
e458579678b242f88ffe6cc343bb50fe1609a518d4e8fdc9641e04ad11181879  .github/workflows/amauta-cloud-ops.yml
HASH
while read -r hash path; do
    mkdir -p "$(dirname "$path")"
    curl --proto '=https' --proto-redir '=https' -fsSL --max-time 40 --retry 2 \
        "https://raw.githubusercontent.com/boikot5225-afk/HanReader/$1/$path" -o "$path"
done <checks
sha256sum -c checks
curl -fsS --max-time 15 "https://api.github.com/repos/boikot5225-afk/HanReader" |
    python3 -I -c 'import sys,json;assert json.load(sys.stdin)["id"]==1447373662'
cat >gate <<'GATE'
#!/bin/sh
set -eu
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
cd /
printf '%s\n' "${SSH_ORIGINAL_COMMAND:-}" | /usr/bin/sudo -n /usr/local/sbin/amauta-ops
GATE
printf '%s\n' 'amauta-ops ALL=(root) NOPASSWD: /usr/local/sbin/amauta-ops ""' >sudoers
visudo -cf sudoers
ssh-keygen -qt ed25519 -N '' -C amauta-ops -f client
expiry=$(date -u -d '+90 days' +%Y%m%d%H%M%SZ)
printf 'restrict,expiry-time="%s",command="%s" %s\n' "$expiry" "$gate" "$(cat client.pub)" >authorized
install -d -m700 "$state"
install -d -m755 "$home" "$home/.ssh"
if ! id "$user" >/dev/null 2>&1; then
    useradd --system --no-create-home --home-dir "$home" --shell /bin/sh --user-group "$user"
fi
touch "$state/managed"
install -m600 tools/vps/ops-report.pub "$state/report.pub"
install -m600 .github/workflows/amauta-cloud-ops.yml "$state/workflow"
install -m700 tools/vps/ops.py "$cmd"
install -m755 gate "$gate"
install -m440 sudoers "$rule"
visudo -c >/dev/null
cd /
if runuser -u "$user" -- env SSH_ORIGINAL_COMMAND=id "$gate" >"$tmp/rejection" 2>/dev/null; then exit 1; fi
grep -Fxq 'OPS_ERROR policy' "$tmp/rejection"
python3 -I -c 'import runpy; m=runpy.run_path("/usr/local/sbin/amauta-ops");assert len(m["report"]())==512'
cd "$tmp"
install -m644 authorized "$keyfile.new"
mv -f "$keyfile.new" "$keyfile"
echo "Доступ ограничен Amauta до $expiry UTC. Повтор установки заменит ключ."
echo 'Открой https://github.com/boikot5225-afk/HanReader/settings/secrets/actions/new'
echo 'Имя секрета AMAUTA_OPS. Скопируй только следующую строку в Secret. Не отправляй её в чат.'
{
    printf '%s\n' "$host"
    awk '{print $1,$2}' /etc/ssh/ssh_host_ed25519_key.pub
    cat client
} | base64 -w0
echo
echo 'Конец секрета. После сохранения очисти буфер обмена и закрой сеанс Termux.'
