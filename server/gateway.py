#!/usr/bin/env python3
"""Amauta 0.46.0 device gateway. Run all CLI commands as the service user."""
import argparse
from collections import deque
from contextlib import contextmanager
import hashlib
import http.client
import http.server
import json
import os
from pathlib import Path
import re
import secrets
import socket
import sqlite3
import sys
import threading
import time

STATE = Path(os.environ.get("AMAUTA_STATE_DIR", "/var/lib/amauta-gateway"))
AI_LIMIT = int(os.environ.get("AMAUTA_AI_DAILY", "1000"))
DEVICE_LIMIT = int(os.environ.get("AMAUTA_DEVICE_DAILY", str(AI_LIMIT)))
MODELS = ("deepseek-flash", "deepseek-v4-flash", "deepseek-v4-pro")
CHAT = "/v1/chat/completions"
SPEECH = "/v1/speech"
VOICE_SOCKET = "/run/amauta-voice.sock"
PAIR_TTL = 600
PAIR_WINDOW = deque()
PAIR_LOCK = threading.Lock()
CAPACITY = {CHAT: threading.BoundedSemaphore(3), SPEECH: threading.BoundedSemaphore(1)}


class Rejected(Exception):
    def __init__(self, status):
        self.status = status


def digest(value):
    return hashlib.sha256(value.encode("ascii")).digest()


def day():
    return int(time.time()) // 86400  # UTC


@contextmanager
def database(write=False):
    db = sqlite3.connect(STATE / "devices.sqlite3", timeout=4)
    try:
        with db:
            if write:
                db.execute("BEGIN IMMEDIATE")
            yield db
    finally:
        db.close()


def init_db():
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    with database() as db:
        db.executescript("""
            CREATE TABLE IF NOT EXISTS pairing (
                hash BLOB PRIMARY KEY, expires INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS device (
                id INTEGER PRIMARY KEY, hash BLOB UNIQUE, created INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS usage (
                day INTEGER, device INTEGER, service TEXT,
                requests INTEGER NOT NULL DEFAULT 0,
                tokens INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(day,device,service));
        """)


def issue():
    code = secrets.token_hex(6).upper()
    with database(write=True) as db:
        db.execute("DELETE FROM pairing")
        db.execute("INSERT INTO pairing VALUES (?,?)", (digest(code), int(time.time()) + PAIR_TTL))
    return code


def pair(code):
    with PAIR_LOCK:
        now = time.monotonic()
        while PAIR_WINDOW and PAIR_WINDOW[0] <= now - 60:
            PAIR_WINDOW.popleft()
        if len(PAIR_WINDOW) >= 30:
            raise Rejected(429)
        PAIR_WINDOW.append(now)
    if not isinstance(code, str) or not re.fullmatch("[A-F0-9]{12}", code):
        raise Rejected(401)
    with database(write=True) as db:
        if not db.execute("DELETE FROM pairing WHERE hash=? AND expires>?",
                          (digest(code), int(time.time()))).rowcount:
            raise Rejected(401)
        token = secrets.token_hex(32)
        device = db.execute("INSERT INTO device(hash,created) VALUES (?,?)",
                            (digest(token), int(time.time()))).lastrowid
    return {"token": token, "device_id": device}


def authorize(db, header):
    match = re.fullmatch("Bearer ([0-9a-f]{64})", header)
    if not match:
        raise Rejected(401)
    row = db.execute("SELECT id FROM device WHERE hash=?", (digest(match[1]),)).fetchone()
    if not row:
        raise Rejected(401)
    return row[0]


def revoke(db, device):
    return db.execute("UPDATE device SET hash=NULL WHERE id=? AND hash IS NOT NULL", (device,)).rowcount


