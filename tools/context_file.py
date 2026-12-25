# SPDX-License-Identifier: GPL-3.0-only
"""Writes the files that engine/flickwort-engine/src/context.rs reads. Used by the build_context scripts."""
import struct
from pathlib import Path

import numpy as np

MAGIC = b"TapCtx01"
# steps per natural logarithm in the output
STEPS = 16
WORD_BITS = 17
COST_BITS = 8
BACKOFF_BITS = 7


def quantize(costs, bits):
    return np.clip(np.rint(costs * STEPS), 0, (1 << bits) - 1).astype(np.int64)


def write(output, words, word_backoff, pairs, triples):
    """Writes a model. All costs are negative natural logarithms.

    words: the words, of which "" stands for the start of a sentence. The other arguments name them by index.
    word_backoff: for each word, the cost of falling back from it.
    pairs: arrays of first word, second word, cost, and the cost of falling back from the pair.
    triples: arrays of first word, second word, third word, and cost. Each needs the pair of its first two words.
    """
    # sorted, so that a word can be found without a table of its own
    order = sorted(range(len(words)), key=lambda index: words[index].encode())
    assert words[order[0]] == "" and len(order) < 1 << WORD_BITS
    new_id = np.empty(len(words), np.int64)
    new_id[order] = np.arange(len(order))

    before, word, cost, backoff = pairs
    key = new_id[before] << WORD_BITS | new_id[word]
    by_key = np.argsort(key)
    key, cost, backoff = key[by_key], cost[by_key], backoff[by_key]
    packed = (key & (1 << WORD_BITS) - 1) << COST_BITS | quantize(cost, COST_BITS)
    packed = packed << BACKOFF_BITS | quantize(backoff, BACKOFF_BITS)
    pair_starts = np.searchsorted(key >> WORD_BITS, np.arange(len(order) + 1))

    first, second, word, cost = triples
    context_key = new_id[first] << WORD_BITS | new_id[second]
    context = np.searchsorted(key, context_key)
    assert (key[np.minimum(context, len(key) - 1)] == context_key).all(), "a triple without its pair"
    word = new_id[word]
    by_context = np.lexsort((word, context))
    context, word, cost = context[by_context], word[by_context], cost[by_context]
    contexts, starts = np.unique(context, return_index=True)
    starts = np.append(starts, len(context))
    packed_triples = word << COST_BITS + BACKOFF_BITS | quantize(cost, COST_BITS)

    texts = "\n".join(words[index] for index in order).encode()
    with open(output, "wb") as out:
        out.write(MAGIC)
        out.write(struct.pack("<5I", len(order), len(texts), len(key), len(contexts), len(word)))
        for numbers in (pair_starts, packed, contexts, starts, packed_triples):
            out.write(numbers.astype("<u4").tobytes())
        out.write(quantize(word_backoff[order], COST_BITS).astype(np.uint8).tobytes())
        out.write(texts)
    print(f"{len(order)} words, {len(key)} pairs, {len(word)} triples after {len(contexts)} pairs, "
          f"{Path(output).stat().st_size / 1e6:.1f} MB")
