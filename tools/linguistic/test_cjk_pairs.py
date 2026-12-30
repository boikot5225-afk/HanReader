"""The hand-checked pairs of Japanese and Chinese words agree with the dictionaries, and the assets are built from them."""
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]


class CjkPairsTest(unittest.TestCase):
    def test_assets_are_up_to_date_and_consistent(self):
        done = subprocess.run([sys.executable, str(ROOT / "tools/build_cjk_pairs.py"), "--check"], capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)


if __name__ == "__main__":
    unittest.main()
