"""Offline regression tests for the Kokoro language bridge and request segmentation."""
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1] / "tools/kokoro"
bridge = runpy.run_path(str(ROOT / "frontend.py"))


class VoiceLanguages(unittest.TestCase):
    def test_frontends(self):
        # Never fetch a dictionary or speech model in CI.
        def fake(code):
            return lambda text: (code + text, None)
        phonemes = bridge["phonemes"]
        with patch.dict(phonemes.__globals__, frontend=fake):
            for voice in ("af_heart", "bm_george", "ef_dora", "jf_alpha", "zf_xiaoni"):
                self.assertEqual([voice[0] + "test"], list(phonemes("test", voice, "abejztest")))
            with self.assertRaises(ValueError):
                list(phonemes("test", "af_heart", "abc"))

    def test_boundaries(self):
        for language, text in (("a", "The stranger stepped out of the shadows. " * 4),
                               ("e", "Al caer la noche, oí pasos en el jardín. " * 4),
                               ("j", "夜になった。風が吹いた。" * 10),
                               ("z", "夜色渐深，窗外传来了轻轻的脚步声。" * 6)):
            pieces = list(bridge["chunks"](text, language))
            self.assertEqual(text, "".join(pieces))
            self.assertGreater(len(pieces), 1)
            if language in "ae":
                self.assertTrue(all(p[-1] in " ,.;:!?" for p in pieces[:-1]))

    def test_adapter_syntax(self):
        script = (ROOT / "serve.sh").read_text()
        adapter = script.split("<<'PY'\n", 1)[1].split("\nPY\n", 1)[0]
        compile(adapter, "amauta-voice.py", "exec")
