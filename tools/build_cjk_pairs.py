#!/usr/bin/env python3
"""Check data/cjk/pairs.tsv and data/cjk/forms.tsv and copy them into app/src/main/assets/cjk.

The pairs are compared by hand: which Japanese word is written with the same signs as a Chinese one, and
whether it means the same. The kana endings are not compared: 笑う and 笑. This script only checks them against the dictionaries of the app and adds the
last column, the signs whose Chinese final predicts the Japanese on'yomi: 安 ān -> あん (n), 動 dòng -> どう (ng).

A pair we call the same becomes unconfirmed (?) in the assets when DeepSeek disagrees (tools/review_cjk_pairs.py,
data/cjk/deepseek.tsv), until a person looks at it and lists it in data/cjk/confirmed.tsv or changes pairs.tsv.

Usage: python3 tools/build_cjk_pairs.py          writes the assets
       python3 tools/build_cjk_pairs.py --check  only checks that they are up to date
"""
import gzip
import os
import re
import sys
import unicodedata

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
DATA = os.path.join(ROOT, "data/cjk")
ASSETS = os.path.join(ROOT, "app/src/main/assets")
VOICED = str.maketrans("かきくけこさしすせそたちつてとはひふへほ", "がぎぐげござじずぜぞだぢづでどばびぶべぼ")
HALF = str.maketrans("はひふへほ", "ぱぴぷぺぽ")
# Current readings the Chinese dictionary gives another way.
READINGS = {"佛": "fó", "匙": "chí", "长": "cháng", "泊": "bó"}
# The same for the usual words: spoken readings of 剥 削 嚼, and 还 «to give back».
SPOKEN = {("剥", "bāo"), ("削", "xiāo"), ("嚼", "jiáo"), ("还", "huán")}


