#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/words/words_nl.txt from wordfreq's word counts and OpenTaal's word list.

usage: build_words_nl.py <wordfreq's large_nl.msgpack.gz> <OpenTaal's wordlist.txt> <nld_sentences.tsv.bz2> <output> <text>...

Needs the msgpack package for Python. The list is https://github.com/OpenTaal/opentaal-wordlist, version 2.20.23, and the
sentences are described in sentences.py. The other texts, which are read like in build_context.py, only show how often a
word is written with a capital. The file in the app was made with both files of nl from FBK-MT/mosel.

wordfreq knows how common a word is, but it writes everything in lowercase, and it holds typos and foreign words. OpenTaal
knows what is spelled correctly, with all forms of a word. All of its words are kept, and the ones that wordfreq does not
have count as rare. Where a word exists with and without a capital, like "Jan" and "jan", the texts show how often people
write each of them. Words that only wordfreq knows are marked as unsure if they are common: they are not offered by
themselves, but not changed into something else.
The ones from rude_nl.txt are marked as rude: they are treated the same way as long as the user does not allow them.

The output is the same as the one of build_words_de.py, with one more line: "@" says what the engine has to know about the
language. Dutch writes nouns without a capital, and the networks for grammar and marks have not learned it.
"""
import math
import re
import sys
from collections import Counter
from itertools import islice
from pathlib import Path

import build_context
from build_words_de import by_frequency, count_pairs, read_lines

HERE = Path(__file__).parent
LETTERS = set("abcdefghijklmnopqrstuvwxyzáàäâãåçéèëêíìïîñóòöôõúùüûýÿ'")
WORD = re.compile(r"[^\W\d_]+(?:'[^\W\d_]+)*")
# other forms of a word have these, or none
ENDINGS = "e en er ers s t te ten de den n je jes st"
# what can be between two words that make a longer one, or nothing, as in "stadsbus" and "boekenkast"
JOINTS = "s en e n er"
TRAITS = "small-nouns no-grammar"
RAREST = 1.0
# the only word with one letter. The others are what is left of "'t", "'s", "'n", "'k", "'m" and "d'r"
ONE_LETTER, LEFT_OF_SHORT_FORMS = {"u"}, ("t", "s", "n", "k", "m", "d")
SHORT_FORM_FREQUENCY = 5.0
# sentences needed to go by them against the list, and how sure it is without them that a word has no capital
ENOUGH = 2
NO_CAPITAL = 0.97
RAREST_SPELLING = 0.02  # with less than this share, a word with its capital is a mistake or part of a name
# how many texts to read from each file, to see which words have a capital
TEXTS = 400_000
# what only wordfreq has: how common and how long it must be, and how much more common than such a word another one can be
# that differs in one letter. Beyond that, the word is probably a typo
UNLISTED_FREQUENCY = 3.0
UNLISTED_LENGTH = 3
TYPO_RATIO = 1.0
# sentences that have two words next to each other, to take them for a typo when the space is missing
COMMON_PAIR = 30
# Slurs against groups of people. They are listed as hidden, so that they are never offered, only left alone
SLURS = ("nikker nikkers neger negers negerin negerinnen negertje negertjes flikker flikkers zandneger zandnegers "
         "spleetoog spleetogen roetmop roetmoppen kaffer kaffers zigeuner zigeuners kutmarokkaan kutmarokkanen "
         "kankermarokkaan kankerturk kankerneger kankerjood kankerhomo jodenstreek nigger niggers nigga tranny").split()
# Forms of "verassen", to cremate, that nearly always are typos of "verrassen", to surprise. Hidden like the slurs
MISTAKES = "verassing verassingen verassend verassende".split()
# insults with a disease that whoever has it would rather not be offered
RUDE_STARTS = re.compile(r"(kanker|tering|tyfus|pleuris|klere)(lijer|hoer|hond|wijf|zooi|mongool|kop|kind)")


def one_change(word):
    """Everything that differs from `word` in one letter, or in the order of two."""
    for at in range(len(word) + 1):
        left, right = word[:at], word[at:]
        yield from (left + letter + right for letter in LETTERS)
        yield from (left + letter + right[1:] for letter in LETTERS if right)
        yield left + right[1:]
        yield left + right[1:2] + right[:1] + right[2:]


def is_typo(word, zipf, listed, pairs):
    """Whether `word` is far less common than one that looks almost the same, or is two words, like "ofzo"."""
    return (any(listed.get(other, 0) > zipf + TYPO_RATIO for other in one_change(word))
            or any(pairs[word[:at], word[at:]] >= COMMON_PAIR for at in range(2, len(word) - 1)))


def count_spellings(paths):
    """Counts words in texts, but not the ones that start a sentence or a quote, which always have a capital."""
    counts = Counter()
    for path in paths:
        for text in islice(build_context.read_text(path), TEXTS):
            counts.update(re.findall(r"(?<=[^\W\d_,] )[^\W\d_]+(?:'[^\W\d_]+)*(?![-./@:]\w)", text.replace("’", "'")))
    return counts


def spell(key, spellings, counts):
    """Returns how to write the word `key` and the share of each way, where `spellings` are the ones in OpenTaal's list."""
    # sorted, so that the same one wins every time if several are equally common
    capital = max((spelling for spelling in sorted(spellings) if spelling != key), key=lambda word: counts[word],
                  default=None)
    if capital is None:
        return {key: 1}
    # some names are ordinary words too, which the list does not always say
    if key not in spellings and not (counts[key] >= ENOUGH and counts[key] > counts[capital]):
        return {capital: 1}
    share = (counts[capital] + 1 - NO_CAPITAL) / (counts[capital] + counts[key] + 1)
    if share < RAREST_SPELLING or capital != key.capitalize() and share < 0.5:
        return {key: 1}  # a capital that is typed stays, so nothing is lost
    if share > 1 - RAREST_SPELLING:
        return {capital: 1}
    return {key: 1 - share, capital: share}


