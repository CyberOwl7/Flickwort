#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/words/words_en.txt from the SCOWL word lists and wordfreq.

usage: build_words.py <folder with SCOWL's lists, such as /usr/share/dict/scowl> <output>

SCOWL says which words there are, and wordfreq (pip install wordfreq==3.1.1) how often they are used. Names, brands and
foreign words that only wordfreq has are listed too, unless codespell (pip install codespell==2.4.3) knows them as
typos.
Each output line is a word, a tab, and its Zipf frequency: the base-10 logarithm of its uses per billion words.
Words that are not offered, only left alone when typed, have another tab and "hidden", or "unsure" if only wordfreq has
them. Those are still offered for glides if they are made of two other words, like "backend". Words with "rude" are only
offered if the user allows them. Lines that start with "=" and a tab have words that are written for each other, or with
">" the ones on the right that the one on the left is often written for. The ones after "/" are never a part of new words.
"""
import math
import re
import sys
from pathlib import Path

import codespell_lib
from wordfreq import get_frequency_dict

TYPOS = Path(codespell_lib.__file__).with_name("data") / "dictionary.txt"

LEVELS = (10, 20, 35, 40, 50, 55, 60)
LISTS = ("english-words", "english-contractions", "english-upper", "english-proper-names",
         "american-words", "american-upper", "british-words", "british-upper")
# contractions that SCOWL lists only as parts or not at all
EXTRA = {"I'm": 10, "I'll": 10, "I've": 10, "I'd": 10, "it's": 10, "that's": 10, "what's": 10, "let's": 10,
         "there's": 10, "he's": 10, "she's": 10, "who's": 20, "here's": 20, "where's": 20, "how's": 20,
         "OK": 10, "okay": 10, "Flickwort": 60}
EXTRA_WORDS = Path(__file__).with_name("extra_words_en.txt")
CONFUSED_WORDS = Path(__file__).with_name("confused_en.txt")
KEPT_WORDS = Path(__file__).with_name("kept_en.txt")
APART_WORDS = Path(__file__).with_name("apart_en.txt")
# other forms of a word have these, or none
ENDINGS = "s es d ed ing"
# mostly typed for "can't" and so on, which wordfreq counts as the word without the apostrophe
FREQUENCIES = {"cant": 1.5, "wont": 1.5, "hes": 1.5, "shes": 1.5, "whats": 1.5, "wheres": 1.5, "hows": 1.5, "lets": 3.2,
               "ill": 4.2, "id": 4.0, "flickwort": 2.0}
RAREST = 1.0
# possessives this common are listed, the engine works out the others
COMMON_POSSESSIVE = 3.3
# words that only wordfreq has: how common and how long they must be, and how much more common than such a word another
# one can be that differs in one letter. Beyond that, the word is probably a typo
UNLISTED_FREQUENCY = 2.5
UNLISTED_LENGTH = 4
TYPO_RATIO = 2.2
# SCOWL's other two-letter words with capitals are mostly chemical elements
SHORT_CAPITALS = {"Mr", "Dr", "Ms", "TV", "UK", "Al", "Ed", "UN", "EU", "DC", "NY", "Jr", "PC", "CD", "HD", "AI",
                  "PR", "VR", "UI", "IQ", "GE", "BP", "Jo", "Oz", "St", "Sr", "Li", "OK"}
# vulgar words and insults, which are only offered as long as the user allows that: words that start with one of these
RUDE = ("fuck", "motherfuck", "muthafuck", "clusterfuck", "mindfuck", "mofo", "shit", "bullshit", "horseshit", "batshit",
        "dipshit", "dogshit", "chickenshit", "apeshit", "cunt", "bitch", "sonofabitch", "asshole", "arsehole", "asshat",
        "asswipe", "dumbass", "smartass", "fatass", "whore", "slut", "skank", "twat", "wank", "dickhead", "douchebag",
        "cocksuck", "blowjob", "handjob", "cumshot", "jizz", "jerkoff", "pissy", "titty", "titties", "retard")
# known so that they are never changed into something else, but never offered: slurs against groups of people
NEVER_OFFER = ("negro", "nigger", "nigga", "faggot", "fag", "kike", "spic", "wetback", "chink", "gook", "tranny",
               "trannies", "darkie", "darky", "coon", "dyke", "raghead", "towelhead", "paki", "wop", "jap", "honky",
               "honkie")
# the same for those that are made of two harmless words, or the keyboard would put them together for a glide
SLURS_OF_TWO = ("towelhead", "towelheads", "raghead", "ragheads", "wetback", "wetbacks", "zipperhead", "zipperheads",
                "porchmonkey", "junglebunny", "cottonpicker", "beaneater", "camelfucker", "goatfucker", "sandmonkey")
ALLOWED = {"spice", "spiced", "spices", "spicy", "spicier", "spiciest", "spiciness", "spicily", "spicing", "spick",
           "spicule", "spicules", "chinked", "japan", "japanese", "japanned", "japans", "japanning", "pakistan",
           "pakistani", "pakistanis", "retardant", "retardants", "retarder", "retarders", "retarding", "japes", "jape",
           "japed", "japing", "japonica", "japonicas", "fagin", "fagan", "cooney", "spica", "spicer", "japheth", "wankel"}


def frequency(key, frequencies):
    if key in FREQUENCIES:
        return FREQUENCIES[key]
    return max(math.log10(frequencies[key]) + 9, RAREST) if key in frequencies else RAREST


def one_change(word):
    """Everything that differs from `word` in one letter, or in the order of two."""
    letters = "abcdefghijklmnopqrstuvwxyz"
    for at in range(len(word) + 1):
        left, right = word[:at], word[at:]
        yield from (left + letter + right for letter in letters)
        yield from (left + letter + right[1:] for letter in letters if right)
        yield left + right[1:]
        yield left + right[1:2] + right[:1] + right[2:]


def unlisted_words(listed, frequencies):
    """Words that are in use but not in SCOWL. Their usual capitals are not known."""
    typos = {line.split("->")[0].lower() for line in TYPOS.read_text(encoding="utf-8").splitlines()}
    for word in frequencies:
        zipf = frequency(word, frequencies)
        if zipf < UNLISTED_FREQUENCY or not re.fullmatch("[a-z]{%d,}" % UNLISTED_LENGTH, word):
            continue
        is_possessive = word.endswith("s") and word[:-1] + "'s" in listed
        if word in listed or word in typos or is_possessive:
            continue
        if all(other not in listed or frequency(other, frequencies) < zipf + TYPO_RATIO for other in one_change(word)):
            yield word


def main(source, output):
    frequencies = get_frequency_dict("en", "large")
    words = {}  # lowercase -> (level, whether it has capitals, word)

    def add(word, level):
        key = word.lower()
        # the most common spelling wins, and lowercase wins a tie, so "march" is not always a month
        rank = (level, word != key, word)
        if key not in words or rank < words[key]:
            words[key] = rank

    for line in EXTRA_WORDS.read_text(encoding="utf-8").splitlines():
        if not line.startswith("#"):
            for word in line.split():
                add(word, 0)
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
                if len(key) == 1 and key not in ("a", "i") or key in ("ing", "es"):
                    continue
                if len(key) == 2 and word != key and word not in SHORT_CAPITALS:
                    continue
                add("I" if word == "i" else word, level)
    for key in frequencies:
        if key.endswith("'s") and key[:-2] in words and frequency(key, frequencies) >= COMMON_POSSESSIVE:
            add(words[key[:-2]][2] + "'s", 0)
        elif key.startswith(RUDE + NEVER_OFFER) and re.fullmatch("[a-z]+", key) and frequency(key, frequencies) >= 2:
            add(key, 0)

    for key in SLURS_OF_TWO:
        add(key, 0)

    unlisted = set(unlisted_words(words, frequencies))
    for word in unlisted:
        add(word, 0)

    lines = []
    for key, (_, _, word) in sorted(words.items()):
        starts_with = key.startswith if key.removesuffix("'s") not in ALLOWED else lambda _: False
        kind = ("\thidden" if starts_with(NEVER_OFFER) or key in SLURS_OF_TWO else "\trude" if starts_with(RUDE)
                else "\tunsure" if key in unlisted else "")
        lines.append(f"{word}\t{frequency(key, frequencies):.2f}{kind}\n")
    groups = [line for line in CONFUSED_WORDS.read_text(encoding="utf-8").splitlines() if not line.startswith("#")]
    unknown = [word for group in groups for word in group.split() if word not in words and word != ">"]
    assert not unknown, f"not in the word list: {unknown}"
    kept = [line for line in KEPT_WORDS.read_text(encoding="utf-8").splitlines() if not line.startswith("#")]
    apart = [line for line in APART_WORDS.read_text(encoding="utf-8").splitlines() if not line.startswith("#")]
    rules = [f"~\t{ENDINGS}\n", *(f"=\t{group}\n" for group in groups), *(f"!\t{line}\n" for line in kept),
             *(f"/\t{line}\n" for line in apart)]
    Path(output).write_text("".join(lines + rules), encoding="utf-8")
    print(f"{len(lines)} words")


if __name__ == "__main__":
    main(*sys.argv[1:])
