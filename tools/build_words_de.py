#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/words/words_de.txt from wordfreq's word counts and the igerman98 spelling dictionary.

usage: build_words_de.py <wordfreq's large_de.msgpack.gz> <deu_sentences.tsv.bz2> <output>

Needs the msgpack package for Python, and hunspell and hunspell-de-de from Debian. The sentences are described in
sentences.py.

wordfreq knows how common a word is, but it writes everything in lowercase and "ss" for "ß", and it holds typos and
foreign words. igerman98 knows what is spelled correctly. Words that both know are kept. Where a word exists with and
without a capital, like "Essen" and "essen", the sentences show how often people write each of them. Words that only
wordfreq knows are marked as unsure if they are common: they are not offered by themselves, but not changed into
something else.
The ones from rude_de.txt are marked as rude: they are treated the same way as long as the user does not allow them.

Each output line is a word and its Zipf frequency: the base 10 logarithm of how often it is used in a billion words.
The lines from confused_de.txt follow after "=", the ones from kept_de.txt after "!", and the endings of words after "~".
The letters that can join two words into a longer one follow after "+", and the words from apart_de.txt, which are never a
part of new ones, after "/". "@" says what the engine has to know about the language, see `Words::parse`.
"""
import gzip
import math
import os
import re
import subprocess
import sys
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from itertools import batched, pairwise, product
from pathlib import Path

import msgpack

import sentences

LIMIT = 1_000_000
BATCH = 5_000
ENOUGH = 2  # sentences needed to go by them against the dictionary
NOUN = 0.95  # how sure the dictionary's entries make it that a word is a noun, or that it is not
RAREST_SPELLING = 0.02  # with less than this share, a word with its capital is a mistake or part of a name
LETTERS = set("abcdefghijklmnopqrstuvwxyzäöü")
DICTIONARY = Path("/usr/share/hunspell/de_DE.dic")
EXTRA_WORDS = Path(__file__).with_name("extra_words_de.txt")
CONFUSED_WORDS = Path(__file__).with_name("confused_de.txt")
RUDE_WORDS = Path(__file__).with_name("rude_de.txt")
KEPT_WORDS = Path(__file__).with_name("kept_de.txt")
APART_WORDS = Path(__file__).with_name("apart_de.txt")
# other forms of a word have these, or none
ENDINGS = "e en er em es n r m s t st te"
# what can be between two words that make a longer one, or nothing, as in "Arbeitszimmer" and "durchzuarbeiten"
JOINTS = "s es n en er e zu"
# "schon" is not a careless way to write "schön"
TRAITS = "needs-marks"
# in wordfreq, single letters are mostly abbreviations, and no German word has just one
SHORTEST = 2
SHORTEST_VERB = 4
RAREST = 1.0
MIXED_CASE = {"gmbh": "GmbH", "ebay": "eBay"}
# also right without the space, by newer rules than the dictionary's
NEW_SPELLINGS = {"zuhause"}
# the short forms of "heraus" and so on, as in "rausgehen", are right wherever the long ones are
SHORT_FORMS = ("ran", "rauf", "raus", "rein", "rum", "runter", "rüber")
# igerman98 knows few of the verbs that start with these, or only as nouns, like "Zusammensein"
PARTICLES = ("aneinander", "aufeinander", "auseinander", "dabei", "dahinter", "davon", "dazu", "dazwischen", "drin",
             "durcheinander", "entgegen", "fern", "fest", "frei", "geheim", "heran", "herauf", "heraus", "herein",
             "herüber", "herum", "herunter", "hervor", "hier", "hierher", "hinab", "hinauf", "hinaus", "hinein", "hinüber",
             "hinunter", "hinzu", "kennen", "nieder", "sauber", "spazieren", "still", "übel", "vorbei", "voran", "voraus",
             "weiter", "wieder", "zurecht", "zurück", "zusammen")
# some write these with a capital in letters, which is not needed
NO_CAPITAL = {"du", "dich", "dir", "dein", "deine", "deinem", "deinen", "deiner", "deines", "euch", "euer", "eure",
              "eurem", "euren", "eurer", "eures"}
# what only wordfreq has: how common and how long it must be, and how much more common than such a word another one can be
# that differs in one letter. Beyond that, the word is probably a typo
UNLISTED_FREQUENCY = 3.0
UNLISTED_LENGTH = 3
TYPO_RATIO = 1.5
# sentences that have two words next to each other, to take them for a typo when the space is missing
COMMON_PAIR = 30
# abbreviations that igerman98 knows only with a period
NOT_WORDS = {"bzw", "usw", "ca", "vgl", "evtl", "ggf", "inkl", "zzgl", "bspw", "sog", "nr", "str", "tel", "abs", "bd"}
# never listed: slurs against groups of people, and vulgar words that rude_de.txt does not have. A word is dropped if it
# starts with one of these
NEVER_SUGGEST = ("arschl", "fick", "gefickt", "verfick", "fotze", "hure", "hurens", "kanake", "missgeburt", "neger",
                 "nigger", "nutte", "schlampe", "schwuchtel", "spast", "wichs", "wixer", "zigeuner", "bitch", "fuck",
                 "motherfuck", "tunte", "transe", "kümmeltürk", "schlitzaug", "judensau")


# slurs that are made of two harmless words are listed as hidden, or the keyboard would put them together for a glide
SLURS_OF_TWO = ("schlitzauge", "schlitzaugen", "kümmeltürke", "kümmeltürken", "judensau", "judensäue")
# English slurs that German texts have too. Listed as hidden as well, or the English list alone could not hide them
ENGLISH_SLURS = ("negro", "nigga", "tranny")


def by_frequency(path):
    """Yields wordfreq's words and their Zipf frequencies, most common first."""
    with gzip.open(path, "rb") as file:
        header, *buckets = msgpack.unpack(file, raw=False)
    assert header == {"format": "cB", "version": 1}, header
    for centibels, bucket in enumerate(buckets):
        for word in bucket:
            yield word, 9 - centibels / 100


