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


OPERATORS = {chr(c): 3 if chr(c) in "⿲⿳" else 2 for c in range(0x2FF0, 0x2FFC)}


def top_parts(ids):
    """The direct children of the first IDS operator, e.g. ⿰氵胡 -> [氵, 胡]."""
    symbols = list(ids)
    if not symbols or symbols[0] not in OPERATORS:
        return []
    position = 1

    def part():
        nonlocal position
        start = position
        need = 1
        while need and position < len(symbols):
            need += OPERATORS.get(symbols[position], 0) - 1
            position += 1
        return "".join(symbols[start:position])

    return [part() for _ in range(OPERATORS[symbols[0]])]


def roles(entry):
    """Semantic|phonetic only where the source's etymology says pictophonetic and both are direct parts.

    The function of a component is never guessed from the graphic decomposition alone; the
    decomposition only confirms that the etymology names the components the sign is drawn with.
    """
    etymology = entry.get("etymology") or {}
    semantic, phonetic = etymology.get("semantic"), etymology.get("phonetic")
    parts = top_parts(entry["decomposition"])
    if etymology.get("type") != "pictophonetic" or not semantic or not phonetic or semantic == phonetic:
        return ""
    if semantic not in parts or phonetic not in parts:
        return ""
    return f"{semantic}|{phonetic}"


def build(source, output):
    with output.open("w", encoding="utf-8", newline="\n") as result:
        result.write("# character\tIDS\tradical\tstroke component paths\tsemantic|phonetic (Make Me a Hanzi etymology)\n")
        for line in source:
            entry = json.loads(line)
            paths = [".".join(map(str, path)) if path is not None else "-" for path in entry["matches"]]
            result.write("\t".join((entry["character"], entry["decomposition"], entry["radical"], ",".join(paths),
                                     roles(entry))) + "\n")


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
