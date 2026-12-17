#!/usr/bin/env python3
"""Слепая проверка подсказок. Передавайте каждому проверяющему только его TSV.

sample ENGINE.tsv PRIVATE_DIR --text BOOK.txt --size 30 --seed 452
    Выбирает позиции среди голов выражений и отдельных слов, включая имена и пропуски.
    Оба проверяющих независимо заполняют grade и при желании note в своих листах.
conflicts PRIVATE_DIR
    Готовит reviewer3.tsv для третьего проверяющего без предыдущих оценок.
resolve PRIVATE_DIR
    Объединяет совпадения и решения третьего в final.tsv и summary.json.

A — значение подходит в данном контексте, допустима словарная форма.
B — значение связано с контекстом, но недостаточно или вводит в заблуждение.
C — значение неверно.
U — нельзя оценить, например имя, пропущенная подсказка или мало контекста.

Книга и результаты остаются локальными. Сохраняйте листы как UTF-8 TSV.
"""
import argparse
import csv
from collections import Counter
import hashlib
import heapq
import json
from pathlib import Path
import sys


GRADES = "ABCU"
FIELDS = ("id", "context", "word", "reading", "gloss", "kind", "name", "grade", "note")


def digest(*parts):
    return hashlib.sha256(json.dumps(parts, ensure_ascii=False).encode()).hexdigest()


def candidates(engine, counts):
    # Same positions across engine versions even if the translation or reading changes.
    previous = (0, -1)
    with engine.open(encoding="utf-8-sig") as source:
        for line_no, line in enumerate(source, 1):
            fields = line.rstrip("\n").split("\t")
            if len(fields) != 9:
                raise ValueError(f"Строка движка {line_no}: нужно 9 полей")
            block, offset, word, reading, gloss, _, kind, name, _ = fields
            if not block.isdecimal() or not offset.isdecimal():
                raise ValueError(f"Строка движка {line_no}: неверная позиция")
            pos = (int(block), int(offset))
            if (pos[0] < 1 or pos <= previous or not word or kind not in ("dep", "word", "phrase")
                    or name not in ("true", "false")):
                raise ValueError(f"Строка движка {line_no}: некорректная или повторная позиция")
            previous = pos
            if kind == "dep":
                counts["dependents"] += 1
                continue
            counts["eligible"] += 1
            yield dict(block=pos[0], offset=pos[1], word=word, reading=reading, gloss=gloss,
                       kind=kind, name=name)


def add_context(rows, text):
    # The JVM reports UTF-16 offsets; Python slices Unicode code points.
    by_block = {}
    for row in rows:
        by_block.setdefault(row["block"], []).append(row)
    with text.open(encoding="utf-8-sig") as source:
        for block, line in enumerate(source, 1):
            if block not in by_block:
                continue
            _, sep, paragraph = line.rstrip("\n").partition("\t")
            if not sep:
                raise ValueError(f"В блоке {block} нет столбца с текстом")
            data = paragraph.encode("utf-16-le")
            for row in by_block.pop(block):
                prefix = data[:2 * row["offset"]].decode("utf-16-le")
                start = len(prefix)
                end = start + len(row["word"])
                if not paragraph.startswith(row["word"], start):
                    raise ValueError(f"Текст не совпадает с разметкой в блоке {block}")
                row["context"] = prefix[-90:] + "⟦" + row["word"] + "⟧" + paragraph[end:end + 90]
    if by_block:
        raise ValueError(f"В книге нет блока {min(by_block)}")


def safe_cell(value):
    # Keep source text and reviewer notes inert in a spreadsheet.
    return "'" + value if isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@")) else value


