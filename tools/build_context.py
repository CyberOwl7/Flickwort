#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/context_<code>.bin, which says how likely a word is after the one or two before it.

usage: build_context.py [--gain <least gain>] <words_<code>.txt> <output> <text>...

Needs numpy, and pyarrow for .parquet files. The texts can be:
- sentences from Tatoeba (.tsv.bz2), see sentences.py. They are short, everyday and written with care, so they count more
- lines of JSON with a "text" (.json.gz), such as the transcripts of common-pile/youtube_filtered. A file may be cut off
- tables with a "text" (.parquet), such as the transcripts in coral-nlp/german-commons
- transcripts of FBK-MT/mosel (.tsv), in a folder with the code of their language. A file may be cut off

The files in the app are made from:
- English, with --gain 48: eng_sentences.tsv.bz2, the first 250 MB of youtube-commons-0000.json.gz from
  common-pile/youtube_filtered, and the chat messages that chat.py takes from common-pile/ubuntu_irc_filtered
- German, with --gain 24: deu_sentences.tsv.bz2 and both files of the source MOSEL from coral-nlp/german-commons
- Dutch, with --gain 6: nld_sentences.tsv.bz2, and from FBK-MT/mosel nl/ytc.tsv and the first 500 MB of nl/voxpopuli.tsv
- Spanish, with --gain 12: spa_sentences.tsv.bz2, es/ytc.tsv from FBK-MT/mosel, and what open_texts.py makes of the
  captions from espnet/yodas (both files) and of Wikipedia
- Russian, with --gain 6: rus_sentences.tsv.bz2, and the same from espnet/yodas and Wikipedia
- Afrikaans, with --gain 12: afr_sentences.tsv.bz2, and what open_texts.py takes from FineWeb-2 (all that is told, and 25
  million words of news) and from Wikipedia

net_<code>.bin, which sees more of the sentence, does most of the work now, so the files are kept small with --gain.

This is a model of triples with Kneser-Ney smoothing: each count is lowered a little, and what that sets free goes to
the words that were not seen, by how likely they are after one word less. At the bottom is how common a word is by
itself. That comes from the word list, because the texts are too few to tell for rare words. Pairs and triples that say
almost the same as the rest of the model are left out.

