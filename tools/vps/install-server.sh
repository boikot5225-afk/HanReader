#!/bin/bash
# Install the verified bootstrap for the local Amauta API on Ubuntu.
set -euo pipefail
[[ $(id -u) == 0 ]] || { echo "Run as root"; exit 1; }
revision=e9d7c5fa9981c1041bcc367a88b8d0bd69498bac
base="https://raw.githubusercontent.com/boikot5225-afk/HanReader/$revision/server"
service=amauta-server.service
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd "$work"
for file in agent.py "$service"; do
    curl --proto '=https' -fsSL --max-time 40 --retry 2 "$base/$file" -o "$file"
done
sha256sum --check --strict <<'CHECK'
eb2e39572dc03600b4c62e05674c23f46bca44e1860cdcf0204c45de4789504e  agent.py
50886056bf80694461d851e3a82b7b4632f9906e0b595a9650e8719f9b132b12  amauta-server.service
CHECK
unit="/etc/systemd/system/$service"
dest=/opt/amauta-server/agent.py
for pair in "$service:$unit" "agent.py:$dest"; do
    target=${pair#*:}
    if [[ -e "$target" ]] && ! cmp -s "${pair%%:*}" "$target"; then
        echo "Existing file differs: $target"; exit 1
    fi
done
/usr/bin/python3 -I -c 'import sys; assert sys.version_info >= (3,10)'
systemd-analyze verify "./$service"
if ! systemctl is-active --quiet "$service"; then
    /usr/bin/python3 -I -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",18765)); s.close()'
fi
install -d -m 0755 /opt/amauta-server
install -m 0644 agent.py "$dest"
install -m 0644 "$service" "$unit"
systemctl daemon-reload
systemctl enable --now "$service"
for attempt in {1..45}; do
    if systemctl is-active --quiet "$service" && curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:18765/healthz -o health.json 2>/dev/null &&
       /usr/bin/python3 -I -c 'import json,re,pathlib; h=json.load(open("health.json")); r=pathlib.Path("/var/lib/amauta-server/current").read_text().strip(); assert re.fullmatch("[0-9a-f]{40}",r) and h=={"service":"amauta","revision":r}; print("Amauta ready",r)' 2>/dev/null; then
        exit 0
    fi
    sleep 1
done
echo "Waiting for a healthy release. Check: journalctl -u amauta-server.service -n 20 --no-pager"
exit 1
