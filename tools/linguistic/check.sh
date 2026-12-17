#!/usr/bin/env bash
# Public checks. No Android tasks, user files, signing keys or API credentials.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
python3 -m unittest discover -s . -p 'test_*.py'
python3 regression.py prepare "$work/input"
bash jvm/run.sh "$work/input" "$work/output"
python3 regression.py check "$work/output"
python3 jvm/harness.py review
python3 jvm/harness.py adaptive
