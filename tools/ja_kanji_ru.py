#!/usr/bin/env python3
"""Learner's Russian in ja/kanji.tsv: meanings of N5-N4 signs and hints of the example words.

    python3 tools/ja_kanji_ru.py          # apply data/ja/kanji_ru.tsv and ja/hints.tsv to ja/kanji.tsv

build_ja_kanji.py runs it after writing the table, so a rebuild keeps the corrections. Running it twice changes nothing.
"""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JA = ROOT / "app/src/main/assets/ja"


def rows(path):
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            yield line.split("\t")


def hints():
    out = {}
    for f in rows(JA / "hints.tsv"):
        if len(f) == 3:
            out[(f[0].lstrip("~"), f[1])] = f[2]
    return out


def example(text, known):
    word, reading, russian = text.split("|", 2)
    # ; and | separate the examples.
    russian = known.get((word, reading), re.sub(r"^\d+\.\s*", "", russian)).replace(";", ",").replace("|", "/")
    return f"{word}|{reading}|{russian}" if re.search("[А-Яа-яЁё]", russian) else None


def apply():
    path = JA / "kanji.tsv"
    meanings, known, out = {f[0]: f[1] for f in rows(ROOT / "data/ja/kanji_ru.tsv")}, hints(), []
    for line in path.read_text(encoding="utf-8").splitlines():
        f = line.split("\t")
        if len(f) == 10 and not line.startswith("#"):
            f[3] = meanings.get(f[0], re.sub(r"^\d+\.\s*", "", f[3])).replace("|", "/")
            if re.search("[\u3040-\u30ff\u4e00-\u9fff=]", f[3]) and not re.search("[А-Яа-яЁё]{3,}", f[3]):
                f[3] = ""
            f[9] = ";".join(filter(None, (example(e, known) for e in f[9].split(";") if e.count("|") >= 2)))
        out.append("\t".join(f))
    path.write_text("\n".join(out) + "\n", encoding="utf-8")


if __name__ == "__main__":
    apply()
