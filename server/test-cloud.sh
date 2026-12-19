#!/bin/bash
cd "$(dirname "$0")" || exit 1
set -eu
D=$(mktemp -d /tmp/pg48.XXXX)
initdb -E UTF8 --no-locale -A trust -D "$D/db" >"$D/init"
pg_ctl -D "$D/db" -o "-c listen_addresses='' -k $D -F" -l "$D/log" start || { cat "$D/log"; exit 1; }
trap 'pg_ctl -D "$D/db" stop; rm -rf -- "$D"' EXIT
export DATABASE_URL="host=$D dbname=postgres" CREDENTIALS_DIRECTORY=$D CLOUD_DISK=$D
python3 -c 'import os,secrets,pathlib; (pathlib.Path(os.environ["CREDENTIALS_DIRECTORY"])/"cloud-key").write_text(secrets.token_hex(32))'
python3 cloud.py init
export AMAUTA_DISPOSABLE=yes
python3 -m unittest -v cloud_integration
if (( $# )); then python3 cloud_android.py "$@"; fi
