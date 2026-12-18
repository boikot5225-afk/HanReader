"""Local phonemizers for the FP32 Kokoro v1 model. Never call a web service."""
from functools import lru_cache
from types import SimpleNamespace
import re

@lru_cache(maxsize=2)
def frontend(lang):
    if lang == "z":
        import jieba
        from misaki.zh import ZHG2P
        jieba.setLogLevel(40)
        return ZHG2P()
    if lang == "j":
        from misaki.cutlet import Cutlet
        return Cutlet()
    if lang == "e":
        from misaki.espeak import EspeakG2P
        return EspeakG2P("es")
    if lang in ("a", "b"):
        from misaki.espeak import EspeakFallback
        engine = EspeakFallback(british=lang == "b")
        return lambda text: engine(SimpleNamespace(text=text))
    raise ValueError("Unsupported language")

def chunks(text, lang):
    # Prefer punctuation and word boundaries. Latin words must not be cut like Han characters.
    limit = 16 if lang == "z" else 22 if lang == "j" else 82
    while len(text) > limit:
        cut = max((i for i in range(1, limit + 1) if text[i-1] in "，。！？；、：,!?;: "), default=0)
        if not cut:
            if lang not in "zj":
                raise ValueError("Word too long")
            cut = limit
        yield text[:cut]
        text = text[cut:]
    yield text

def phonemes(text, voice, vocab):
    lang = voice[0]
    convert = frontend(lang)
    for part in chunks(text, lang):
        if not any(c.isalnum() for c in part):
            continue
        raw = convert(part.strip())[0]
        if not raw or '❓' in raw or any(c.isalpha() and c not in vocab for c in raw):
            raise ValueError("Unsupported phoneme")
        phones = "".join(c for c in raw if c in vocab).strip()
        if not 1 <= len(phones) <= 120:
            raise ValueError("Invalid phoneme length")
        yield phones
