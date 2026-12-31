#!/usr/bin/env python3
"""Build app/src/main/assets/cjk/writing.tsv: how each kanji is written in Chinese.

One line for a kanji of ja/kanji.tsv that has strokes in both trainers:
kanji \\t Chinese sign \\t pinyin \\t Japanese strokes \\t Chinese strokes \\t what is drawn otherwise (empty: the same sign by hand).
The Chinese sign comes from data/cjk/forms.tsv, the notes from data/cjk/strokes.tsv.

Usage: python3 tools/build_cjk_writing.py [--check]
"""
import gzip
import json
import os
import sys
import zipfile

from build_cjk_pairs import READINGS

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
ASSETS = os.path.join(ROOT, "app/src/main/assets")
TARGET = os.path.join(ASSETS, "cjk/writing.tsv")


def rows(path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.strip() and not line.startswith("#"):
                yield line.split("\t")


def strokes(path):
    out = {}
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name.startswith("characters/") and name.endswith(".json"):
                item = json.loads(z.read(name))
                out[item["character"]] = len(item["medians"])
    return out


def word(count):
    if count % 100 in range(11, 15) or count % 10 not in (1, 2, 3, 4):
        return f"{count} черт"
    return f"{count} черта" if count % 10 == 1 else f"{count} черты"


def build():
    errors = []
    japanese = strokes(os.path.join(ASSETS, "ja/kanji-strokes.zip"))
    chinese = strokes(os.path.join(ASSETS, "hanzi/hanzi-strokes.zip"))
    forms = {f[0]: f[1] for f in rows(os.path.join(ROOT, "data/cjk/forms.tsv"))}
    kanji = [f[0] for f in rows(os.path.join(ASSETS, "ja/kanji.tsv"))]
    pinyin = {}
    with gzip.open(os.path.join(ROOT, "data/zh/lexicon.dat"), "rt", encoding="utf-8") as f:
        for line in f:
            w = line.rstrip("\n").split("\t")
            if len(w) > 1 and len(w[0]) == 1 and w[1].strip():
                pinyin.setdefault(w[0], w[1].split("|")[0].split("/")[0])
    pinyin.update(READINGS)
    # 國, 學: old kanji outside the jōyō list are traditional signs in Chinese, not signs of a simplified text.
    simplified = {f[1]: f[2] for f in rows(os.path.join(ASSETS, "zh/script.tsv")) if f[0] == "t"}
    notes = {}
    for f in rows(os.path.join(ROOT, "data/cjk/strokes.tsv")):
        if len(f) != 2:
            errors.append(f"strokes: {f}")
            continue
        for sign in f[1]:
            if sign in notes or sign in forms or sign not in japanese or sign not in chinese or sign not in kanji:
                errors.append(f"strokes: {sign} in «{f[0]}»")
            notes[sign] = f[0]
    out = []
    for sign in kanji:
        other = forms.get(sign, sign)
        if other == sign and sign not in pinyin:
            other = simplified.get(sign, sign)
        # Without a reading it is no sign of a modern Chinese text: nothing to compare with.
        if sign not in japanese or other not in chinese or other not in pinyin:
            continue
        a, b = japanese[sign], chinese[other]
        note = notes.get(sign, "") if other == sign else ""
        if not note and other == sign and a != b:
            note = f"В японском {word(a)}, в китайском {b}."
        out.append("\t".join((sign, other, pinyin[other], str(a), str(b), note)))
    return "# Built by tools/build_cjk_writing.py; do not edit.\n" + "\n".join(out) + "\n", errors


def main():
    text, errors = build()
    for e in errors:
        print(e, file=sys.stderr)
    if errors:
        sys.exit(f"{len(errors)} errors")
    old = open(TARGET, encoding="utf-8").read() if os.path.exists(TARGET) else None
    if "--check" in sys.argv:
        if old != text:
            sys.exit("Out of date: writing.tsv")
    elif old != text:
        with open(TARGET, "w", encoding="utf-8") as f:
            f.write(text)
    lines = [l.split("\t") for l in text.splitlines()[1:]]
    print(len(lines), "signs:", sum(l[0] == l[1] and not l[5] for l in lines), "the same,",
          sum(l[0] == l[1] and bool(l[5]) for l in lines), "a little otherwise,", sum(l[0] != l[1] for l in lines), "another sign")


if __name__ == "__main__":
    main()
