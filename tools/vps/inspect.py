"""Local read-only capacity report. Never print raw config, addresses or container names."""
import collections
import json
import os
import re
import subprocess


def run(*args):
    try:
        result = subprocess.run(args, capture_output=True, text=True, errors="replace",
                                timeout=15, env={"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C"})
        return result.stdout if result.returncode == 0 else None
    except (OSError, subprocess.TimeoutExpired):
        return None


def nginx_report(config):
    if config is None:
        return "nginx config check failed or unavailable"
    text = re.sub(r"(?m)#.*$", "", config)
    counts = {k: len(re.findall(r"(?:^|[;{}])\s*" + k + r"\s+", text, re.M))
              for k in ("server_name", "proxy_pass", "ssl_certificate", "upstream")}
    ports = set()
    for target in re.findall(r"(?:^|[;{}])\s*listen\s+([^;\s]+)", text, re.M):
        port = target.split(":")[-1]
        if port.isdigit() and len(port) <= 5:
            ports.add(int(port))
    return f"nginx config OK, listen={sorted(ports)} {counts}"


def report():
    print("Amauta capacity v1")
    with open("/proc/meminfo") as f:
        print("Available MiB", next(int(s.split()[1]) // 1024 for s in f if s.startswith("MemAvailable:")))
    print(nginx_report(run("nginx", "-T")))
    sockets = run("ss", "-H", "-ltn")
    if sockets is not None:
        used = {line.split()[3].split(":")[-1] for line in sockets.splitlines() if len(line.split()) >= 4}
        print("Listening TCP", {p: str(p) in used for p in (80, 443, 18765)})
    else:
        print("Listening TCP unknown")
    docker = ("docker", "--host", "unix:///var/run/docker.sock")
    rows = run(*docker, "ps", "-a", "--format", "{{.State}}")
    if rows is None:
        print("Docker unavailable")
        return
    counts = collections.Counter(v if v in {"running", "paused", "restarting", "exited", "created",
                                          "dead", "removing"} else "other" for v in rows.splitlines())
    print("Docker", dict(counts))
    ids = run(*docker, "ps", "-q")
    if not ids:
        return
    fields = '[{{.HostConfig.Memory}},{{.HostConfig.Privileged}},{{eq (printf "%s" .HostConfig.NetworkMode) "host"}},{{.RestartCount}}]'
    details = run(*docker, "inspect", "--format", fields, *ids.split())
    if details:
        containers = [json.loads(row) for row in details.splitlines()]
        print("Unlimited RAM / privileged / host net / restarts",
              sum(m == 0 for m, _, _, _ in containers), sum(p for _, p, _, _ in containers),
              sum(h for _, _, h, _ in containers), sum(r for _, _, _, r in containers))
    stats = run(*docker, "stats", "--no-stream", "--format", "{{.MemPerc}} {{.CPUPerc}}")
    if stats:
        for row in stats.splitlines()[:12]:
            if re.fullmatch(r"[0-9.]+% [0-9.]+%", row):
                print("Container RAM / CPU", row)
    else:
        print("Container stats unavailable")
    print("Reboot requested", os.path.isfile("/run/reboot-required"))


if __name__ == "__main__":
    report()
