"""One worker per VPS. All durable authorization and quota decisions are in PostgreSQL."""
import argparse
import hashlib
import hmac
import http.client
import json
import os
import re
import secrets
import shutil
import smtplib
import ssl
import sys
import threading
import time
from collections import Counter
from contextlib import contextmanager
from email.message import EmailMessage
from pathlib import Path

import jwt
import psycopg
import pyotp
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from fastapi import Body, FastAPI, HTTPException, Request, Response
from fastapi.responses import FileResponse
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

import gateway

ROOT = Path(__file__).resolve().parent
DSN = os.getenv("DATABASE_URL", "dbname=amauta")
app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
MiB = 1024**2
CHUNK = 2 * MiB
MAX_BYTES = 2100 * MiB
PLANS = {
    "user": dict(devices=2, storage=512*MiB, tokens=40000, speech_ms=900000, images=5, requests=100),
    "premium": dict(devices=5, storage=4096*MiB, tokens=500000, speech_ms=7200000, images=100, requests=1000),
    "legacy": dict(devices=1, storage=0, tokens=500000, speech_ms=3600000, images=0, requests=250),
    "owner": {}
}
GOOGLE = os.getenv("GOOGLE_CLIENT_ID", "")
JWKS = jwt.PyJWKClient("https://www.googleapis.com/oauth2/v3/certs", timeout=6)
TODAY = "(now() AT TIME ZONE 'UTC')::date"


def require(ok, code=422):
    if not ok:
        raise HTTPException(code)


def secret(name):
    path = Path(os.environ["CREDENTIALS_DIRECTORY"]) / name
    return path.read_text().strip()


def cipher():
    return AESGCM(bytes.fromhex(secret("cloud-key")))


def seal(raw, context):
    nonce = secrets.token_bytes(12)
    return nonce + cipher().encrypt(nonce, raw, context.encode())


def unseal(raw, context):
    return cipher().decrypt(raw[:12], raw[12:], context.encode())


def mac(value):
    return hmac.digest(bytes.fromhex(secret("cloud-key")), value.encode(), "sha256")


@contextmanager
def db():
    with psycopg.connect(DSN, row_factory=dict_row, connect_timeout=4) as conn:
        yield conn.execute


def install():
    with db() as q:
        q((ROOT / "cloud.sql").read_text())


def email_of(data):
    value = str(data.get("email", "")).strip().lower()
    require(len(value) < 255 and re.fullmatch(r"[a-z0-9._+%-]+@[a-z0-9.-]+[.][a-z]{2,63}", value))
    return value


def challenge(q, kind, email, code, minutes):
    q("DELETE FROM challenges WHERE expires<=now() OR (kind=%s AND email=%s)", (kind,email))
    q("INSERT INTO challenges VALUES(%s,%s,%s,now()+%s*interval '1 minute')",
      (mac(kind+"|"+email+"|"+code),kind,email,minutes))


def consume(q, kind, email, code):
    if not q("DELETE FROM challenges WHERE hash=%s AND expires>now() RETURNING email",
              (mac(kind+"|"+email+"|"+str(code)),)).fetchone():
        raise HTTPException(401,detail="invalid_"+kind)


def login_token(q, uid, kind):
    token = secrets.token_hex(32)
    expiry = "now()+interval '20 minutes'" if kind == "web" else "NULL"
    device = q(f"INSERT INTO access_tokens(uid,kind,hash,expires) VALUES(%s,%s,%s,{expiry}) RETURNING id",
               (uid,kind,gateway.digest(token))).fetchone()
    return dict(token=token,device_id=device["id"])


def auth(q, request, kind="device", owner=False):
    header = request.headers.get("Authorization","")
    require(re.fullmatch("Bearer [a-f0-9]{64}", header),401)
    user = q("""SELECT p.*,t.id AS device FROM profiles p JOIN access_tokens t ON t.uid=p.id
                WHERE t.hash=%s AND t.kind=%s AND NOT t.revoked AND (t.expires IS NULL OR t.expires>now())
                FOR UPDATE OF p,t""",(gateway.digest(header[7:]),kind)).fetchone()
    require(user,401)
    require(not user["blocked"] and (not owner or user["role"]=="owner"),403)
    return user


