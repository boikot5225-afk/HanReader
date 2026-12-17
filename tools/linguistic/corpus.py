"""Build private offline regression data. Usage: python3 corpus.py INPUT OUTPUT

Requires lxml. Keep both directories outside version control. all/ retains the
original block numbering for historical comparisons. Split files retain section
numbers, not block numbers. Never publish these files or use exam for tuning.
"""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import posixpath
import tempfile
import unicodedata
from urllib.parse import unquote, urlsplit
import zipfile

from lxml import etree

# Union of sections sampled in the 0.45.1 and 0.45.2 manual audits (zero-based).
AUDITED = {
    "en": {0, 1, 9, 21, 33},
    "mega": {6, 12, 16, 17},
    "es": {6, 7, 13, 21, 29},
    "long": {3, 25, 63, 85, 145},
    "death": {4, 7, 10, 14},
}
RATIOS = {"development": 60, "validation": 20, "exam": 20}
MAX_DOCUMENT = 16 << 20
MAX_BOOK = 64 << 20
BLOCKS = etree.XPath(
    './/*[local-name()="p" or local-name()="h1" or local-name()="h2" or '
    '(local-name()="div" and not(.//*[local-name()="p" or local-name()="div"]))]'
)


def parse(data):
    if len(data) > MAX_DOCUMENT:
        raise ValueError("oversize document")
    parser = etree.XMLParser(load_dtd=False, resolve_entities=False, no_network=True)
    root = etree.fromstring(data, parser)
    dtd = root.getroottree().docinfo.internalDTD
    if dtd is not None and dtd.entities():
        raise ValueError("XML entity declarations are prohibited")
    return root


def resource(base, href):
    url = urlsplit(href)
    path = unquote(url.path)
    name = posixpath.normpath(posixpath.join(posixpath.dirname(base), path))
    if (url.scheme or url.netloc or "\\" in path or name.startswith(("/", "../"))
            or name in ("..", ".") or not path):
        raise ValueError("unsafe EPUB reference")
    return name


def documents(path):
    if path.suffix == ".fb2":
        with path.open("rb") as source:
            root = parse(source.read(MAX_DOCUMENT + 1))
        yield from root.xpath('//*[local-name()="body"]/*[local-name()="section"]') or [root]
        return

    with zipfile.ZipFile(path) as archive:
        remaining = MAX_BOOK

        def read(name):
            nonlocal remaining
            info = archive.getinfo(name)
            remaining -= info.file_size
            if remaining < 0 or info.file_size > MAX_DOCUMENT:
                raise ValueError("oversize EPUB")
            return parse(archive.read(info))

        container = read("META-INF/container.xml")
        opf = resource("", container.xpath('//*[local-name()="rootfile"]/@full-path')[0])
        package = read(opf)
        items = {e.get("id"): e.get("href") for e in package.xpath('//*[local-name()="item"]')}
        for ref in package.xpath('//*[local-name()="itemref"]/@idref'):
            yield read(resource(opf, items[ref]))


def extract(path):
    sections = defaultdict(list)
    for index, doc in enumerate(documents(path)):
        for element in BLOCKS(doc):
            text = " ".join("".join(element.itertext()).split())
            if text:
                sections[index].append(text)
    if not sections:
        raise ValueError("empty book")
    return dict(sections)


def canonical(text):
    return unicodedata.normalize("NFKC", text).casefold()


def passages(lines):
    # Ignore typography and short dialogue when comparing two editions.
    return {"".join(c for c in canonical(line) if c.isalnum())
            for line in lines if len(line) >= 60}


def repeated_sections(books):
    original = set().union(*(passages(rows) for rows in books["en"].values()))
    repeated = []
    for section, rows in books["mega"].items():
        sample = passages(rows)
        if len(sample) >= 10 and len(original & sample) >= 0.8 * len(sample):
            repeated.append(section)
    return repeated


def allocate(sections, audited):
    """Largest groups first, filling the largest character deficit per book."""
    weights = {i: sum(map(len, lines)) for i, lines in sections.items()}
    total = sum(weights.values())
    deficit = {key: total * ratio for key, ratio in RATIOS.items()}
    assignment = {}
    for i in sorted(weights, key=lambda i: (i not in audited, -weights[i], i)):
        part = "development" if i in audited else max(deficit, key=deficit.get)
        assignment[i] = part
        deficit[part] -= weights[i] * 100
    return assignment


def split(books, excluded):
    # Reserve every manually audited passage before deduplicating the rest.
    seen = set()
    kept = {k: {} for k in books}
    for audited in (True, False):
        for k, sections in books.items():
            for i, lines in sections.items():
                if (i in AUDITED[k]) != audited or (k == "mega" and i in excluded):
                    continue
                for line in lines:
                    key = canonical(line)
                    if key not in seen:
                        kept[k].setdefault(i, []).append(line)
                        seen.add(key)

    result = {part: {} for part in RATIOS}
    for k, sections in kept.items():
        assignment = allocate(sections, AUDITED[k])
        for part in RATIOS:
            result[part][k] = {i: sections[i] for i in sorted(sections) if assignment[i] == part}
    return result


def private_dir(path):
    path = path.resolve()
    for parent in (path, *path.parents):
        git = parent / ".git"
        if git.is_file() or (git / "HEAD").exists():
            raise ValueError("private data must stay outside repositories")
    return path


def save(path, text):
    # Atomic replacement also avoids writing through an existing file symlink.
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=path.parent, delete=False) as f:
        f.write(text)
    Path(f.name).replace(path)


def build(source, output):
    source, output = private_dir(source), private_dir(output)
    if source == output:
        raise ValueError("choose a separate output directory")
    books = {}
    for k in AUDITED:
        path = source / (k + (".fb2" if k == "en" else ".epub"))
        books[k] = extract(path)
    excluded = repeated_sections(books)
    manifest = {"excluded_mega_sections": excluded, "target_percent": RATIOS}
    output.mkdir(mode=0o700, parents=True, exist_ok=True)
    for part, corpus in {"all": books, **split(books, excluded)}.items():
        folder = output / part
        if folder.is_symlink():
            raise ValueError("unsafe output folder")
        folder.mkdir(mode=0o700, exist_ok=True)
        manifest[part] = {}
        for k, sections in corpus.items():
            rows = [(i, text) for i, lines in sections.items() for text in lines]
            save(folder / (k + ".txt"), "".join(f"{i}\t{s}\n" for i, s in rows))
            manifest[part][k] = {"sections": list(sections), "blocks": len(rows),
                                 "characters": sum(len(s) for _, s in rows)}
    save(output / "manifest.json", json.dumps(manifest, indent=2) + "\n")
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        build(args.input, args.output)
    except Exception as error:
        # XML diagnostics, paths and ZIP member names can contain private text.
        parser.exit(1, f"Corpus preparation failed ({type(error).__name__}). Check files and directories.\n")
