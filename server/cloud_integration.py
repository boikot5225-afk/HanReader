"""Run only against the disposable PostgreSQL cluster created by test-cloud.sh."""
import os
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import patch
import hashlib
import pyotp
from fastapi.testclient import TestClient
import cloud as c

HTTP=TestClient(c.app)
def headers(token):
    return {"Authorization":"Bearer "+token}

def post(path,token="",**data):
    return HTTP.post("/v1/"+path,json=data,headers=headers(token))

def get(path,token=""):
    return HTTP.get("/v1/"+path,headers=headers(token))

def put(raw,token):
    return HTTP.post("/v1/block",content=raw,headers={**headers(token),"Content-Type":"application/octet-stream"})

def code(email):
    with c.db() as q:
        c.challenge(q,"email",email,"test-code",10)

def web(email,**data):
    code(email)
    return post("login",email=email,code="test-code",**data)

def pair(token):
    key=post("code",token).json()["code"]
    return post("pair",code=key)


@unittest.skipUnless(os.getenv("AMAUTA_DISPOSABLE")=="yes","temporary database only")
class Cloud(unittest.TestCase):
    def setUp(self):
        self.assertRegex(c.DSN,r"^host=/[a-zA-Z0-9/._-]+/pg48[.][a-zA-Z0-9]+ dbname=postgres$")
        with c.db() as q:
            q("TRUNCATE profiles, challenges CASCADE")
            q("UPDATE config SET registration=false")
        self.owner_email="owner@example.org"
        self.factor=c.bootstrap(self.owner_email)
        self.admin=web(self.owner_email,otp=pyotp.TOTP(self.factor).now()).json()["token"]
        self.email="reader@example.org"
        invite=post("manage",self.admin,action="invite",email=self.email).json()["invite"]
        self.user=web(self.email,invite=invite,role="owner").json()["token"]
        self.device=pair(self.user).json()["token"]

    def test_dashboard_and_disconnect(self):
        self.assertEqual(HTTP.get("/admin").status_code,200)
        self.assertIn("overrides",get("me",self.user).json())
        key=post("code",self.user).json()["code"]
        self.assertEqual(post("disconnect",self.user).status_code,200)
        self.assertEqual(post("pair",code=key).status_code,401)
        self.assertEqual(get("history",self.device).status_code,401)
        self.assertEqual(get("me",self.user).status_code,200)
        self.assertEqual(get("users",self.admin).status_code,200)

    def test_verified_setup(self):
        candidate=pyotp.random_base32()
        now=1234567890
        digits=pyotp.TOTP(candidate).at(now)
        email=self.owner_email
        device=pair(self.admin).json()["token"]
        code(email)
        with patch.object(c.pyotp,"random_base32",return_value=candidate), \
             patch.object(c.time,"time",return_value=now), patch("builtins.print") as output:
            with patch.object(c,"terminal_digits",return_value=str((int(digits)+1)%1000000).zfill(6)):
                with self.assertRaises(SystemExit):
                    c.setup_owner()
            self.assertEqual(get("users",self.admin).status_code,200)
            with c.db() as q:
                self.assertEqual(c.unseal(q("SELECT factor FROM profiles WHERE role='owner'").fetchone()["factor"],email).decode(),self.factor)
                c.consume(q,"email",email,"test-code")
            with patch.object(c,"terminal_digits",return_value=digits):
                c.setup_owner()
            primary=output.call_args.args[0]
            self.assertRegex(primary,"^[A-F0-9]{12}$")
            self.assertEqual(get("users",self.admin).status_code,401)
            self.assertEqual(get("history",device).status_code,401)
            self.assertEqual(post("login",email=email,code=primary,otp=digits).json()["detail"],"otp_reused")
        with patch.object(c.time,"time",return_value=now+30):
            self.assertEqual(post("login",email=email,code=primary,otp=pyotp.TOTP(candidate).at(now+30)).status_code,200)

    def test_login_diagnostics(self):
        email=self.owner_email
        code(email)
        self.assertEqual(post("login",email=email,code="bad",otp="").json()["detail"],"invalid_email")
        def attempt(otp):
            return post("login",email=email,code="test-code",otp=otp)
        self.assertEqual(attempt("123").json()["detail"],"otp_format")
        with c.db() as q:
            now=q("SELECT last_step FROM profiles WHERE role='owner'").fetchone()["last_step"]*30
        with patch.object(c.time,"time",return_value=now):
            digits=pyotp.TOTP(self.factor).at(now)
            previous=pyotp.TOTP(self.factor).at(now-30)
            following=pyotp.TOTP(self.factor).at(now+30)
            if len({digits,previous,following})==3:
                self.assertEqual(attempt(previous).json()["detail"],"otp_expired")
                self.assertEqual(attempt(following).json()["detail"],"otp_ahead")
            wrong=next(str(n).zfill(6) for n in range(4) if str(n).zfill(6) not in (previous,digits,following))
            self.assertEqual(attempt(wrong).json()["detail"],"otp_invalid")
            self.assertEqual(attempt(digits).json()["detail"],"otp_reused")
            with c.db() as q:
                q("UPDATE profiles SET last_step=-1 WHERE role='owner'")
            self.assertEqual(attempt(digits[:3]+" "+digits[3:]).status_code,200)
            self.assertEqual(attempt(digits).json()["detail"],"invalid_email")

    def test_roles_and_recovery(self):
        self.assertEqual(web("unknown@example.org").status_code,401)
        self.assertEqual(web(self.owner_email).status_code,401)
        self.assertEqual(web(self.owner_email,otp=pyotp.TOTP(self.factor).now()).status_code,401)
        self.assertEqual(get("me",self.user).json()["role"],"user")
        self.assertEqual(get("users",self.user).status_code,403)
        self.assertEqual(get("users",self.device).status_code,401)
        self.assertEqual(get("users",self.admin).status_code,200)
        self.assertEqual(post("manage",self.user,action="registration",open=True).status_code,403)
        self.assertEqual(post("manage",self.admin,action="registration",open=True).status_code,200)
        self.assertEqual(web("new@example.org").status_code,200)
        c.bootstrap(self.owner_email,True)
        self.assertEqual(get("users",self.admin).status_code,401)

    def test_devices(self):
        key=post("code",self.user).json()["code"]
        with ThreadPoolExecutor(2) as pool:
            self.assertEqual(sorted(pool.map(lambda _:post("pair",code=key).status_code,range(2))),[200,401])
        self.assertEqual(pair(self.user).status_code,429)
        uid=get("me",self.user).json()["id"]
        self.assertEqual(post("manage",self.admin,action="plan",id=uid,role="owner").status_code,422)
        post("manage",self.admin,action="plan",id=uid,role="premium")
        token=pair(self.user).json()["token"]
        self.assertEqual(post("unpair",token).status_code,200)
        self.assertEqual(get("history",token).status_code,401)
        post("manage",self.admin,action="block",id=uid,blocked=True)
        self.assertEqual(get("history",self.device).status_code,401)
        self.assertEqual(get("me",self.user).status_code,401)

    def test_snapshots(self):
        raw=b"PK private offline archive"
        sha=hashlib.sha256(raw).hexdigest()
        parts=[sha]
        dev=self.device
        another=pair(self.user).json()["token"]
        self.assertEqual(post("commit",dev,base=0,parts=parts).status_code,422)
        self.assertEqual(put(raw,dev).json()["digest"],sha)
        self.assertEqual(post("missing",another,base=0,parts=parts).json()["missing"],[])
        with ThreadPoolExecutor(2) as pool:
            self.assertEqual(sorted(pool.map(lambda t:post("commit",t,base=0,parts=parts).status_code,[dev,another])),[200,409])
        self.assertEqual(get("version/1",another).json()["parts"],parts)
        self.assertEqual(get("block/"+sha,another).content,raw)
        owner=pair(self.admin).json()["token"]
        self.assertEqual(get("block/"+sha,owner).status_code,404)
        self.assertEqual(get("version/1",owner).status_code,404)
        self.assertEqual(get("history",another).json()["storage"],len(raw))
        with c.db() as q:
            self.assertNotIn(raw,q("SELECT payload FROM blocks").fetchone()["payload"])
            q("UPDATE snapshots SET created=now()-interval '31 days'")
        self.assertEqual(post("commit",another,base=1,parts=parts).json()["revision"],2)
        self.assertEqual(get("version/1",dev).status_code,404)
        self.assertEqual(get("block/"+sha,dev).content,raw)

    def test_legacy_tokens_never_inherit_a_profile(self):
        import sqlite3
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as folder:
            old=c.Path(folder)/"legacy.sqlite"
            key="a"*64
            with sqlite3.connect(old) as conn:
                conn.execute("CREATE TABLE device(id INTEGER, hash BLOB)")
                conn.execute("INSERT INTO device VALUES (?,?)",(1,c.gateway.digest(key)))
            c.migrate(old)
            c.migrate(old)
            self.assertEqual(get("history",key).status_code,403)
            self.assertEqual(post("speech",key).status_code,422)
            self.assertEqual(post("image",key,prompt="test").status_code,403)
            self.assertEqual(get("users",key).status_code,401)
            with sqlite3.connect(old) as conn:
                conn.execute("UPDATE device SET hash=NULL")
            c.migrate(old)
            self.assertEqual(post("speech",key).status_code,401)

    def test_images_and_role(self):
        self.assertEqual(pair(self.admin).json()["role"],"owner")
        self.assertEqual(pair(self.user).json()["role"],"user")
        with patch.object(c,"cloudflare",return_value=b'{"success":true}') as provider:
            self.assertEqual(post("translate",self.device,text="meaning").status_code,200)
            for _ in range(5):
                self.assertEqual(post("image",self.device,prompt="picture").status_code,200)
            self.assertEqual(post("image",self.device,prompt="picture").status_code,429)
            self.assertEqual(provider.call_count,6)
        self.assertEqual(get("me",self.user).json()["used"]["images"],5)

    def test_erase(self):
        digest=put(b"snapshot",self.device).json()["digest"]
        self.assertEqual(post("commit",self.device,base=0,parts=[digest]).status_code,200)
        self.assertEqual(post("erase",self.admin,email=self.email,revision=1).status_code,403)
        self.assertEqual(post("erase",self.user,email=self.email,revision=0).status_code,409)
        self.assertEqual(post("erase",self.user,email=self.email,revision=1).status_code,200)
        self.assertEqual(get("me",self.user).json()["storage"],0)
        self.assertEqual(get("history",self.device).status_code,401)

    def test_quota(self):
        uid=get("me",self.user).json()["id"]
        post("manage",self.admin,action="plan",id=uid,role="user",limits=dict(storage=2,requests=1))
        self.assertEqual(put(b"big",self.device).status_code,429)
        data={"text":"Hello","voice":"af_alloy"}
        owner=pair(self.admin).json()["token"]
        other=pair(self.user).json()["token"]
        with patch.object(c,"secret",return_value="dummy"),patch.object(c.gateway,"upstream",return_value=(b"wav",200)):
            self.assertEqual(post("speech",self.device,**data).status_code,200)
            self.assertEqual(post("speech",other,**data).status_code,429)
            for _ in range(3):
                self.assertEqual(post("speech",owner,**data).status_code,200)
        self.assertEqual(get("me",self.admin).json()["used"]["speech_ms"],600)
        self.assertEqual(get("me",self.admin).json()["limits"],{})
