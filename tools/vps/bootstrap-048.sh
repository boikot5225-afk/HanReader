#!/bin/bash
set -euo pipefail
umask 077
[[ $EUID == 0 && ${1:-} =~ ^[0-9a-f]{40}$ ]] || { echo 'Run as root on VPS, with the full commit SHA'; exit 1; }
dir=$(mktemp -d /root/amauta-cloud.XXXXXXXX)
trap 'rm -rf -- "$dir"' EXIT
cd "$dir"
mkdir -p server tools/vps
cat >checks <<'CHECKS'
d5eca07c0ee931ff7b4956c392f7fd8c6c6f16cd4710ed4d81d05a8808b929d4  server/cloud.py
a02a16d612fd6b6dc3da247b9a7b834c60d5e2a7c2c5685bc1f4cf65d79151ef  server/gateway.py
86d705a02d3913616cfea710c56f521fd664dc48f877d82bbb6c8c9975b5e88a  server/admin.html
6556330d0175f3873f847ea941481b941ef5c29d6e9517777442d90b72c3ab22  server/cloud.sql
6c69d9cbb0dadf15b9697d033fd649ccf791d045def82507be6b227f575e1803  server/cloud-requirements.txt
db4787ee601383190412f932e2cee9fde0d817161e6d27433ca05edb0921824b  tools/vps/cloud48.sh
CHECKS
while read -r hash file; do
    curl --proto '=https' --proto-redir '=https' --connect-timeout 10 --max-time 90 --retry 3 -fsSL \
        "https://raw.githubusercontent.com/boikot5225-afk/HanReader/$1/$file" -o "$file"
done <checks
sha256sum -c checks
bash tools/vps/cloud48.sh
