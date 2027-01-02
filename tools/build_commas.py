#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/commas.bin, a small neural network that says where a comma is missing.

usage: build_commas.py <output> <share>:<text>...

Needs numpy, jax and optax, and pyarrow for .parquet files. The texts are read like in build_context.py. The share says
how much of what the network learns from is from that text. The file in the app is made from:
- 30:deu_sentences.tsv.bz2
- 25: German Political Speeches and 10: Plenarprotokolle des Bundestages, both from coral-nlp/german-commons. They are
  spoken, but written down by people who know where the commas belong
- 5: part-0001.parquet of the source MOSEL from coral-nlp/german-commons
- 15:eng_sentences.tsv.bz2
- 15: the first 120 MB of youtube-commons-0000.json.gz from common-pile/youtube_filtered
The others have files of their own, made of their sentences from Tatoeba, and of what open_texts.py takes from Wikipedia,
from the captions in espnet/yodas and from FineWeb-2:
- commas_es.bin: 35:spa_sentences.tsv.bz2, 35: Wikipedia and 30: captions
- commas_ru.bin: 40:rus_sentences.tsv.bz2, 35: Wikipedia and 25: captions
- commas_af.bin, for Afrikaans: 5:afr_sentences.tsv.bz2, 50: news and 20: what is told from FineWeb-2, and 25: Wikipedia

