import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

if __package__:
    from .compare import compare
else:
    from compare import compare


def token(offset, word="机密", gloss="секрет", kind="word", block=1):
    return f"{block}\t{offset}\t{word}\treadingKey\t{gloss}\tunitKey\t{kind}\tfalse\tcontextKey\n"


class CompareTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.before, self.after, self.out = (self.base / name for name in ("before", "after", "report"))
        self.before.mkdir()
        self.after.mkdir()

    def pair(self, old, new, filename="secretVolume.tsv"):
        for folder, data in ((self.before, old), (self.after, new)):
            (folder / filename).write_text(data, encoding="utf-8")

    def report(self):
        return compare(self.before, self.after, self.out)

    def cli(self):
        return subprocess.run([sys.executable, str(Path(__file__).with_name("compare.py")),
                               self.before, self.after, self.out], capture_output=True, text=True)

    def test_summaries_exclude_identifiers_and_text(self):
        self.pair(token(0), token(0, gloss="исправлено"))
        self.pair(token(2), token(2), "anotherSecret.tsv")
        result = self.cli()
        self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))
        data = (self.out / "summary.json").read_text(encoding="utf-8")
        for value in ("secretVolume", "anotherSecret", "机密", "секрет", "исправлено",
                      "readingKey", "unitKey", "contextKey"):
            self.assertNotIn(value, data + (self.out / "summary.md").read_text(encoding="utf-8"))
        summary = json.loads(data)
        self.assertEqual(summary["total"]["before"]["tokens"], 2)
        self.assertEqual([f["changes"]["positions"] for f in summary["files"]], [0, 1])
        private = self.out / "private" / "changes.tsv"
        with private.open(encoding="utf-8") as f:
            self.assertEqual(list(csv.reader(f, delimiter="\t")),
                             [["file", "block", "offset", "fields"], ["secretVolume.tsv", "1", "0", "gloss"]])

    def test_changed_segmentation_does_not_shift_later_matches(self):
        self.pair(token(0) + token(2) + token(0, block=2),
                  token(0, word="机") + token(1, word="密") + token(0, block=2))
        changes = self.report()["total"]["changes"]
        self.assertEqual(changes["positions"], 3)
        for key in ("added", "removed", "surface"):
            self.assertEqual(changes[key], 1)

    def test_phrase_dependents_are_not_missing_glosses(self):
        self.pair(token(0, gloss="") + token(2) + token(3),
                  token(0, kind="phrase") + token(2, gloss="", kind="dep") + token(3, gloss=""))
        total = self.report()["total"]
        self.assertEqual(total["after"]["units"], 2)
        self.assertEqual(total["after"]["missing"], 1)
        self.assertEqual(total["changes"]["lost_gloss"], 1)
        self.assertEqual(total["changes"]["gained_gloss"], 1)

    def test_incompatible_exports_do_not_emit_partial_results_or_log_contents(self):
        for invalid in ("classifiedFragment", token(0) * 2, token(4) + token(0), token(-1)):
            with self.subTest():
                self.pair(token(0), invalid)
                result = self.cli()
                self.assertEqual(result.returncode, 2)
                for private in ("secretVolume", "classifiedFragment", "机密", str(self.base)):
                    self.assertNotIn(private, result.stdout + result.stderr)
                self.assertFalse((self.out / "summary.json").exists())
                self.assertFalse((self.out / "private" / "changes.tsv").exists())

    def test_mismatched_sources_or_missing_files_fail(self):
        self.pair(token(0), token(0))
        for path in (self.before, self.after):
            (path / "secretVolume.txt").write_text(path.name, encoding="utf-8")
        with self.assertRaises(ValueError):
            self.report()
        (self.after / "secretVolume.tsv").unlink()
        with self.assertRaises(ValueError):
            self.report()

    def test_refuses_git_output_and_redirected_private_directory(self):
        self.pair(token(0), token(0))
        self.out.mkdir()
        (self.out / "private").symlink_to(self.after, target_is_directory=True)
        with self.assertRaises(ValueError):
            self.report()
        self.assertFalse((self.after / "changes.tsv").exists())
        (self.out / "private").unlink()
        (self.out / ".git").write_text("gitdir: elsewhere", encoding="utf-8")
        with self.assertRaises(ValueError):
            self.report()


if __name__ == "__main__":
    unittest.main()
