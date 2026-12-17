#!/bin/bash
set -euo pipefail
[[ $EUID == 0 && $(uname -m) == x86_64 ]] || { echo 'Requires root on x86_64 Ubuntu 24.04'; exit 1; }
umask 077
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
cat > "$tmp" <<'KOKORO_PY'
import sys, hashlib, shutil, tempfile, tarfile, zipfile, urllib.request, time
from pathlib import Path
if sys.version_info[:2] != (3,12):
    sys.exit('Requires Python 3.12')
base = Path.cwd()
files = \
{
  "onnxruntime-1.22.1-cp312-cp312-manylinux_2_27_x86_64.manylinux_2_28_x86_64.whl": [
    "https://files.pythonhosted.org/packages/0a/50/519828a5292a6ccd8d5cd6d2f72c6b36ea528a2ef68eca69647732539ffa/onnxruntime-1.22.1-cp312-cp312-manylinux_2_27_x86_64.manylinux_2_28_x86_64.whl",
    "2d39a530aff1ec8d02e365f35e503193991417788641b184f5b1e8c9a6d5ce8d"
  ],
  "numpy-2.3.5-cp312-cp312-manylinux_2_27_x86_64.manylinux_2_28_x86_64.whl": [
    "https://files.pythonhosted.org/packages/b6/23/2a1b231b8ff672b4c450dac27164a8b2ca7d9b7144f9c02d2396518352eb/numpy-2.3.5-cp312-cp312-manylinux_2_27_x86_64.manylinux_2_28_x86_64.whl",
    "0d8163f43acde9a73c2a33605353a4f1bc4798745a8b1d73183b28e5b435ae28"
  ],
  "assets/model_quantized.onnx": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/onnx/model_quantized.onnx",
    "fbae9257e1e05ffc727e951ef9b9c98418e6d79f1c9b6b13bd59f5c9028a1478"
  ],
  "assets/tokenizer.json": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/tokenizer.json",
    "77a02c8e164413299b4b4c403b14f8e0e1c1b727db4d46a09d6327b861060a34"
  ],
  "assets/zf_xiaobei.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zf_xiaobei.bin",
    "5dde6e1c9c4f12c8b327bc29c0cee361a23b52b952c04636858ba637ec66e640"
  ],
  "assets/zf_xiaoni.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zf_xiaoni.bin",
    "08892b62a39af0a615cd0581238db7e19e44c578e8fa0bfd0e586e93327d9cba"
  ],
  "assets/zf_xiaoxiao.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zf_xiaoxiao.bin",
    "03adb5d5e3ddd88b047954e974e651cb0a4b524c985057e5d872e962c7be1169"
  ],
  "assets/zf_xiaoyi.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zf_xiaoyi.bin",
    "bc1555c5c486099196ac254bae5e0bb543c121952a3092f50b7d8724f1bc36b3"
  ],
  "assets/zm_yunjian.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zm_yunjian.bin",
    "de48a00bdbf3649f07162269a2b6e0513604389bfac8a2e6c75cb34b323ad6fa"
  ],
  "assets/zm_yunxi.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zm_yunxi.bin",
    "7243892fb4e560d47014090ddf010f8b8b790f3c6b029ff82b2ac06aa4e27c8b"
  ],
  "assets/zm_yunxia.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zm_yunxia.bin",
    "6b2b8fc15b3df19a368daebe5c581c7fabf433ee5b8a17ffd6b3d723cff8936d"
  ],
  "assets/zm_yunyang.bin": [
    "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/zm_yunyang.bin",
    "261e2c89470534dbbcb8fd98b8fdc495ec94063d9bb6c8277f7be43cccba3f42"
  ],
  "misaki-0.9.4-py3-none-any.whl": [
    "https://files.pythonhosted.org/packages/82/ec/0ee4110ddb54278b8f21c40a140370ae8f687036c4edf578316602697c56/misaki-0.9.4-py3-none-any.whl",
    "90e2eeb169786c014c429e5058d2ea6bcd02d651f2a24450ba6c9ffc0f8da15a"
  ],
  "pypinyin-0.55.0-py2.py3-none-any.whl": [
    "https://files.pythonhosted.org/packages/b9/7b/4cabc76fcc21c3c7d5c671d8783984d30ac9d3bb387c4ba784fca3cdfa3a/pypinyin-0.55.0-py2.py3-none-any.whl",
    "d53b1e8ad2cdb815fb2cb604ed3123372f5a28c6f447571244aca36fc62a286f"
  ],
  "ordered_set-4.1.0-py3-none-any.whl": [
    "https://files.pythonhosted.org/packages/33/55/af02708f230eb77084a299d7b08175cff006dea4f2721074b92cdb0296c0/ordered_set-4.1.0-py3-none-any.whl",
    "046e1132c71fcf3330438a539928932caf51ddbc582496833e23de611de14562"
  ],
  "jieba-0.42.1.tar.gz": [
    "https://files.pythonhosted.org/packages/c6/cb/18eeb235f833b726522d7ebed54f2278ce28ba9438e3135ab0278d9792a2/jieba-0.42.1.tar.gz",
    "055ca12f62674fafed09427f176506079bc135638a14e23e25be909131928db2"
  ],
  "cn2an-0.5.23-py3-none-any.whl": [
    "https://files.pythonhosted.org/packages/02/5c/03f0cb3d31c132e09f5523c76e963436fcd13c0318428021bd210f7bb216/cn2an-0.5.23-py3-none-any.whl",
    "b19ab3c53676765c038ccdab51f69b7efa4f0b888139c34088935769241f1cbf"
  ],
  "proces-0.1.7-py3-none-any.whl": [
    "https://files.pythonhosted.org/packages/6f/88/06cc0c7d890ed8d7e16ef0e56880dea516a21643fb1f3a69a50f4cc6f716/proces-0.1.7-py3-none-any.whl",
    "308325bbc96877263f06e57e5e9c760c4b42cc722887ad60be6b18fc37d68762"
  ]
}

