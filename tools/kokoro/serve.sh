#!/bin/bash
# Run once from the VPS console after tune.sh. No changes to the Amauta updater.
set -euo pipefail
umask 077
site=/etc/nginx/sites-enabled/zz-amauta.conf
dir=/etc/amauta-kokoro
[[ $EUID == 0 && -f $site && ! -L $site ]]
if [[ ${AMAUTA_GATEWAY:-0} == 1 ]]; then
    exec 9>/run/amauta-voice.lock
elif [[ -f /etc/systemd/system/amauta-gateway.service ]]; then
    echo "Use the unified Amauta installer"
    exit 1
else
    exec 9>/run/amauta-https.lock
fi
flock -n 9
grep -Fxq "# Managed Amauta HTTPS v1" "$site"
if systemctl is-active -q kokoro-lab.service; then echo 'Kokoro lab busy'; exit 1; fi
cd /var/lib/kokoro-lab
echo '7100f97d63d652d55d8befa70a01121fa2c1080097e7e7cff30db66057698f4b  /usr/local/share/kokoro-lab.py
8fbea51ea711f2af382e88c833d9e288c6dc82ce5e98421ea61c058ce21a34cb  model.onnx' | sha256sum -c -
install -d -m700 "$dir"
if [[ ! -s $dir/token ]]; then openssl rand -hex 32 > "$dir/token"; fi
chmod 600 "$dir/token"
cat >/usr/local/share/amauta-voice.py <<'PY'
import os, socket, sys, runpy, re, hmac, io, wave, json
from pathlib import Path
from http.server import BaseHTTPRequestHandler
from socketserver import UnixStreamServer

token = (Path(os.environ["CREDENTIALS_DIRECTORY"])/"token").read_bytes().strip()
if not re.fullmatch(b"[a-f0-9]{64}",token):
    sys.exit("Invalid credential")
model = None

