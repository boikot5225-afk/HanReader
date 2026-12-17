#!/bin/bash
# Ubuntu 24.04, systemd 255. Only the controller runs as root.
set -euo pipefail
cd /root
[[ $EUID == 0 && $(nproc) == 2 ]] || { echo 'Expected root on a two CPU server'; exit 1; }
echo '7100f97d63d652d55d8befa70a01121fa2c1080097e7e7cff30db66057698f4b  /usr/local/share/kokoro-lab.py' | sha256sum -c -
worker=$(cat <<'PY'
import os, sys, time, threading, statistics, resource, runpy
from pathlib import Path
quota = int(sys.argv[1])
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
opt = ort.SessionOptions()
opt.intra_op_num_threads = threads
opt.inter_op_num_threads = 1
opt.enable_cpu_mem_arena = False
opt.enable_mem_pattern = False
opt.add_session_config_entry('session.intra_op.allow_spinning','0')
session = ort.InferenceSession(str(k['ASSETS']/'model_quantized.onnx'),opt,providers=['CPUExecutionProvider'])
def generate():
    return k['render'](session,'zm_yunjian',k['PHONES'])

print('Testing',quota,'%',threads,'threads, warming up')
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
print('RESULT %3d %d %5.2f %5.2f %.3f %3.0f %4.1f %4.0f %4d' % (
    quota,threads,statistics.median(durations),statistics.median(times),
    sum(durations)/sum(times),own,host,peak,minimum))
PY
)
echo 'Kokoro INT8 zm_yunjian, 1 warmup + 3 measured per limit'
rows=()
for limit in 80 100 150 200; do
    output=$(systemd-run --wait --pipe --quiet --collect --unit=kokoro-lab \
        -p DynamicUser=yes -p StateDirectory=kokoro-lab -p WorkingDirectory=/var/lib/kokoro-lab \
        -p CPUQuota="${limit}%" -p CPUWeight=idle -p CPUSchedulingPolicy=idle \
        -p MemoryMax=1100M -p MemorySwapMax=0 -p Nice=19 -p NoNewPrivileges=yes \
        -p ProtectHome=yes -p PrivateTmp=yes -p PrivateNetwork=yes -p RuntimeMaxSec=360 \
        /usr/bin/python3 -I -Bu -c "$worker" "$limit") || { echo "$output"; echo 'STOP: test interrupted'; exit 1; }
    echo "$output"
    rows+=("${output##*$'\n'}")
    sleep 3
done
echo '       cap T audio   gen speed CPU host  RSS free'
printf '%s\n' "${rows[@]}"
echo 'DONE'
