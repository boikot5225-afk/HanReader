"""Offline comparison of aligned page grades and actual request usage. No text or API needed."""
from collections import Counter
from itertools import combinations
import argparse
import json
from pathlib import Path

MODES = ("flash", "selective", "full")


def summarize(pages):
    """One page has one shared Flash call and at most one Pro call per review policy.

    The request identifier must refer to an actual call, not the hash of its payload.
    Reusing an answer across policies counts once in the bill, but once per policy
    when comparing alternatives. A duplicate paid call needs a separate identifier.
    """
    ledger = {}
    used = {mode: set() for mode in MODES}
    grades = {mode: Counter() for mode in MODES}
    pairs = {(a, b): Counter() for a, b in combinations(MODES, 2)}
    seen = set()
    for page in pages:
        pid = page["page"]
        if type(pid) is not int or pid < 1 or pid in seen:
            raise ValueError("Missing or duplicate page number")
        seen.add(pid)
        marks = page["grades"]
        n = len(marks["flash"])
        if not n or set(marks) != set(MODES) or set(page["calls"]) != set(MODES):
            raise ValueError("All three strategies must cover the same page")
        for mode in MODES:
            values = marks[mode]
            if not isinstance(values, str) or len(values) != n or set(values) - set("ABCU"):
                raise ValueError("Grades must be aligned strings of A, B, C, U")
            grades[mode].update(values)
            call = page["calls"][mode]
            if call is None and mode != "flash":
                if values != marks["flash"]:
                    raise ValueError("No Pro call, but grades differ from Flash")
                continue
            rid, incoming, outgoing = call
            if not isinstance(rid, str) or not rid or any(type(x) is not int or x < 0 for x in (incoming, outgoing)):
                raise ValueError("Invalid request ID or usage")
            entry = (pid, mode == "flash", incoming, outgoing)
            if ledger.setdefault(rid, entry) != entry:
                raise ValueError("Conflicting usage or scope for request ID")
            for strategy in MODES if mode == "flash" else (mode,):
                used[strategy].add(rid)
        if page["calls"]["full"] == page["calls"]["selective"] and marks["full"] != marks["selective"]:
            raise ValueError("Shared reply has inconsistent grades")
        for (a, b), changes in pairs.items():
            changes.update(x + y for x, y in zip(marks[a], marks[b]))

    if not seen:
        raise ValueError("No pages")

    def cost(ids):
        prompt = sum(ledger[i][2] for i in ids)
        completion = sum(ledger[i][3] for i in ids)
        return dict(calls=len(ids), prompt=prompt, completion=completion, tokens=prompt + completion)

    return dict(pages=len(seen), actual=cost(ledger),
                strategies={k: dict(grades=dict(grades[k]), **cost(used[k])) for k in MODES},
                transitions={a + "_to_" + b: dict(counts) for (a, b), counts in pairs.items()})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pages", type=Path)
    data = json.loads(parser.parse_args().pages.read_text(encoding="utf-8"))
    print(json.dumps(summarize(data), indent=2, sort_keys=True))
