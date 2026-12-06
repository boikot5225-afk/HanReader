#!/usr/bin/env python3
"""Download and package open Make Me a Hanzi stroke shapes and medians."""

from __future__ import annotations

import argparse
import io
import json
import sys
import urllib.request
import zipfile
from pathlib import Path

SOURCE_COMMIT = "618dbab8a8ddefb958763c8b4afbaa741a4460de"
SOURCE_URL = (
    "https://raw.githubusercontent.com/skishore/makemeahanzi/"
    f"{SOURCE_COMMIT}/graphics.txt"
)
LICENSE_URL = (
    "https://raw.githubusercontent.com/skishore/makemeahanzi/"
    f"{SOURCE_COMMIT}/APL/english/ARPHICPL.TXT"
)
FORMAT_VERSION = 2
MIN_EXPECTED_CHARACTERS = 9000
FIXED_ZIP_DATE = (2026, 1, 1, 0, 0, 0)


def download(url: str) -> bytes:
    request = urllib.request.Request(
        url,
        headers={"User-Agent": "HanReader-stroke-data-builder"},
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.read()


def zip_info(name: str) -> zipfile.ZipInfo:
    info = zipfile.ZipInfo(name, FIXED_ZIP_DATE)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    return info


def write_entry(archive: zipfile.ZipFile, name: str, payload: bytes) -> None:
    archive.writestr(zip_info(name), payload, compress_type=zipfile.ZIP_DEFLATED)


def build(output: Path, force: bool) -> None:
    if output.exists() and not force:
        try:
            with zipfile.ZipFile(output) as archive:
                metadata = json.loads(archive.read("metadata.json"))
                if (
                    metadata.get("sourceCommit") == SOURCE_COMMIT
                    and int(metadata.get("formatVersion", 0)) == FORMAT_VERSION
                    and int(metadata.get("characterCount", 0)) >= MIN_EXPECTED_CHARACTERS
                ):
                    print(f"Stroke asset already prepared: {output}")
                    return
        except (OSError, KeyError, ValueError, zipfile.BadZipFile):
            pass

    print(f"Downloading Make Me a Hanzi graphics from {SOURCE_COMMIT} …", flush=True)
    graphics = download(SOURCE_URL)
    license_text = download(LICENSE_URL)

    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(output.suffix + ".tmp")
    count = 0

    with zipfile.ZipFile(
        temporary,
        mode="w",
        compression=zipfile.ZIP_DEFLATED,
        compresslevel=9,
    ) as archive:
        for raw_line in io.BytesIO(graphics):
            line = raw_line.strip()
            if not line:
                continue
            item = json.loads(line)
            character = item.get("character")
            strokes = item.get("strokes")
            medians = item.get("medians")
            if (
                not isinstance(character, str)
                or not character
                or not isinstance(strokes, list)
                or not isinstance(medians, list)
                or len(strokes) != len(medians)
            ):
                continue

            code_point = ord(character[0])
            compact = json.dumps(
                {
                    "character": character,
                    "strokes": strokes,
                    "medians": medians,
                },
                ensure_ascii=False,
                separators=(",", ":"),
            ).encode("utf-8")
            write_entry(archive, f"characters/{code_point:X}.json", compact)
            count += 1

        if count < MIN_EXPECTED_CHARACTERS:
            raise RuntimeError(
                f"Only {count} characters were packaged; expected at least "
                f"{MIN_EXPECTED_CHARACTERS}."
            )

        metadata = json.dumps(
            {
                "formatVersion": FORMAT_VERSION,
                "source": "Make Me a Hanzi",
                "sourceCommit": SOURCE_COMMIT,
                "characterCount": count,
                "coordinates": "SVG path transformed to x/1024, (900-y)/1024",
            },
            ensure_ascii=False,
            separators=(",", ":"),
        ).encode("utf-8")
        write_entry(archive, "metadata.json", metadata)
        write_entry(archive, "LICENSE-ARPHIC.txt", license_text)
        write_entry(
            archive,
            "ATTRIBUTION.txt",
            (
                "Stroke shapes and medians are derived from Make Me a Hanzi by Skishore, "
                "revision " + SOURCE_COMMIT + ". The data is distributed under the "
                "Arphic Public License included in this archive.\n"
            ).encode("utf-8"),
        )

    temporary.replace(output)
    print(f"Packaged {count} characters into {output} ({output.stat().st_size} bytes)")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("app/src/main/assets/hanzi/hanzi-strokes.zip"),
    )
    parser.add_argument("--force", action="store_true")
    arguments = parser.parse_args()

    try:
        build(arguments.output, arguments.force)
    except Exception as error:
        print(f"Failed to prepare stroke data: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
