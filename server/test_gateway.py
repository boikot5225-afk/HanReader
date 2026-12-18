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

    def test_voice_catalogue_matches_downloads_and_android(self):
        import re
        root = Path(__file__).resolve().parents[1]
        voices = json.loads((root / "tools/kokoro/voices.json").read_text())
        android = (root / "app/src/main/java/com/hanreader/app/reader/Kokoro.kt").read_text()
        self.assertEqual(44, len(voices))
        self.assertEqual(set(voices), set(re.findall(r"\b[abejz][fm]_[a-z]+\b", android)))
        self.assertEqual(set(voices), g.VOICES)
        for name in voices:
            self.assertEqual("kokoro", g.validate(g.SPEECH, dict(self.speech, voice=name)))
        for name in ("../../x", "af_heart.bin", "xx_unknown"):
            with self.assertRaises(g.Rejected):
                g.validate(g.SPEECH, dict(self.speech, voice=name))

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

    @patch("gateway.upstream", return_value=(b"{}", 500001))
    def test_personal_testing_preserves_global_cap_and_metering(self, up):
        token = self.connect()
        with patch.dict(g.os.environ, {}, clear=True):
            self.assertIsNone(g.device_limit("AMAUTA_DEVICE_DAILY"))
        with patch.multiple(g, DEVICE_LIMIT=None, TOKEN_LIMIT=None, VOICE_LIMIT_MS=None):
            self.post(g.CHAT, self.chat, token)
            self.post(g.CHAT, self.chat, token)
            self.post(g.CHAT, self.chat, token, 429)
            up.return_value = (b"wav", 1000)
            self.post(g.SPEECH, self.speech, token)
            with g.database(write=True) as db:
                db.execute("UPDATE usage SET voice_ms=3600000 WHERE service='kokoro'")
            self.post(g.SPEECH, self.speech, token)
            with g.database() as db:
                self.assertEqual(db.execute("SELECT SUM(tokens), SUM(voice_ms) FROM usage").fetchone(),
                                 (1000002, 3601000))
            with patch.object(g, "VOICE_LIMIT_MS", 0):
                self.post(g.SPEECH, self.speech, token, 429)

    @patch("gateway.upstream", return_value=(b"{}", 321))
    def test_quota_shared_across_models_but_not_devices(self, up):
        a, b = self.connect(), self.connect()
        budget = len(g.encode(self.chat)) + self.chat["max_tokens"]
        with patch.multiple(g, DEVICE_LIMIT=20, AI_LIMIT=100, TOKEN_LIMIT=budget+300):
            self.post(g.CHAT,self.chat,a)
            self.post(g.CHAT,dict(self.chat, model="deepseek-v4-pro"),a,429)
            self.post(g.CHAT,self.chat,b)
            self.post(g.CHAT,dict(self.chat, max_tokens=100),a)
            self.assertEqual(up.call_count,3)

    @patch("gateway.upstream")
    def test_timeouts_and_missing_usage_keep_reservation(self, up):
        token = self.connect()
        budget = len(g.encode(self.chat)) + self.chat["max_tokens"]
        with patch.multiple(g, DEVICE_LIMIT=20, AI_LIMIT=100, TOKEN_LIMIT=budget*2):
            up.side_effect = [g.Rejected(422), g.Rejected(504), (b"{}", None)]
            self.post(g.CHAT,self.chat,token,422)
            self.post(g.CHAT,self.chat,token,504)
            self.post(g.CHAT,self.chat,token)
            self.post(g.CHAT,self.chat,token,429)
            self.assertEqual(up.call_count,3)

    @patch("gateway.upstream", return_value=(b"wav", 1200))
    def test_voice_budget_reset_and_last_clip(self, up):
        a,b = self.connect(), self.connect()
        with patch.object(g,"VOICE_LIMIT_MS",2000), patch.object(g,"day",return_value=102):
            self.post(g.SPEECH,self.speech,a)
            self.post(g.SPEECH,self.speech,a,429)  # would pass the limit
            self.post(g.SPEECH,self.speech,a,429)  # blocked before synthesis
            self.post(g.SPEECH,self.speech,b)
            with patch.object(g,"day",return_value=103):
                self.post(g.SPEECH,self.speech,a)
            self.assertEqual(up.call_count,4)

    def test_wav_ms_round_up_and_reject_truncation(self):
        import io, wave
        buf = io.BytesIO()
        with wave.open(buf, "wb") as wav:
            wav.setparams((1,2,24000,0,"NONE","NONE"))
            wav.writeframes(bytes(48002))
        self.assertEqual(g.duration_ms(buf.getvalue()), 1001)
        with self.assertRaises(g.Rejected):
            g.duration_ms(buf.getvalue()[:-2])

    def test_upgrade_and_parallel_reservations(self):
        from concurrent.futures import ThreadPoolExecutor
        header = "Bearer " + self.connect()
        with g.database(write=True) as db:
            db.execute("DROP TABLE usage")
            db.execute("""CREATE TABLE usage(day INTEGER, device INTEGER, service TEXT,
                requests INTEGER DEFAULT 0, tokens INTEGER DEFAULT 0, PRIMARY KEY(day, device, service))""")
            db.execute("INSERT INTO usage VALUES (?,1,?,1,200)", (g.day(), g.MODELS[0]))
        g.init_db()
        g.init_db()
        def take(model):
            try:
                return g.reserve(header, model, 500)
            except g.Rejected as err:
                self.assertEqual(err.status,429)
                return None
        with patch.multiple(g, DEVICE_LIMIT=10, AI_LIMIT=20, TOKEN_LIMIT=1100):
            with ThreadPoolExecutor(3) as pool:
                held = [x for x in pool.map(take, g.MODELS) if x]
            self.assertEqual(len(held),1)
            g.settle(held[0], 340)
            self.assertIsNotNone(take(g.MODELS[0]))
