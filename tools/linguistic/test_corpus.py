"""Synthetic, offline tests. Run with python3 -m unittest discover -s tools/linguistic."""
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

if __package__:
    from . import corpus
else:
    import corpus


def epub(path, key):
    with ZipFile(path, "w") as archive:
        archive.writestr("META-INF/container.xml",
                         '<root><rootfile full-path="OPS/book.opf"/></root>')
        items, refs = [], []
        for i in range(20):
            items.append(f'<item id="s{i}" href="chapters/a%20{i}.xhtml"/>')
            refs.append(f'<itemref idref="s{i}"/>')
            archive.writestr(f"OPS/chapters/a {i}.xhtml",
                             f'<html xmlns="http://www.w3.org/1999/xhtml"><body>'
                             f'<p>{key} <b>{i}</b>   end</p><div>Shared</div></body></html>')
        archive.writestr("OPS/book.opf", '<package><manifest>' + ''.join(items[::-1]) +
                         '</manifest><spine>' + ''.join(refs) + '</spine></package>')


class CorpusTest(unittest.TestCase):
    def test_cli_data_and_privacy(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output = root / "prepared"
            sections = "".join(f"<section><p>en {i} end</p><p>SHARED</p></section>"
                               for i in range(36))
            (root / "en.fb2").write_text(f"<FictionBook><body>{sections}</body></FictionBook>")
            for key in ("es", "mega", "death", "long"):
                epub(root / (key + ".epub"), key)
            manifest = corpus.build(root, output)
            self.assertEqual(json.loads((output / "manifest.json").read_text()), manifest)
            self.assertNotIn("Shared", json.dumps(manifest))
            self.assertEqual((output / "all/es.txt").read_text().splitlines()[:4],
                             ["0\tes 0 end", "0\tShared", "1\tes 1 end", "1\tShared"])
            self.assertEqual(manifest["all"]["en"]["blocks"], 72)
            seen = set()
            for key, audited in corpus.AUDITED.items():
                ids = set()
                for part in corpus.RATIOS:
                    selected = set(manifest[part][key]["sections"])
                    self.assertTrue(selected)
                    self.assertFalse(ids & selected)
                    ids.update(selected)
                    path = output / part / (key + ".txt")
                    for row in path.read_text().splitlines():
                        section, text = row.split("\t")
                        self.assertIn(int(section), selected)
                        self.assertNotIn(text.casefold(), seen)
                        seen.add(text.casefold())
                self.assertEqual(ids, set(manifest["all"][key]["sections"]))
                self.assertTrue(audited & ids <= set(manifest["development"][key]["sections"]))
            snapshot = {p: p.read_bytes() for p in output.rglob("*") if p.is_file()}
            corpus.build(root, output)
            for p, content in snapshot.items():
                self.assertEqual(content, p.read_bytes())
                self.assertEqual(0, p.stat().st_mode & 0o077)

    def test_repeated_edition_removed_as_whole(self):
        rows = [f"Article {i} " + "synthetic material " * 4 for i in range(15)]
        variant = [s.upper().replace(" ", "–") for s in rows] + ["extra material"]
        books = {"en": {1: rows}, "mega": {3: variant, 4: ["other"]}}
        excluded = corpus.repeated_sections(books)
        self.assertEqual(excluded, [3])
        parts = corpus.split(books, excluded)
        for part in parts.values():
            self.assertNotIn(3, part["mega"])

    def test_ratio_by_character_weight(self):
        groups = {i: ["x" * 100] for i in range(10)}
        assignment = corpus.allocate(groups, {2, 7, 8})
        for part, percent in corpus.RATIOS.items():
            self.assertEqual(percent // 10, list(assignment.values()).count(part))

    def test_unsafe_sources(self):
        with self.assertRaises(ValueError):
            corpus.parse(b'<!DOCTYPE doc [<!ENTITY x SYSTEM "file:///tmp/local">]><doc>&x;</doc>')
        for href in ("https://example.org/remote", "/etc/passwd", "../../x", "%2e%2e/../x"):
            with self.subTest(href=href), self.assertRaises(ValueError):
                corpus.resource("OPS/book.opf", href)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".git").mkdir()
            (root / ".git/HEAD").touch()
            with self.assertRaises(ValueError):
                corpus.private_dir(root / "untracked")


if __name__ == "__main__":
    unittest.main()
