#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/emojis.txt from Unicode's list of emojis.

usage: build_emojis.py <emoji-test.txt from https://unicode.org/Public/17.0.0/emoji/> <output>

A line that starts with "# " begins a group. Every other line is an emoji, followed by its five skin tones from light to
dark if it has them, with spaces between them.
"""
import re
import sys
from pathlib import Path

TONES = [chr(code) for code in range(0x1F3FB, 0x1F400)]
VARIATION = "\ufe0f"
# skin tones and hair on their own
LEFT_OUT = "Component"


def plain(emoji):
    """The emoji without skin tones. They take the place of the variation selector."""
    return "".join(char for char in emoji if char not in TONES and char != VARIATION)


def main(source, output):
    groups = {}
    tones = {}
    group = None
    for line in Path(source).read_text(encoding="utf-8").splitlines():
        if line.startswith("# group: "):
            group = line.removeprefix("# group: ")
        match = re.match(r"([0-9A-F ]+?) *; fully-qualified", line)
        if not match or group == LEFT_OUT:
            continue
        emoji = "".join(chr(int(code, 16)) for code in match[1].split())
        used = {char for char in emoji if char in TONES}
        if not used:
            groups.setdefault(group, []).append(emoji)
        elif len(used) == 1:  # two people can also have different ones, which would be 25 to choose from
            tones.setdefault(plain(emoji), {})[used.pop()] = emoji

    lines = []
    for group, emojis in groups.items():
        lines.append(f"# {group}")
        for emoji in emojis:
            variants = tones.pop(plain(emoji), {})
            assert len(variants) in (0, len(TONES)), emoji
            lines.append(" ".join([emoji] + [variants[tone] for tone in TONES if tone in variants]))
    assert not tones, tones
    Path(output).write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"{sum(map(len, groups.values()))} emojis in {len(groups)} groups")


if __name__ == "__main__":
    main(*sys.argv[1:])
