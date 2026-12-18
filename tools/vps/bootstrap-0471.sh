#!/bin/bash
# Pinned installer for Amauta 0.47.1 on the configured Ubuntu VPS.
set +x
set -euo pipefail
umask 077
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
[[ $EUID == 0 ]] || { echo 'Run as root on the VPS'; exit 1; }
work=$(mktemp -d /run/amauta-0471.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' INT TERM
cd "$work"
mkdir -p server tools/kokoro tools/vps
base=https://raw.githubusercontent.com/boikot5225-afk/HanReader/877c985e3912847f095db95881e207ed55f1b5d3
for file in server/gateway.py tools/vps/cloud.sh tools/kokoro/serve.sh tools/kokoro/prepare-voices.sh tools/kokoro/fetch_voices.py tools/kokoro/frontend.py tools/kokoro/voices.json tools/kokoro/voices-requirements.txt; do
    curl --proto '=https' --proto-redir '=https' -fsSL --connect-timeout 10 --max-time 90 --retry 2 "$base/$file" -o "$file"
done
sha256sum -c - <<'HASHES'
a02a16d612fd6b6dc3da247b9a7b834c60d5e2a7c2c5685bc1f4cf65d79151ef  server/gateway.py
ddc82fe5c5a73c2dc676697d71011d8903cc5420f2b743b15408bae24dbdfe58  tools/vps/cloud.sh
63a9295c87ce07ba692863f69669a185ce057257db2d525614ceccd4c20388cb  tools/kokoro/serve.sh
a9707253e7b1999d330f32f9561efa1f5a4ee6a72f05dedd9d8b6091aa1c5123  tools/kokoro/prepare-voices.sh
50bd920c86592ac554887748086452ba0ed90f89d8d2b51d5b8225024e4886f5  tools/kokoro/fetch_voices.py
272c512dda52b560d43567254548cd6e0825eecc54133fa11c6a3ee3362cd827  tools/kokoro/frontend.py
431be4084d1a29379b972dfae2ccea57e6057d09be2c4eab2257920c6f4d5ee2  tools/kokoro/voices.json
54e41907d6624f2c557604a39c5b5a49611e88137db38739899cfa2850dd0930  tools/kokoro/voices-requirements.txt
HASHES
bash tools/vps/cloud.sh
