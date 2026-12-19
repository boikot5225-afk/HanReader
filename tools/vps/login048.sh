#!/bin/bash
set -euo pipefail
umask 077
[[ $EUID == 0 && ${1:-} =~ ^[0-9a-f]{40}$ ]]
exec 9>/run/amauta-https.lock
flock -n 9
cd /opt/amauta-cloud
systemctl is-active --quiet amauta-cloud
work=$(mktemp -d /root/amauta-login.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
url="https://raw.githubusercontent.com/boikot5225-afk/HanReader/$1/server"
for f in admin.html cloud.py; do
    curl --proto '=https' --proto-redir '=https' -fsSL --retry 2 --max-time 45 "$url/$f" -o "$work/$f"
done
(cd "$work"; sha256sum -c - <<'HASH'
0166ca7739b16b3a6978f87ac8db37fe622f4c1df8ec057ef756a8b4740c759a  admin.html
299067c9ecbb59a900fcbc99669a4ab21fbb393171e04bf15bfc1710c9b1a4a3  cloud.py
HASH
)
if ! cmp -s cloud.py "$work/cloud.py" || ! cmp -s admin.html "$work/admin.html"; then
    case "$(sha256sum cloud.py | cut -d' ' -f1)" in
        dfbde2b1e7aa4eb568bc7ce2b17ee3a16e728ae8efe1bd4e8716c8bbb85fccdb)
            echo '0166ca7739b16b3a6978f87ac8db37fe622f4c1df8ec057ef756a8b4740c759a  admin.html' | sha256sum -c - ;;
        d5eca07c0ee931ff7b4956c392f7fd8c6c6f16cd4710ed4d81d05a8808b929d4)
            echo '86d705a02d3913616cfea710c56f521fd664dc48f877d82bbb6c8c9975b5e88a  admin.html' | sha256sum -c - ;;
        0bb81e40c1f3b06941286bcd6cf712f620129489a5a86587803d3c3c44300ce7)
            sha256sum admin.html | grep -Eq '^(240094b6551a9c7bd272c096a04512728d20a500a2bf0eb9b50913714e3b30ca|83704f877b6bb2881d98edf232ee85ca7b174db184e5a1ee7e631e30571b0f1e) ' ;;
        *) echo 'Unknown version. No changes.'; exit 1 ;;
    esac
    backup=$(mktemp -d /root/amauta-before-login.XXXXXXXX)
    cp -p admin.html cloud.py "$backup/"
    rollback() {
        trap - EXIT
        cp -p "$backup"/{cloud.py,admin.html} .
        systemctl restart amauta-cloud
        echo 'Возвращена предыдущая версия.'
        exit 1
    }
    trap rollback EXIT
    install -m644 "$work"/{cloud.py,admin.html} .
    systemctl restart amauta-cloud
    for i in {1..20}; do
        if curl -fsS --max-time 3 http://127.0.0.1:18767/v1/cloud 2>/dev/null | grep -q server_time; then break; fi
        sleep 1
    done
    curl -fsS --max-time 5 http://127.0.0.1:18767/v1/cloud | grep -q server_time
    curl -fsS --max-time 5 http://127.0.0.1:18767/admin | grep -q otp_invalid
    trap 'rm -rf -- "$work"' EXIT
fi
echo 'Открой https://amauta.saintjust.space/admin?login=2 и введи новый код. Не отправляй его в чат.'
/usr/local/sbin/amauta-cloud login
