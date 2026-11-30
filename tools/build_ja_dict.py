#!/usr/bin/env python3
"""Builds app/src/main/assets/ja/dict.tsv from jmdict-simplified (JMdict, CC BY-SA 4.0, EDRDG).

    gh release download -R scriptin/jmdict-simplified -p 'jmdict-all-*.json.tgz'
    tar xzf jmdict-all-*.json.tgz
    git clone --depth 1 https://github.com/jamsinclair/open-anki-jlpt-decks /tmp/jlpt
    python3 tools/build_ja_dict.py jmdict-all-*.json /tmp/jlpt/src

Every written form (kanji and kana) of a kept entry is a key. A line is
    key \t entry \t entry ...
(entries headed by the key first, then common ones) and an entry is
    word|reading|pos|common|ru¦ru¦...|en¦en¦...|jlpt|ai
(jlpt: 1 = N5 … 5 = N1, empty when not listed; ai: «ai» when the Russian is DeepSeek's translation
from data/ja/ru_deepseek.tsv, see translate_ja_meanings.py) sorted by the UTF-8 bytes of the key (the app's SortedTsv binary-searches it in place).
Kept: entries with a Russian gloss and entries marked common. Russian glosses are cleaned of
numbering and cross references («(см.) さしみ»); the labels (кн.), (перен.) stay.

JLPT levels: the unofficial lists of Jonathan Waller (tanos.co.uk, CC BY) as cleaned up in
open-anki-jlpt-decks (src/n5.csv … n1.csv). They also give ja/jlpt.tsv, «key \t level», the
dictionary keys of the listed words (for «I know everything up to N4»).
Of several entries under one key, [PREFER] and then the easier JLPT level come first: いる is
居る «to be» before 要る «to need» (both N5, both written in kana).
"""
import hashlib
import json
import os
import re
import sys

OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "ja")

POS = [
    ("v", "гл."), ("adj-i", "прил."), ("adj-ix", "прил."), ("adj-na", "na-прил."), ("adj-no", "сущ."),
    ("adj-pn", "опред."), ("adj-t", "прил."), ("adj-f", "опред."), ("adv", "нар."), ("aux", "вспом."),
    ("conj", "союз"), ("cop", "связка"), ("ctr", "счётн."), ("exp", "выраж."), ("int", "межд."),
    ("n", "сущ."), ("num", "числ."), ("pn", "мест."), ("pref", "преф."), ("prt", "частица"), ("suf", "суфф."),
]
SEE = re.compile(r"\((?:[^()]*\s)?см\.\)\s*[\u3040-\u30ff\u4e00-\u9fff【】\d\s,、]*$")
NUMBER = re.compile(r"^\s*\d+\)\s*")
# The usual sense of frequent words written in kana: kana key -> its kanji form.
PREFER = {
    "いる": "居る", "なる": "成る", "ある": "有る", "する": "為る", "くる": "来る", "みる": "見る", "いう": "言う",
    "いく": "行く", "できる": "出来る", "いい": "良い", "よい": "良い", "ない": "無い", "こと": "事", "もの": "物",
    "とき": "時", "ところ": "所", "ほう": "方", "なか": "中", "うち": "内", "くれる": "呉れる", "あげる": "上げる",
    "もらう": "貰う", "おく": "置く", "しまう": "仕舞う", "わかる": "分かる", "ため": "為", "よう": "様",
    "まま": "儘", "ほど": "程", "ころ": "頃", "はず": "筈", "わけ": "訳", "ひと": "人", "きく": "聞く",
}
UNSAFE = str.maketrans({"|": "/", "¦": "/", "\t": " ", "\n": " "})


def pos_of(tags):
    for tag in tags:
        for prefix, name in POS:
            if tag == prefix or tag.startswith(prefix + "-") or (prefix == "v" and re.match(r"^v[1-5sz]", tag)):
                return name
    return ""


def clean_ru(text):
    text = NUMBER.sub("", text).strip()
    if not text or SEE.search(text) and not re.search(r"[а-яё]{3,}", SEE.sub("", text)):
        return ""
    text = re.sub(r"\{([^}]*)\}", r"(\1)", text).lstrip(" :;")
    if not re.search(r"[а-яёА-ЯЁa-zA-Z]", text):
        return ""
    return re.sub(r"\s+", " ", text).strip(" ;,").translate(UNSAFE)


def clean_jlpt(text):
    """「けっこん (する)」, 「コピーする」, 「(て) しまう」 -> the word itself."""
    text = re.sub(r"\([^)]*\)", "", text).replace(" ", "").strip("～〜")
    return text[:-2] if len(text) > 3 and text.endswith("する") else text