def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def download(path, url, expected):
    if path.is_file() and digest(path)==expected:
        return
    print('Fetching',path.name, flush=True)
    part = path.with_suffix('.part')
    for n in range(3):
        try:
            with urllib.request.urlopen(url, timeout=90) as response, part.open('wb') as out:
                shutil.copyfileobj(response, out)
            if digest(part)!=expected:
                raise ValueError('Checksum mismatch '+path.name)
            part.replace(path)
            return
        except (OSError,ValueError):
            if n==2:
                raise
            time.sleep(3)

def install():
    (base/'assets').mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as temp:
        work = Path(temp)
        lib = work/'lib'
        lib.mkdir()
        for name,(url,sha) in files.items():
            if name.startswith('assets/'):
                download(base/name,url,sha)
                continue
            p = work/name
            download(p,url,sha)
            if name.endswith('.whl'):
                with zipfile.ZipFile(p) as archive:
                    archive.extractall(lib)
            else:
                with tarfile.open(p) as archive:
                    for member in archive:
                        if member.isfile() and member.name.startswith('jieba-0.42.1/jieba/'):
                            archive.extract(member,work,filter='data')
                (work/'jieba-0.42.1/jieba').rename(lib/'jieba')
        if (base/'lib').exists():
            (base/'lib').rename(work/'previous')
        lib.rename(base/'lib')

if sys.argv[1]=='install':
    install()
    sys.exit(0)
sys.path.insert(0,str(base/'lib'))
import os
import json
import resource
import statistics
import time
import wave
from pathlib import Path

os.environ.update(OMP_NUM_THREADS='1', OPENBLAS_NUM_THREADS='1', MKL_NUM_THREADS='1')
import numpy as np
import onnxruntime as ort

HERE = base
ASSETS = HERE / "assets"
VOICES = "zf_xiaobei zf_xiaoni zf_xiaoxiao zf_xiaoyi zm_yunjian zm_yunxi zm_yunxia zm_yunyang".split()
TEXT = "晚上八点，雨停了。银行门口的灯还亮着。林警官回过头，轻声问：你听见了吗？"
# Fixed Misaki 0.9.4 Mandarin input for identical pronunciation across hosts.
PHONES = ["wa↓nʂa↘ŋ pa→tjɛ↓n, y↓tʰi↗ŋ lɤ.",
          "i↗nxa↗ŋ mə↗nkʰou↓ tɤ tə→ŋ xai↗ lja↘ŋ ꭧɤ.",
          "li↗n ʨi↓ŋkwa→n xwei↗kwo↘ tʰou↗, ʨʰi→ŋʂə→ŋ wə↘n: ni↓ tʰi→ŋʨjɛ↘n lɤ ma?"]