def as_in_wordfreq(word):
    return word.lower().replace("ß", "ss")


def spelled_correctly(words):
    """Returns those of [words] that the German dictionary accepts as they are written."""
    result = subprocess.run(["hunspell", "-d", "de_DE", "-i", "utf-8", "-G"], input="\n".join(words), text=True,
                            encoding="utf-8", capture_output=True, check=True)
    return set(result.stdout.split("\n")) - {""}


def count_spellings(path):
    """Counts words in sentences. Those at the start or after a quotation mark always have a capital, so they are left out."""
    counts = Counter()
    for sentence in sentences.read(path):
        counts.update(word for word in re.findall(r"(?<=[a-zäöüß,] )[^\W\d_]+\b(?![-./@:]\w)", sentence))
    return counts


def verb_after_particle(word):
    """Returns what is left of a word like "hinausgehst" without "hinaus", or "" if it is no such word."""
    particle = max((particle for particle in PARTICLES if word.startswith(particle)), key=len, default=word)
    tail = word[len(particle):]
    return tail if len(tail) >= SHORTEST_VERB else ""


def with_sharp_s(word):
    """Returns every way to write [word] with "ß" for some of its "ss", starting with none."""
    first, *rest = word.split("ss")
    return [first + "".join(s + part for s, part in zip(choice, rest)) for choice in product(("ss", "ß"), repeat=len(rest))]


def count_pairs(path):
    """Counts how often one word follows another."""
    counts = Counter()
    for sentence in sentences.read(path):
        words = [token and sentences.key(token) for token in sentences.tokens(sentence)]
        counts.update(pair for pair in pairwise(words) if all(pair))
    return counts


def one_change(word):
    """Everything that differs from `word` in one letter, or in the order of two."""
    for at in range(len(word) + 1):
        left, right = word[:at], word[at:]
        yield from (left + letter + right for letter in LETTERS)
        yield from (left + letter + right[1:] for letter in LETTERS | {"ß"} if right)
        yield left + right[1:]
        yield left + right[1:2] + right[:1] + right[2:]


def is_typo(word, zipf, listed, pairs):
    """Whether `word` is far less common than one that looks almost the same, or is two words, like "garnicht"."""
    return (any(listed.get(other, 0) > zipf + TYPO_RATIO for other in one_change(word))
            or any(pairs[word[:at], word[at:]] >= COMMON_PAIR for at in range(2, len(word) - 1)))


