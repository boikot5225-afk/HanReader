"""Synthetic offline smoke tests. Run the JVM harness on en, es and zh between
'prepare INPUT_DIR' and 'check OUTPUT_DIR'. No book files or dependencies needed.
"""
import argparse
from pathlib import Path
import sys

# Only pin fields relevant to each contrast. Targets occur once per sentence.
CASES = {
    "en": [
        ("He got his convertible out of the garage.", {"convertible": dict(reading="convertible/noun", gloss="кабриолет")}),
        ("I found my convertible where I left it.", {"convertible": dict(gloss="кабриолет")}),
        ("We rented a convertible sedan.", {"convertible": dict(reading="convertible/adj", gloss="с откидным верхом")}),
        ("They issued a convertible bond.", {"convertible": dict(context="")}),
        ("A convertible currency.", {"convertible": dict(context="")}),
        ("The convertible. Cars waited outside.", {"convertible": dict(context="")}),
        ("The army called him up.", {"called": dict(context=""), "up": dict(context="")}),
        ("The teacher called her up to the board.", {"called": dict(context="")}),
        ("The coach called him up on the phone.", {"called": dict(context="позвонить")}),
        ("She called me up.", {"called": dict(context="позвонить"), "me": dict(kind="word"), "up": dict(context="часть call up")}),
        ("He calls her on the phone.", {"calls": dict(gloss="позвонить")}),
        ("She called him up to the stage.", {"called": dict(context=""), "up": dict(context="")}),
        ("They called her a genius.", {"called": dict(context="")}),
        ("I called him. Up the stairs he went.", {"called": dict(context="")}),
        ("I told you to go jump in the lake.", {"told": dict(context="велеть"), "go": dict(gloss="иди к чёрту", kind="phrase")}),
        ("I told you so.", {"I": dict(unit="I told you so")}),
        ("He told me to go.", {"told": dict(context="велеть"), "go": dict(kind="word")}),
        ("He told Anna to go.", {"told": dict(context="велеть"), "go": dict(kind="word")}),
        ("He told someone to go.", {"told": dict(context="велеть"), "go": dict(kind="word")}),
        ("He told me not to go.", {"told": dict(context="велеть"), "go": dict(kind="word")}),
        ("Two coffees to go.", {"to": dict(kind="phrase")}),
        ("Something told me to stop.", {"told": dict(context="подсказать")}),
        ("I expect you now to keep your promise.", {"expect": dict(context="")}),
        ("He told her to wait.", {"told": dict(gloss="велеть", reading="tell/verb")}),
        ("He told her a story.", {"told": dict(gloss="рассказывать", context="")}),
        ("She told us not to leave.", {"told": dict(context="велеть")}),
        ("She told it to us.", {"told": dict(context="")}),
        ("We go where we are told.", {"told": dict(context="велеть")}),
        ("That is what I am told.", {"told": dict(context="")}),
        ("We were told to stay.", {"told": dict(context="велеть")}),
        ("Is the doctor expecting you?", {"expecting": dict(gloss="ждать", reading="expect/verb")}),
        ("I wasn't expecting you to answer.", {"expecting": dict(context="")}),
        ("We expect him tonight.", {"expect": dict(context="ждать")}),
        ("We expect to win.", {"expect": dict(gloss="надеяться", context="")}),
        ("We expect her call.", {"expect": dict(context="")}),
        ("They waved at Velma.", {"at": dict(reading="at/prep"), "Velma": dict(name="true")}),
        ("A big Packard stopped.", {"big": dict(reading="big/adj", name="false")}),
        ("I can paint.", {"can": dict(reading="can/verb")}),
        ("She found a coffee can.", {"can": dict(reading="can/noun")}),
        ("He works on the fifth floor.", {"floor": dict(gloss="этаж", context="этаж")}),
        ("I cleaned the floor yesterday.", {"floor": dict(gloss="пол", context="")}),
        ("“Welcome,” she purred.", {"purred": dict(context="промурлыкала")}),
        ("The cat purred in my lap.", {"purred": dict(context="", gloss="мурлыкать")}),
        ("We need more elbow room here.", {
            "elbow": dict(kind="phrase", unit="elbow room"),
            "room": dict(kind="dep", gloss="", unit=""),
        }),
        ("Her elbow was sore.", {"elbow": dict(kind="word", unit="elbow")}),
    ],
    "es": [
        ("Había que esperar.", {"Había": dict(unit="hay que", gloss="нужно"), "que": dict(kind="dep", gloss=""), "esperar": dict(kind="word")}),
        ("Habrá que volver.", {"Habrá": dict(unit="hay que")}),
        ("Habría que salir.", {"Habría": dict(unit="hay que")}),
        ("Había una carta que leer.", {"Había": dict(unit="haber")}),
        ("No sabía si había quejas.", {"había": dict(unit="haber")}),
        ("Había que, según Ana, salir.", {"Había": dict(unit="haber"), "que": dict(kind="word")}),
        ("Hay que ver.", {"Hay": dict(unit="hay que ver")}),
        ("Llamaron a la puerta.", {"Llamaron": dict(gloss="постучать", reading="llamar#постучать")}),
        ("Voy a llamar a la puerta de casa.", {"llamar": dict(gloss="постучать")}),
        ("Llamé a la puerta.", {"Llamé": dict(gloss="постучать")}),
        ("Hay que llamar a la doctora.", {"llamar": dict(gloss="звать")}),
        ("Voy a llamar. A la puerta llegó Luis.", {"llamar": dict(gloss="звать")}),
        ("Quiero llamar a «La Puerta».", {"llamar": dict(gloss="звать")}),
        ("Voy a llamar al móvil.", {"llamar": dict(gloss="позвонить")}),
        ("Quiero llamar por teléfono.", {"llamar": dict(gloss="позвонить", reading="llamar#позвонить")}),
        ("Puedo llamar yo misma al móvil de Luis.", {"llamar": dict(gloss="позвонить")}),
        ("Estaba llamándote al móvil.", {"llamándote": dict(gloss="позвонить")}),
        ("¿Cómo vas a llamar a tu perro?", {"llamar": dict(gloss="звать")}),
        ("¿Cómo se llama el teléfono?", {"Cómo": dict(unit="cómo se llama"), "llama": dict(kind="dep", gloss="")}),
        ("Luis sonrió dirigiéndose a la mesa.", {"a": dict(gloss="к", reading="a#к", unit="a")}),
        ("Luis sonrió dirigiéndose a la escuela.", {"a": dict(gloss="в", context="")}),
        ("Encontré una marca de lectura.", {"de": dict(gloss="для", reading="de#для", unit="de")}),
        ("Encontré una marca de Portugal.", {"de": dict(gloss="из", context="")}),
        ("Juan tocaba el saxofón en casa.", {
            "Juan": dict(name="true"), "tocaba": dict(gloss="играть на инструменте", unit="tocar"),
        }),
        ("Mi amiga tocaba la pared.", {"tocaba": dict(gloss="трогать", unit="tocar")}),
        ("Hoy vimos el casco viejo de la ciudad.", {"casco": dict(gloss="исторический центр")}),
        ("Este casco viejo pesa mucho.", {"casco": dict(gloss="шлем", name="false")}),
        ("El portero detuvo el balón.", {"portero": dict(gloss="вратарь")}),
        ("Los vecinos llamaron al portero.", {"portero": dict(gloss="консьерж")}),
        ("Me gusta el café con leche.", {
            "café": dict(unit="café con leche", gloss="кофе с молоком"),
            "con": dict(kind="dep"), "leche": dict(kind="dep"),
        }),
    ],
    "zh": [
        ("你别问我。", {"别": dict(gloss="не (запрет)")}),
        ("你们别过来。", {"别": dict(gloss="не (запрет)")}),
        ("你别生气。", {"别": dict(gloss="не (запрет)")}),
        ("她别过头去。", {"别": dict(context="")}),
        ("他腰间别着一支笔。", {"别": dict(context="")}),
        ("别。问我吧。", {"别": dict(context="")}),
        ("电池大概可以用五个小时。", {"大概": dict(gloss="приблизительно")}),
        ("明天大概会下雨。", {"大概": dict(gloss="вероятно")}),
        ("窗户大概是被风吹开的。", {"大概": dict(gloss="вероятно")}),
        ("她大概是三十岁。", {"大概": dict(gloss="приблизительно")}),
        ("大概过了半个小时。", {"大概": dict(gloss="приблизительно")}),
        ("他的姓曾是王。", {"曾": dict(reading="céng", gloss="когда-то")}),
        ("曾日华在等车。", {"曾日华": dict(reading="ZēngRìhuá", gloss="Цзэн Жихуа", unit="曾日华", name="true")}),
        ("请问曾日华住在哪儿？", {"曾日华": dict(reading="ZēngRìhuá", unit="曾日华", name="true")}),
        ("他曾在这里工作。", {"曾": dict(reading="céng", gloss="когда-то", unit="曾", name="false", context="")}),
        ("我曾偶然见到他。", {"曾": dict(reading="céng", unit="曾", name="false", context="")}),
        ("我姓曾。", {"曾": dict(reading="Zēng", gloss="Цзэн (фамилия)")}),
        ("王明背起书包。", {"王明": dict(name="true"), "背": dict(reading="bēi")}),
        ("他弓起背看书。", {"背": dict(reading="bèi", gloss="спина")}),
        ("这箱苹果很重。", {"重": dict(reading="zhòng", context="")}),
        ("她重又站起来。", {"重": dict(reading="chóng", context="снова")}),
        ("李总今天很忙。", {"总": dict(gloss="директор")}),
        ("我总想回家。", {"总": dict(gloss="всегда", name="false")}),
        ("她冷喝一句。", {"喝": dict(reading="hè", gloss="крикнуть")}),
        ("妹妹喝了一口茶。", {"喝": dict(reading="hē", gloss="пить")}),
    ],
}
FIELDS = "line offset text reading gloss unit kind name context".split()


