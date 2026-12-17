#!/bin/bash
# Ubuntu 24.04, systemd 255. Only the controller runs as root.
set -euo pipefail
cd /root
[[ $EUID == 0 && $(nproc) == 2 ]] || { echo 'Expected root on a two CPU server'; exit 1; }
echo '7100f97d63d652d55d8befa70a01121fa2c1080097e7e7cff30db66057698f4b  /usr/local/share/kokoro-lab.py' | sha256sum -c -
worker=$(cat <<'PY'
import os, sys, time, threading, statistics, resource, runpy
from pathlib import Path
mode = sys.argv[1]
quota = int(sys.argv[2])
threads = 1 if quota <= 100 else 2
k = runpy.run_path('/usr/local/share/kokoro-lab.py')
available, cpu = k['available'], k['cpu']
ort = k['ort']
minimum = available()
if minimum < 1250:
    sys.exit('STOP: available RAM below 1250 MiB before run')

def sample():
    total, idle = cpu()
    return total, idle, time.process_time(), time.monotonic()

def load(a,b):
    busy = 100*(1-(b[1]-a[1])/max(1,b[0]-a[0]))
    own = 100*(b[2]-a[2])/max(.001,b[3]-a[3])
    return busy, own

def watch():
    global minimum
    a = sample()
    streak = 0
    while True:
        time.sleep(1)
        b = sample()
        busy, own = load(a,b)
        a = b
        minimum = min(minimum,available())
        # Two vCPUs. Count steal time against available capacity.
        streak = streak+1 if busy-own/2 > 20 else 0
        if minimum < 600 or streak >= 3:
            print('STOP: low RAM or other CPU load; min MiB',minimum,flush=True)
            os._exit(75)

baseline = sample()
time.sleep(3)
if load(baseline,sample())[0] > 20:
    sys.exit('STOP: host already busy before run')
threading.Thread(target=watch,daemon=True).start()
models = {
    "fp32": ("model.onnx", "8fbea51ea711f2af382e88c833d9e288c6dc82ce5e98421ea61c058ce21a34cb"),
    "q4": ("model_q4.onnx", "04cf570cf9c4153694f76347ed4b9a48c1b59ff1de0999e6605d123966b197c7")
}
if mode == "fetch":
    import shutil
    if shutil.disk_usage(".").free < 1024**3:
        sys.exit("STOP: less than 1 GiB free disk")
    url = k["files"]["assets/model_quantized.onnx"][0].rsplit("/",1)[0]
    for filename, sha in models.values():
        k["download"](Path(filename), url+"/"+filename, sha)
    sys.exit(0)
if mode == 'int8':
    path = k['ASSETS']/'model_quantized.onnx'
else:
    filename, sha = models[mode]
    path = Path(filename)
    if k["digest"](path) != sha:
        sys.exit("STOP: invalid model checksum")
opt = ort.SessionOptions()
opt.intra_op_num_threads = threads
opt.inter_op_num_threads = 1
opt.enable_cpu_mem_arena = False
opt.enable_mem_pattern = False
opt.add_session_config_entry('session.intra_op.allow_spinning','0')
session = ort.InferenceSession(str(path),opt,providers=['CPUExecutionProvider'])
def generate():
    return k['render'](session,'zm_yunjian',k['PHONES'])

print('Testing',mode,quota,'%',threads,'threads, warming up')
generate()
a = sample()
times, durations = [], []
for i in range(3):
    start = time.monotonic()
    audio = generate()
    times.append(time.monotonic()-start)
    durations.append(len(audio)/24000)
    print('Run',i+1,'%.2fs  %.3fx'%(times[-1],durations[-1]/times[-1]))
host, own = load(a,sample())
peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss/1024
speed = sum(durations)/sum(times)
worst = min(d/t for d,t in zip(durations,times))
print('RESULT %-4s %3d %5.2f %5.2f %.3f %.3f %3.0f %4.1f %4.0f %4d' % (
    mode,quota,statistics.median(durations),statistics.median(times),
    speed,worst,own,host,peak,minimum))
PY
)

rows=()
run() {
    local network=yes
    if [[ $1 == fetch ]]; then network=no; fi
    local output
    echo "Starting $1 $2%"
    output=$(systemd-run --wait --pipe --quiet --collect --unit=kokoro-lab \
        -p DynamicUser=yes -p StateDirectory=kokoro-lab -p WorkingDirectory=/var/lib/kokoro-lab \
        -p CPUQuota="$2%" -p CPUWeight=idle -p CPUSchedulingPolicy=idle \
        -p MemoryMax=1100M -p MemorySwapMax=0 -p Nice=19 -p NoNewPrivileges=yes \
        -p ProtectHome=yes -p PrivateTmp=yes -p PrivateNetwork="$network" -p RuntimeMaxSec=600 \
        /usr/bin/python3 -I -Bu -c "$worker" "$1" "$2") || { echo "$output"; echo "STOP $1 $2%"; exit 1; }
    echo "$output"
    if [[ $1 != fetch ]]; then rows+=("${output##*$'\n'}"); fi
    sleep 3
}
echo 'Kokoro zm_yunjian / verifying FP32 and Q4'
run fetch 80
echo 'One warmup + 3 runs per setup'
run int8 150
for limit in 100 150; do
    for model in fp32 q4; do
        run "$model" "$limit"
    done
done
echo '       type cap audio   gen speed worst CPU host  RSS free'
printf '%s\n' "${rows[@]}"
echo 'DONE'
