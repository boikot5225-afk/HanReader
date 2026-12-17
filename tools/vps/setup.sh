#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $(id -un) == amauta && $HOME == /home/amauta ]] || { echo "Run as amauta"; exit 1; }
host=${1:?Provide the VPS IPv4 address}
python3 -c 'import ipaddress,sys; ipaddress.IPv4Address(sys.argv[1])' "$host"
test -r /etc/ssh/ssh_host_ed25519_key.pub
cd "$HOME"
mkdir -m 700 .amauta-audit
cd .amauta-audit
cat > report.pub <<'PUB'
-----BEGIN PUBLIC KEY-----
MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAn3FjXIjm5mvSCEjduGfA
Rv/vLG7E0iiC1UWKgHwqGNku3vS/3Ubtx7e6uy8aPept+wWxsihuvTrT5FMovmlM
qy+OMVI0a/XH8o4AbspmJL/zdc1o5iFqgsX/hKXaTH7Rh2sveltkQtwqa1GfIN5H
Q98SdLjpYupO/7EG3nSGxafXVAgTrMQAuZc6xSJkJmKwYEpuvOYHfP1gec9x3XZ0
b4JEsnV1Hi+Mm8hlyYYV7J8SSwIbsIn9bfhgnZS5Isex7gTN/SkEEXvBw5ldE/pD
DE5LfhSP+22Ru1+uwHt9hy9ld1++mXQV12oqY8O5CIc9lt5Fe9ViK26+ufeNryIX
a0KCMtx04lzxT876I7LfaA3h92SgzZvBlVrJo/jTO8fFz8vJtEmD9CR0JN6rPHjF
FXHAgLIO3c78V6E3AmJWbIX/EDAjLlSGvHAanv+PTfmzlHbhl27jNnxiiwFvQzAJ
UqWEVKpIz/V+OUqM4bLuz8n3JFNFHHIBfKfpYfiPi45PAgMBAAE=
-----END PUBLIC KEY-----
PUB
cat > audit <<'AUDIT'
#!/bin/bash
set -euo pipefail
export PATH=/usr/bin:/bin LC_ALL=C
[[ ${SSH_ORIGINAL_COMMAND:-} == audit ]] || exit 1
{
  nproc
  cut -d' ' -f1-3 /proc/loadavg
  awk '/^(MemTotal|MemAvailable|SwapTotal|SwapFree):/ {print $1,$2}' /proc/meminfo
  df -Pk / | awk 'NR==2 {print "DiskKiB",$2,$4}'
  for unit in docker nginx postgresql redis-server; do
    if systemctl is-active --quiet "$unit" 2>/dev/null; then echo "$unit active"; else echo "$unit unconfirmed"; fi
  done
  if [[ -e /run/reboot-required ]]; then echo reboot-required; fi
} | openssl pkeyutl -encrypt -pubin -inkey "$HOME/.amauta-audit/report.pub" -pkeyopt rsa_padding_mode:oaep -pkeyopt rsa_oaep_md:sha256 | base64 -w0
echo
AUDIT
chmod 700 audit
SSH_ORIGINAL_COMMAND=audit ./audit >/dev/null
ssh-keygen -q -t ed25519 -N '' -C amauta-audit -f client
until_utc=$(date -u -d '+24 hours' +%Y%m%d%H%M%SZ)
mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
keys="$HOME/.ssh/authorized_keys"
touch "$keys"
chmod 600 "$keys"
printf '\nrestrict,expiry-time="%s",command="/home/amauta/.amauta-audit/audit" %s\n' "$until_utc" "$(cat client.pub)" >> "$keys"
{
  echo "$host"
  awk -v ip="$host" '{print ip,$1,$2}' /etc/ssh/ssh_host_ed25519_key.pub
  base64 -w0 client
  echo
} > github-secret
rm client
echo "Ready until $until_utc UTC. Do not send github-secret to chat."