def available():
    with open('/proc/meminfo') as f:
        return next(int(line.split()[1]) // 1024 for line in f if line.startswith('MemAvailable:'))


def cpu():
    with open('/proc/stat') as f:
        ticks = list(map(int, f.readline().split()[1:9]))
    return sum(ticks), ticks[3] + ticks[4]


def load():
    options = ort.SessionOptions()
    options.intra_op_num_threads = options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    options.add_session_config_entry("session.intra_op.allow_spinning", "0")
    return ort.InferenceSession(str(ASSETS / "model_quantized.onnx"), options, providers=["CPUExecutionProvider"])


def render(session, voice, phrases):
    vocab = json.loads((ASSETS/'tokenizer.json').read_text())['model']['vocab']
    styles = np.fromfile(ASSETS / (voice + '.bin'), dtype='<f4').reshape(-1,256)
    parts = []
    for phonemes in phrases:
        ids = [vocab[p] for p in phonemes]
        audio = session.run(None, dict(input_ids=np.array([[0,*ids,0]],dtype=np.int64),
                                      style=styles[[len(ids)]],speed=np.array([1],np.float32)))[0].flatten()
        if not np.isfinite(audio).all() or np.std(audio)<0.001:
            raise ValueError("Invalid audio")
        parts.append(audio)
    return np.concatenate(parts)


def save(path, audio):
    with wave.open(str(path), 'wb') as f:
        f.setparams((1,2,24000,0,'NONE','NONE'))
        f.writeframes((audio* (30000 / np.max(np.abs(audio)))).astype('<i2').tobytes())


def main():
    out = HERE / 'samples'
    out.mkdir(exist_ok=True)
    initial = available()
    print("Kokoro INT8 | ORT",ort.__version__, "1 thread | available MiB",initial,flush=True)
    start = time.perf_counter()
    session = load()
    cold = time.perf_counter()-start
    render(session,VOICES[0],PHONES)
    print("Load %.2fs | warmup %.2fs" % (cold,time.perf_counter()-start-cold),flush=True)
    stats = {v: [] for v in VOICES}
    total, idle = cpu()
    minimum = initial
    for repeat in range(3):
        for voice in VOICES[repeat:]+VOICES[:repeat]:
            minimum = min(minimum, available())
            if minimum < 350:
                raise SystemExit("Stopped due to low available RAM")
            start = time.perf_counter()
            t = time.process_time()
            a = render(session,voice,PHONES)
            used = time.process_time()-t
            wall = time.perf_counter()-start
            stats[voice].append(dict(audio=len(a)/24000,wall=wall,cpu=used))
            if repeat==0:
                save(out/(voice+'.wav'),a)
        print('Round',repeat+1,'/ 3',flush=True)
    end, end_idle = cpu()
    print('voice       audio_s gen_s xReal CPU%')
    for v,rr in stats.items():
        length,seconds,used = [statistics.median(row[key] for row in rr) for key in ('audio','wall','cpu')]
        print('%-11s %5.2f %5.2f %5.2f %4.0f' % (v,length,seconds,length/seconds,100*used/seconds))
    result = dict(peak_MiB=round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss/1024,1),
                  host_busy_pct=round(100*(1-(end_idle-idle)/max(end-total,1)),1),min_avail_MiB=minimum)
    print(result)
    (out/'stats.json').write_text(json.dumps(dict(text=TEXT,voices=stats,load_s=cold,**result),ensure_ascii=False,indent=2))


if __name__=='__main__':
    if available()<1250:
        sys.exit('Low RAM. Retry with at least 1250 MiB available.')
    if sys.argv[1]=='bench':
        main()
    elif sys.argv[1]=='speak':
        voice, text = sys.argv[2:]
        if voice not in VOICES or not 1 <= len(text.strip()) <= 45:
            sys.exit('Use one supported voice and 1-45 Mandarin characters')
        from misaki.zh import ZHG2P
        phones = ZHG2P()(text)[0].strip()
        if not 1 <= len(phones) < 510:
            sys.exit('Invalid phoneme count')
        save(HERE/'speech.wav',render(load(),voice,[phones]))
    else:
        sys.exit('Unknown command')
KOKORO_PY
install -m 644 "$tmp" /usr/local/share/kokoro-lab.py
run_job() {
    systemd-run --collect --unit=kokoro-lab -p DynamicUser=yes -p StateDirectory=kokoro-lab \
        -p WorkingDirectory=/var/lib/kokoro-lab -p CPUQuota=80% -p MemoryMax=1100M \
        -p Nice=15 -p NoNewPrivileges=yes -p ProtectHome=yes -p PrivateTmp=yes \
        -p RuntimeMaxSec=1800 "$@"
}
case ${1:-setup} in
    setup) run_job /bin/sh -ec '/usr/bin/python3 -I -Bu /usr/local/share/kokoro-lab.py install && exec /usr/bin/python3 -I -Bu /usr/local/share/kokoro-lab.py bench' ;;
    bench|speak) run_job -p PrivateNetwork=yes /usr/bin/python3 -I -Bu /usr/local/share/kokoro-lab.py "$@" ;;
    *) exit 2 ;;
esac
echo 'Follow with journalctl -fu kokoro-lab -o cat'