def available():
    with open("/proc/meminfo") as f:
        return next(int(l.split()[1])//1024 for l in f if l.startswith("MemAvailable:"))

def synthesize(text, voice):
    global model
    if model is None:
        if available() < 1200:
            raise MemoryError
        k = runpy.run_path("/usr/local/share/kokoro-lab.py")
        from misaki.zh import ZHG2P
        import jieba
        jieba.setLogLevel(40)
        ort = k["ort"]
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = opts.inter_op_num_threads = 1
        opts.enable_cpu_mem_arena = opts.enable_mem_pattern = False
        opts.add_session_config_entry("session.intra_op.allow_spinning","0")
        session = ort.InferenceSession("model.onnx", opts, providers=["CPUExecutionProvider"])
        model = k, session, ZHG2P()
    k, session, frontend = model
    vocab = json.loads(Path("assets/tokenizer.json").read_text())["model"]["vocab"]
    buf = io.BytesIO()
    with wave.open(buf,"wb") as wav:
        wav.setparams((1,2,24000,0,"NONE","NONE"))
        while text:
            if available() < 600:
                raise MemoryError
            # Keep peak memory close to that of the short benchmark sentences.
            cut = min(len(text), 16)
            if len(text) > cut:
                cut = next((i for i in range(cut,5,-1) if text[i-1] in "，。！？；、：,!? "),cut)
            part, text = text[:cut], text[cut:]
            if not re.search(r"[\u4e00-\u9fff0-9]",part):
                continue
            raw = frontend(part)[0]
            if "❓" in raw or any(ch not in vocab and ch.isalpha() for ch in raw):
                raise ValueError
            phones = "".join(ch for ch in raw if ch in vocab).strip()
            if not 1 <= len(phones) <= 120:
                raise ValueError
            audio = k["render"](session,voice,[phones])
            wav.writeframes((audio.clip(-1,1)*32767).astype("<i2").tobytes())
    if not 44 < len(buf.getvalue()) <= 5000000:
        raise ValueError
    return buf.getvalue()

class Handler(BaseHTTPRequestHandler):
    timeout = 8
    def log_message(self,*args):
        pass

    def do_POST(self):
        auth = self.headers.get("Authorization","").encode("latin1")
        if self.path != "/v1/speech" or not hmac.compare_digest(auth,b"Bearer "+token):
            return self.send_error(403)
        try:
            n = int(self.headers.get("Content-Length","0"))
            if not 0 < n <= 4096:
                raise ValueError
            req = json.loads(self.rfile.read(n))
            text = req["text"].strip()
            voice = req["voice"]
            if not re.fullmatch(r"zf_(xiaobei|xiaoni|xiaoxiao|xiaoyi)|zm_(yunjian|yunxi|yunxia|yunyang)",voice):
                raise ValueError
            if not 1 <= len(text) <= 180 or re.search(r"[A-Za-z]",text):
                raise ValueError
            data = synthesize(text,voice)
        except (ValueError,KeyError,AttributeError,TypeError):
            return self.send_error(422)
        except Exception:
            return self.send_error(503)
        self.send_response(200)
        self.send_header("Content-Type","audio/wav")
        self.send_header("Content-Length",str(len(data)))
        self.send_header("Cache-Control","no-store")
        self.end_headers()
        self.wfile.write(data)

class Server(UnixStreamServer):
    def handle_error(self,*args):
        pass

with Server("/run/amauta-voice.sock",Handler,bind_and_activate=False) as server:
    server.socket.close()
    server.socket = socket.socket(fileno=3)
    server.timeout = 120
    server.handle_timeout = lambda: sys.exit(0)
    while True:
        server.handle_request()
PY
chmod 644 /usr/local/share/amauta-voice.py
cat >/etc/systemd/system/amauta-voice.socket <<'UNIT'
[Socket]
ListenStream=/run/amauta-voice.sock
SocketUser=www-data
SocketMode=0600
Backlog=4
RemoveOnStop=yes
[Install]
WantedBy=sockets.target
UNIT
cat >/etc/systemd/system/amauta-voice.service <<'UNIT'
[Unit]
Description=Amauta Mandarin FP32
[Service]
DynamicUser=yes
User=kokoro-lab
StateDirectory=kokoro-lab
WorkingDirectory=/var/lib/kokoro-lab
LoadCredential=token:/etc/amauta-kokoro/token
ExecStart=/usr/bin/python3 -I -Bu /usr/local/share/amauta-voice.py serve
PrivateNetwork=yes
PrivateTmp=yes
ProtectHome=yes
ProtectSystem=strict
NoNewPrivileges=yes
RestrictAddressFamilies=AF_UNIX
CPUQuota=100%
CPUWeight=idle
CPUSchedulingPolicy=idle
Nice=19
MemoryMax=1100M
MemorySwapMax=0
TasksMax=16
LimitCORE=0
UNIT
chmod 644 /etc/systemd/system/amauta-voice.{socket,service}
if [[ ${AMAUTA_GATEWAY:-0} == 1 ]]; then
    sed -i 's/^SocketUser=www-data$/SocketUser=root/;s/^SocketMode=0600$/SocketGroup=amauta-gateway\nSocketMode=0660/' /etc/systemd/system/amauta-voice.socket
    systemctl daemon-reload
    systemctl stop amauta-voice.socket amauta-voice.service
fi
systemctl daemon-reload
systemctl enable --now amauta-voice.socket
if [[ ${AMAUTA_GATEWAY:-0} == 1 ]]; then exit 0; fi
systemctl try-restart amauta-voice.service
cp -p "$site" "$dir/previous.conf"
python3 -I - "$site" <<'PY'
import sys
from pathlib import Path
p=Path(sys.argv[1])
s=p.read_text()
marker="    location = /healthz {"
if "location = /v1/speech" not in s:
    if s.count(marker)!=1:
        sys.exit("Unexpected Nginx site layout")
    p.write_text(s.replace(marker, """    location = /v1/speech {
        limit_except POST { deny all; }
        client_max_body_size 4k;
        client_body_timeout 10s;
        access_log off;
        proxy_pass http://unix:/run/amauta-voice.sock:/v1/speech;
        proxy_set_header Authorization $http_authorization;
        proxy_cache off;
        proxy_buffering off;
        proxy_read_timeout 90s;
    }
""" + marker))
PY
if ! nginx -t || ! systemctl reload nginx; then
    cp -p "$dir/previous.conf" "$site"
    exit 1
fi
echo 'Kokoro enabled. Private token for Amauta only. Do not share:'
cat "$dir/token"
