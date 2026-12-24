#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/context_de.bin, which says how likely a word is after the one or two before it.

usage: build_context_de.py <words_de.txt> <deu_sentences.tsv.bz2> <output>

Needs numpy. The sentences are described in sentences_de.py.

This is a model of triples with Kneser-Ney smoothing: each count is lowered a little, and what that sets free goes to
the words that were not seen, by how likely they are after one word less. At the bottom is how common a word is by
itself. That comes from the word list, because a million sentences are too few to tell for rare words.

Words are counted in lowercase. Those that are written with and without a capital, like "Essen" and "essen", are counted
once more with their capital, so that context.rs can tell how likely it is.
"""
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np

import context_file
import sentences_de

# how often pairs and triples must be seen to be kept
FEWEST_PAIRS = 1
FEWEST_TRIPLES = 2
# These are in Tatoeba far more than anywhere else, mostly as an example for any name. They would be suggested far too often.
PLACEHOLDERS = {"tom", "toms", "maria", "marias", "mary", "marys", "sami", "elke", "johannes", "boston", "tatoeba",
                "esperanto"}
START = 0
UNKNOWN = -1
BITS = context_file.WORD_BITS


def read_words(path):
    """Returns the frequency of each word in lowercase, and of those with a capital that are also written without."""
    spellings = defaultdict(dict)
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        word, zipf, *_ = line.split("\t")
        if word != "=":
            spellings[sentences_de.key(word)][word] = 10 ** (float(zipf) - 9)
    words = {key: sum(found.values()) for key, found in spellings.items()}
    capitals = {word: share for key, found in spellings.items() if len(found) > 1
                for word, share in found.items() if word != key}
    return words, capitals


def read_sentences(path, listed):
    """Returns the words that are both in the sentences and in the list, how likely each is by itself, and two rows of
    numbers for all sentences: the words, and the same words with the capital they have."""
    frequencies, capitals = listed
    tokens = [(token and sentences_de.key(token), token) for sentence in sentences_de.read(path)
              for token in ("", *sentences_de.tokens(sentence))]
    found = {key for key, _ in tokens if key} - PLACEHOLDERS
    keys = [key for key in frequencies if key in found]
    with_capital = [word for word in capitals if sentences_de.key(word) in found]
    words = ["", *keys, *with_capital]
    alone = np.array([1.0, *(frequencies[key] for key in keys), *(capitals[word] for word in with_capital)])
    numbers = {word: index for index, word in enumerate(words) if word}

    row, written = [START], [UNKNOWN]
    for key, token in tokens:
        if key != "":
            # the first word of a sentence always has a capital
            has_choice = key and token != key and row[-1] != START
            written.append(numbers.get(token, UNKNOWN) if has_choice else UNKNOWN)
            row.append(numbers.get(key, UNKNOWN))
        elif row[-1] != START:
            row.append(START)
            written.append(UNKNOWN)
    return words, alone, 1 + len(keys), np.array(row), np.array(written)


def discounts(counts):
    """How much to take from what was seen once, twice, and more often, by Chen and Goodman."""
    one, two, three, four = (np.count_nonzero(counts == count) for count in (1, 2, 3, 4))
    share = one / (one + 2 * two)
    result = np.array([1 - 2 * share * two / one, 2 - 3 * share * three / two, 3 - 4 * share * four / three])
    assert (result > 0).all(), result
    return result[np.minimum(counts, 3) - 1]


def smooth(context, count, is_kept, is_repeated, contexts):
    """Returns the lowered share of each word in its context, and what each context has left for all other words.

    is_repeated: what counts another one again, only with its capital
    """
    totals = np.bincount(context, count * ~is_repeated, contexts)
    lowered = np.where(is_kept, count - discounts(count), 0) / totals[context]
    return lowered, 1 - np.bincount(context, lowered * ~is_repeated, contexts)


def find(sorted_keys, keys):
    """Returns where each of the keys is, and whether it is there."""
    at = np.minimum(np.searchsorted(sorted_keys, keys), len(sorted_keys) - 1)
    return at, sorted_keys[at] == keys


def cost(share):
    return -np.log(share)


def learn(row, written, alone, first_capital):
    """Returns the model as context_file.py takes it.

    alone: how likely each word is without a context. Those from `first_capital` on repeat others with their capital.
    """
    size = len(alone)
    unlisted = size  # stands for all words that are not listed, when they come last
    low = (1 << BITS) - 1

    # what comes before a sentence says nothing about it
    first = np.concatenate([[UNKNOWN], np.where(row[1:-1] == START, UNKNOWN, row[:-2])])
    second, word, written = row[:-1], row[1:], written[1:]
    follows = word != START
    has_capital = written != UNKNOWN
    word = np.where(word == UNKNOWN, unlisted, word)
    first = np.concatenate([first[follows], first[has_capital]])
    second = np.concatenate([second[follows], second[has_capital]])
    word = np.concatenate([word[follows], written[has_capital]])

    # Pairs matter when a triple was not seen. So what counts is how many different words they were seen after.
    known = second != UNKNOWN
    pair = second[known] << BITS | word[known]
    is_start = second[known] == START
    different = np.unique((first[known] + 1)[~is_start] << 2 * BITS | pair[~is_start]) & (1 << 2 * BITS) - 1
    pair, pair_count = np.unique(np.concatenate([different, pair[is_start]]), return_counts=True)

    known &= (first != UNKNOWN) & (second != START)
    contexts, context = np.unique(first[known] << BITS | second[known], return_inverse=True)
    triple, triple_count = np.unique(context << BITS | word[known], return_counts=True)
    context, third = triple >> BITS, triple & low

    keep_triple = (triple_count >= FEWEST_TRIPLES) & (third != unlisted)
    keep_pair = pair_count >= FEWEST_PAIRS
    keep_pair[find(pair, contexts[context[keep_triple]])[0]] = True
    keep_pair &= pair & low != unlisted

    alone = np.append(alone, 1)
    is_repeated = lambda word: (word >= first_capital) & (word != unlisted)
    pair_first, pair_word = pair >> BITS, pair & low
    lowered, word_left = smooth(pair_first, pair_count, keep_pair, is_repeated(pair_word), size)
    pair_share = lowered + word_left[pair_first] * alone[pair_word]

    lowered, left = smooth(context, triple_count, keep_triple, is_repeated(third), len(contexts))
    second = contexts[context] & low
    at, _ = find(pair, second << BITS | third)
    share = np.where(keep_pair[at], pair_share[at], word_left[second] * alone[third])
    triple_share = lowered + left[context] * share

    pair_left = np.ones(len(pair))
    at, is_there = find(pair, contexts)
    pair_left[at[is_there]] = left[is_there]

    context = contexts[context[keep_triple]]
    return (cost(word_left), (pair_first[keep_pair], pair_word[keep_pair], cost(pair_share[keep_pair]), cost(pair_left[keep_pair])),
            (context >> BITS, context & low, third[keep_triple], cost(triple_share[keep_triple])))


def main(words_path, sentences_path, output):
    words, alone, first_capital, row, written = read_sentences(sentences_path, read_words(words_path))
    assert len(words) < 1 << BITS
    print(f"{np.count_nonzero(row != START)} words in {np.count_nonzero(row == START)} sentences")
    word_left, pairs, triples = learn(row, written, alone, first_capital)
    context_file.write(output, words, word_left, pairs, triples)


if __name__ == "__main__":
    main(*sys.argv[1:])
