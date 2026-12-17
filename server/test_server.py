import json
from pathlib import Path
import socket
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import urlopen

import agent

GOOD = "a" * 40
BAD = "b" * 40
API = Path(__file__).with_name("api.py").read_bytes()


class Delivery(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        opts = patch.multiple(agent, ROOT=self.root, PORT=port)
        opts.start()
        self.addCleanup(opts.stop)

    def test_source_policy(self):
        job = dict(path=".github/workflows/amauta-server.yml", head_sha=GOOD, head_branch=agent.BRANCH, head_repository=dict(full_name=agent.REPO),
                   event="push", conclusion="success")
        for change in [{}, dict(path="other.yml"), dict(head_sha="../oops"), dict(conclusion="failure"), dict(conclusion=None),
                       dict(event="pull_request"), dict(head_branch="main"), dict(head_repository=dict(full_name="fork"))]:
            with patch.object(agent, "fetch", return_value=json.dumps({"workflow_runs": [job | change]})):
                self.assertEqual(None if change else GOOD, agent.candidate())

    def test_corrupt_download(self):
        with patch.object(agent, "fetch", side_effect=[b"0" * 64, API]):
            with self.assertRaises(ValueError):
                agent.stage(GOOD)
        self.assertFalse((self.root / (GOOD + ".py")).exists())

    def test_live_activation_and_rollback(self):
        digest = Path(__file__).with_name("release.sha256").read_bytes()
        with patch.object(agent, "fetch", side_effect=[digest, API]):
            agent.stage(GOOD)
        child, current = agent.activate(None, None, GOOD)
        try:
            self.assertEqual(GOOD, current)
            self.assertEqual(GOOD, agent.saved("current"))
            with self.assertRaises(HTTPError) as err:
                urlopen(f"http://127.0.0.1:{agent.PORT}/unknown", timeout=2)
            self.assertEqual(404, err.exception.code)
            (self.root / (BAD + ".py")).write_text("raise SystemExit(2)")
            child, current = agent.activate(child, current, BAD)
            self.assertEqual(GOOD, current)
            self.assertEqual(BAD, agent.saved("failed"))
            self.assertTrue(agent.healthy(child, GOOD))
        finally:
            agent.stop(child)

    def test_nginx_privacy(self):
        import runpy
        report = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools/vps/inspect.py"))["nginx_report"]
        output = report("server { listen 443 ssl; server_name private.example; proxy_pass http://secret; }")
        self.assertIn("443", output)
        self.assertNotIn("private", output)
        self.assertNotIn("secret", output)
        self.assertIn("unavailable", report(None))