def jlpt_lists(folder):
    """(written form, reading) -> level 1 (N5) … 5 (N1)."""
    import csv
    levels = {}
    for level, n in enumerate([5, 4, 3, 2, 1], 1):
        for row in csv.DictReader(open(os.path.join(folder, f"n{n}.csv"), encoding="utf-8")):
            forms = [clean_jlpt(x) for x in row["expression"].split(";")]
            readings = [clean_jlpt(x) for x in (row["reading"] or row["expression"]).split(";")]
            pairs = list(zip(forms, readings)) if len(forms) == len(readings) else [(f, r) for f in forms for r in readings]
            # Also: columns swapped (いただく,頂く) and the honorific prefix dropped (お皿 → 皿).
            pairs += [(r, f) for f, r in pairs] + [(f[1:], r[1:]) for f, r in pairs if f[:1] in "おご" and r[:1] in "おご"]
            for f, r in pairs:
                if f and r:
                    levels[(f, r)] = min(levels.get((f, r), 9), level)
    return levels


def jlpt_of(word, levels):
    """The easiest listed (form, reading) of the entry and the forms that matched."""
    kana = [k["text"] for k in word["kana"]]
    best, forms = 9, []
    for f in [k["text"] for k in word["kanji"]] + kana:
        for r in kana:
            level = levels.get((f, r))
            if level:
                best = min(best, level)
                forms.append(f)
    return best, forms


def ai_meanings():
    """data/ja/ru_deepseek.tsv: (word, reading, first English sense) -> Russian senses."""
    path = os.path.join(os.path.dirname(__file__), "..", "data", "ja", "ru_deepseek.tsv")
    out = {}
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            parts = line.rstrip("\n").split("\t")
            if len(parts) == 4 and parts[3]:
                out[tuple(parts[:3])] = parts[3]
    return out


AI = ai_meanings()


def entry_of(word, levels):
    kanji = [k for k in word["kanji"] if "sK" not in k.get("tags", [])]
    kana = [k for k in word["kana"] if "sk" not in k.get("tags", [])] or word["kana"]
    usually_kana = "uk" in word["sense"][0].get("misc", [])
    head = (kana if usually_kana or not kanji else kanji)[0]["text"]
    reading = next((k["text"] for k in kana if kanji == [] or "*" in k.get("appliesToKanji", ["*"])
                    or head in k.get("appliesToKanji", [])), kana[0]["text"] if kana else head)
    ru, en, pos = [], [], ""
    for sense in word["sense"]:
        pos = pos or pos_of(sense["partOfSpeech"])
        r = [clean_ru(g["text"]) for g in sense["gloss"] if g["lang"] == "rus"]
        r = [x for x in r if x]
        if r:
            ru.append("; ".join(r))
        e = [g["text"].translate(UNSAFE) for g in sense["gloss"] if g["lang"] == "eng"]
        if e and len(en) < 4:
            en.append("; ".join(e[:3]))
    common = any(k.get("common") for k in word["kanji"] + word["kana"])
    if not ru and not common:
        return None
    keys = [k["text"] for k in word["kanji"] + word["kana"]]
    jlpt, listed = jlpt_of(word, levels)
    ai = AI.get((head, reading, en[0])) if not ru and en else None
    line = "|".join([head, reading, pos, "1" if common else "0", ai or "¦".join(ru[:6]), "¦".join(en), str(jlpt) if jlpt < 9 else ""]
                    + (["ai"] if ai else []))
    known = set(listed + [head]) if jlpt < 9 else set()
    return head, keys, common, bool(ru), line, jlpt, known


def main(path, jlpt_folder):
    data = json.load(open(path, encoding="utf-8"))
    levels = jlpt_lists(jlpt_folder)
    by_key, known = {}, {}
    for order, word in enumerate(data["words"]):
        e = entry_of(word, levels)
        if e is None:
            continue
        head, keys, common, has_ru, line, jlpt, listed = e
        for k in listed:
            known[k] = min(known.get(k, 9), jlpt)
        for k in dict.fromkeys(keys):
            preferred = PREFER.get(k) in (x["text"] for x in word["kanji"])
            by_key.setdefault(k, []).append((k != head, not preferred, jlpt, not common, not has_ru, order, line))
    os.makedirs(OUT, exist_ok=True)
    lines = sorted((k.encode("utf-8"), k + "\t" + "\t".join(x[-1] for x in sorted(v))) for k, v in by_key.items())
    target = os.path.join(OUT, "dict.tsv")
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        for _, line in lines:
            f.write(line + "\n")
    with open(os.path.join(OUT, "jlpt.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for k in sorted(known, key=lambda k: k.encode("utf-8")):
            f.write(f"{k}\t{known[k]}\n")
    body = open(target, "rb").read()
    manifest = {"format": 2, "source": os.path.basename(path), "keys": len(lines),
                "files": {"dict.tsv": {"bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()}}}
    with open(os.path.join(OUT, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(len(lines), "keys,", len(body), "bytes")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
