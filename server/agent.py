"""Opt-in pull deployment of one tested Python file from the Amauta release branch."""
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import time
from urllib.request import Request, urlopen

REPO = "boikot5225-afk/HanReader"
BRANCH = "review/amauta-server"
URL = f"https://api.github.com/repos/{REPO}/actions/runs?branch=review%2Famauta-server&event=push&per_page=20"
ROOT = Path("/var/lib/amauta-server")
PORT = 18765


def fetch(url):
    with urlopen(Request(url, headers={"User-Agent": "Amauta-updater"}), timeout=10) as response:
        data = response.read(512001)
        if len(data) > 512000:
            raise ValueError("Response too large")
        return data


def candidate():
    runs = json.loads(fetch(URL))["workflow_runs"]
    job = next((r for r in runs if r["path"] == ".github/workflows/amauta-server.yml"), None)
    if job is None:
        return
    revision = job["head_sha"]
    if (job["head_branch"] != BRANCH or job["event"] != "push" or
            job["head_repository"]["full_name"] != REPO or job["conclusion"] != "success" or
            not re.fullmatch("[0-9a-f]{40}", revision)):
        return
    return revision


def put(path, data):
    temp = path.with_suffix(".new")
    temp.write_bytes(data)
    temp.replace(path)


def stage(revision):
    prefix = f"https://raw.githubusercontent.com/{REPO}/{revision}/server/"
    digest = fetch(prefix + "release.sha256").decode().strip()
    data = fetch(prefix + "api.py")
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Release digest mismatch")
    compile(data, "api.py", "exec")
    put(ROOT / (revision + ".py"), data)


def launch(revision):
    return subprocess.Popen([sys.executable, "-I", "-B", str(ROOT / (revision + ".py"))],
                            env={"AMAUTA_REVISION": revision, "AMAUTA_PORT": str(PORT)})


def stop(child):
    if child is not None and child.poll() is None:
        child.terminate()
        try:
            child.wait(timeout=4)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()


def healthy(child, revision):
    for _ in range(30):
        if child.poll() is not None:
            return False
        try:
            with urlopen(f"http://127.0.0.1:{PORT}/healthz", timeout=0.5) as response:
                if json.loads(response.read(512)) == {"service": "amauta", "revision": revision}:
                    return child.poll() is None
        except (OSError, ValueError):
            pass
        time.sleep(0.15)
    return False


def activate(child, previous, revision):
    stop(child)
    trial = None
    try:
        trial = launch(revision)
        if healthy(trial, revision):
            put(ROOT / "current", revision.encode())
            print("Activated", revision, flush=True)
            return trial, revision
    except Exception as exc:
        print("Activation error", type(exc).__name__, flush=True)
    stop(trial)
    put(ROOT / "failed", revision.encode())
    print("Health check failed, restoring", previous, flush=True)
    return (launch(previous) if previous else None), previous


def saved(name):
    path = ROOT / name
    if path.exists():
        value = path.read_text().strip()
        if re.fullmatch("[0-9a-f]{40}", value):
            return value


def main():
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    current = saved("current")
    child = launch(current) if current else None
    try:
        while True:
            if child is not None and child.poll() is not None:
                raise RuntimeError("API exited")
            try:
                revision = candidate()
                if revision and revision not in (current, saved("failed")):
                    stage(revision)
                    child, current = activate(child, current, revision)
            except (OSError, ValueError, KeyError, TypeError, SyntaxError) as exc:
                print("Update unavailable", type(exc).__name__, flush=True)
            for _ in range(150):
                if child is not None and child.poll() is not None:
                    raise RuntimeError("API exited")
                time.sleep(2)
    finally:
        stop(child)


if __name__ == "__main__":
    main()