class Speller:
    def __init__(self, sentences):
        self.counts = count_spellings(sentences)
        self.stems = {line.split("/")[0] for line in DICTIONARY.read_text(encoding="iso-8859-1").splitlines()}

    def spell(self, words):
        """Returns the right spellings of each of [words] and the share of each: none if it is not German."""
        variants = [with_sharp_s(word) for word in words]
        # Only short words can be abbreviations in capitals, like "CD" and "CDs".
        capitals = [[word.upper(), word[:-1].upper() + word[-1]] if len(word) <= 5 and "ss" not in word else []
                    for word in words]
        long_forms = [f"he{word}" if word.startswith(SHORT_FORMS) else "" for word in words]
        lowercase = [variant for group in variants for variant in group] + long_forms
        tails = [verb_after_particle(word) for word in words]
        correct = spelled_correctly(lowercase + tails + [word.capitalize() for word in lowercase]
                                    + [word for group in capitals for word in group])
        for word, long_form, tail, group, abbreviations in zip(words, long_forms, tails, variants, capitals):
            if word in MIXED_CASE:
                yield {MIXED_CASE[word]: 1}
                continue
            found = {}
            for variant in group:
                if variant.capitalize() in correct:
                    is_in_use = self.counts[variant] >= ENOUGH
                    can_be_lowercase = variant in correct or variant in NEW_SPELLINGS or is_in_use or tail in correct
                    found |= self.with_case(variant, can_be_lowercase)
            if long_form in correct or tail in correct:
                found = found or {word: 1}
            yield found or dict.fromkeys([spelling for spelling in abbreviations if spelling in correct][-1:], 1)

    def with_case(self, word, can_be_lowercase):
        """Returns how to write [word], with a capital, without, or both, and the share of each."""
        noun = word.capitalize()
        # A capital is always accepted, because a sentence can start with the word.
        if not can_be_lowercase:
            return {noun: 1}
        if word in NO_CAPITAL:
            return {word: 1}
        # where no sentence has the word, go by whether it is in the dictionary itself or is a form of another one
        expected = NOUN if noun in self.stems and word not in self.stems else 1 - NOUN
        share = (self.counts[noun] + expected) / (self.counts[noun] + self.counts[word] + 1)
        if share < RAREST_SPELLING:
            return {word: 1}  # a capital that is typed stays, so nothing is lost
        return {word: 1 - share, noun: share}


def read_lines(path):
    return [line for line in path.read_text(encoding="utf-8").splitlines() if not line.startswith("#")]


def main(frequencies, sentences, output):
    common = dict(by_frequency(frequencies))
    speller = Speller(sentences)
    common |= {word: RAREST for word in map(as_in_wordfreq, speller.counts) if word not in common}
    candidates = [(word, zipf) for word, zipf in common.items()
                  if len(word) >= SHORTEST and set(word) <= LETTERS and word not in NOT_WORDS
                  and not word.startswith(NEVER_SUGGEST)]
    extra = [word for line in read_lines(EXTRA_WORDS) for word in line.split()]
    words = {word: common.get(word.lower(), RAREST) for word in ["Flickwort", *extra]}
    rude = {word: common.get(as_in_wordfreq(word), RAREST) for line in read_lines(RUDE_WORDS) for word in line.split()}
    extra_keys = {word.lower() for word in extra} | {as_in_wordfreq(word) for word in rude} | {*ENGLISH_SLURS}
    candidates = [(word, zipf) for word, zipf in candidates if word not in extra_keys]
    unlisted = []
    batches = [candidates[start:start + BATCH] for start in range(0, len(candidates), BATCH)]
    with ThreadPoolExecutor() as pool:
        # hunspell needs minutes for the rarest words, so only as many are looked at as are needed
        for group in batched(batches, os.cpu_count()):
            for batch, spellings in zip(group, pool.map(lambda batch: list(speller.spell([word for word, _ in batch])), group)):
                for (word, zipf), found in zip(batch, spellings):
                    if len(words) < LIMIT:
                        words |= {spelling: zipf + math.log10(share) for spelling, share in found.items()}
                    if not found and zipf >= UNLISTED_FREQUENCY and len(word) >= UNLISTED_LENGTH:
                        unlisted.append((word, zipf))
            if len(words) >= LIMIT:
                break
    listed = {word.lower(): zipf for word, zipf in words.items()}
    pairs = count_pairs(sentences)
    hidden = {word: zipf for word, zipf in unlisted if not is_typo(word, zipf, listed, pairs)}
    slurs = {word: RAREST for word in SLURS_OF_TWO + ENGLISH_SLURS}
    lines = [f"{word}\t{zipf:.2f}" + "\tunsure" * (word in hidden) + "\trude" * (word in rude) + "\thidden" * (word in slurs) + "\n" for word, zipf in
             sorted((words | hidden | rude | slurs).items(), key=lambda item: (item[0].lower(), item[0]))]
    groups = read_lines(CONFUSED_WORDS)
    unknown = [word for group in groups for word in group.split(">")[-1].split() if word != ">" and word.lower() not in listed]
    assert not unknown, f"not in the word list: {unknown}"
    rules = [f"~\t{ENDINGS}\n", f"+\t{JOINTS}\n", f"@\t{TRAITS}\n", *(f"=\t{group}\n" for group in groups), *(f"!\t{line}\n" for line in read_lines(KEPT_WORDS)),
             *(f"/\t{line}\n" for line in read_lines(APART_WORDS))]
    Path(output).write_text("".join(lines + rules), encoding="utf-8")
    print(f"{len(lines)} words, {len(hidden)} of them hidden, {len(rude)} rude")


if __name__ == "__main__":
    main(*sys.argv[1:])
