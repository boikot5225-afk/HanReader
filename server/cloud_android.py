"""Disposable loopback fixture for FullBackupTest. No real tokens or external providers."""
import os
import socket
import subprocess
import sys
import threading
import time
import uvicorn
from cloud_integration import c, pair, web

if __name__ == "__main__":
    if os.environ.get("AMAUTA_DISPOSABLE") != "yes" or not c.re.fullmatch(
            r"host=/[a-zA-Z0-9/._-]+/pg48[.][a-zA-Z0-9]+ dbname=postgres", c.DSN):
        sys.exit("Requires test-cloud.sh")
    with c.db() as q:
        q("UPDATE config SET registration=true")
    token=web("mobile@example.org").json()["token"]
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        server=uvicorn.Server(uvicorn.Config(c.app, access_log=False, log_level="warning"))
        thread=threading.Thread(target=server.run, kwargs={"sockets":[listener]},daemon=True)
        thread.start()
        for _ in range(100):
            if server.started:
                break
            time.sleep(.05)
        if not server.started:
            sys.exit("Loopback API failed to start")
        env={k:v for k,v in os.environ.items() if k not in ("CREDENTIALS_DIRECTORY","DATABASE_URL","AMAUTA_DISPOSABLE")}
        env.update(AMAUTA_TEST_LOOPBACK=f"http://127.0.0.1:{listener.getsockname()[1]}/v1",
                   AMAUTA_TEST_FIRST=pair(token).json()["token"], AMAUTA_TEST_SECOND=pair(token).json()["token"])
        try:
            subprocess.run(sys.argv[1:],env=env,check=True)
            with c.db() as q:
                if not q("SELECT 1 FROM snapshots JOIN profiles ON profiles.id=uid WHERE email='mobile@example.org'").fetchone():
                    sys.exit("FullBackupTest did not execute")
        finally:
            server.should_exit=True
            thread.join(timeout=5)
