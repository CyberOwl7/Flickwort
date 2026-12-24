#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/words_de.txt from wordfreq's word counts and the igerman98 spelling dictionary.

usage: build_words_de.py <wordfreq's large_de.msgpack.gz> <output>

Needs the msgpack package for Python, and hunspell, hunspell-de-de and fortunes-de from Debian.

wordfreq knows how common a word is, but it writes everything in lowercase and "ss" for "ß", and it holds typos and
foreign words. igerman98 knows what is spelled correctly. Words that both know are kept. Where a word exists with and
without a capital, like "Frage" and "frage", the sayings in fortunes-de show which one people write more often.

Each output line is a word and its Zipf frequency: the base 10 logarithm of how often it is used in a billion words.
"""
import gzip
import os
import re
import subprocess
import sys
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from itertools import batched, product
from pathlib import Path

import msgpack

LIMIT = 100_000
BATCH = 5_000
ENOUGH = 3  # sayings needed to go by them
LETTERS = set("abcdefghijklmnopqrstuvwxyzäöü")
DICTIONARY = Path("/usr/share/hunspell/de_DE.dic")
SAYINGS = Path("/usr/share/games/fortunes/de")
CHATS = ("channel-debian.fortunes", "debian", "infodrom", "linuxtag")  # often written without any capitals
# in wordfreq, single letters are mostly abbreviations, and no German word has just one
SHORTEST = 2
EXTRA = {"Tapling": 1.0}
MIXED_CASE = {"gmbh": "GmbH", "ebay": "eBay", "whatsapp": "WhatsApp", "youtube": "YouTube"}
# abbreviations that igerman98 knows only with a period
NOT_WORDS = {"bzw", "usw", "ca", "vgl", "evtl", "ggf", "inkl", "zzgl", "bspw", "sog", "nr", "str", "tel", "abs", "bd"}
# still typed normally, just never offered: a word is dropped if it starts with one of these
NEVER_SUGGEST = ("arschl", "fick", "gefickt", "verfick", "fotze", "hure", "hurens", "kanake", "missgeburt", "neger",
                 "nigger", "nutte", "schlampe", "schwuchtel", "spast", "wichs", "wixer", "zigeuner", "bitch", "fuck",
                 "motherfuck", "tunte", "transe", "kümmeltürk", "schlitzaug", "judensau")


def by_frequency(path):
    """Yields wordfreq's words and their Zipf frequencies, most common first."""
    with gzip.open(path, "rb") as file:
        header, *buckets = msgpack.unpack(file, raw=False)
    assert header == {"format": "cB", "version": 1}, header
    for centibels, bucket in enumerate(buckets):
        for word in bucket:
            yield word, 9 - centibels / 100


def spelled_correctly(words):
    """Returns those of [words] that the German dictionary accepts as they are written."""
    result = subprocess.run(["hunspell", "-d", "de_DE", "-i", "utf-8", "-G"], input="\n".join(words), text=True,
                            encoding="utf-8", capture_output=True, check=True)
    return set(result.stdout.split("\n"))


def count_spellings():
    """Counts words in German sentences. The first word of a sentence is left out, because it always has a capital."""
    counts = Counter()
    for path in SAYINGS.iterdir():
        if path.suffix in (".dat", ".u8") or path.name in CHATS:
            continue
        text = " ".join(path.read_text(encoding="utf-8", errors="replace").split())
        counts.update(re.findall(r"(?<=[a-zäöüß,] )[A-ZÄÖÜa-zäöüß][a-zäöüß]+\b", text))
    return counts


def with_sharp_s(word):
    """Returns every way to write [word] with "ß" for some of its "ss", starting with none."""
    first, *rest = word.split("ss")
    return [first + "".join(s + part for s, part in zip(choice, rest)) for choice in product(("ss", "ß"), repeat=len(rest))]


class Speller:
    def __init__(self):
        self.counts = count_spellings()
        self.stems = {line.split("/")[0] for line in DICTIONARY.read_text(encoding="iso-8859-1").splitlines()}

    def spell(self, words):
        """Returns the right spellings of each of [words]: none if it is not German, two for "Masse" and "Maße"."""
        variants = [with_sharp_s(word) for word in words]
        # Only short words can be abbreviations in capitals, like "CD" and "CDs".
        capitals = [[word.upper(), word[:-1].upper() + word[-1]] if len(word) <= 5 and "ss" not in word else []
                    for word in words]
        lowercase = [variant for group in variants for variant in group]
        correct = spelled_correctly(lowercase + [word.capitalize() for word in lowercase]
                                    + [word for group in capitals for word in group])
        for word, group, abbreviations in zip(words, variants, capitals):
            if word in MIXED_CASE:
                yield [MIXED_CASE[word]]
                continue
            found = [self.with_case(variant, variant in correct) for variant in group if variant.capitalize() in correct]
            yield found or [spelling for spelling in abbreviations if spelling in correct][-1:]

    def with_case(self, word, can_be_lowercase):
        """Returns [word] with a capital if it needs one or mostly has one."""
        noun = word.capitalize()
        # A capital is always accepted, because a sentence can start with the word.
        if not can_be_lowercase:
            return noun
        if self.counts[word] + self.counts[noun] >= ENOUGH:
            return noun if self.counts[noun] > self.counts[word] else word
        return noun if noun in self.stems and word not in self.stems else word


def main(frequencies, output):
    candidates = [(word, zipf) for word, zipf in by_frequency(frequencies)
                  if len(word) >= SHORTEST and set(word) <= LETTERS and word not in NOT_WORDS
                  and not word.startswith(NEVER_SUGGEST)]
    words = dict(EXTRA)
    speller = Speller()
    batches = [candidates[start:start + BATCH] for start in range(0, len(candidates), BATCH)]
    with ThreadPoolExecutor() as pool:
        # hunspell needs minutes for the rarest words, so only as many are looked at as are needed
        for group in batched(batches, os.cpu_count()):
            for batch, spellings in zip(group, pool.map(lambda batch: list(speller.spell([word for word, _ in batch])), group)):
                for (_, zipf), found in zip(batch, spellings):
                    if len(words) < LIMIT:
                        words |= dict.fromkeys(found, zipf)
            if len(words) >= LIMIT:
                break
    lines = [f"{word}\t{zipf:.2f}\n" for word, zipf in sorted(words.items(), key=lambda item: (item[0].lower(), item[0]))]
    Path(output).write_text("".join(lines), encoding="utf-8")
    print(f"{len(lines)} words")


if __name__ == "__main__":
    main(*sys.argv[1:])