def rows(path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.strip() and not line.startswith("#"):
                yield line.split("\t")


def hiragana(text):
    return "".join(chr(ord(c) - 0x60) if "ァ" <= c <= "ヶ" else c for c in text)


def signs(word):
    """The kanji of a word without its kana endings: 笑う -> 笑, 美味しい -> 美味."""
    return "".join(c for c in word if not "ぁ" <= c <= "ヿ")


def plain(syllable):
    marks = unicodedata.normalize("NFD", syllable.lower())
    return "".join(c for c in marks if not unicodedata.combining(c))


def on_readings():
    out = {}
    for f in rows(os.path.join(ASSETS, "ja/kanji.tsv")):
        out[f[0]] = [hiragana(x) for x in f[1].split("、") if x]
    return out


def split_reading(word, kana, on):
    """The on'yomi of every sign inside [kana], or None: 学生 がくせい -> [がく, せい]."""
    def forms(reading, first, last):
        found = {reading}
        if not last and reading[-1:] in "くつちき" and len(reading) > 1:
            found.add(reading[:-1] + "っ")
        if not first:
            for r in list(found):
                found.add(r[0].translate(VOICED) + r[1:])
                found.add(r[0].translate(HALF) + r[1:])
        return found

    def step(i, at):
        if i == len(word):
            return [] if at == len(kana) else None
        for reading in on.get(word[i], []):
            for form in sorted(forms(reading, i == 0, i == len(word) - 1), key=len, reverse=True):
                if kana.startswith(form, at):
                    rest = step(i + 1, at + len(form))
                    if rest is not None:
                        return [form] + rest
        return None
    return step(0, 0)


def law(word, kana, pinyin, on, stats=None):
    syllables = pinyin.split()
    parts = split_reading(word, kana, on) if len(syllables) == len(word) else None
    if not parts:
        return ""
    out = []
    for sign, part, syllable in zip(word, parts, syllables):
        p = plain(syllable)
        kind = "ng" if p.endswith("ng") else "n" if p.endswith("n") else None
        if kind is None:
            continue
        holds = part.endswith("ん") if kind == "n" else len(part) > 1 and part[-1] in "ういお"
        if stats is not None:
            stats.setdefault((kind, sign), holds)
        if holds:
            out.append(f"{sign}|{syllable}|{part}|{kind}")
    return ";".join(out)


def build():
    errors = []
    on = on_readings()
    forms = {}
    for f in rows(os.path.join(DATA, "forms.tsv")):
        if len(f) != 2 or len(f[0]) != 1 or len(f[1]) != 1 or f[0] == f[1] or f[0] in forms:
            errors.append(f"forms: {f}")
        forms[f[0]] = f[1]
    simplified = {}
    for f in rows(os.path.join(ASSETS, "zh/script.tsv")):
        if f[0] == "t":
            simplified[f[1]] = f[2]
    extra = {}
    for f in rows(os.path.join(DATA, "variants.tsv")):
        extra.setdefault(f[0], set()).add(f[1])
    def optional(name):
        path = os.path.join(DATA, name)
        return rows(path) if os.path.exists(path) else ()
    doubts = {tuple(f[:3]): f[4:6] for f in optional("deepseek.tsv") if len(f) >= 6 and f[3] != "same"}
    confirmed = {tuple(f[:3]) for f in optional("confirmed.tsv")}
    japanese = {}
    for f in rows(os.path.join(ASSETS, "ja/dict.tsv")):
        japanese[f[0]] = {e.split("|")[1] for e in f[1:]}
    chinese = {}
    with gzip.open(os.path.join(ROOT, "data/zh/lexicon.dat"), "rt", encoding="utf-8") as f:
        for line in f:
            w = line.rstrip("\n").split("\t")
            chinese[w[0]] = w[1] + " " + " ".join(re.findall(r"\[([^\]]*)\]", w[2]))
    seen, out, stats = set(), [], {}
    for f in rows(os.path.join(DATA, "pairs.tsv")):
        f += [""] * (7 - len(f))
        word, kana, zh, pinyin, kind, ja_ru, zh_ru = f
        where = f"{word} {kana}"
        if (word, kana) in seen:
            errors.append(f"{where}: twice")
        seen.add((word, kana))
        if kind not in "=~!" or len(kind) != 1:
            errors.append(f"{where}: kind {kind!r}")
        if (kind == "=") != (not ja_ru and not zh_ru) or bool(ja_ru) != bool(zh_ru):
            errors.append(f"{where}: meanings do not fit the kind")
        if kana not in japanese.get(word, ()):
            errors.append(f"{where}: not in the Japanese dictionary")
        if zh not in chinese:
            errors.append(f"{where}: {zh} is not in the Chinese dictionary")
        elif READINGS.get(zh) != pinyin and not set(plain(pinyin).split()) <= set(plain(chinese[zh]).split()) | {"yi", "bu"}:
            errors.append(f"{where}: {pinyin} against {chinese[zh][:40]}")
        if not signs(word) or len(signs(word)) != len(zh):
            errors.append(f"{where}: different length")
        for a, b in zip(signs(word), zh):
            if not (a == b or a == "々" or forms.get(a) == b or simplified.get(a) == b or b in extra.get(a, ())):
                errors.append(f"{where}: {a} is not {b}")
        if kind == "=" and (word, kana, zh) in doubts and (word, kana, zh) not in confirmed:
            kind = "?"
            ja_ru, zh_ru = doubts[(word, kana, zh)]
        out.append("\t".join([word, kana, zh, pinyin, kind, ja_ru, zh_ru, law(word, kana, pinyin, on, stats)]).rstrip("\t"))
    pairs = {tuple(line.split("\t")[:2]): line.split("\t")[2] for line in out}
    usual = {}
    for f in optional("usual.tsv"):
        where = "usual " + " ".join(f[:3])
        if len(f) != 5 or not all(f):
            errors.append(f"{where}: five fields are needed")
            continue
        word, kana, zh, pinyin, ru = f
        words = usual.setdefault((word, kana), [])
        if kana not in japanese.get(word, ()):
            errors.append(f"{where}: not in the Japanese dictionary")
        if zh not in chinese:
            errors.append(f"{where}: not in the Chinese dictionary")
        elif chinese[zh].strip() and (zh, pinyin) not in SPOKEN and not set(plain(pinyin).split()) <= set(plain(chinese[zh]).split()):
            errors.append(f"{where}: {pinyin} against {chinese[zh][:40]}")
        if len(pinyin.split()) != len(zh) or pinyin != pinyin.lower() or "|" in ru or ";" in ru:
            errors.append(f"{where}: {pinyin} {ru}")
        if pairs.get((word, kana)) == zh:
            errors.append(f"{where}: is the pair itself")
        if len(words) == 2 or any(w.startswith(zh + "|") for w in words):
            errors.append(f"{where}: twice")
        words.append("|".join((zh, pinyin, ru)))
    texts = {
        "usual.tsv": "# Built by tools/build_cjk_pairs.py from data/cjk/usual.tsv; do not edit.\n"
                     + "".join("\t".join((*key, ";".join(words))) + "\n" for key, words in usual.items()),
        "pairs.tsv": "# Built by tools/build_cjk_pairs.py from data/cjk/pairs.tsv; do not edit.\n" + "\n".join(out) + "\n",
        "forms.tsv": "# Built by tools/build_cjk_pairs.py from data/cjk/forms.tsv; do not edit.\n"
                     + "\n".join(a + "\t" + b for a, b in forms.items()) + "\n",
    }
    return texts, errors, stats


def main():
    texts, errors, stats = build()
    for e in errors[:60]:
        print(e, file=sys.stderr)
    if errors:
        sys.exit(f"{len(errors)} errors")
    target = os.path.join(ASSETS, "cjk")
    stale = []
    for name, text in texts.items():
        path = os.path.join(target, name)
        old = open(path, encoding="utf-8").read() if os.path.exists(path) else None
        if old == text:
            continue
        stale.append(name)
        if "--check" not in sys.argv:
            os.makedirs(target, exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                f.write(text)
    if stale and "--check" in sys.argv:
        sys.exit("Out of date: " + ", ".join(stale))
    for kind in ("n", "ng"):
        held = [v for (k, _), v in stats.items() if k == kind]
        print(f"-{kind}: holds for {sum(held)} of {len(held)} signs")
    print("Checked", texts["pairs.tsv"].count("\n") - 1, "pairs,", texts["usual.tsv"].count("\n") - 1, "usual words,", texts["forms.tsv"].count("\n") - 1, "forms")


if __name__ == "__main__":
    main()