The network is the one of build_marks.py, but it says something after every word: whether there should be a comma before
that word, before the one before it, and so on. The later it is, the more it knows about what follows the comma. Where
there is a comma already, it is not asked.
"""
import itertools
import re
import struct
import sys
import time
from pathlib import Path

import numpy as np

import build_context
import build_marks
import sentences
import tables

ROWS, WIDTH, MEMORY = 1 << 16, 32, 160
# how many of the last words it may put a comma before
LOOKS = 4
# the first rows of the table are not for words
COMMA, NUMBER, FIRST_WORD = build_marks.COMMA, build_marks.NUMBER, build_marks.FIRST_WORD
# the most words to take from one file
MOST = 12_000_000
LONGEST = 48
# how many words are read at once: rows of sentences in a row
BATCH, LENGTH, STEPS = 128, 64, 14_000
LEARNING_RATE, WARM_UP = 3e-3, 300
# How often a sentence has none of its commas, how often each of the others has one, how often apostrophes are missing,
# and how often the mark after the sentence before is
NO_COMMAS, KEPT_COMMA, NO_APOSTROPHES, NO_MARK_BEFORE = 0.5, 0.6, 0.15, 0.15
# how often a name from the examples of Tatoeba is replaced by any other word
OTHER_NAME = 0.8
PIECE = re.compile(r"[^\W_]+(?:['’ʼ.@/:&][^\W_]+)*|[.!?…]+(?![^\W_])|\n")
APOSTROPHES = ("'", "’", "‘", "`", "´")
# before a word: nothing, a comma, or something else that no comma is missing next to
CLEAN, HAS_COMMA, OTHER = 0, 1, 2


def hash_of(text):
    """FNV-1a, the same as in recurrent.rs."""
    value = 0x811C9DC5
    for byte in text.encode():
        value = (value ^ byte) * 0x01000193 & 0xFFFFFFFF
    return FIRST_WORD + (value ^ value >> 15) % (ROWS - FIRST_WORD)


class Numbers(build_marks.Numbers):
    def __call__(self, word):
        number = self.of.get(word)
        if number is None:
            number = super().__call__(word)
            self.rows[number] = hash_of(word), hash_of("-" + word[-3:])
        return number


def read(path, numbers):
    """Returns the sentences of a file that end with a mark, one after the other: their words, what is before each, and
    where each sentence starts."""
    words, gaps, starts = [], [], [0]
    for text in build_context.read_text(path):
        begin, end, is_whole = len(words), 0, True
        for match in PIECE.finditer(text):
            piece, between = match[0], text[end:match.start()]
            if piece[0].isalnum():
                # the apostrophe of the Afrikaans "'n", which has no capital
                is_article = between.endswith(APOSTROPHES) and piece == "n"
                between = between[:-1] if is_article else between
                if len(words) == begin:
                    # speech recognition cuts texts anywhere
                    is_whole = not piece[0].islower() or is_article
                    gaps.append(OTHER)
                else:
                    rest = between.strip()
                    gaps.append(CLEAN if not rest and between else HAS_COMMA if rest == "," and between[-1:] == " " else OTHER)
                word = sentences.key(piece).replace("’", "'").replace("ʼ", "'")
                # the old spelling comes with the old rules for commas
                is_whole &= word != "daß"
                words.append(numbers(word) if build_marks.WORD.fullmatch(word) else NUMBER)
            else:
                if is_whole and piece[0] in ".!?" and 1 < len(words) - begin <= LONGEST:
                    starts.append(len(words))
                else:
                    del words[begin:], gaps[begin:]
                begin, is_whole = len(words), True
            end = match.end()
        del words[begin:], gaps[begin:]
        if len(words) >= MOST:
            break
    return np.array(words, np.int32), np.array(gaps, np.int8), np.array(starts, np.int64)


class Batches:
    def __init__(self, files, shares, numbers):
        self.files, self.rng = files, np.random.default_rng(0)
        self.shares = np.array(shares) / sum(shares)
        self.rows, self.bare = np.array(numbers.rows, np.int32), np.array(numbers.bare, np.int32)
        self.is_name = np.zeros(len(self.rows), bool)
        self.is_name[numbers.names] = True
        # so that a file with long sentences does not count more
        lengths = np.array([len(words) / (len(starts) - 1) for words, _, starts in files])
        self.shares = self.shares / lengths / (self.shares / lengths).sum()

    def sentence(self, file):
        """Returns the words of a sentence with some of its commas, and what is before the last words at each of them:
        1 for a missing comma, 0 for nothing, and -1 where nobody asks."""
        words, gaps, starts = self.files[file]
        rng = self.rng
        at = rng.integers(len(starts) - 1)
        first = begin = starts[at]
        if at > 0 and rng.random() < NO_MARK_BEFORE:
            begin = starts[at - 1]
        found, before = words[begin:starts[at + 1]], gaps[begin:starts[at + 1]].copy()
        if begin != first:
            before[first - begin] = CLEAN
        names = self.is_name[found]
        if names.any() and rng.random() < OTHER_NAME:
            found = np.where(names, rng.integers(FIRST_WORD, len(self.rows)), found)
        if rng.random() < NO_APOSTROPHES:
            found = self.bare[found]
        is_kept = before == HAS_COMMA
        is_kept &= False if rng.random() < NO_COMMAS else rng.random(len(found)) < KEPT_COMMA
        answers = np.where(before == HAS_COMMA, 1, np.where(before == CLEAN, 0, -1))
        answers[is_kept] = -1
        answers[0] = -1
        places = np.arange(len(found)) + np.cumsum(is_kept)
        result = np.full(places[-1] + 1, COMMA, np.int32)
        result[places] = found
        looks = np.full((len(result), LOOKS), -1, np.int8)
        for look in range(min(LOOKS, len(found))):
            looks[places[look:], look] = answers[:len(found) - look]
        return result, looks

    def __call__(self):
        words, looks, begins, size = [], [], [], 0
        while size < BATCH * LENGTH:
            for file in self.rng.choice(len(self.files), 64, p=self.shares):
                found, answers = self.sentence(file)
                words.append(found)
                looks.append(answers)
                begins.append(size)
                size += len(found)
        size = BATCH * LENGTH
        begin = np.zeros(sum(map(len, words)), bool)
        begin[begins] = True
        words, looks = np.concatenate(words)[:size], np.concatenate(looks)[:size].reshape(BATCH, LENGTH, LOOKS)
        begin = begin[:size].reshape(BATCH, LENGTH)
        # the start of a sentence that is cut in two is in another row
        looks = np.where(np.cumsum(begin, 1)[..., None] > 0, looks, -1)
        return self.rows[words].reshape(BATCH, LENGTH, 2), begin, looks


def train(batches):
    import jax
    import jax.numpy as jnp
    import optax

    def start(key):
        keys = jax.random.split(key, 4)
        inputs, layer = 2 * WIDTH, lambda key, *size: jax.random.normal(key, size) / np.sqrt(size[0])
        return dict(table=jax.random.normal(keys[0], (ROWS, WIDTH)) * 0.1,
                    # what to forget, what to look at, and what to remember instead
                    inputs=layer(keys[1], inputs, 3 * MEMORY), memory=layer(keys[2], MEMORY, 3 * MEMORY),
                    bias=jnp.zeros(3 * MEMORY), out=layer(keys[3], MEMORY, LOOKS), out_bias=jnp.full(LOOKS, -2.0))

    def scores(net, rows, begins):
        words = net["table"][rows].reshape(*rows.shape[:2], -1) @ net["inputs"] + net["bias"]

        def read(memory, word):
            values, begins = word
            memory = jnp.where(begins[:, None], 0, memory)
            old = memory @ net["memory"]
            update = jax.nn.sigmoid(values[:, :MEMORY] + old[:, :MEMORY])
            reset = jax.nn.sigmoid(values[:, MEMORY:2 * MEMORY] + old[:, MEMORY:2 * MEMORY])
            new = jnp.tanh(values[:, 2 * MEMORY:] + reset * old[:, 2 * MEMORY:])
            memory = memory + update * (new - memory)
            return memory, memory

        _, memories = jax.lax.scan(read, jnp.zeros((len(rows), MEMORY)), (words.swapaxes(0, 1), begins.T))
        return memories.swapaxes(0, 1) @ net["out"] + net["out_bias"]

    def loss(net, rows, begins, looks):
        each = optax.sigmoid_binary_cross_entropy(scores(net, rows, begins), looks == 1)
        return (each * (looks >= 0)).sum() / (looks >= 0).sum()

    net = start(jax.random.PRNGKey(0))
    rate = optax.warmup_cosine_decay_schedule(0, LEARNING_RATE, WARM_UP, STEPS, LEARNING_RATE / 100)
    optimizer = optax.chain(optax.clip_by_global_norm(1.0), optax.adam(rate))
    state = optimizer.init(net)

    @jax.jit
    def step(net, state, *batch):
        value, gradient = jax.value_and_grad(loss)(net, *batch)
        updates, state = optimizer.update(gradient, state)
        return optax.apply_updates(net, updates), state, value

    began, last, values = time.time(), time.time(), []
    for number in itertools.count(1):
        net, state, value = step(net, state, *batches())
        values.append(value)
        if time.time() - last > 30 or number == STEPS:
            last = time.time()
            print(f"{number / STEPS:.0%} after {last - began:.0f} s: {np.mean(values):.4f}", flush=True)
            values = []
        if number == STEPS:
            return {name: np.asarray(value, np.float32) for name, value in net.items()}


# Texts from the web often lack commas, so what they teach is too careful. This is added to what the network says, by the end
# of the file's name.
MISSING = {"_af": 0.8}


def write(output, net):
    """Writes the file that commas.rs reads. The rows of a table are stored as single bytes, each row with its
    own scale."""
    with open(output, "wb") as file:
        file.write(b"FlkCom01")
        file.write(struct.pack("<4I", ROWS, WIDTH, MEMORY, LOOKS))
        for name in ("table", "inputs", "memory", "bias", "out", "out_bias"):
            file.write(tables.floats(net[name]) if net[name].ndim == 1 else tables.rows(net[name]))


def main(output, *texts):
    numbers = Numbers()
    files, shares = [], []
    for text in texts:
        share, path = text.split(":", 1)
        shares.append(float(share))
        files.append(read(path, numbers))
        words, gaps, starts = files[-1]
        print(f"{path}: {len(words)} words in {len(starts) - 1} sentences, "
              f"{np.mean(gaps == HAS_COMMA):.1%} after a comma", flush=True)
    net = train(Batches(files, shares, numbers))
    net["out_bias"] = net["out_bias"] + MISSING.get(Path(output).stem[-3:], 0)
    write(output, net)


if __name__ == "__main__":
    main(*sys.argv[1:])