def limits(u):
    return {} if u["role"]=="owner" else {**PLANS[u["role"]],**u["limits"]}


def cap(u, key, amount):
    if u["role"] != "owner":
        require(amount <= limits(u)[key],429)


@app.middleware("http")
async def secure(request, call_next):
    # Nginx also bounds request bodies, including chunked requests.
    if request.method == "POST":
        limit = CHUNK if request.url.path=="/v1/block" else 262144
        length = request.headers.get("content-length","")
        if not length.isdecimal() or len(length)>10 or int(length)>limit:
            return Response(status_code=413)
        if request.url.path != "/v1/block" and not request.headers.get("content-type","").startswith("application/json"):
            return Response(status_code=415)
    response = await call_next(request)
    response.headers.update({"Cache-Control":"no-store","X-Content-Type-Options":"nosniff",
                             "Referrer-Policy":"no-referrer","X-Frame-Options":"DENY"})
    return response


@app.get("/admin")
def admin():
    return FileResponse(ROOT/"admin.html",media_type="text/html")


@app.get("/v1/cloud")
def health():
    with db() as q:
        return {"server_time":int(time.time()),"version":"0.48.0","google":GOOGLE,"email":bool(os.getenv("SMTP_HOST")),
                "open":q("SELECT registration FROM config").fetchone()["registration"]}


def send_code(email, code):
    message = EmailMessage()
    message["From"],message["To"],message["Subject"] = os.environ["SMTP_FROM"],email,"Amauta Reader"
    message.set_content(f"Код входа в Amauta {code}. Действует 10 минут. Никому не сообщайте его.")
    with smtplib.SMTP_SSL(os.environ["SMTP_HOST"],int(os.getenv("SMTP_PORT","465")),
                          timeout=10,context=ssl.create_default_context()) as smtp:
        smtp.login(os.environ["SMTP_USER"],secret("smtp-password"))
        smtp.send_message(message)


@app.post("/v1/email")
def email_code(data:dict):
    require(os.getenv("SMTP_HOST"),503)
    email = email_of(data)
    code = secrets.token_hex(6).upper()
    with db() as q:
        # Serialize per address, without revealing whether a profile exists.
        q("SELECT pg_advisory_xact_lock(hashtext(%s))",(email,))
        if q("SELECT 1 FROM challenges WHERE email=%s AND kind='email' AND expires>now()+interval '9 minutes'",(email,)).fetchone():
            return {"ok":True}
        challenge(q,"email",email,code,10)
    try:
        send_code(email,code)
    except (OSError, KeyError, ValueError, smtplib.SMTPException):
        with db() as q:
            q("DELETE FROM challenges WHERE hash=%s",(mac("email|"+email+"|"+code),))
        raise HTTPException(503) from None
    return {"ok":True}


def google_email(token):
    require(GOOGLE,503)
    try:
        key = JWKS.get_signing_key_from_jwt(token).key
        claims = jwt.decode(token,key,algorithms=["RS256"],audience=GOOGLE,
                            issuer=["https://accounts.google.com","accounts.google.com"],
                            options={"require":["sub","iat","exp","email"]})
    except (jwt.PyJWTError, ValueError, TypeError):
        raise HTTPException(401) from None
    require(claims.get("email_verified") is True and
            (claims["email"].lower().endswith("@gmail.com") or claims.get("hd")),401)
    return email_of(claims)


@app.post("/v1/login")
def login(data:dict):
    google = data.get("google")
    email = google_email(google) if google else email_of(data)
    with db() as q:
        if not google:
            consume(q,"email",email,data.get("code",""))
        u = q("SELECT * FROM profiles WHERE email=%s FOR UPDATE",(email,)).fetchone()
        if not u:
            if not q("SELECT registration FROM config FOR SHARE").fetchone()["registration"]:
                consume(q,"invite",email,data.get("invite",""))
            u = q("INSERT INTO profiles(email,role) VALUES(%s,'user') RETURNING *",(email,)).fetchone()
        require(not u["blocked"] and u["role"]!="legacy",403)
        if u["role"]=="owner":
            step = int(time.time())//30
            factor = pyotp.TOTP(unseal(u["factor"],email).decode())
            otp = "".join(str(data.get("otp","")).split())
            if not re.fullmatch("[0-9]{6}",otp):
                raise HTTPException(401,detail="otp_format")
            if not factor.verify(otp,for_time=step*30):
                # Explain a boundary miss only after the first factor. Never accept adjacent codes.
                if factor.verify(otp,for_time=(step-1)*30):
                    raise HTTPException(401,detail="otp_expired")
                if factor.verify(otp,for_time=(step+1)*30):
                    raise HTTPException(401,detail="otp_ahead")
                raise HTTPException(401,detail="otp_invalid")
            if step<=u["last_step"]:
                raise HTTPException(401,detail="otp_reused")
            q("UPDATE profiles SET last_step=%s WHERE id=%s",(step,u["id"]))
        return login_token(q,u["id"],"web")


