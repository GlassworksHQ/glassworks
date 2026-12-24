#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Writes locale-data.mjs's tables, one <tag>.json per language (stdlib only).

  python3 tools/vitro-parity/lib/locale_tables.py DIR < tables.json

stdin is {"tags": [every language there is], "tables": {tag: the file's text}}. Nothing is written unless the tables are
exactly the tags' and each tag is a language tag (en, zh-Hans, sr-Latn), so none of them can name a file outside DIR. DIR
is emptied first: a language the frontend dropped leaves no table behind.
"""
import json
import pathlib
import re
import shutil
import sys

TAG = re.compile(r"[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")


def write(folder, tags, tables):
    bad = [t for t in tags if not TAG.fullmatch(t)]
    if bad:
        raise ValueError(f"not a language tag: {bad}")
    if set(tables) != set(tags):
        raise ValueError(f"not the languages asked for: {sorted(set(tables) ^ set(tags))}")
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    for tag in tags:
        (folder / f"{tag}.json").write_bytes(tables[tag].encode())


if __name__ == "__main__":
    given = json.loads(sys.stdin.buffer.read())
    write(pathlib.Path(sys.argv[1]), given["tags"], given["tables"])
