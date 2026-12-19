#!/usr/bin/python3 -I
"""Only the exact running GitHub job may request one operation at a time."""
import base64
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

REPO = "boikot5225-afk/HanReader"
BRANCH = "review/amauta-cloud-ops"
WORKFLOW = ".github/workflows/amauta-cloud-ops.yml"
API = "https://api.github.com/repos/" + REPO
LIVE = Path("/opt/amauta-cloud")
STATE = Path("/var/lib/amauta-ops")
FILES = ("admin.html", "cloud.py", "gateway.py")
UNIT = "amauta-cloud.service"
ENV = {"PATH":"/usr/sbin:/usr/bin:/sbin:/bin","LANG":"C.UTF-8","SYSTEMD_PAGER":"cat"}


class Failure(Exception):
    pass


def require(value):
    if not value:
        raise Failure("policy")


def fetch(url, limit=512000):
    request = urllib.request.Request(url, headers={"User-Agent":"amauta-ops/1","Cache-Control":"no-cache"})
    with urllib.request.urlopen(request, timeout=12) as r:
        require(r.url == url)
        data = r.read(limit+1)
        require(0 < len(data) <= limit)
        return data


def api(path):
    return json.loads(fetch(API+path))


def raw(sha, path):
    return fetch(f"https://raw.githubusercontent.com/{REPO}/{sha}/{path}")


def parse(command):
    m = re.fullmatch(r"run ([a-f0-9]{40}) ([1-9][0-9]{0,17})", command)
    require(m)
    return m.groups()


def authorize(sha, run_id):
    path = "/actions/runs/"+run_id
    run = api(path)
    require(str(run["id"])==run_id and run["head_sha"]==sha and run["path"]==WORKFLOW
            and run["head_branch"]==BRANCH and run["event"]=="push" and run["status"]=="in_progress"
            and run["actor"]["id"]==283425271 and run["triggering_actor"]["id"]==283425271
            and run["head_repository"]["id"]==1447373662)
    jobs=api(path+"/attempts/"+str(int(run["run_attempt"]))+"/jobs")["jobs"]
    require(any(j["name"]=="qualify" and j["conclusion"]=="success" and j["head_sha"]==sha for j in jobs))
    require(any(j["name"]=="operate" and j["status"]=="in_progress" for j in jobs))
    require(raw(sha,WORKFLOW)==(STATE/"workflow").read_bytes())
    match=re.fullmatch(rb"(status|deploy|rollback) [a-zA-Z0-9_-]{1,40}\n?",raw(sha,"tools/vps/ops-request.txt"))
    require(match)
    require(api("/git/ref/heads/"+BRANCH)["object"]["sha"]==sha)
    return match[1].decode()


def call(*args, data=None, timeout=12):
    return subprocess.run(args,env=ENV,input=data,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,
                          cwd="/",timeout=timeout,check=False)


def bundle(folder):
    return {name:(folder/name).read_bytes() for name in FILES}


def fingerprint(contents):
    return hashlib.sha256(b"".join(hashlib.sha256(contents[n]).digest() for n in FILES)).hexdigest()[:16]


def replace(path, content, mode=0o600):
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        f.write(content)
        os.fchmod(f.fileno(),mode)
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name,path)


def healthy():
    for _ in range(16):
        try:
            info=json.loads(fetch("http://127.0.0.1:18767/v1/cloud",4096))
            if info.get("version") and fetch("http://127.0.0.1:18767/admin")== (LIVE/"admin.html").read_bytes():
                return True
        except (OSError,ValueError,Failure):
            pass
        time.sleep(1)
    return False


def apply(contents, restart):
    for name in FILES:
        if (LIVE/name).read_bytes()!=contents[name]:
            replace(LIVE/name,contents[name],0o644)
    if restart and call("systemctl","restart",UNIT,timeout=45).returncode:
        raise Failure("health")
    if not healthy():
        raise Failure("health")