@app.post("/v1/code")
def device_code(request:Request):
    with db() as q:
        u = auth(q,request,"web")
        code = secrets.token_hex(6).upper()
        challenge(q,"device",u["email"],code,10)
        # Only a digest of the code is stored, usable without an email in older clients.
        q("UPDATE challenges SET hash=%s WHERE kind='device' AND email=%s",(mac("pair:"+code),u["email"]))
        return {"code":code}


@app.post("/v1/pair")
def pair(data:dict):
    code = str(data.get("code",""))
    require(re.fullmatch("[A-F0-9]{12}",code),401)
    with db() as q:
        row = q("DELETE FROM challenges WHERE hash=%s AND kind='device' AND expires>now() RETURNING email",
                (mac("pair:"+code),)).fetchone()
        require(row,401)
        u = q("SELECT * FROM profiles WHERE email=%s FOR UPDATE",(row["email"],)).fetchone()
        require(u and not u["blocked"] and u["role"]!="legacy",403)
        cap(u,"devices",1+q("SELECT count(*) AS n FROM access_tokens WHERE uid=%s AND kind='device' AND NOT revoked",
                             (u["id"],)).fetchone()["n"])
        return {**login_token(q,u["id"],"device"),"role":u["role"]}


@app.post("/v1/unpair")
@app.post("/v1/logout")
def logout(request:Request):
    with db() as q:
        u=auth(q,request,"web" if request.url.path.endswith("logout") else "device")
        q("UPDATE access_tokens SET revoked=true WHERE id=%s",(u["device"],))
        return {"ok":True}


def profile(q,u):
    usage = q(f"SELECT metric,amount FROM daily WHERE uid=%s AND day={TODAY}",(u["id"],)).fetchall()
    devices = q("""SELECT id,kind,created,expires FROM access_tokens WHERE uid=%s AND NOT revoked
                   AND (expires IS NULL OR expires>now()) ORDER BY id""",(u["id"],)).fetchall()
    return dict(id=u["id"],email=u["email"],role=u["role"],blocked=u["blocked"],limits=limits(u),overrides=u["limits"],
                used={x["metric"]:x["amount"] for x in usage},devices=devices,revision=u["revision"],
                storage=storage(q,u["id"]),requested=u["requested"],experimental=u["role"]=="owner")


@app.get("/v1/me")
def me(request:Request):
    with db() as q:
        u=auth(q,request,"web")
        result=profile(q,u)
        result["current"]=u["device"]
        return result


@app.post("/v1/erase")
def erase(request:Request,data:dict):
    with db() as q:
        u=auth(q,request,"web")
        uid=u["id"]
        require(data.get("email")==u["email"],403)
        require(data.get("revision")==u["revision"],409)
        q("DELETE FROM snapshots WHERE uid=%s",(uid,))
        q("DELETE FROM blocks WHERE uid=%s",(uid,))
        q("UPDATE profiles SET revision=0,requested=false WHERE id=%s",(uid,))
        q("UPDATE access_tokens SET revoked=true WHERE uid=%s AND id<>%s",(uid,u["device"]))
        q("DELETE FROM challenges WHERE email=%s",(u["email"],))
        return {"ok":True}


@app.post("/v1/disconnect")
def disconnect(request:Request):
    with db() as q:
        u=auth(q,request,"web")
        q("UPDATE access_tokens SET revoked=true WHERE uid=%s AND id<>%s",(u["id"],u["device"]))
        q("DELETE FROM challenges WHERE email=%s",(u["email"],))
        return {"ok":True}


