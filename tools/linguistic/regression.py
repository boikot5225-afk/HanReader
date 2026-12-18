"""Synthetic offline smoke tests. Run the JVM harness on en, es and zh between
'prepare INPUT_DIR' and 'check OUTPUT_DIR'. No book files or dependencies needed.
"""
import argparse
from pathlib import Path
import sys

# Only pin fields relevant to each contrast. Targets occur once per sentence.
CASES = {
    "en": [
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
        ("Everyone except the cook stayed.", {"except": dict(reading="except/prep", gloss="кроме")}),
        ("The hall was empty except for two chairs.", {
            "except": dict(kind="phrase", unit="except for", gloss="кроме"),
            "for": dict(kind="dep", gloss="", unit=""),
        }),
        ("The sign said except. For whom?", {"except": dict(kind="word"), "For": dict(kind="word")}),
        ("Except for one truck, the road was clear.", {"one": dict(gloss="один")}),
        ("Except for what little fuel remained, the tank was empty.", {
            "what": dict(unit="what little", gloss="то немногое"), "little": dict(kind="dep")}),
        ("Except for what few cars remained, the lot was empty.", {"what": dict(unit="what few")}),
        ("What little animal is this?", {"What": dict(kind="word")}),
        ("We must except the fee from this rule.", {"except": dict(reading="except/verb", gloss="исключать")}),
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
        ("Luis se dirigió a la puerta.", {
            "dirigió": dict(gloss="направляться к", unit="dirigirse a"),
            "a": dict(kind="dep", gloss=""),
        }),
        ("Los trenes se dirigían al norte.", {"dirigían": dict(gloss="направляться к", unit="dirigirse a")}),
        ("Ana decidió dirigirse a casa.", {"dirigirse": dict(gloss="направляться к", unit="dirigirse a")}),
        ("Ana se dirigió al doctor en la puerta.", {"dirigió": dict(gloss="обращаться к", unit="dirigirse a")}),
        ("Ana se dirigió a la doctora. La puerta se abrió.", {"dirigió": dict(gloss="обращаться к")}),
        ("¿Adónde se dirigió? A la puerta.", {"dirigió": dict(gloss="направляться", unit="dirigirse")}),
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
        ("我问过她。", {"过": dict(reading="guo", gloss="частица опыта · доводилось")}),
        ("他在考虑过海的问题。", {"过": dict(reading="guò", gloss="пересечь")}),
        ("你考虑过吗？", {"过": dict(reading="guo", context="частица опыта · доводилось")}),
        ("他做过什么？", {"过": dict(reading="guo", context="частица опыта · доводилось")}),
        ("请考虑过安检后再吃饭。", {"过": dict(reading="guò", gloss="пройти")}),
        ("过了一会儿，他回来了。", {"过": dict(reading="guò", gloss="прошло (о времени)")}),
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
