#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Checks that every Java and properties example in the documentation is real code.

Each fenced ```java or ```properties block in README.md and docs/*.md must appear, line by line and
in order, in one file under samples/ or under a src/test directory. Build snippets (kotlin) and
shell commands are not checked.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CHECKED = {"java", "properties"}
FENCE = re.compile(r"^( *)```(\w*)\n(.*?)^\1```", re.M | re.S)


def sources():
    files = [p for p in (ROOT / "samples").rglob("*") if p.is_file() and "build" not in p.parts]
    files += [p for p in ROOT.glob("*/src/test/**/*") if p.is_file()]
    return {p: [line.rstrip() for line in p.read_text(encoding="utf-8").splitlines()]
            for p in files if p.suffix in {".java", ".properties"}}


def lines_of(block, indent):
    return [line[len(indent):].rstrip() if line.startswith(indent) else line.rstrip()
            for line in block.splitlines()]


def found_in(example, text):
    wanted = [line for line in example if line.strip()]
    present = [line for line in text if line.strip()]
    for start in range(len(present) - len(wanted) + 1):
        if present[start:start + len(wanted)] == wanted:
            return True
    return False


def main():
    code = sources()
    docs = [ROOT / "README.md", *sorted((ROOT / "docs").glob("*.md"))]
    checked = missing = 0
    for doc in docs:
        for match in FENCE.finditer(doc.read_text(encoding="utf-8")):
            indent, language, block = match.groups()
            if language not in CHECKED:
                continue
            checked += 1
            example = lines_of(block, indent)
            if not any(found_in(example, text) for text in code.values()):
                missing += 1
                print(f"{doc.relative_to(ROOT)}: example not found in samples/ or tests:")
                print("\n".join("    " + line for line in example))
    print(f"{checked} examples checked, {missing} not found")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