@app.post("/v1/revoke")
def revoke(request:Request,data:dict):
    with db() as q:
        u=auth(q,request,"web")
        require(type(data.get("device")) is int)
        q("UPDATE access_tokens SET revoked=true WHERE id=%s AND (uid=%s OR %s)",
          (data["device"],u["id"],u["role"]=="owner"))
        return {"ok":True}


@app.get("/v1/users")
def users(request:Request):
    with db() as q:
        auth(q,request,"web",True)
        return dict(users=[profile(q,row) for row in q("SELECT * FROM profiles ORDER BY id").fetchall()],
                    free=shutil.disk_usage(os.getenv("CLOUD_DISK","/var/lib/postgresql")).free,
                    load=os.getloadavg(),voice_queue=voice_queue.depth())


@app.post("/v1/manage")
def manage(request:Request,data:dict):
    with db() as q:
        auth(q,request,"web",True)
        action=data.get("action")
        if action=="invite":
            email=email_of(data)
            code=secrets.token_hex(12).upper()
            challenge(q,"invite",email,code,7*1440)
            return {"invite":code}
        if action=="registration":
            require(type(data.get("open")) is bool)
            q("UPDATE config SET registration=%s",(data["open"],))
            return {"ok":True}
        uid=data.get("id")
        require(type(uid) is int)
        u=q("SELECT * FROM profiles WHERE id=%s FOR UPDATE",(uid,)).fetchone()
        require(u,404)
        if action=="backup":
            q("UPDATE profiles SET requested=true WHERE id=%s",(uid,))
            return {"ok":True}
        require(u["role"]!="owner",403)
        if action=="block":
            require(type(data.get("blocked")) is bool)
            if data["blocked"]:
                q("UPDATE access_tokens SET revoked=true WHERE uid=%s",(uid,))
                q("DELETE FROM challenges WHERE email=%s",(u["email"],))
            q("UPDATE profiles SET blocked=%s WHERE id=%s",(data["blocked"],uid))
        elif action=="plan":
            role=data.get("role")
            overrides=data.get("limits",{})
            require(role in ("user","premium") and u["role"]!="legacy" and isinstance(overrides,dict))
            require(all(k in PLANS[role] and type(v) is int and 0<=v<=10**12 for k,v in overrides.items()))
            q("UPDATE profiles SET role=%s,limits=%s WHERE id=%s",(role,Jsonb(overrides),uid))
            allowed=overrides.get("devices",PLANS[role]["devices"])
            q("""UPDATE access_tokens SET revoked=true WHERE id IN
                 (SELECT id FROM access_tokens WHERE uid=%s AND kind='device' AND NOT revoked ORDER BY id OFFSET %s)""",
              (uid,allowed))
        else:
            raise HTTPException(422)
        return {"ok":True}


def storage(q,uid):
    return q("SELECT coalesce(sum(bytes),0) AS size FROM blocks WHERE uid=%s",(uid,)).fetchone()["size"]


def prune(q,uid):
    # Keep the newest revision indefinitely, even when the reader is inactive.
    q("""DELETE FROM snapshots WHERE uid=%s AND created<now()-interval '30 days'
         AND version<(SELECT revision FROM profiles WHERE id=%s)""",(uid,uid))
    q("""DELETE FROM blocks WHERE uid=%s AND created<now()-interval '1 day'
         AND digest NOT IN (SELECT unnest(parts) FROM snapshots WHERE uid=%s)""",(uid,uid))


def sync_user(q,request):
    u=auth(q,request)
    require(u["role"]!="legacy",403)
    return u


@app.get("/v1/history")
def history(request:Request):
    with db() as q:
        u=sync_user(q,request)
        versions=q("""SELECT version,device,bytes,extract(epoch from created)::bigint AS time
                      FROM snapshots WHERE uid=%s ORDER BY version DESC""",(u["id"],)).fetchall()
        return dict(profile=u["id"],role=u["role"],revision=u["revision"],versions=versions,
                    requested=u["requested"],limits=limits(u),storage=storage(q,u["id"]))


def valid_parts(data):
    parts=data.get("parts")
    require(isinstance(parts,list) and 0<len(parts)<=MAX_BYTES//CHUNK and
            all(isinstance(x,str) and re.fullmatch("[0-9a-f]{64}",x) for x in parts))
    return parts


