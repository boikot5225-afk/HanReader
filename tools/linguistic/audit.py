"""One local audit, with optional comparison and blind sampling."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import mkdtemp

import compare
import corpus
import review

HERE = Path(__file__).resolve().parent


def audit(args):
    root = corpus.private_dir(args.root)
    src = corpus.private_dir(root / 'corpus' / args.part)
    files = {k: src / (k + '.txt') for k in corpus.AUDITED}
    if set(src.glob('*.txt')) != set(files.values()) or any(
            f.is_symlink() or not f.stat().st_size for f in files.values()):
        raise ValueError('Expected five nonempty files')
    fingerprints = {k: hashlib.sha256(f.read_bytes()).hexdigest() for k, f in files.items()}
    if args.before:
        before = corpus.private_dir(args.before)
        if json.loads((before / 'inputs.json').read_text()) != fingerprints:
            raise ValueError('Corpus mismatch')
    out = Path(mkdtemp(prefix=args.part + '-', dir=root))
    print(out, flush=True)
    (out / 'inputs.json').write_text(json.dumps(fingerprints))
    result = subprocess.run(['sh', HERE / 'jvm/run.sh', src, out, *files],
                            check=True, stdout=subprocess.PIPE, text=True)
    lines = result.stdout.splitlines()
    if len(lines) != len(files):
        raise ValueError('Missing engine output')
    for key, line in zip(files, lines):
        name, count, status = line.split()
        if name != key or int(count) <= 0 or status != 'broken=0':
            raise ValueError('Incomplete tokenization')
    print(result.stdout, end='')
    if args.before:
        changes = compare.compare(before, out, out / 'diff')['total']['changes']
        print(json.dumps(changes))
    if args.size:
        for key, text in files.items():
            review.sample(out / (key + '.tsv'), out / 'review' / key, text, args.size, args.seed)
    (out / 'complete.json').write_text(json.dumps(dict(part=args.part, seed=args.seed,
        size=args.size, counts=lines, revision=subprocess.check_output(
            ['git', 'rev-parse', 'HEAD'], cwd=HERE, text=True).strip(),
        dirty=bool(subprocess.check_output(['git', 'status', '--porcelain'], cwd=HERE)))))


if __name__ == '__main__':
    os.umask(0o077)
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('root', type=Path)
    p.add_argument('part', choices=tuple(corpus.RATIOS))
    p.add_argument('--before', type=Path)
    p.add_argument('--size', type=int, default=0, help="blind samples per book")
    p.add_argument('--seed', default='452')
    try:
        audit(p.parse_args())
    except (OSError, ValueError, subprocess.CalledProcessError) as e:
        sys.exit(f'Audit failed ({type(e).__name__}). No complete report.')