def reserve(header, service):
    # Reserve before forwarding. On timeout, the provider may already have charged.
    with database(write=True) as db:
        device = authorize(db, header)
        today = day()
        if service in MODELS:
            total, own = db.execute("""
                SELECT COALESCE(SUM(requests),0), COALESCE(SUM(CASE WHEN device=? THEN requests END),0)
                FROM usage WHERE day=? AND service IN (?,?,?)
            """, (device, today, *MODELS)).fetchone()
            if total >= AI_LIMIT or own >= DEVICE_LIMIT:
                raise Rejected(429)
        db.execute("""
            INSERT INTO usage(day,device,service,requests) VALUES (?,?,?,1)
            ON CONFLICT(day,device,service) DO UPDATE SET requests=requests+1
        """, (today, device, service))
    return today, device, service


def encode(data):
    return json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode()


def validate(path, data):
    if path == SPEECH:
        if (set(data) != {"text", "voice"} or not isinstance(data["text"], str)
                or not 1 <= len(data["text"].strip()) <= 180 or not isinstance(data["voice"], str)
                or not re.fullmatch("zf_(xiaobei|xiaoni|xiaoxiao|xiaoyi)|zm_(yunjian|yunxi|yunxia|yunyang)", data["voice"])):
            raise Rejected(422)
        return "kokoro"
    if (set(data) != {"model", "messages", "max_tokens", "stream", "response_format", "thinking"}
            or data["model"] not in MODELS or data["stream"] is not False
            or type(data["max_tokens"]) is not int or not 1 <= data["max_tokens"] <= 8000
            or data["response_format"] != {"type": "json_object"} or data["thinking"] != {"type": "disabled"}
            or not isinstance(data["messages"], list) or len(data["messages"]) != 2):
        raise Rejected(422)
    for msg, role in zip(data["messages"], ("system", "user")):
        if (not isinstance(msg, dict) or set(msg) != {"role", "content"} or msg["role"] != role
                or not isinstance(msg["content"], str) or not msg["content"].strip()):
            raise Rejected(422)
    return data["model"]


class VoiceConnection(http.client.HTTPConnection):
    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect(VOICE_SOCKET)


def upstream(path, key, body):
    # Fixed destinations only. Never forward caller headers, follow redirects or retry.
    speech = path == SPEECH
    if speech:
        conn = VoiceConnection("localhost", timeout=80)
    else:
        conn = http.client.HTTPSConnection("api.deepseek.com", timeout=145)
    try:
        conn.request("POST", SPEECH if speech else "/chat/completions", body,
                     {"Authorization": "Bearer " + key, "Content-Type": "application/json"})
        reply = conn.getresponse()
        if reply.status != 200:
            raise Rejected(reply.status if reply.status in (400, 402, 422, 429, 503) else 502)
        cap = 5_000_000 if speech else 256_000
        raw = reply.read(cap + 1)
        if len(raw) > cap or key.encode() in raw:
            raise Rejected(502)
        if speech:
            if len(raw) <= 44 or raw[:4] != b"RIFF" or raw[8:12] != b"WAVE":
                raise Rejected(502)
            return raw, 0
        result = json.loads(raw)
        choice = result["choices"][0]
        content = choice["message"]["content"]
        if not isinstance(content, str) or key in content:
            raise Rejected(502)
        tokens = (result.get("usage") or {}).get("total_tokens")
        if type(tokens) is not int or not 0 <= tokens <= 10_000_000:
            tokens = None
        reason = "stop" if choice.get("finish_reason") == "stop" else "length"
        return encode({"choices": [{"message": {"content": content}, "finish_reason": reason}],
                       "usage": {"total_tokens": tokens}}), tokens or 0
    except TimeoutError:
        raise Rejected(504) from None
    except (OSError, http.client.HTTPException, ValueError, KeyError, IndexError,
            TypeError, AttributeError, RecursionError):
        raise Rejected(502) from None
    finally:
        conn.close()