Words are counted in lowercase. Those that are written with and without a capital, like "Essen" and "essen", are counted
once more with their capital, so that context.rs can tell how likely it is.
"""
import gzip
import json
import sys
from collections import defaultdict
from itertools import batched
from multiprocessing import Pool
from pathlib import Path

import numpy as np

import context_file
import sentences

# how many times each sentence from Tatoeba counts
TATOEBA_WEIGHT = 3
# How often pairs and triples must be seen to be kept, and how much they must change: the logarithm of how much more
# likely they make a word, times how often it was seen. Triples need twice the gain of pairs.
FEWEST_PAIRS, FEWEST_TRIPLES = 2, 3
LEAST_GAIN = 6.0
# These are in Tatoeba far more than anywhere else, mostly as an example for any name. They would be suggested far too often.
PLACEHOLDERS = {"tom", "toms", "tom's", "maria", "marias", "maria's", "mary", "marys", "mary's", "sami", "sami's",
                "layla", "ziri", "yanni", "elke", "johannes", "boston", "tatoeba", "esperanto", "мэри", "эсперанто", "татоэба"}
# the ones that are ordinary words in a language, as "elke" is "each" in Dutch, where the list has them in lowercase
ORDINARY = {"elke"}
START = 0
UNKNOWN = -1
BITS = context_file.WORD_BITS
# how many words to count at a time, because of the memory
CHUNK = 20_000_000
LOW = (1 << BITS) - 1


def read_words(path):
    """Returns the frequency of each word in lowercase, of those with a capital that are also written without, and which
    word is meant when one is written without its apostrophe."""
    spellings, hidden = defaultdict(dict), set()
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        word, zipf, *rest = line.split("\t")
        if word not in "=~!+/@":
            spellings[sentences.key(word)][word] = 10 ** (float(zipf) - 9)
            if rest == ["hidden"]:
                hidden.add(sentences.key(word))
    words = {key: sum(found.values()) for key, found in spellings.items()
             if key not in PLACEHOLDERS or key in ORDINARY and key in found}
    # whether a word is written with "ё" says nothing about its sentence
    capitals = {word: share for key, found in spellings.items() if len(found) > 1
                for word, share in found.items() if word != key and "ё" not in word.lower()}
    # chat often has "dont" and "im", which would teach that they fit as well as "don't" and "i'm"
    meant = {}
    for key in words:
        bare = key.replace("'", "")
        if bare != key and (bare not in words or bare in hidden and words[bare] < words[key]):
            meant[bare] = key
    return words, capitals, meant


def read_text(path):
    """Yields texts from a file."""
    if path.endswith(".tsv.bz2"):
        yield from sentences.read(path)
    elif path.endswith(".json.gz"):
        with gzip.open(path, "rt", encoding="utf-8") as file:
            try:
                for line in file:
                    yield json.loads(line)["text"]
            except (EOFError, json.JSONDecodeError):
                pass  # the file is only a part
    elif path.endswith(".tsv"):
        with open(path, encoding="utf-8", errors="replace", newline="\n") as file:
            place = {name: index for index, name in enumerate(next(file).rstrip("\n").split("\t"))}
            for line in file:
                row = line.rstrip("\n").split("\t")
                # speech recognition took some for another language, and made some up
                if (len(row) == len(place) and row[place["lid"]] == Path(path).parent.name
                        and not any(row[index] == "True" for name, index in place.items() if name.startswith("hall_"))):
                    yield row[place["text"]]
    else:
        import pyarrow.parquet
        for batch in pyarrow.parquet.ParquetFile(path).iter_batches(columns=["text"]):
            yield from batch["text"].to_pylist()


def start_worker(words, meant):
    global numbers
    numbers = {word: index for index, word in enumerate(words) if word}
    numbers.update((bare, numbers[key]) for bare, key in meant.items())


def number_texts(texts):
    """Returns two rows of numbers: the words, and the same words with the capital they have."""
    row, written = [START], [UNKNOWN]
    article = numbers.get("n", UNKNOWN)
    for text in texts:
        last_sentence, begin = None, len(row)
        for token in (*sentences.tokens(text), ""):
            if token != "":
                key = token and sentences.key(token)
                # the first word of a sentence always has a capital, or the one after the Afrikaans "'n"
                is_first = row[-1] == START or row[-2:] == [START, article]
                has_choice = key and token != key and not is_first
                written.append(numbers.get(token, UNKNOWN) if has_choice else UNKNOWN)
                row.append(numbers.get(key, UNKNOWN))
            elif row[-1] != START:
                sentence = row[begin:]
                if sentence == last_sentence:  # speech recognition sometimes gets stuck
                    del row[begin:], written[begin:]
                    continue
                last_sentence = sentence
                row.append(START)
                written.append(UNKNOWN)
                begin = len(row)
    return np.array(row[1:], np.int32), np.array(written[1:], np.int32)


def read_texts(paths, listed):
    """Returns the words that are both in the texts and in the list, how likely each is by itself, how many of them are
    in lowercase, and the two rows of numbers for all texts, with how much each word counts."""
    frequencies, capitals, meant = listed
    words = ["", *frequencies, *capitals]
    first_capital = 1 + len(frequencies)
    parts = [(np.array([START]), np.array([UNKNOWN]), 1)]
    with Pool(initializer=start_worker, initargs=(words, meant)) as pool:
        for path in paths:
            is_tatoeba = path.endswith(".tsv.bz2")
            batches = batched(read_text(path), 20000 if is_tatoeba else 200)
            for row, written in pool.imap(number_texts, batches):
                parts.append((row, written, TATOEBA_WEIGHT if is_tatoeba else 1))
    row = np.concatenate([part[0] for part in parts])
    written = np.concatenate([part[1] for part in parts])
    weight = np.concatenate([np.full(len(part[0]), part[2], np.int8) for part in parts])
    del parts

    # only words that were seen get a number, and if there are too many, the ones that were seen most
    seen = np.bincount(row[row > START], minlength=first_capital)[:first_capital]
    fewest = max(1, np.sort(seen)[::-1][min(LOW - 1 - len(capitals), len(seen) - 1)] + 1)
    keeps = np.append(seen >= fewest, np.zeros(len(capitals), bool))
    keeps[START] = True
    number_of = {word: index for index, word in enumerate(words[:first_capital])}
    for index, word in enumerate(words[first_capital:], first_capital):
        keeps[index] = keeps[number_of[sentences.key(word)]] if sentences.key(word) in number_of else False
    new_number = np.append(np.where(keeps, np.cumsum(keeps) - 1, UNKNOWN), UNKNOWN).astype(np.int32)
    alone = np.array([1.0, *frequencies.values(), *capitals.values()])[keeps]
    kept = [word for word, keep in zip(words, keeps) if keep]
    return kept, alone, int(np.count_nonzero(keeps[:first_capital])), new_number[row], new_number[written], weight


def discounts(counts):
    """How much to take from what was seen once, twice, and more often, by Chen and Goodman."""
    one, two, three, four = (np.count_nonzero(counts == count) for count in (1, 2, 3, 4))
    share = one / (one + 2 * two)
    result = np.array([1 - 2 * share * two / one, 2 - 3 * share * three / two, 3 - 4 * share * four / three])
    assert (result > 0).all(), result
    return result


def smooth(context, count, taken, is_kept, is_repeated, contexts):
    """Returns the lowered share of each word in its context, and what each context has left for all other words.

    taken: how much to lower the counts that are 1, 2, and more
    is_repeated: what counts another one again, only with its capital
    """
    totals = np.bincount(context, count * ~is_repeated, contexts)
    lowered = np.where(is_kept, count - taken[np.minimum(count, 3) - 1], 0) / np.maximum(totals, 1)[context]
    return lowered, 1 - np.bincount(context, lowered * ~is_repeated, contexts)


def find(sorted_keys, keys):
    """Returns where each of the keys is, and whether it is there."""
    at = np.minimum(np.searchsorted(sorted_keys, keys), len(sorted_keys) - 1)
    return at, sorted_keys[at] == keys


def merge(keys, counts, weights):
    """Returns the different keys, sorted, and the sums of their counts and weights."""
    order = np.argsort(keys)
    keys = keys[order]
    starts = np.flatnonzero(np.append(True, keys[1:] != keys[:-1]))
    add = lambda values: np.add.reduceat(values[order], starts, dtype=np.int32)
    return keys[starts], add(counts), add(weights)


def count_triples(row, written, weight, unlisted):
    """Counts each word with the two before it. Returns the three as one number, how often each is there, and how much
    that counts. A word before that is not known, or that does not matter, is `unlisted` too."""
    parts = []
    for start in range(1, len(row), CHUNK):
        chunk = slice(start, start + CHUNK)
        word, capital, second = row[chunk], written[chunk], row[start - 1:start - 1 + CHUNK][:len(row[chunk])]
        first = np.concatenate([row[max(start - 2, 0):start - 2 + CHUNK]] if start > 1 else [[UNKNOWN], row[:CHUNK - 1]])[:len(word)]
        # what comes before a sentence says nothing about it
        first = np.where(second == START, UNKNOWN, first)
        follows, has_capital = (word != START) & (second != UNKNOWN), (capital != UNKNOWN) & (second != UNKNOWN)
        number = lambda numbers: np.where(numbers == UNKNOWN, unlisted, numbers).astype(np.int64)
        before = number(first) << 2 * BITS | number(second) << BITS
        keys = np.concatenate([(before | number(word))[follows], (before | number(capital))[has_capital]])
        weights = np.concatenate([weight[chunk][follows], weight[chunk][has_capital]])
        parts.append(merge(keys, np.ones(len(keys), np.int8), weights))
    return merge(*(np.concatenate(each) for each in zip(*parts)))


def cost(share):
    return -np.log(share)


def learn(row, written, weight, alone, first_capital, least_gain):
    """Returns the model as context_file.py takes it.

    alone: how likely each word is without a context. Those from `first_capital` on repeat others with their capital.
    """
    size = len(alone)
    unlisted = size  # stands for all words that are not listed, when they come last
    assert unlisted <= LOW

    keys, times, triple_count = count_triples(row, written, weight, unlisted)
    is_repeated = lambda word: (word >= first_capital) & (word != unlisted)
    alone = np.append(alone, 1)

    # Pairs matter when a triple was not seen. So what counts is how many different words they were seen after.
    is_start = keys >> BITS & LOW == START
    seen_after = np.where(is_start, times, 1)
    pair, pair_count, _ = merge(keys & (1 << 2 * BITS) - 1, seen_after, seen_after)
    pair_first, pair_word = pair >> BITS, pair & LOW

    known = (keys >> 2 * BITS != unlisted) & ~is_start
    keys, times, triple_count = keys[known], times[known], triple_count[known]
    contexts, context = np.unique(keys >> BITS, return_inverse=True)
    second, third = keys >> BITS & LOW, keys & LOW
    triple_taken, pair_taken = discounts(times), discounts(pair_count)
    triple_pair, _ = find(pair, second << BITS | third)

    def shares(keep_pair, keep_triple):
        lowered, word_left = smooth(pair_first, pair_count, pair_taken, keep_pair, is_repeated(pair_word), size)
        pair_share = lowered + word_left[pair_first] * alone[pair_word]
        lowered, left = smooth(context, triple_count, triple_taken, keep_triple, is_repeated(third), len(contexts))
        fallback = np.where(keep_pair[triple_pair], pair_share[triple_pair], word_left[second] * alone[third])
        return pair_share, word_left, lowered + left[context] * fallback, left, fallback

    # First everything, to see what matters. A pair that starts triples is needed for them.
    keep_pair, keep_triple = pair_word != unlisted, third != unlisted
    pair_share, word_left, triple_share, left, fallback = shares(keep_pair, keep_triple)
    keep_triple &= (times >= FEWEST_TRIPLES) & (triple_count * np.abs(np.log(triple_share / (left[context] * fallback))) >= 2 * least_gain)
    gain = pair_count * np.abs(np.log(pair_share / (word_left[pair_first] * alone[pair_word])))
    keep_pair &= (pair_count >= FEWEST_PAIRS) & (gain >= least_gain)
    keep_pair[find(pair, contexts[context[keep_triple]])[0]] = True
    keep_pair &= pair_word != unlisted
    pair_share, word_left, triple_share, left, _ = shares(keep_pair, keep_triple)

    pair_left = np.ones(len(pair))
    at, is_there = find(pair, contexts)
    pair_left[at[is_there]] = left[is_there]

    context = contexts[context[keep_triple]]
    return (cost(word_left), (pair_first[keep_pair], pair_word[keep_pair], cost(pair_share[keep_pair]), cost(pair_left[keep_pair])),
            (context >> BITS, context & LOW, third[keep_triple], cost(triple_share[keep_triple])))


def main(*arguments):
    least_gain = LEAST_GAIN
    if arguments[0] == "--gain":
        least_gain, arguments = float(arguments[1]), arguments[2:]
    words_path, output, *texts = arguments
    words, alone, first_capital, row, written, weight = read_texts(texts, read_words(words_path))
    print(f"{np.count_nonzero(row != START)} words in {np.count_nonzero(row == START)} sentences")
    word_left, pairs, triples = learn(row, written, weight, alone, first_capital, least_gain)
    context_file.write(output, words, word_left, pairs, triples)


if __name__ == "__main__":
    main(*sys.argv[1:])
