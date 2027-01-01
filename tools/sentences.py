# SPDX-License-Identifier: GPL-3.0-only
"""Reads the sentences that the German word list and the contexts are learned from.

They come from Tatoeba, where people write and translate everyday sentences:
https://downloads.tatoeba.org/exports/per_language/deu/deu_sentences.tsv.bz2 (or eng, nld, spa, rus, afr)
"""
import bz2
import re

# one sentence in this many is not learned from, so that it can be used to measure
HELD_OUT = 100
# The same rules as text.rs: words, other things made of letters and digits, and the ends of sentences.
TOKEN = re.compile(r"\w+(?:['’ʼ.@/:&][^\W_]\w*)*|[.!?…](?![^\W_])|\n")
WORD = re.compile(r"[^\W\d_]+(?:['’ʼ][^\W\d_]+)*")

# "Tom" is in very many sentences. In Russian it is written like the word for "that one" or "volume", so they would teach
# that the word is far more common than it is.
TOM = re.compile(r"\bТом(?:а|у|ом|е)?\b")


def read(path, held_out=False):
    """Yields the sentences, or those that are held out."""
    with bz2.open(path, "rt", encoding="utf-8", newline="\n") as file:
        for line in file:
            number, _, sentence = line.rstrip("\n").split("\t", 2)
            if (int(number) % HELD_OUT == 0) == held_out and not TOM.search(sentence):
                yield sentence


def tokens(text):
    """Yields each word as it is written, "" at the end of a sentence, and None for anything else."""
    for token in TOKEN.findall(text):
        if token[0].isalnum() or token[0] == "_":
            yield token.replace("’", "'").replace("ʼ", "'") if WORD.fullmatch(token) else None
        else:
            yield ""


def key(word):
    """The form of a word that is looked up. Russian is mostly written without the dots of "ё", and the apostrophe in front
    of the Afrikaans "'n" is not a part of it."""
    return word.lower().replace("ё", "е").lstrip("'")
