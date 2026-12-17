"""Compare two private TSV exports: python3 compare.py BEFORE AFTER REPORT_DIR.

Only summary.json and summary.md contain aggregates suitable for sharing.
private/changes.tsv is a local index into the original exports. Block numbers
are one-based, offsets are zero-based UTF-16 positions, as emitted by Kotlin.
"""
import argparse
import csv
import json
from pathlib import Path
import tempfile


FIELDS = ("surface", "reading", "gloss", "unit", "kind", "name", "context")
COUNTS = ("tokens", "units", "glossed", "missing", "phrases", "dependents", "names", "contextual")
CHANGES = ("positions", "added", "removed", *FIELDS, "gained_gloss", "lost_gloss")


def blank():
    return {"before": dict.fromkeys(COUNTS, 0), "after": dict.fromkeys(COUNTS, 0),
            "changes": dict.fromkeys(CHANGES, 0)}


def rows(path, counts):
    previous = (0, -1)
    with path.open(encoding="utf-8") as source:
        for line in source:
            block, offset, *fields = line.rstrip("\n").split("\t")
            position = int(block), int(offset)
            word, _, gloss, _, kind, name, context = fields
            if (not word or position[0] < 1 or position[1] < 0 or position <= previous
                    or kind not in ("word", "phrase", "dep") or name not in ("true", "false")):
                raise ValueError("Invalid token or position")
            previous = position
            counts["tokens"] += 1
            if kind == "dep":
                counts["dependents"] += 1
            else:
                counts["units"] += 1
                counts["glossed" if gloss.strip() else "missing"] += 1
                counts["phrases"] += kind == "phrase"
                counts["names"] += name == "true"
                counts["contextual"] += bool(context.strip())
            yield position, fields


def compare_file(old, new, writer):
    # A segmentation change can insert or delete a token. Merge by coordinate
    # instead of treating the rest of the book as changed.
    stats = blank()
    changes = stats["changes"]
    left, right = rows(old, stats["before"]), rows(new, stats["after"])
    a, b = next(left, None), next(right, None)
    while a is not None or b is not None:
        if b is None or (a is not None and a[0] < b[0]):
            position, fields = a[0], ["removed"]
            a = next(left, None)
        elif a is None or b[0] < a[0]:
            position, fields = b[0], ["added"]
            b = next(right, None)
        else:
            position = a[0]
            x, y = a[1], b[1]
            a, b = next(left, None), next(right, None)
            if x == y:
                continue
            fields = [name for name, u, v in zip(FIELDS, x, y) if u != v]
            # A word absorbed by a phrase should not count as a missing gloss.
            if x[0] == y[0] and "dep" not in (x[4], y[4]) and bool(x[2].strip()) != bool(y[2].strip()):
                fields.append("gained_gloss" if y[2].strip() else "lost_gloss")
        changes["positions"] += 1
        for field in fields:
            changes[field] += 1
        writer.writerow((old.name, *position, ",".join(fields)))
    return stats


def markdown(summary):
    lines = ["# Сравнение локальных словарных подсказок", "",
             "Номера соответствуют порядку файлов по имени. Единица — отдельное слово или начало выражения.",
             "Зависимые части выражений не входят в число единиц без перевода. Имена учитываются.",
             "", "| № | Единиц до | После | Без перевода до | После | Изменено позиций | Добавлено | Удалено |",
             "|---|---:|---:|---:|---:|---:|---:|---:|"]
    entries = [*enumerate(summary["files"], 1), ("Всего", summary["total"])]
    for number, stats in entries:
        a, b, c = stats["before"], stats["after"], stats["changes"]
        lines.append(f"| {number} | {a['units']} | {b['units']} | {a['missing']} | {b['missing']} | "
                     f"{c['positions']} | {c['added']} | {c['removed']} |")
    lines += ["", "## Изменения на совпадающих позициях", "",
              "| № | Форма | Чтение или ключ | Перевод | Единица | Тип | Имя | Контекст | Перевод появился | Исчез |",
              "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for number, stats in entries:
        values = [stats["changes"][field] for field in (*FIELDS, "gained_gloss", "lost_gloss")]
        lines.append(f"| {number} | " + " | ".join(map(str, values)) + " |")
    lines += ["", "Одна позиция может изменить несколько полей. Появление и исчезновение перевода учитываются "
              "только для той же формы, если в обоих вариантах это самостоятельная единица.",
              "Изменение перевода само по себе не доказывает улучшения качества."]
    return "\n".join(lines) + "\n"


def compare(before, after, report):
    before, after, report = (Path(p).resolve() for p in (before, after, report))
    if report in (before, after) or any(
            (p / ".git").is_file() or (p / ".git" / "HEAD").exists() for p in (report, *report.parents)):
        raise ValueError("Use a separate report directory outside repositories")
    names = sorted(p.name for p in before.glob("*.tsv"))
    if not names or names != sorted(p.name for p in after.glob("*.tsv")):
        raise ValueError("Expected matching sets of TSV files")
    private = report / "private"
    if private.is_symlink():
        raise ValueError("Unsafe output directory")
    private.mkdir(mode=0o700, parents=True, exist_ok=True)
    total = blank()
    summary = {"files": [], "total": total}
    with tempfile.TemporaryDirectory(dir=report) as temp:
        stage = Path(temp)
        with (stage / "changes.tsv").open("w", encoding="utf-8", newline="") as out:
            writer = csv.writer(out, delimiter="\t", lineterminator="\n")
            writer.writerow(("file", "block", "offset", "fields"))
            for name in names:
                old, new = before / name, after / name
                # The runner may keep source blocks alongside the token export.
                x, y = old.with_suffix(".txt"), new.with_suffix(".txt")
                if x.exists() and y.exists() and x.read_bytes() != y.read_bytes():
                    raise ValueError("Source blocks differ")
                stats = compare_file(old, new, writer)
                summary["files"].append(stats)
                for section, counts in stats.items():
                    for key, value in counts.items():
                        total[section][key] += value
        (stage / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        (stage / "summary.md").write_text(markdown(summary), encoding="utf-8")
        for target in (private / "changes.tsv", report / "summary.json", report / "summary.md"):
            source = stage / target.name
            source.chmod(0o600)
            source.replace(target)
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("before", "after", "report_dir"):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    try:
        compare(args.before, args.after, args.report_dir)
    except (OSError, ValueError, csv.Error):
        parser.exit(2, "Comparison failed. Check input format, source alignment and report directory.\n")