@app.post("/v1/missing")
@app.post("/v1/commit")
def save(request:Request,data:dict):
    parts=valid_parts(data)
    with db() as q:
        u=sync_user(q,request)
        uid=u["id"]
        require(data.get("base")==u["revision"],409)
        sizes={r["digest"]:r["bytes"] for r in q("SELECT digest,bytes FROM blocks WHERE uid=%s AND digest=ANY(%s)",
                                               (uid,parts)).fetchall()}
        if request.url.path.endswith("missing"):
            return dict(missing=sorted(set(parts)-sizes.keys()))
        require(len(sizes)==len(set(parts)) and all(sizes[x]==CHUNK for x in parts[:-1]))
        size=sum(sizes[x] for x in parts)
        cap(u,"storage",size)
        v=u["revision"]+1
        q("INSERT INTO snapshots(uid,version,device,parts,bytes) VALUES(%s,%s,%s,%s,%s)",
          (uid,v,u["device"],parts,size))
        q("UPDATE profiles SET revision=%s,requested=false WHERE id=%s",(v,uid))
        prune(q,uid)
        return {"revision":v}




@app.post("/v1/block")
def upload(request:Request,raw:bytes=Body(media_type="application/octet-stream")):
    require(0<len(raw)<=CHUNK)
    digest=hashlib.sha256(raw).hexdigest()
    with db() as q:
        u=sync_user(q,request)
        uid=u["id"]
        if not q("SELECT 1 FROM blocks WHERE uid=%s AND digest=%s",(uid,digest)).fetchone():
            cap(u,"storage",storage(q,uid)+len(raw))
            require(shutil.disk_usage(os.getenv("CLOUD_DISK","/var/lib/postgresql")).free > 512*MiB,507)
            q("INSERT INTO blocks(uid,digest,payload,bytes) VALUES(%s,%s,%s,%s)",
              (uid,digest,seal(raw,f"{uid}/{digest}"),len(raw)))
        return {"digest":digest}


@app.get("/v1/version/{version}")
def version(request:Request,version:int):
    with db() as q:
        u=sync_user(q,request)
        row=q("SELECT parts,bytes FROM snapshots WHERE uid=%s AND version=%s",(u["id"],version)).fetchone()
        require(row,404)
        return row


@app.get("/v1/block/{digest}")
def download(request:Request,digest:str):
    with db() as q:
        u=sync_user(q,request)
        row=q("SELECT payload FROM blocks WHERE uid=%s AND digest=%s",(u["id"],digest)).fetchone()
        require(row,404)
        return Response(unseal(row["payload"],f"{u['id']}/{digest}"),media_type="application/octet-stream")


class VoiceQueue:
    """One synthesizer, bounded waiting, owner first among waiting requests."""
    def __init__(self):
        self.lock=threading.Condition()
        self.busy=False
        self.waiting=[]

    def depth(self):
        with self.lock:
            return len(self.waiting)+int(self.busy)

    @contextmanager
    def slot(self,owner):
        item=(not owner,object())
        with self.lock:
            require(len(self.waiting)<(8 if owner else 7),429)
            self.waiting.append(item)
            self.waiting.sort(key=lambda x:x[0])
            try:
                require(self.lock.wait_for(lambda: not self.busy and self.waiting[0] is item,timeout=25),503)
                self.busy=True
            finally:
                self.waiting.remove(item)
                self.lock.notify_all()
        try:
            yield
        finally:
            with self.lock:
                self.busy=False
                self.lock.notify_all()


voice_queue=VoiceQueue()
parallel=threading.BoundedSemaphore(3)


@contextmanager
def ordinary_slot():
    require(parallel.acquire(False),503)
    try:
        yield
    finally:
        parallel.release()


def change(q,uid,day,metric,amount):
    return q("""INSERT INTO daily(uid,day,metric,amount) VALUES(%s,%s,%s,%s)
                ON CONFLICT(uid,day,metric) DO UPDATE SET amount=daily.amount+excluded.amount
                RETURNING amount""",(uid,day,metric,amount)).fetchone()["amount"]


