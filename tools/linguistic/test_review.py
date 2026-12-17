"""Synthetic fixtures only. Run python3 -m unittest discover -s tools/linguistic."""
import csv
import json
from pathlib import Path
import tempfile
import unittest

if __package__:
    from . import review
else:
    import review


class ReviewTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.engine = root / "engine.tsv"
        self.text = root / "input.txt"
        self.directory = root / "private"
        self.text.write_text("7\t🍋 Look up!\n8\t名字。\n9\tSin.\n", encoding="utf-8")
        self.engine.write_text(
            "1\t3\tLook\tlook up\tнайти\tlook up\tphrase\tfalse\t\n"
            "1\t8\tup\t\t\t\tdep\tfalse\t\n"
            "2\t0\t名字\tmíngzi\tимя\t名字\tword\ttrue\t\n"
            "3\t0\tSin\tsin/prep\t\tsin\tword\tfalse\t\n", encoding="utf-8")

    def sample(self, directory=None, size=3):
        return review.sample(self.engine, directory or self.directory, self.text, size, "fixed")

    def read(self, name):
        with (self.directory / name).open(encoding="utf-8", newline="") as f:
            return list(csv.DictReader(f, delimiter="\t"))

    def grade(self, reviewer, scores):
        path = self.directory / f"reviewer{reviewer}.tsv"
        rows = self.read(path.name)
        for row in rows:
            row.update(grade=scores[row["word"]], note="личный комментарий " + str(reviewer))
        with path.open("w", encoding="utf-8", newline="") as f:
            out = csv.DictWriter(f, review.FIELDS, delimiter="\t")
            out.writeheader()
            out.writerows(reversed(rows))  # The reviewer may have sorted their own copy.

    def test_repeatable_blind_sheets_include_missing_hints_and_handle_utf16(self):
        summary = self.sample()
        self.assertEqual((3, 1), (summary["eligible"], summary["dependents"]))
        a, b = (self.read(f"reviewer{n}.tsv") for n in (1, 2))
        self.assertTrue({r["id"] for r in a}.isdisjoint(r["id"] for r in b))
        self.assertEqual({"名字", "Sin", "Look"}, {r["word"] for r in a})
        self.assertEqual({r["context"] for r in a}, {r["context"] for r in b})
        self.assertIn("🍋 ⟦Look⟧ up!", {r["context"] for r in a})
        self.assertNotIn("block", a[0])
        self.assertFalse(any(r["grade"] or r["note"] for r in a + b))
        second = self.directory.with_name("again")
        self.sample(second)
        self.assertEqual((second / "reviewer1.tsv").read_bytes(), (self.directory / "reviewer1.tsv").read_bytes())
        with self.assertRaises(FileExistsError):
            self.sample()

    def test_third_reviewer_sees_only_conflicts_without_prior_notes(self):
        self.sample()
        self.grade(1, {"Look": "A", "名字": "B", "Sin": "U"})
        self.grade(2, {"Look": "A", "名字": "C", "Sin": "U"})
        self.assertEqual(1, review.review(self.directory)["conflicts"])
        third = self.read("reviewer3.tsv")
        self.assertEqual(["名字"], [r["word"] for r in third])
        self.assertEqual(("", ""), (third[0]["grade"], third[0]["note"]))
        with self.assertRaises(ValueError):
            review.review(self.directory, resolve=True)
        self.grade(3, {"名字": "A"})
        report = review.review(self.directory, resolve=True)
        self.assertEqual(2, report["agreed"])
        self.assertEqual(2, report["evaluable"])
        self.assertEqual(dict(A=2, B=0, C=0, U=1), report["grades"])
        self.assertEqual(report, json.loads((self.directory / "summary.json").read_text()))
        final = {row["word"]: row for row in self.read("final.tsv")}
        self.assertEqual("A", final["名字"]["final"])
        self.assertEqual("3", final["Look"]["offset"])
        self.assertEqual("", final["Look"]["grade3"])

    def test_no_conflict_needs_no_third_grade(self):
        self.sample()
        for n in (1, 2):
            self.grade(n, {"Look": "A", "名字": "A", "Sin": "U"})
        review.review(self.directory)
        self.assertEqual([], self.read("reviewer3.tsv"))
        self.assertEqual(3, review.review(self.directory, resolve=True)["agreed"])

    def test_rejects_bad_grades_and_swapped_or_edited_examples(self):
        self.sample()
        path = self.directory / "reviewer1.tsv"
        self.grade(1, {"Look": "AB", "名字": "B", "Sin": "U"})
        with self.assertRaises(ValueError):
            review.review(self.directory)
        self.grade(1, {"Look": "A", "名字": "B", "Sin": "U"})
        self.grade(2, {"Look": "A", "名字": "B", "Sin": "U"})
        original = path.read_text(encoding="utf-8")
        other = (self.directory / "reviewer2.tsv").read_text(encoding="utf-8")
        for modified in (other, original.replace("名字", "OTHER"), original + original.splitlines()[1] + "\n",
                         "\n".join(original.splitlines()[:-1])):
            path.write_text(modified, encoding="utf-8")
            with self.assertRaises(ValueError):
                review.review(self.directory)
        self.assertFalse((self.directory / "reviewer3.tsv").exists())

    def test_rejects_insufficient_pool_and_mismatched_book(self):
        with self.assertRaises(ValueError):
            self.sample(size=4)
        self.text.write_text("7\tWrong text\n", encoding="utf-8")
        with self.assertRaises(ValueError):
            self.sample()
        self.assertFalse(self.directory.exists())


if __name__ == "__main__":
    unittest.main()
