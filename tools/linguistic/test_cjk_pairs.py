"""The hand-checked pairs of Japanese and Chinese words agree with the dictionaries, and the assets are built from them."""
from pathlib import Path
import contextlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import build_cjk_pairs  # noqa: E402
import find_cjk_usual as usual  # noqa: E402
import review_cjk_pairs as review  # noqa: E402


class CjkPairsTest(unittest.TestCase):
    def test_assets_are_up_to_date_and_consistent(self):
        done = subprocess.run([sys.executable, str(ROOT / "tools/build_cjk_pairs.py"), "--check"], capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)

    def test_the_writing_of_the_signs_is_up_to_date(self):
        done = subprocess.run([sys.executable, str(ROOT / "tools/build_cjk_writing.py"), "--check"], capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)


class DeepSeekReviewTest(unittest.TestCase):
    """The paid client is always replaced."""
    PAIRS = ["家庭\tかてい\t家庭\tjiā tíng\t=", "電話\tでんわ\t电话\tdiàn huà\t=", "手紙\tてがみ\t手纸\tshǒu zhǐ\t!\tписьмо\tбумага"]

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.data = Path(folder.name)
        (self.data / "pairs.tsv").write_text("# head\n" + "\n".join(self.PAIRS) + "\n", encoding="utf-8")
        for name, value in (("DATA", folder.name), ("ANSWERS", str(self.data / "deepseek.tsv")), ("DISPUTED", str(self.data / "disputed.tsv"))):
            patch = mock.patch.object(review, name, value)
            patch.start()
            self.addCleanup(patch.stop)

    def run_review(self, ask):
        with contextlib.redirect_stdout(io.StringIO()):
            review.review("key", ask, pause=lambda _: None)

    def test_answers_are_kept_and_never_asked_twice(self):
        asked = []

        def ask(key, batch):
            asked.append([r[0] for r in batch])
            return {review.key_of(r): ("partly", "дом", "семья") if r[0] == "家庭" else ("same", "", "") for r in batch}, {"total_tokens": 7}
        self.run_review(ask)
        self.run_review(ask)
        self.assertEqual(asked, [["家庭", "電話", "手紙"]])
        self.assertEqual([(r[0], r[4], a[0]) for r, a in review.disputes()], [("家庭", "=", "partly"), ("手紙", "!", "same")])

    def test_a_failed_batch_is_split_and_a_refused_key_stops_at_once(self):
        sizes = []

        def odd(key, batch):
            sizes.append(len(batch))
            if any(r[0] == "電話" for r in batch):
                raise ValueError("bad json")
            return {review.key_of(r): ("same", "", "") for r in batch}, {}
        self.run_review(odd)
        self.assertEqual({r[0] for r in review.read(review.ANSWERS)}, {"家庭", "手紙"})
        self.assertLess(len(sizes), 8)
        calls = []

        def refused(key, batch):
            calls.append(1)
            error = OSError("payment required")
            error.code = 402
            raise error
        self.run_review(refused)
        self.assertEqual(len(calls), 1)

    def test_only_complete_answers_about_asked_pairs_count(self):
        batch = [p.split("\t") for p in self.PAIRS]
        content = json.dumps({"items": [
            {"id": "0", "kind": "partly", "ja": "дом", "zh": "семья"}, {"id": "1", "kind": "different", "ja": "phone", "zh": ""},
            {"id": "9", "kind": "same"}, {"id": "2", "kind": "maybe"}, "noise"]})
        self.assertEqual(review.parse(content, batch), {("家庭", "かてい", "家庭"): ("partly", "дом", "семья")})

    def test_a_doubt_marks_the_asset_until_a_person_confirms(self):
        real = ROOT / "data/cjk"
        for name in ("pairs.tsv", "forms.tsv", "variants.tsv"):
            (self.data / name).write_text((real / name).read_text(encoding="utf-8"), encoding="utf-8")
        (self.data / "deepseek.tsv").write_text("電話\tでんわ\t电话\tpartly\tтелефон\tзвонок\n手紙\tてがみ\t手纸\tpartly\tа\tб\n", encoding="utf-8")
        with mock.patch.object(build_cjk_pairs, "DATA", str(self.data)):
            def line(word):
                texts, errors, _ = build_cjk_pairs.build()
                self.assertEqual(errors, [])
                return next(x for x in texts["pairs.tsv"].splitlines() if x.startswith(word + "\t")).split("\t")
            self.assertEqual(line("電話")[4:7], ["?", "телефон", "звонок"])
            self.assertEqual(line("手紙")[4], "!")
            (self.data / "confirmed.tsv").write_text("電話\tでんわ\t电话\n", encoding="utf-8")
            self.assertEqual(line("電話")[4], "=")


class UsualChineseWordTest(unittest.TestCase):
    """The paid client is always replaced."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        patch = mock.patch.object(usual, "ANSWERS", str(Path(folder.name) / "answers.tsv"))
        patch.start()
        self.addCleanup(patch.stop)

    def test_words_without_a_clear_pair_are_asked_once(self):
        rows = usual.todo()
        words = {r[0] for r in rows}
        self.assertTrue({"働く", "写真", "高い", "手紙"} <= words)
        self.assertFalse({"電話", "笑う", "ああ"} & words)  # the same word in Chinese, or no kanji
        self.assertEqual(len(rows), len({usual.key_of(r) for r in rows}))
        self.assertTrue(3000 < len(rows) < 4500, len(rows))
        asked = []

        def ask(key, batch):
            asked.extend(usual.key_of(r) for r in batch)
            return {usual.key_of(r): "工作=работать" if r[0] == "働く" else "" for r in batch}, {}
        with contextlib.redirect_stdout(io.StringIO()):
            usual.find("key", ask, pause=lambda _: None)
            usual.find("key", ask, pause=lambda _: None)
        self.assertEqual(len(asked), len(rows))
        self.assertEqual(usual.todo(), [])

    def test_only_well_formed_answers_count(self):
        batch = [("働く", "はたらく", "работать"), ("高い", "たかい", "высокий"), ("粋", "いき", "шик")]
        content = json.dumps({"items": [
            {"id": "0", "words": [{"zh": "工作", "ru": "работать; трудиться"}, {"zh": "work", "ru": "работа"}, "x"]},
            {"id": "1", "words": [{"zh": "高", "ru": "высокий"}, {"zh": "贵", "ru": "дорогой"}, {"zh": "大", "ru": "большой"}]},
            {"id": "2", "words": []}, {"id": "7", "words": []}, {"id": "1"}, 5]})
        self.assertEqual(usual.parse(content, batch), {
            ("働く", "はたらく"): "工作=работать трудиться", ("高い", "たかい"): "高=высокий;贵=дорогой", ("粋", "いき"): ""})


if __name__ == "__main__":
    unittest.main()
