#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/emoji_words_<code>.txt, what emojis are called in one language and what to search them by.

usage: build_emoji_words.py <code> <common folder of https://github.com/unicode-org/cldr> <app/src/main/assets>

It was last run with version 48 of that. Every line is an emoji from emojis.txt, a tab, its name, a tab, and other words
for it with a "|" between them. Emojis that people use a lot come first, in the order of common_emojis.txt, because the
search shows them first if several fit equally well. Those that are only another form of one, like a woman who runs, come
last. extra_emoji_words_<code>.txt adds words that are missing in CLDR.
"""
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

HERE = Path(__file__).parent
VARIATION = "\ufe0f"
# a man, a woman, and facing right
FORMS = ("\u200d\u2642", "\u200d\u2640", "\u200d\u27a1")


def read(path):
    """Yields lines without comments."""
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("//"):
            yield line


def main(code, cldr, assets):
    names, words = {}, {}
    # the second one has flags, families and others that consist of several emojis
    for folder in ("annotations", "annotationsDerived"):
        for entry in ElementTree.parse(Path(cldr, folder, f"{code}.xml")).iter("annotation"):
            emoji = entry.get("cp").replace(VARIATION, "")
            if entry.get("type") == "tts":
                names[emoji] = entry.text.strip()
            else:
                words[emoji] = [word.strip() for word in entry.text.split("|")]
    for line in read(HERE / f"extra_emoji_words_{code}.txt"):
        emojis, extra = line.split("\t")
        for emoji in emojis.split():
            words.setdefault(emoji.replace(VARIATION, ""), []).extend(extra.split("|"))

    # a group begins with "# ", but "#️⃣" is an emoji
    emojis = [line.split(" ")[0] for line in read(Path(assets, "emojis.txt")) if not line.startswith("# ")]
    common = {emoji: rank for rank, emoji in enumerate(" ".join(read(HERE / "common_emojis.txt")).split())}
    assert common.keys() <= set(emojis), common.keys() - set(emojis)
    emojis.sort(key=lambda emoji: (common.get(emoji, len(common)), any(form in emoji for form in FORMS)))

    lines = []
    for emoji in emojis:
        plain = emoji.replace(VARIATION, "")
        name = names.pop(plain)
        others = dict.fromkeys(word for word in words.pop(plain, []) if word != name)
        lines.append(f"{emoji}\t{name}\t{'|'.join(others)}")
    path = Path(assets, f"emoji_words_{code}.txt")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(lines)} emojis, {path.stat().st_size // 1000} kB")


if __name__ == "__main__":
    main(*sys.argv[1:])
