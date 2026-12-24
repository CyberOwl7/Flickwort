#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/context_en.bin, which says how likely a word is after the one or two before it.

usage: build_context.py <output>

The numbers come from the general US English language model that is part of PocketSphinx, made from everyday speech
(pip install pocketsphinx==5.1.1 numpy). Only the ones that help are kept, in the form that context.rs reads.
"""
import re
import struct
import sys
from pathlib import Path

import numpy as np
import pocketsphinx

import context_file

MODEL = Path(pocketsphinx.__file__).parent / "model/en-us/en-us.lm.bin"
# the model's numbers are logarithms to this base
UNIT = np.log(1.0001)


def read_model(path):
    """Reads the format of PocketSphinx's lm_trie.c. Words are listed by what is predicted, then by what is before."""
    data = path.read_bytes()
    header = b"Trie Language Model"
    assert data.startswith(header) and data[len(header)] == 3, "not a model of triples"
    at = len(header) + 1
    singles, pairs, triples = struct.unpack_from("<3I", data, at)
    at += 12 + 4
    # the values that the 16-bit numbers in pairs and triples stand for
    pair_values, backoff_values, triple_values = np.frombuffer(data, "<f4", 3 << 16, at).reshape(3, -1)
    at += 3 * 4 << 16
    single = np.frombuffer(data, [("cost", "<f4"), ("backoff", "<f4"), ("next", "<u4")], singles + 1, at)
    at += single.nbytes

    word_bits, next_bits = singles.bit_length(), triples.bit_length()
    pair_bits, triple_bits = word_bits + 32 + next_bits, word_bits + 16
    pair_size, triple_size = (((1 + count) * bits + 7) // 8 + 8
                              for count, bits in ((pairs, pair_bits), (triples, triple_bits)))
    pair_data = np.frombuffer(data, np.uint8, pair_size, at)
    at += pair_size
    triple_data = np.frombuffer(data, np.uint8, triple_size, at)
    at += triple_size
    length, = struct.unpack_from("<I", data, at)
    words = data[at + 4:at + 4 + length].decode().split("\0")[:-1]
    assert len(words) == singles and at + 4 + length == len(data)

    def field(source, count, size, offset, width):
        bit = np.arange(count, dtype=np.int64) * size + offset
        value = np.zeros(count, np.uint64)
        for byte in range(5):
            value |= source[(bit >> 3) + byte].astype(np.uint64) << np.uint64(8 * byte)
        return (value >> (bit & 7).astype(np.uint64) & np.uint64((1 << width) - 1)).astype(np.int64)

    pairs = int(single["next"][-1])  # a few less than the header says
    pair_before = field(pair_data, pairs, pair_bits, 0, word_bits)
    backoff = backoff_values[field(pair_data, pairs, pair_bits, word_bits, 16)]
    pair_cost = pair_values[field(pair_data, pairs, pair_bits, word_bits + 16, 16)]
    first_triple = field(pair_data, pairs + 1, pair_bits, word_bits + 32, next_bits)
    pair_word = np.repeat(np.arange(singles), np.diff(single["next"].astype(np.int64)))
    triple_first = field(triple_data, triples, triple_bits, 0, word_bits)
    triple_cost = triple_values[field(triple_data, triples, triple_bits, word_bits, 16)]
    triple_pair = np.repeat(np.arange(pairs), np.diff(first_triple))
    to_costs = lambda values: -values.astype(np.float64) * UNIT
    return (words, to_costs(single["backoff"][:-1]),
            (pair_before, pair_word, to_costs(pair_cost), to_costs(backoff)),
            (triple_first, pair_before[triple_pair], pair_word[triple_pair], to_costs(triple_cost)))


def main(output):
    words, word_backoff, pairs, triples = read_model(MODEL)
    kept = [index for index, word in enumerate(words) if word == "<s>" or re.fullmatch(r"[a-z]+('[a-z]*)*", word)]
    new_id = np.full(len(words), -1)
    new_id[kept] = np.arange(len(kept))
    start = new_id[words.index("<s>")]

    def keep(numbers, *costs):
        """Leaves out what has a word that is not kept, or the start of a sentence after a word."""
        numbers = [new_id[each] for each in numbers]
        use = np.logical_and.reduce([numbers[0] >= 0] + [(each >= 0) & (each != start) for each in numbers[1:]])
        return [each[use] for each in (*numbers, *costs)]

    before, word, cost, backoff = pairs
    first, second, third, triple_cost = triples
    context_file.write(output, ["" if words[index] == "<s>" else words[index] for index in kept], word_backoff[kept],
                       keep((before, word), cost, backoff), keep((first, second, third), triple_cost))


if __name__ == "__main__":
    main(*sys.argv[1:])
