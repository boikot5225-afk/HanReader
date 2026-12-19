import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
import ops


class Operations(unittest.TestCase):
    def setUp(self):
        tmp=TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root=Path(tmp.name)
        self.live=root/"live"
        self.live.mkdir()
        self.old={n:b"<script>old" for n in ops.FILES}
        for name,content in self.old.items():
            (self.live/name).write_bytes(content)
        (root/"workflow").write_bytes(b"trusted")
        self.sha="a"*40
        self.run=dict(id=10,head_sha=self.sha,path=ops.WORKFLOW,head_branch=ops.BRANCH,event="push",
                      status="in_progress",actor=dict(id=283425271),triggering_actor=dict(id=283425271),
                      head_repository=dict(id=1447373662),run_attempt=1)
        self.jobs=[dict(name="qualify",conclusion="success",head_sha=self.sha),dict(name="operate",status="in_progress")]
        def api(path):
            if path.endswith("/jobs"):
                return dict(jobs=self.jobs)
            if path.startswith("/git"):
                return dict(object=dict(sha=self.sha))
            return self.run
        mock=patch.multiple(ops,STATE=root,LIVE=self.live,api=api,
            raw=lambda sha,path:b"trusted" if path==ops.WORKFLOW else b"deploy v1\n")
        mock.start()
        self.addCleanup(mock.stop)

    def test_policy(self):
        self.assertEqual(ops.authorize(self.sha,"10"),"deploy")
        for field,bad in (("event","pull_request"),("head_branch","fork"),("actor",dict(id=1)),
                          ("triggering_actor",dict(id=1)),("status","completed"),("head_sha","b"*40)):
            with patch.dict(self.run,{field:bad}),self.assertRaises(ops.Failure):
                ops.authorize(self.sha,"10")
        self.jobs[0]["conclusion"]="failure"
        with self.assertRaises(ops.Failure):
            ops.authorize(self.sha,"10")

    def test_commands(self):
        for cmd in ["bash","run "+self.sha+" 15;id","run "+self.sha+" 0","sudo reboot","run HEAD 10"]:
            with self.assertRaises(ops.Failure):
                ops.parse(cmd)
        self.assertEqual(ops.parse("run "+self.sha+" 10"),(self.sha,"10"))

    def test_workflow_and_request(self):
        for request in [b"deploy HEAD;id",b"other 1",b"status 1\nrollback 2"]:
            with patch.object(ops,"raw",side_effect=[b"trusted",request]),self.assertRaises(ops.Failure):
                ops.authorize(self.sha,"10")
        with patch.object(ops,"raw",return_value=b"changed"),self.assertRaises(ops.Failure):
            ops.authorize(self.sha,"10")

    def test_dashboard_no_restart(self):
        with patch.object(ops,"healthy",return_value=True),patch.object(ops,"call") as call:
            ops.update({**self.old,"admin.html":b"<script>updated"})
            self.assertEqual(ops.previous("previous"),self.old)
            ops.update(ops.previous("previous"))
            self.assertEqual(ops.bundle(self.live),self.old)
            call.assert_not_called()

    def test_health_rollback(self):
        with patch.object(ops,"healthy",side_effect=[False,True]),patch.object(ops,"call") as call:
            call.return_value.returncode=0
            with self.assertRaisesRegex(ops.Failure,"health"):
                ops.update({**self.old,"cloud.py":b"changed"})
            self.assertEqual(ops.bundle(self.live),self.old)
            self.assertEqual(call.call_count,2)