def main(frequencies, dictionary, sentences, output, *texts):
    common = {word: zipf for word, zipf in by_frequency(frequencies) if set(word) <= LETTERS and WORD.fullmatch(word)}
    counts = count_spellings([sentences, *texts])
    known = {}
    for line in Path(dictionary).read_text(encoding="utf-8").splitlines():
        if WORD.fullmatch(line) and set(line.lower()) <= LETTERS and (len(line) > 1 or line in ONE_LETTER):
            known.setdefault(line.lower(), set()).add(line)

    words = {}
    for key, spellings in known.items():
        zipf = common.get(key, RAREST)
        words |= {spelling: max(zipf + math.log10(share), 0) for spelling, share in spell(key, spellings, counts).items()}
    extra = ["Flickwort", *(word for line in read_lines(HERE / "extra_words_nl.txt") for word in line.split())]
    rude = [word for line in read_lines(HERE / "rude_nl.txt") for word in line.split()]
    listed = {word.lower() for word in words}
    # what the list has already is written the way the list says
    words |= {word: common.get(word.lower(), RAREST) for word in extra if word.lower() not in listed or word != word.lower()}
    respelled = {word.lower() for word in extra if word != word.lower()}
    for word in [word for word in words if word in respelled]:
        if word.lower() not in known:
            del words[word]
    words |= {word: common.get(word, RAREST) for word in rude if word not in words}
    rude = set(rude) | {word for word in words if RUDE_STARTS.match(word)}
    slurs = {word: common.get(word, RAREST) for word in SLURS}
    short = {word: SHORT_FORM_FREQUENCY for word in LEFT_OF_SHORT_FORMS}
    mistakes = {word: common.get(word, RAREST) for word in MISTAKES}
    never = slurs | short | mistakes
    replaced = never.keys() & listed
    words = {word: zipf for word, zipf in words.items() if word.lower() not in replaced}

    listed = {word.lower(): zipf for word, zipf in words.items()} | never
    pairs = count_pairs(sentences)
    unsure = {word: zipf for word, zipf in common.items()
              if word not in listed and zipf >= UNLISTED_FREQUENCY and len(word) >= UNLISTED_LENGTH
              and not is_typo(word, zipf, listed, pairs)}
    lines = [f"{word}\t{zipf:.2f}" + "\tunsure" * (word in unsure) + "\trude" * (word in rude) + "\thidden" * (word in never)
             + "\n" for word, zipf in sorted((words | unsure | never).items(), key=lambda item: (item[0].lower(), item[0]))]
    groups = read_lines(HERE / "confused_nl.txt")
    missing = [word for group in groups for word in group.split() if word != ">" and word.lower() not in listed]
    assert not missing, f"not in the word list: {missing}"
    rules = [f"~\t{ENDINGS}\n", f"+\t{JOINTS}\n", f"@\t{TRAITS}\n", *(f"=\t{group}\n" for group in groups),
             *(f"!\t{line}\n" for line in read_lines(HERE / "kept_nl.txt")),
             *(f"/\t{line}\n" for line in read_lines(HERE / "apart_nl.txt"))]
    Path(output).write_text("".join(lines + rules), encoding="utf-8", newline="\n")
    print(f"{len(lines)} words, {len(unsure)} of them unsure, {len(never)} hidden, {len(rude)} rude")


if __name__ == "__main__":
    main(*sys.argv[1:])
