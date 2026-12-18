"""Download the public, pinned Kokoro voice embeddings. No book data or device credentials."""
import hashlib
import json
import re
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

BASE = "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices/"

def fetch(folder, name, digest):
    if not re.fullmatch("[abejz][fm]_[a-z]+", name):
        raise ValueError(name)
    dest = folder / (name + ".bin")
    if dest.is_file() and hashlib.sha256(dest.read_bytes()).hexdigest() == digest:
        return
    for attempt in range(3):
        try:
            with urllib.request.urlopen(BASE + dest.name, timeout=45) as response:
                data = response.read(522241)
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError("Voice checksum mismatch: " + name)
            with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
                f.write(data)
            Path(f.name).chmod(0o644)
            Path(f.name).replace(dest)
            return
        except OSError:
            if attempt == 2:
                raise
            time.sleep(2)

if __name__ == "__main__":
    voices = json.loads(Path(__file__).with_name("voices.json").read_text())
    for name, digest in voices.items():
        fetch(Path(sys.argv[1]), name, digest)
    print("Kokoro voices verified:", len(voices))
