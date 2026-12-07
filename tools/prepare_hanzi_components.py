#!/usr/bin/env python3
"""Build the offline graphical index from the pinned Make Me a Hanzi dictionary."""

import argparse
import json
from pathlib import Path
import urllib.request

from prepare_hanzi_strokes import SOURCE_COMMIT

SOURCE = f"https://raw.githubusercontent.com/skishore/makemeahanzi/{SOURCE_COMMIT}/dictionary.txt"
CHISE_COMMIT = "705448fa48702f98de8a23bd69349028270c9814"
CHISE_BASE = f"https://raw.githubusercontent.com/chise/ids/{CHISE_COMMIT}/"
CHISE_FILES = ("IDS-UCS-Basic.txt", "IDS-UCS-Ext-A.txt")


def build(source, output):
    with output.open("w", encoding="utf-8", newline="\n") as result:
        result.write("# character\tIDS\tradical\tstroke component paths\n")
        for line in source:
            entry = json.loads(line)
            paths = [".".join(map(str, path)) if path is not None else "-" for path in entry["matches"]]
            result.write("\t".join((entry["character"], entry["decomposition"], entry["radical"], ",".join(paths))) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, help="Use a local copy of the pinned dictionary")
    parser.add_argument("--output", type=Path, default=Path("app/src/main/assets/hanzi/components.tsv"))
    parser.add_argument("--chise-dir", type=Path, help="Local copies of the pinned CHISE files")
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    if args.source:
        with args.source.open(encoding="utf-8") as source:
            build(source, args.output)
    else:
        with urllib.request.urlopen(SOURCE, timeout=60) as source:
            build(source, args.output)
    missing = {
        row.split("\t")[0] for row in args.output.read_text(encoding="utf-8").splitlines()[1:]
        if "？" in row.split("\t")[1]
    }
    fallback = {}
    for name in CHISE_FILES:
        if args.chise_dir:
            data = (args.chise_dir / name).read_text(encoding="utf-8")
        else:
            with urllib.request.urlopen(CHISE_BASE + name, timeout=60) as source:
                data = source.read().decode("utf-8")
        for line in data.splitlines():
            fields = line.split("\t")
            if len(fields) >= 3 and fields[1] in missing:
                ids = fields[2]
                if ids and "⿰" <= ids[0] <= "⿻" and not any(mark in ids for mark in "&[?？"):
                    fallback[fields[1]] = ids
    with args.output.with_name("chise-components.tsv").open("w", encoding="utf-8", newline="\n") as result:
        result.write("# character\tIDS from CHISE, without stroke assignments\n")
        for sign, ids in sorted(fallback.items()):
            result.write(f"{sign}\t{ids}\n")


if __name__ == "__main__":
    main()
