"""No external network, API billing or model required."""
from collections import deque
import http.client
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch
import gateway as g


class DeviceGateway(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        settings = patch.multiple(g, STATE=Path(tmp.name), PAIR_WINDOW=deque(), AI_LIMIT=2, DEVICE_LIMIT=1)
        settings.start()
        self.addCleanup(settings.stop)
        g.init_db()
        self.server = g.Gateway(("127.0.0.1", 0), g.Handler)
        self.server.credentials = {g.CHAT:"provider-fixture", g.SPEECH:"voice-fixture"}
        self.addCleanup(self.server.server_close)
        threading.Thread(target=self.server.serve_forever, args=(.01,), daemon=True).start()
        self.addCleanup(self.server.shutdown)
        self.speech = {"voice":"zm_yunjian", "text":"晚上八点。"}
        self.chat = {"model":"deepseek-flash","stream":False,"max_tokens":8000,
                     "response_format":{"type":"json_object"},"thinking":{"type":"disabled"},
                     "messages":[{"role":"system","content":"JSON"},{"role":"user","content":"{}"}]}

    def post(self, route, data, token="", status=200):
        c = http.client.HTTPConnection(*self.server.server_address, timeout=3)
        try:
            c.request("POST",route,g.encode(data),{"Content-Type":"application/json","Authorization":"Bearer "+token})
            r = c.getresponse()
            body = r.read()
            self.assertEqual(r.status,status)
            self.assertEqual(r.getheader("Cache-Control"),"no-store")
            return body
        finally:
            c.close()

    def connect(self):
        code = g.issue()
        device = json.loads(self.post("/v1/pair",{"code":code}))
        self.post("/v1/pair",{"code":code},status=401)
        self.assertRegex(device["token"],r"^[0-9a-f]{64}$")
        return device["token"]

    def test_expired_and_replaced_codes(self):
        old, new = g.issue(), g.issue()
        self.post("/v1/pair",{"code":old},status=401)
        with patch.object(g.time,"time",return_value=g.time.time()+601):
            self.post("/v1/pair",{"code":new},status=401)

    @patch("gateway.upstream")
    def test_android_access_diagnostics_require_auth_without_using_quota(self, upstream):
        # AmautaDevice.checkAccess sends {} to both services. A 422 only confirms
        # access if validation follows authentication and precedes billing.
        token = self.connect()
        for route in (g.CHAT, g.SPEECH):
            self.post(route, {}, token, 422)
        self.post("/v1/unpair", {}, token)
        for route in (g.CHAT, g.SPEECH):
            self.post(route, {}, token, 401)
        upstream.assert_not_called()
        with g.database() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM usage").fetchone()[0], 0)

    @patch("gateway.upstream")
    def test_shared_auth_separate_credentials_and_revocation(self,up):
        token = self.connect()
        up.return_value = b"{}", 123
        for route,data in [(g.CHAT,self.chat),(g.SPEECH,self.speech)]:
            self.post(route,data,"bad",401)
            self.post(route,data,token)
            self.assertEqual(up.call_args.args[1],self.server.credentials[route])
            self.assertNotIn(token.encode(),up.call_args.args[2])
        self.post("/v1/unpair",{},token)
        for route,data in [(g.CHAT,self.chat),(g.SPEECH,self.speech)]:
            self.post(route,data,token,401)
        self.assertEqual(up.call_count,2)
        self.assertNotIn(token.encode(),(g.STATE/"devices.sqlite3").read_bytes())

    @patch("gateway.upstream",return_value=(b"{}", 5))
    def test_limits_and_allowlist(self,up):
        a,b,c = self.connect(),self.connect(),self.connect()
        self.post(g.CHAT,dict(self.chat,model="other"),a,422)
        self.post(g.CHAT,dict(self.chat,url="other"),a,422)
        self.post(g.SPEECH,dict(self.speech,voice="other"),a,422)
        self.post(g.CHAT,self.chat,a)
        self.post(g.CHAT,self.chat,a,429)
        self.post(g.CHAT,dict(self.chat,model="deepseek-v4-pro"),b)
        self.post(g.CHAT,self.chat,c,429)
        self.post(g.SPEECH,self.speech,a)
        self.assertEqual(up.call_count,3)
        with g.database() as db:
            self.assertEqual(db.execute("SELECT SUM(tokens) FROM usage WHERE service!='kokoro'").fetchone()[0],10)
