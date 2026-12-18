#!/bin/bash
# Ubuntu 24.04 x86_64. Prepare the optional frontends before touching running services.
set -euo pipefail
cd "$(dirname "$0")"
[[ $EUID == 0 && $(uname -m) == x86_64 ]]
/usr/bin/python3 -I -c 'import sys; assert sys.version_info[:2] == (3,12)'
target=/opt/amauta-voices-0.47.1
if [[ -d $target ]]; then
    (cd "$target" && sha256sum -c sources.sha256)
    cmp voices.json "$target/voices.json"
    cmp frontend.py "$target/frontend.py"
    cmp voices-requirements.txt "$target/voices-requirements.txt"
    python3 -I fetch_voices.py "$target/assets"
    exit 0
fi
if [[ ! -x /usr/bin/pip3 ]]; then
    apt-get update
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends python3-pip
fi
umask 022
work=$(mktemp -d /opt/.amauta-voices.XXXXXXXX)
trap 'if [[ -d $work ]]; then rm -rf -- "$work"; fi' EXIT
install -m644 voices.json frontend.py voices-requirements.txt "$work"
mkdir "$work/assets"
install -m644 /var/lib/kokoro-lab/assets/tokenizer.json "$work/assets/tokenizer.json"
python3 -I fetch_voices.py "$work/assets"
# Use an isolated target, never replace distro Python packages.
/usr/bin/python3 -I -m pip install --disable-pip-version-check --no-cache-dir --ignore-installed \
    --target "$work/lib" --require-hashes --no-deps -r voices-requirements.txt
(
    cd "$work"
    sha256sum voices.json frontend.py voices-requirements.txt >sources.sha256
    echo '77a02c8e164413299b4b4c403b14f8e0e1c1b727db4d46a09d6327b861060a34  assets/tokenizer.json' | sha256sum -c -
    # Never load user-writable lab code as root. Only test the new locked dependencies here.
    /usr/bin/python3 -I -B - <<'PY'
import sys
sys.path.insert(0,"lib")
from fugashi import Tagger
import jaconv, mojimoji, phonemizer, espeakng_loader
assert Tagger()("おはよう")
from pathlib import Path
assert Path(espeakng_loader.get_library_path()).is_file()

PY
)
chmod -R a+rX "$work"
mv -T "$work" "$target"