class Handler(http.server.BaseHTTPRequestHandler):
    timeout = 10

    def log_message(self, *_):
        pass

    def _send(self, status, raw, content_type="application/json"):
        self.send_response(status)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if self.path == "/healthz":
            self._send(200, encode({"service": "amauta-gateway", "version": "0.46.0"}))
        else:
            self._send(404, b"{}")

    def _body(self, limit):
        if self.headers.get("Transfer-Encoding") or len(self.headers.get_all("Content-Length", [])) > 1:
            raise Rejected(400)
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 <= length <= limit:
            raise Rejected(413)
        if not length and self.path == "/v1/unpair":
            return {}
        if self.headers.get_content_type() != "application/json":
            raise Rejected(415)
        data = json.loads(self.rfile.read(length).decode())
        if not isinstance(data, dict):
            raise Rejected(400)
        return data

    def _post(self):
        if self.path == "/v1/pair":
            return encode(pair(self._body(512).get("code")))
        if self.path not in (CHAT, SPEECH, "/v1/unpair"):
            raise Rejected(404)
        header = self.headers.get("Authorization", "")
        if self.path == "/v1/unpair":
            if self._body(512):
                raise Rejected(400)
            with database(write=True) as db:
                revoke(db, authorize(db, header))
            return b'{"ok":true}'
        with database() as db:
            authorize(db, header)
        data = self._body(4096 if self.path == SPEECH else 262144)
        service = validate(self.path, data)
        body = encode(data)
        slot = CAPACITY[self.path]
        if not slot.acquire(blocking=False):
            raise Rejected(429)
        try:
            key = self.server.credentials[self.path]
            usage = reserve(header, service)
            raw, tokens = upstream(self.path, key, body)
            if tokens:
                with database(write=True) as db:
                    db.execute("UPDATE usage SET tokens=tokens+? WHERE day=? AND device=? AND service=?",
                               (tokens, *usage))
            return raw
        finally:
            slot.release()

    def do_POST(self):
        try:
            raw = self._post()
        except Rejected as err:
            return self._send(err.status, b"{}")
        except (ValueError, RecursionError):
            return self._send(400, b"{}")
        except Exception:
            return self._send(503, b"{}")
        self._send(200, raw, "audio/wav" if self.path == SPEECH else "application/json")


class Gateway(http.server.ThreadingHTTPServer):
    def handle_error(self, *_):
        pass  # never log request text, tokens or upstream exception details


def credentials():
    directory = Path(os.environ["CREDENTIALS_DIRECTORY"])
    result = {}
    for route, name in ((CHAT, "deepseek"), (SPEECH, "voice")):
        key = (directory / name).read_text().strip()
        if not re.fullmatch(r"[!-~]{8,512}", key):
            raise SystemExit("Invalid service credential")
        result[route] = key
    return result


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="action", required=True)
    for cmd in ("pair", "list", "serve"):
        commands.add_parser(cmd)
    commands.add_parser("revoke").add_argument("id", type=int)
    args = parser.parse_args()
    init_db()
    if args.action == "serve":
        with Gateway(("127.0.0.1", 18766), Handler) as server:
            server.credentials = credentials()
            server.serve_forever()
    elif args.action == "pair":
        print(issue())
    elif args.action == "list":
        print("ID status created_UTC service requests_today_UTC reported_tokens_today_UTC")
        with database() as db:
            for row in db.execute("""
                SELECT d.id, CASE WHEN d.hash IS NULL THEN 'revoked' ELSE 'active' END,
                  datetime(d.created,'unixepoch'), COALESCE(u.service,'-'), COALESCE(u.requests,0), COALESCE(u.tokens,0)
                FROM device d LEFT JOIN usage u ON u.device=d.id AND u.day=? ORDER BY d.id,u.service
            """, (day(),)):
                print(*row)
    else:
        with database(write=True) as db:
            if not revoke(db, args.id):
                raise SystemExit("No active device with that ID")
            print("Revoked", args.id)


if __name__ == "__main__":
    main()
