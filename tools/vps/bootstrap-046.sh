#!/bin/bash
# Pinned installer for Amauta 0.46.0 on the configured Ubuntu VPS.
set +x
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID == 0 ]] || { echo 'Run as root on the VPS'; exit 1; }
work=$(mktemp -d /run/amauta-046.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' INT TERM
cd "$work"
mkdir -p server tools/kokoro tools/vps
base=https://raw.githubusercontent.com/boikot5225-afk/HanReader/04dab674c05b3cca38ad551c259ddda937440e29
for file in server/gateway.py tools/kokoro/serve.sh tools/vps/cloud.sh; do
    curl --proto '=https' --proto-redir '=https' -fsSL --connect-timeout 10 --max-time 90 --retry 2 "$base/$file" -o "$file"
done
sha256sum -c - <<'HASHES'
7caf8a3ffe9bca4133ddbadf93573e57bf9d9cdfc6f6cdda3d6cf87dca0b9aaf  server/gateway.py
ae4834219a5a9c3511e40a2e9790aa61d4549d0cfea45dc159f3731c25028c3b  tools/kokoro/serve.sh
59df43bfe41df5cdfa7ac0c2002a764724a600f9050b78753d1fc1e9974e0b49  tools/vps/cloud.sh
HASHES
bash tools/vps/cloud.sh