def write_sheet(path, fields, rows):
    with path.open("x", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fields, delimiter="\t", lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow({k: safe_cell(row.get(k, "")) for k in fields})


def sheet(rows, reviewer):
    result = {}
    for row in rows:
        item = {k: safe_cell(row[k]) for k in FIELDS[1:-2]}
        item["id"] = row["ids"][reviewer - 1]
        result[item["id"]] = item
    return [result[key] for key in sorted(result)]


def sample(engine, directory, text, size, seed):
    if size <= 0:
        raise ValueError("Размер выборки должен быть положительным")
    counts = Counter()
    rows = heapq.nsmallest(size, candidates(engine, counts),
                           key=lambda r: digest(seed, r["block"], r["offset"]))
    if len(rows) != size:
        raise ValueError(f"Запрошено {size}, доступно {len(rows)}")
    add_context(rows, text)
    for row in rows:
        row["ids"] = [digest(seed, reviewer, row)[:24] for reviewer in (1, 2, 3)]
    directory.mkdir(parents=True, mode=0o700, exist_ok=False)
    (directory / ".gitignore").write_text("*\n", encoding="utf-8")
    result = dict(seed=seed, size=size, eligible=counts["eligible"],
                  dependents=counts["dependents"], rows=rows)
    (directory / "private.json").write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8")
    for reviewer in (1, 2):
        write_sheet(directory / f"reviewer{reviewer}.tsv", FIELDS, sheet(rows, reviewer))
    return {k: v for k, v in result.items() if k != "rows"}


def read_answers(directory, rows, reviewer):
    path = directory / f"reviewer{reviewer}.tsv"
    pending = {r["id"]: r for r in sheet(rows, reviewer)}
    answers = {}
    with path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f, delimiter="\t")
        if reader.fieldnames != list(FIELDS):
            raise ValueError(f"{path.name}: изменена шапка")
        for row in reader:
            expected = pending.pop(row["id"], None)
            if not expected or None in row or any(row[k] != v for k, v in expected.items()):
                raise ValueError(f"{path.name}, строка {reader.line_num}: изменён пример или повторный ID")
            grade = (row["grade"] or "").strip().upper()
            if grade not in set(GRADES):
                raise ValueError(f"{path.name}, строка {reader.line_num}: нужна оценка A, B, C или U")
            answers[row["id"]] = (grade, row["note"] or "")
    if pending:
        raise ValueError(f"{path.name}: пропущено {len(pending)} примеров")
    return [answers[r["ids"][reviewer - 1]] for r in rows]


def review(directory, resolve=False):
    summary = json.loads((directory / "private.json").read_text(encoding="utf-8"))
    rows = summary.pop("rows")
    pairs = list(zip(read_answers(directory, rows, 1), read_answers(directory, rows, 2)))
    disputed = [r for r, (a, b) in zip(rows, pairs) if a[0] != b[0]]
    summary.update(agreed=len(rows) - len(disputed), conflicts=len(disputed))
    if not resolve:
        write_sheet(directory / "reviewer3.tsv", FIELDS, sheet(disputed, 3))
        return summary
    third = iter(read_answers(directory, disputed, 3))
    counts = Counter()
    final = []
    for row, (a, b) in zip(rows, pairs):
        decision = next(third) if a[0] != b[0] else ("", "")
        grade = decision[0] or a[0]
        counts[grade] += 1
        final.append(dict(row, grade1=a[0], note1=a[1], grade2=b[0], note2=b[1],
                          grade3=decision[0], note3=decision[1], final=grade))
    summary.update(grades={g: counts[g] for g in GRADES}, evaluable=len(rows) - counts["U"])
    write_sheet(directory / "final.tsv",
                ("block", "offset", *FIELDS[1:-2], "grade1", "note1", "grade2", "note2",
                 "grade3", "note3", "final"), final)
    with (directory / "summary.json").open("x", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
    return summary


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    pick = commands.add_parser("sample", epilog=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    pick.add_argument("engine", type=Path)
    pick.add_argument("directory", type=Path, help="Новый приватный каталог вне репозитория")
    pick.add_argument("--text", type=Path, help="Книга в формате глава TAB текст, по умолчанию рядом с TSV")
    pick.add_argument("--size", type=int, default=30)
    pick.add_argument("--seed", default="452")
    for command in ("conflicts", "resolve"):
        commands.add_parser(command).add_argument("directory", type=Path)
    args = parser.parse_args(argv)
    try:
        if args.command == "sample":
            result = sample(args.engine, args.directory, args.text or args.engine.with_suffix(".txt"),
                            args.size, args.seed)
        else:
            result = review(args.directory, resolve=args.command == "resolve")
    except (ValueError, OSError, csv.Error) as exc:
        parser.error(str(exc))
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