def cloudflare(data,translate):
    account=secret("cf-account")
    require(re.fullmatch("[a-zA-Z0-9]{16,64}",account),503)
    if translate:
        model="@cf/meta/m2m100-1.2b"
        body=dict(text=data["text"],source_lang="russian",target_lang="english")
    else:
        model="@cf/black-forest-labs/flux-1-schnell"
        body=dict(prompt=data["prompt"],steps=4)
    key=secret("cf-token")
    require(key,503)
    conn=http.client.HTTPSConnection("api.cloudflare.com",timeout=55)
    try:
        conn.request("POST",f"/client/v4/accounts/{account}/ai/run/{model}",gateway.encode(body),
                     {"Authorization":"Bearer "+key,"Content-Type":"application/json"})
        result=conn.getresponse()
        require(result.status==200,422 if result.status in (400,422) else 502)
        raw=result.read(12000001)
        require(len(raw)<=12000000 and key.encode() not in raw,502)
        value=json.loads(raw)["result"]["translated_text" if translate else "image"]
        require(isinstance(value,str) and key not in value,502)
        return gateway.encode({"success":True,"result":{"translated_text" if translate else "image":value}})
    finally:
        conn.close()


@app.post(gateway.CHAT)
@app.post(gateway.SPEECH)
@app.post("/v1/image")
@app.post("/v1/translate")
def provider(request:Request,data:dict):
    path=request.url.path
    speech=path==gateway.SPEECH
    image=path in ("/v1/image","/v1/translate")
    translate=path=="/v1/translate"
    with db() as q:
        u=auth(q,request)
    try:
        if image:
            field="text" if translate else "prompt"
            require(isinstance(data.get(field),str) and 0<len(data[field])<=(300 if translate else 2048))
            require(u["role"]!="legacy",403)
            metric,estimate="images",int(not translate)
        else:
            gateway.validate(path,data)
            metric,estimate=("speech_ms",gateway.VOICE_MAX_MS) if speech else ("tokens",len(gateway.encode(data))+data["max_tokens"])
        with (voice_queue.slot(u["role"]=="owner") if speech else ordinary_slot()):
            with db() as q:
                u=auth(q,request)
                uid=u["id"]
                day=q(f"SELECT {TODAY} AS day").fetchone()["day"]
                cap(u,"requests",change(q,uid,day,"requests",1))
                if speech and u["role"]!="owner":
                    estimate=min(estimate,limits(u)[metric]-change(q,uid,day,metric,0))
                    require(estimate>0,429)
                cap(u,metric,change(q,uid,day,metric,estimate))
            # Unknown charges retain their reservation until the UTC day ends.
            if image:
                raw=cloudflare(data,translate)
            else:
                raw,actual=gateway.upstream(path,secret("voice" if speech else "deepseek"),gateway.encode(data))
                if actual is not None:
                    with db() as q:
                        change(q,uid,day,metric,actual-estimate)
                    require(not speech or actual<=estimate,429)
            return Response(raw,media_type="audio/wav" if speech else "application/json")
    except gateway.Rejected as error:
        raise HTTPException(error.status) from None
    except (OSError,ValueError,KeyError,http.client.HTTPException):
        raise HTTPException(502) from None


def bootstrap(address,reset=False):
    email=email_of({"email":address})
    factor=pyotp.random_base32()
    with db() as q:
        if reset:
            row=q("UPDATE profiles SET factor=%s,last_step=-1 WHERE role='owner' AND email=%s RETURNING id",
                  (seal(factor.encode(),email),email)).fetchone()
            require(row,404)
            q("UPDATE access_tokens SET revoked=true WHERE uid=%s",(row["id"],))
            q("DELETE FROM challenges WHERE email=%s",(email,))
        else:
            # Never promote a client-provided or previously registered profile.
            q("INSERT INTO profiles(email,role,factor) VALUES(%s,'owner',%s)",(email,seal(factor.encode(),email)))
    return factor


def terminal_digits():
    import select
    import sys
    import termios
    fd=sys.stdin.fileno()
    saved=termios.tcgetattr(fd)
    hidden=saved.copy()
    hidden[3] &= ~termios.ECHO
    try:
        termios.tcsetattr(fd,termios.TCSAFLUSH,hidden)
        print("Введи 6 цифр из новой записи и нажми Enter (ввод скрыт)",flush=True)
        if not select.select([fd],[],[],180)[0]:
            raise SystemExit("Время вышло. Привязка не изменена.")
        return "".join(input().split())
    finally:
        termios.tcsetattr(fd,termios.TCSAFLUSH,saved)
        print(flush=True)