def prepare(directory):
    directory.mkdir(parents=True, exist_ok=True)
    for lang, cases in CASES.items():
        with (directory / f"{lang}.txt").open("w", encoding="utf-8") as out:
            for i, (sentence, _) in enumerate(cases, 1):
                print(i, sentence, sep="\t", file=out)


def check(path, cases):
    rows = {}
    with path.open(encoding="utf-8") as stream:
        for number, line in enumerate(stream, 1):
            values = line.rstrip("\n").split("\t")
            if len(values) != len(FIELDS):
                raise ValueError(f"{path}:{number}: expected {len(FIELDS)} fields")
            row = dict(zip(FIELDS, values))
            i, offset = int(row["line"]), int(row["offset"])
            # All test data is BMP, so Python and Kotlin offsets agree.
            if (not 1 <= i <= len(cases) or offset < 0 or not row["text"]
                    or not cases[i - 1][0].startswith(row["text"], offset)
                    or (i, offset) in rows):
                raise ValueError(f"{path}:{number}: unexpected or duplicate token position")
            rows[i, offset] = row

    errors = []
    for i, (sentence, targets) in enumerate(cases, 1):
        for word, expected in targets.items():
            row = rows.get((i, sentence.index(word)))
            label = f"{path.stem}:{i} {sentence} [{word}]"
            if not row or row["text"] != word:
                errors.append(f"{label} missing or incorrectly segmented")
                continue
            for field, value in expected.items():
                if row[field] != value:
                    errors.append(f"{label} {field}: expected {value!r}, got {row[field]!r}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("prepare", "check"))
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.directory)
        return
    failures = []
    for lang, cases in CASES.items():
        try:
            failures.extend(check(args.directory / f"{lang}.tsv", cases))
        except (OSError, ValueError) as exc:
            failures.append(str(exc))
    if failures:
        sys.exit("\n".join(failures))
    print(f"Passed {sum(map(len, CASES.values()))} synthetic cases ({', '.join(CASES)})")


if __name__ == "__main__":
    main()
