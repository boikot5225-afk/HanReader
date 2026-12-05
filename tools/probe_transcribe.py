"""Probe OpenRouter speech-to-text (MAI-Transcribe 2.5): are segment and word timestamps returned?

Needs OPENROUTER_API_KEY. Synthesizes short speech with gTTS, sends it as base64 JSON, prints a summary
and stores the raw responses in probe_out/. Run by .github/workflows/transcribe-probe.yml.
"""
import base64, json, os, subprocess, sys, time, urllib.request, urllib.error
from gtts import gTTS

MODEL = os.environ.get("MODEL", "microsoft/mai-transcribe-2.5")
URL = "https://openrouter.ai/api/v1/audio/transcriptions"
SAMPLES = {
    "ja": "何もない町だよ。本当に何もない。時計を見ると、九時十分だった。その時、ドアが開いた。",
    "en": "The station cat sleeps by the door. Every morning the train arrives at nine ten.",
}

def call(body):
    req = urllib.request.Request(URL, json.dumps(body).encode(), {
        "Authorization": "Bearer " + os.environ["OPENROUTER_API_KEY"], "Content-Type": "application/json"})
    t = time.time()
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            return r.status, json.loads(r.read()), time.time() - t
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")[:2000], time.time() - t

os.makedirs("probe_out", exist_ok=True)
ok = True
for lang, text in SAMPLES.items():
    path = f"probe_out/{lang}.mp3"
    gTTS(text, lang=lang).save(path)
    audio = base64.b64encode(open(path, "rb").read()).decode()
    # What the app sends: mono 16 kHz AAC-LC 48 kbit/s in ADTS frames (MediaAudio.encodeAac).
    aac = f"probe_out/{lang}.aac"
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", path, "-ac", "1", "-ar", "16000", "-c:a", "aac",
                    "-profile:a", "aac_low", "-b:a", "48k", "-f", "adts", aac], check=True)
    aac_audio = base64.b64encode(open(aac, "rb").read()).decode()
    verbose = {"response_format": "verbose_json", "timestamp_granularities": ["word", "segment"]}
    for variant, data, fmt, extra in [("verbose", audio, "mp3", verbose),
                                      ("verbose+lang", audio, "mp3", {**verbose, "language": lang}),
                                      ("aac16k+lang", aac_audio, "aac", {**verbose, "language": lang})]:
        status, res, secs = call({"model": MODEL, "input_audio": {"data": data, "format": fmt}, **extra})
        json.dump(res, open(f"probe_out/{lang}-{variant}.json", "w"), ensure_ascii=False, indent=1)
        print(f"== {lang} {variant}: HTTP {status}, {secs:.1f}s")
        if status != 200:
            print(res); ok = False; continue
        words, segs = res.get("words") or [], res.get("segments") or []
        print("text:", res.get("text"))
        print("keys:", sorted(res.keys()), "| language:", res.get("language"), "| duration:", res.get("duration"), "| usage:", res.get("usage"))
        print(f"segments: {len(segs)}", [(s.get("start"), s.get("end"), s.get("text")) for s in segs[:4]])
        print(f"words: {len(words)}", [(w.get("word"), w.get("start"), w.get("end")) for w in words[:12]])
sys.exit(0 if ok else 1)
