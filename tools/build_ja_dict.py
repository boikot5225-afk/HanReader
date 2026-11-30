#!/usr/bin/env python3
"""Builds app/src/main/assets/ja/dict.tsv from jmdict-simplified (JMdict, CC BY-SA 4.0, EDRDG).

    gh release download -R scriptin/jmdict-simplified -p 'jmdict-all-*.json.tgz'
    tar xzf jmdict-all-*.json.tgz
    python3 tools/build_ja_dict.py jmdict-all-*.json

Every written form (kanji and kana) of a kept entry is a key. A line is
    key \t entry \t entry ...
(entries headed by the key first, then common ones) and an entry is
    word|reading|pos|common|ru¦ru¦...|en¦en¦...
sorted by the UTF-8 bytes of the key (the app's SortedTsv binary-searches it in place).
Kept: entries with a Russian gloss and entries marked common. Russian glosses are cleaned of
numbering and cross references («(см.) さしみ»); the labels (кн.), (перен.) stay.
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


def entry_of(word):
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
    line = "|".join([head, reading, pos, "1" if common else "0", "¦".join(ru[:6]), "¦".join(en)])
    return head, keys, common, bool(ru), line


def main(path):
    data = json.load(open(path, encoding="utf-8"))
    by_key = {}
    for order, word in enumerate(data["words"]):
        e = entry_of(word)
        if e is None:
            continue
        head, keys, common, has_ru, line = e
        for k in dict.fromkeys(keys):
            by_key.setdefault(k, []).append((k != head, not common, not has_ru, order, line))
    os.makedirs(OUT, exist_ok=True)
    lines = sorted((k.encode("utf-8"), k + "\t" + "\t".join(x[4] for x in sorted(v))) for k, v in by_key.items())
    target = os.path.join(OUT, "dict.tsv")
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        for _, line in lines:
            f.write(line + "\n")
    body = open(target, "rb").read()
    manifest = {"format": 1, "source": os.path.basename(path), "keys": len(lines),
                "files": {"dict.tsv": {"bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()}}}
    with open(os.path.join(OUT, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(len(lines), "keys,", len(body), "bytes")


if __name__ == "__main__":
    main(sys.argv[1])
