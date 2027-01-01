#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/words/words_af.txt from texts and the Afrikaans spelling dictionary.

usage: build_words_af.py <folder> <af_full.txt> <output> <share>:<text>...

The folder has the spelling dictionary of LibreOffice, af_ZA.aff and af_ZA.dic from
https://github.com/LibreOffice/dictionaries, as index.aff and index.dic. af_full.txt has how often words are in subtitles,
from https://github.com/hermitdave/FrequencyWords (content/2018/af). The texts are read like in build_context.py. The file in
the app was made with 50:talk.json.gz and 25:news.json.gz, which open_texts.py takes from FineWeb-2, 5: the Afrikaans
sentences of Tatoeba, and the Afrikaans Wikipedia as 5:wiki.json.gz. The rest is for the subtitles.

wordfreq has no Afrikaans. So how common a word is comes from these texts: the share says how much each one counts.

The dictionary knows what is spelled correctly, with all forms of a word, but it has nearly everything in lowercase, also
names, and not all of them. So the texts say what is written with a capital, and words that the dictionary does not have are
listed if they are names, or if many texts have them and no common word looks almost the same. The ones that are English are
marked as unsure, as people use many of those: they are not offered, but not changed into something else. The ones from
rude_af.txt are marked as rude.

The word for "a" is "'n". The engine looks it up as "n", because apostrophes in front of a word are not a part of it, and
many people leave it out.