def update(target):
    current=bundle(LIVE)
    if current==target:
        if not healthy():
            raise Failure("health")
        return
    require(all(0<len(target[n])<=512000 for n in FILES))
    require(b"<script>" in target["admin.html"])
    restart=any(current[n]!=target[n] for n in FILES[1:])
    folder=STATE/fingerprint(current)
    folder.mkdir(mode=0o700,exist_ok=True)
    for name in FILES:
        replace(folder/name,current[name])
    replace(STATE/"pending",folder.name.encode())
    try:
        apply(target,restart)
        replace(STATE/"previous",folder.name.encode())
        (STATE/"pending").unlink()
    except Exception:
        try:
            apply(current,restart)
            (STATE/"pending").unlink()
        except Exception:
            raise Failure("rollback") from None
        raise Failure("health") from None


def previous(pointer):
    name=(STATE/pointer).read_text()
    require(re.fullmatch("[0-9a-f]{16}",name))
    contents=bundle(STATE/name)
    require(fingerprint(contents)==name)
    return contents


def report():
    units=[UNIT,"amauta-maintenance.timer","postgresql","nginx","amauta-voice.socket"]
    active="".join(str(int(call("systemctl","is-active","--quiet",u).returncode==0)) for u in units)
    sql="""BEGIN READ ONLY;
    SELECT concat_ws(',',blocked::int,(factor IS NOT NULL)::int,(last_step>=0)::int,
       (SELECT count(*) FROM access_tokens WHERE uid=p.id AND kind='web' AND NOT revoked AND expires>now()),
       (SELECT count(*) FROM challenges WHERE kind='email' AND email=p.email AND expires>now()),
       revision) FROM profiles p WHERE role='owner'; COMMIT;"""
    query=call("runuser","-u","amauta-gateway","--","psql","-XAtq","-v","ON_ERROR_STOP=1","-d","amauta","-c",sql)
    row=query.stdout.decode().strip()
    result=dict(units=active,db=row if not query.returncode and re.fullmatch(r"[01],[01],[01],\d+,\d+,\d+",row) else "error",
                nginx=call("nginx","-t").returncode==0,freeMB=shutil.disk_usage(LIVE).free//1048576,
                pending=(STATE/"pending").exists(),utc=int(time.time()))
    try:
        result["version"]=json.loads(fetch("http://127.0.0.1:18767/v1/cloud",4096))["version"][:16]
    except Exception:
        result["version"]="offline"
    logs=call("journalctl","-u",UNIT,"--since=-1h","--no-pager","-n","200","-o","cat").stdout
    result["exceptions"]=logs.count(b"Traceback (most recent call last)")
    cipher=call("openssl","pkeyutl","-encrypt","-pubin","-inkey",str(STATE/"report.pub"),
                "-pkeyopt","rsa_padding_mode:oaep","-pkeyopt","rsa_oaep_md:sha256",
                data=json.dumps(result,separators=(",",":")).encode())
    require(cipher.returncode==0 and len(cipher.stdout)==384)
    return base64.b64encode(cipher.stdout).decode()


def main():
    os.umask(0o077)
    os.environ.clear()
    os.environ.update(ENV)
    require(os.getuid()==0 and len(sys.argv)==1)
    sha,run_id=parse(sys.stdin.readline(90).rstrip("\n"))
    with (STATE/"lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        op=authorize(sha,run_id)
        if op!="status":
            marker=STATE/("used-"+run_id)
            require(not marker.exists())
            require(not (STATE/"pending").exists() or op=="rollback")
            if op=="deploy":
                target={n:raw(sha,"server/"+n) for n in FILES}
            else:
                target=previous("pending" if (STATE/"pending").exists() else "previous")
            require(api("/git/ref/heads/"+BRANCH)["object"]["sha"]==sha)
            marker.touch(exist_ok=False)
            update(target)
        print("OPS_OK",op,fingerprint(bundle(LIVE)),report())


if __name__=="__main__":
    try:
        main()
    except Exception as error:
        reason="local"
        if isinstance(error,Failure):
            reason=str(error)
        elif isinstance(error,BlockingIOError):
            reason="busy"
        elif isinstance(error,(urllib.error.URLError,TimeoutError,ssl.SSLError)):
            reason="transport"
        print("OPS_ERROR",reason)
        sys.exit(1)
