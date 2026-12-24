#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/words_en.txt from the SCOWL word lists.

usage: build_words.py <folder with SCOWL's lists, such as /usr/share/dict/scowl> <output>

Each output line is a word and its SCOWL size level, where 10 holds the most common words.
"""
import sys
from pathlib import Path

LEVELS = (10, 20, 35, 40, 50, 55, 60)
LISTS = ("english-words", "english-contractions", "english-upper", "english-proper-names",
         "american-words", "american-upper", "british-words", "british-upper")
# contractions that SCOWL lists only as parts or not at all
EXTRA = {"I'm": 10, "I'll": 10, "I've": 10, "I'd": 10, "it's": 10, "that's": 10, "what's": 10, "let's": 10,
         "there's": 10, "he's": 10, "she's": 10, "who's": 20, "here's": 20, "where's": 20, "how's": 20,
         "OK": 10, "okay": 10, "Tapling": 60}
# still typed normally, just never offered: a word is dropped if it starts with one of these
NEVER_SUGGEST = ("fuck", "motherfuck", "shit", "bullshit", "cunt", "nigger", "nigga", "faggot", "fag", "kike", "spic",
                 "wetback", "chink", "gook", "tranny", "trannies", "whore", "slut", "retard", "darkie", "darky", "coon",
                 "dyke", "raghead", "towelhead", "paki", "wop", "jap", "honky", "honkie", "bitch", "asshole", "arsehole")
ALLOWED = {"spice", "spiced", "spices", "spicy", "spicier", "spiciest", "spiciness", "spicily", "spicing", "spick",
           "spicule", "spicules", "chinked", "japan", "japanese", "japanned", "japans", "japanning", "pakistan",
           "pakistani", "pakistanis", "retardant", "retardants", "japes", "jape", "japed", "japing", "japonica",
           "japonicas", "fagin"}


def main(source, output):
    words = {}  # lowercase -> (level, word)

    def add(word, level):
        key = word.lower()
        # the most common spelling wins, and lowercase wins a tie, so "march" is not always a month
        rank = (level, word != key, word)
        if key not in words or rank < words[key]:
            words[key] = rank

    for word, level in EXTRA.items():
        add(word, level)
    for name in LISTS:
        for level in LEVELS:
            path = Path(source) / f"{name}.{level}"
            if not path.exists():
                continue
            for word in path.read_text(encoding="utf-8").split():
                key = word.lower()
                if key.endswith("'s") or not key.isascii() or not key.replace("'", "").isalpha():
                    continue
                if len(key) == 1 and key not in ("a", "i"):
                    continue
                if key.startswith(NEVER_SUGGEST) and key not in ALLOWED:
                    continue
                add("I" if word == "i" else word, level)
    lines = [f"{word}\t{level}\n" for _, (level, _, word) in sorted(words.items())]
    Path(output).write_text("".join(lines), encoding="utf-8")
    print(f"{len(lines)} words")


if __name__ == "__main__":
    main(*sys.argv[1:])