The output is the same as the one of build_words_nl.py.
"""
import math
import multiprocessing
import re
import sys
from collections import Counter
from itertools import batched
from pathlib import Path

import build_context
import build_words_nl
import hunspell
from build_words_de import read_lines
from build_words_es_ru import spell

HERE = Path(__file__).parent
LETTERS = set("abcdefghijklmnopqrstuvwxyzáéíóúàèäëïöüêîôûç'")
APOSTROPHES = str.maketrans("’‘´`ʼ", "'''''")
WORD = re.compile(r"(?<![\w@#/.])[^\W\d_]+(?:'[^\W\d_]+)*(?![-./@:]?\w)")
# a word inside a sentence. After "'n" at the start of a sentence, the next word gets the capital
INSIDE = re.compile(r"(?:(?<=[^\W\d_] )|(?<=[^\W\d_], ))(?<!'n )[^\W\d_]+(?:'[^\W\d_]+)*(?![-./@:]?\w)")
# other forms of a word have these, or none
ENDINGS = "e s te de er ers ste 's tjie tjies jie jies ie ies etjie etjies ing ings heid lik like end ende"
# what can be between two words that make a longer one, or nothing
JOINTS = "s e"
# Nouns have no capital. The sounds at the ends of "hond" and "hont", and those of "vir" and "fir", are the same.
TRAITS = "small-nouns skips-marks one-letter:un alike:dtvfkc"
ARTICLE, ONE_LETTER = "'n", {"u": None, "o": 3.5}
RAREST = 1.0
SUBTITLES = 15
# how often a word must be in the texts, and how much of that with a capital, to take it for a name
SEEN, NAME, RAREST_NAME = 12, 0.9, 1.3
# the same for any other word that the dictionary does not have, and how common it must be
SEEN_OFTEN, RAREST_NEW = 30, 2.2
# how many of the uses of a word of the dictionary must have a capital to list it that way too
RAREST_CAPITAL = 0.04
# a word of the dictionary that has a capital more often than not, but not nearly always, is mostly a part of names like
# "Universiteit van Pretoria". On its own it is written small
MOSTLY_CAPITAL = 0.88
UNLISTED_FREQUENCY, UNLISTED_LENGTH = 2.9, 3
TYPO_RATIO = 1.0
# words of the dictionary that nearly always are others without their marks, at this share of them
RAREST_PLAIN, LEAST_MARKED = 1 / 12, 20
MARKS = str.maketrans("áéíóúàèäëïöüêîôûç", "aeiouaeaeioueiouc")
# Slurs against groups of people. They are listed as hidden, so that they are never offered, only left alone
SLURS = ("hotnot hotnots hotnotjie hotnotte koelie koelies houtkop houtkoppe moffie moffies moffiegat kaffir kaffirs kaffer "
         "kaffers nigger niggers nigga faggot tranny letta lettas").split()
SLUR_STARTS = re.compile("kaffer|hotnot")
# what is no word, but in the dictionary or common in texts
MISTAKES = ("oa aa nn ld st nd rd th fotos videos onmiddelik onmiddelike vrind vrinde restourant restourante kommitee "
            "universitiet defnitief asblief").split()


def count_batch(texts):
    words, inside = Counter(), Counter()
    for text in texts:
        text = text.translate(APOSTROPHES)
        words.update(word.lower() for word in WORD.findall(text))
        inside.update(INSIDE.findall(text))
    return words, inside


def count(path):
    """Counts the words of a text in lowercase, and as they are written inside of sentences."""
    words, inside = Counter(), Counter()
    with multiprocessing.Pool() as pool:
        for found in pool.imap_unordered(count_batch, batched(build_context.read_text(path), 2000)):
            words.update(found[0])
            inside.update(found[1])
    return words, inside


def read_subtitles(path):
    counts = Counter()
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        word, number = line.rsplit(" ", 1)
        counts[word.translate(APOSTROPHES).strip("'")] += int(number)
    return counts


def frequencies(counts):
    """Returns the Zipf frequency of each word from its counts in several texts, which each count as much as their share."""
    whole = sum(share for share, _ in counts)
    rates = Counter()
    for share, words in counts:
        total = sum(words.values())
        for word, number in words.items():
            rates[word] += share / whole * number / total
    return {word: math.log10(rate * 1e9) for word, rate in rates.items() if set(word) <= LETTERS}


def without_missing_marks(words, kept):
    """Leaves out words that are another one without its marks and far rarer than that, like "wereld", and words that are
    hardly in the texts next to a common one, like "belgie"."""
    marked = {}
    for word, zipf in words.items():
        plain = word.lower().translate(MARKS)
        if plain != word.lower():
            marked[plain] = max(zipf, marked.get(plain, 0))
    return {word: zipf for word, zipf in words.items()
            if word.lower() in kept or zipf > marked.get(word.lower(), -9) + math.log10(RAREST_PLAIN)}


def main(folder, subtitles, output, *sources):
    texts, inside = [], Counter()
    for source in sources:
        share, path = source.split(":", 1)
        words, written = count(path)
        texts.append((float(share), words))
        inside.update(written)
        print(f"{path}: {sum(words.values())} words", flush=True)
    seen = sum((words for _, words in texts), Counter())
    common = frequencies([*texts, (SUBTITLES, read_subtitles(subtitles))])
    dictionary = {form for _, forms in hunspell.read(folder) for form in forms
                  if set(form.lower()) <= LETTERS and len(form) > 1 and form[0] != "'" and form.lower() not in MISTAKES}
    print(f"{len(dictionary)} words in the dictionary")

    capitals = {}
    for way, number in inside.items():
        if way != way.lower():
            capitals.setdefault(way.lower(), Counter())[way] += number
    english = [line.split("\t")[0] for line in read_lines(HERE.parent / "engine/words/words_en.txt") if line[1:2] != "\t"]
    english = {word for word in english if word == word.lower()}
    extra = [word for line in read_lines(HERE / "extra_words_af.txt") for word in line.split()]
    fixed = {word.lower(): word for word in ["Flickwort", *extra] if word != word.lower()}
    groups = read_lines(HERE / "confused_af.txt")
    confused = {word for group in groups for word in group.split()}

    known = {word.lower(): {word} for word in dictionary}
    names, new = [], []
    build_words_nl.LETTERS = LETTERS
    for word, zipf in common.items():
        if word in MISTAKES:
            continue
        ways = capitals.get(word, Counter())
        total = inside[word] + sum(ways.values())
        # numbers like "XVII" are no names
        best = max(sorted(ways), key=ways.get, default="")
        share = sum(ways.values()) / max(total, 1)
        if re.fullmatch("[IVXLCDM]+", best):
            continue
        if word in known:
            if share > RAREST_CAPITAL and total >= SEEN:
                known[word].add(best)
                if share > NAME:
                    known[word] = {best}
        elif len(word) > 1 and total >= SEEN and share >= NAME and zipf >= RAREST_NAME and word not in english:
            known[word] = {best}
            names.append(word)
    listed = {word: common.get(word, RAREST) for word in known}
    for word, zipf in common.items():
        if (word not in known and word not in english and word not in MISTAKES and len(word) >= UNLISTED_LENGTH and zipf >= RAREST_NEW
                and seen[word] >= SEEN_OFTEN and "'" not in word
                and not any(listed.get(other, 0) > zipf for other in build_words_nl.one_change(word))):
            new.append(word)
    known |= {word: {word} for word in new}
    by_frequency = lambda words: " ".join(sorted(words, key=common.get, reverse=True)[:120])
    print(f"{len(names)} names in the texts: {by_frequency(names)}\n{len(new)} other words: {by_frequency(new)}", flush=True)

    words = {}
    for key, spellings in known.items():
        if key in fixed:
            spellings = {fixed[key]}
            words[fixed[key]] = common.get(key, RAREST)
            continue
        zipf = max(common.get(key, 0), RAREST)
        shares = spell(key, spellings, inside)
        best = max(shares, key=shares.get)
        if key in shares and best != key and shares[best] < MOSTLY_CAPITAL:
            shares[key], shares[best] = shares[best], shares[key]
        words |= {way: max(zipf + math.log10(share), 0) for way, share in shares.items()}
    keys = {word.lower() for word in words}
    words |= {word: max(common.get(word.lower(), 0), 2.0) for word in ["Flickwort", *extra]
              if len(word) > 1 and word.lower() not in keys}
    words = without_missing_marks(words, confused)
    rude = {word for line in read_lines(HERE / "rude_af.txt") for word in line.split()}
    words |= {word: max(common.get(word, 0), RAREST) for word in rude if word not in words}
    hidden = {*SLURS, *(word for word in words if SLUR_STARTS.match(word.lower()))}
    words = {word: zipf for word, zipf in words.items() if word not in hidden and len(word) > 1}
    hidden = {word: max(common.get(word, 0), RAREST) for word in hidden}
    words[ARTICLE] = common["n"]
    words |= {letter: zipf or common[letter] for letter, zipf in ONE_LETTER.items()}

    listed = {word.lower(): zipf for word, zipf in words.items()} | hidden
    plain = {word.translate(MARKS) for word in listed} - listed.keys()
    unsure = {word: zipf for word, zipf in common.items()
              if word not in listed and word not in plain and word not in MISTAKES and zipf >= UNLISTED_FREQUENCY and len(word) >= UNLISTED_LENGTH
              and not any(listed.get(other, 0) > zipf + TYPO_RATIO for other in build_words_nl.one_change(word) if word not in english)}
    lines = [f"{word}\t{zipf:.2f}" + "\tunsure" * (word in unsure) + "\trude" * (word in rude) + "\thidden" * (word in hidden)
             + "\n" for word, zipf in sorted((words | unsure | hidden).items(), key=lambda item: (item[0].lower(), item[0]))]
    # what is left of ">" does not have to be a word
    missing = {word for group in groups for word in group.split(">")[-1].split() if word.lower() not in listed and word != "n"}
    print("in confused_af.txt but not in the list:", *sorted(missing))
    rules = [f"~\t{ENDINGS}\n", f"+\t{JOINTS}\n", f"@\t{TRAITS}\n", *(f"=\t{group}\n" for group in groups),
             *(f"!\t{line}\n" for line in read_lines(HERE / "kept_af.txt")),
             *(f"/\t{line}\n" for line in read_lines(HERE / "apart_af.txt"))]
    Path(output).write_text("".join(lines + rules), encoding="utf-8", newline="\n")
    print(f"{len(lines)} words, {len(unsure)} of them unsure, {len(hidden)} hidden, {len(rude)} rude")
    print("unsure:", by_frequency(unsure))


if __name__ == "__main__":
    main(*sys.argv[1:])