def setup_owner():
    # Only the local operator can start enrollment. Never hold a DB lock during input.
    with db() as q:
        owner=q("SELECT id,email,factor FROM profiles WHERE role='owner' AND NOT blocked").fetchone()
    if not owner:
        raise SystemExit("Нет активного владельца.")
    email=owner["email"]
    candidate=pyotp.random_base32()
    encrypted=seal(candidate.encode(),email)
    factor=pyotp.TOTP(unseal(encrypted,email).decode())
    print("После подтверждения прежние сеансы и подключения владельца будут отключены.")
    print("Не пересылай ключ и коды. Добавь запись по времени (30 с, SHA-1), имя")
    print("Amauta-"+secrets.token_hex(3))
    print("Ключ для аутентификатора")
    print(candidate,flush=True)
    for _ in range(3):
        digits=terminal_digits()
        step=int(time.time())//30
        if re.fullmatch("[0-9]{6}",digits) and factor.verify(digits,for_time=step*30):
            break
        print("Код не совпал. Проверь ключ и автоматическое время телефона.")
    else:
        raise SystemExit("Привязка не изменена.")
    code=secrets.token_hex(6).upper()
    with db() as q:
        row=q("""UPDATE profiles SET factor=%s,last_step=%s
                 WHERE id=%s AND email=%s AND role='owner' AND NOT blocked
                 AND factor=%s RETURNING id""",
              (encrypted,step,owner["id"],email,owner["factor"])).fetchone()
        if not row:
            raise SystemExit("Профиль уже изменён. Обновление отменено.")
        q("UPDATE access_tokens SET revoked=true WHERE uid=%s",(row["id"],))
        q("DELETE FROM challenges WHERE email=%s",(email,))
        challenge(q,"email",email,code,10)
    print("Привязка подтверждена. В кабинете используй СЛЕДУЮЩИЕ 6 цифр.")
    print("Код входа на 10 минут")
    print(code)


def migrate(old=Path("/var/lib/amauta-gateway/devices.sqlite3")):
    # No legacy bearer can read or write a cloud profile. Keep existing speech and AI available.
    import sqlite3
    with sqlite3.connect(f"file:{old}?mode=ro",uri=True) as source, db() as q:
        devices=list(source.execute("SELECT id,hash FROM device WHERE hash IS NOT NULL"))
        q("""UPDATE access_tokens SET revoked=true WHERE uid IN
               (SELECT id FROM profiles WHERE role='legacy') AND NOT (hash=ANY(%s::bytea[]))""",
          ([digest for _,digest in devices],))
        for device,digest in devices:
            row=q("INSERT INTO profiles(email,role) VALUES(%s,'legacy') ON CONFLICT DO NOTHING RETURNING id",
                  (f"legacy-{device}",)).fetchone()
            if row:
                q("INSERT INTO access_tokens(uid,kind,hash) VALUES(%s,'device',%s)",(row["id"],digest))


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=["init","migrate","owner","reset","login","prune"])
    parser.add_argument("address",nargs="?")
    args=parser.parse_args()
    if args.action=="init":
        install()
    elif args.action=="migrate":
        migrate()
    elif args.action=="prune":
        with db() as q:
            for item in q("SELECT id FROM profiles FOR UPDATE").fetchall():
                prune(q,item["id"])
            q("DELETE FROM challenges WHERE expires<now()")
            q("DELETE FROM access_tokens WHERE kind='web' AND expires<now()")
    elif args.action=="login" and args.address=="setup":
        import sys
        if not sys.stdin.isatty() or not sys.stdout.isatty():
            raise SystemExit("Нужен личный интерактивный терминал VPS.")
        setup_owner()
    elif args.action=="login":
        with db() as q:
            owner=q("SELECT email FROM profiles WHERE role='owner'").fetchone()
            require(owner,404)
            code=secrets.token_hex(6).upper()
            challenge(q,"email",owner["email"],code,10)
        print("Одноразовый код входа владельца на 10 минут",code)
    else:
        print("Сохраните секрет TOTP в приложении-аутентификаторе",bootstrap(args.address,args.action=="reset"))
