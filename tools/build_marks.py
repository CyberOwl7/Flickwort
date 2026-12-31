#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/marks.bin, a small neural network that says whether a sentence is a question.

usage: build_marks.py <output> <text>...

Needs numpy, jax and optax, and pyarrow for .parquet files. The texts are read like in build_context.py. The file in the
app is made from both languages at once, so that it also knows sentences that mix them:
- eng_sentences.tsv.bz2 and deu_sentences.tsv.bz2
- the first 120 MB of youtube-commons-0000.json.gz from common-pile/youtube_filtered
- chat that chat.py takes from ubuntu-chat-dolma-0000.json.gz of common-pile/ubuntu_irc_filtered
- part-0001.parquet of the source MOSEL from coral-nlp/german-commons
Spanish and Russian have files of their own, which belong to their downloads:
- marks_es.bin: spa_sentences.tsv.bz2, captions that open_texts.py takes from espnet/yodas, and es/ytc.tsv from
  FBK-MT/mosel
- marks_ru.bin: rus_sentences.tsv.bz2, and captions from espnet/yodas

The network reads a sentence word by word, and remembers what matters in one row of numbers (a gated recurrent unit). It
has no word list. Each word and its last letters stand for rows in one table, by their hash, so that it can also make
something of words that it has never seen, like "kommst" from "-st".

It does not tell where an exclamation mark belongs. That was tried, but the mark depends on the mood and not on the words:
at most three of four were right. Sentences with one count as no question.

People leave out commas, apostrophes and the marks between short sentences when they chat. So these are taken out of many
of the sentences it learns from.
"""
import itertools
import re
import struct
import sys
import time

import numpy as np

import build_context
import sentences

# how many rows the table has, how many numbers a row has, and how many the network remembers
ROWS, WIDTH, MEMORY = 1 << 15, 32, 96
# how many words before the end it reads
LONGEST = 32
MARKS = ".?!"
QUESTION = MARKS.index("?")
# the first rows of the table are not for words
PADDING, COMMA, NUMBER, FIRST_WORD = 0, 1, 2, 3
# the most sentences to take from one file, so that none outweighs the others
MOST = 1_600_000
BATCH, STEPS = 512, 12_000
LEARNING_RATE, WARM_UP = 3e-3, 300
# how often something is left out: all commas, all apostrophes, and the mark after the sentence before
NO_COMMAS, NO_APOSTROPHES, NO_MARK_BEFORE = 0.6, 0.15, 0.2
# how often a sentence with each mark is learned from. Questions are rarer in the texts, but matter as much.
SHARES = [0.55, 0.35, 0.1]
# how often a name from the examples of Tatoeba is replaced by any other word
OTHER_NAME = 0.8
PIECE = re.compile(r"[^\W_]+(?:['’ʼ.@/:&][^\W_]+)*|[.!?…]+(?![^\W_])|[,\n]")
WORD = re.compile(r"[^\W\d_]+(?:'[^\W\d_]+)*")


def hash_of(text):
    """FNV-1a, the same as in marks.rs."""
    value = 0x811C9DC5
    for byte in text.encode():
        value = (value ^ byte) * 0x01000193 & 0xFFFFFFFF
    return FIRST_WORD + (value ^ value >> 15) % (ROWS - FIRST_WORD)


def rows_of(word):
    """The two rows of a word: one for itself, and one for its end."""
    return hash_of(word), hash_of("-" + word[-3:])


class Numbers:
    """Remembers the rows of all words, and of the same ones without apostrophes."""

    def __init__(self):
        self.of, self.rows = {}, [(0, 0), (COMMA, COMMA), (NUMBER, NUMBER)]
        self.bare = [0, 1, 2]
        self.names = []

    def __call__(self, word):
        number = self.of.get(word)
        if number is None:
            number = self.of[word] = len(self.rows)
            self.rows.append(rows_of(word))
            self.bare.append(number)
            if word in build_context.PLACEHOLDERS:
                self.names.append(number)
            if "'" in word:
                self.bare[number] = self(word.replace("'", ""))
        return number


def read(path, numbers):
    """Returns the sentences of a file that end with a mark, one after the other: their words, where each starts, and
    their marks."""
    words, starts, marks = [], [0], []
    texts = sentences.read(path) if path.endswith(".tsv.bz2") else build_context.read_text(path)
    for text in texts:
        begin = len(words)
        for piece in PIECE.findall(text):
            if piece == ",":
                words.append(COMMA)
            elif piece[0].isalnum():
                word = sentences.key(piece).replace("’", "'").replace("ʼ", "'")
                words.append(numbers(word) if WORD.fullmatch(word) else NUMBER)
            else:
                mark = "?" if "?" in piece else piece
                # "..." and lines without a mark say nothing
                if mark[0] in MARKS and (len(mark) == 1 or mark[0] == "!") and len(words) > begin:
                    starts.append(len(words))
                    marks.append(MARKS.index(mark[0]))
                else:
                    del words[begin:]
                begin = len(words)
        del words[begin:]
        if len(marks) >= MOST:
            break
    return np.array(words, np.int32), np.array(starts, np.int64), np.array(marks, np.int32)


class Batches:
    def __init__(self, files, numbers):
        self.files, self.rng = files, np.random.default_rng(0)
        self.rows, self.bare = np.array(numbers.rows, np.int32), np.array(numbers.bare, np.int32)
        self.is_name = np.zeros(len(self.rows), bool)
        self.is_name[numbers.names] = True
        # the sentences with each mark in each file, and how often to take one from there
        self.places = [[np.flatnonzero(file[2] == mark) for file in files] for mark in range(len(MARKS))]
        sizes = np.sqrt([[len(found) for found in places] for places in self.places])
        self.share = (sizes / sizes.sum(1, keepdims=True) * np.array(SHARES)[:, None]).ravel()

    def sentence(self, mark, file):
        words, starts, _ = self.files[file]
        rng = self.rng
        at = rng.choice(self.places[mark][file])
        begin = starts[at]
        if at > 0 and rng.random() < NO_MARK_BEFORE:
            begin = starts[at - 1]
        found = words[begin:starts[at + 1]]
        if rng.random() < NO_COMMAS:
            found = found[found != COMMA]
        if rng.random() < NO_APOSTROPHES:
            found = self.bare[found]
        found = found[-LONGEST:]
        names = self.is_name[found]
        if names.any() and rng.random() < OTHER_NAME:
            found = np.where(names, rng.integers(FIRST_WORD, len(self.rows)), found)
        return found

    def __call__(self):
        found = np.zeros((BATCH, LONGEST), np.int32)
        marks, files = np.divmod(self.rng.choice(len(self.share), BATCH, p=self.share), len(self.files))
        for index, (mark, file) in enumerate(zip(marks, files)):
            words = self.sentence(mark, file)
            # at the end, so that the last word is always in the same place
            found[index, LONGEST - len(words):] = words
        return self.rows[found], (marks == QUESTION).astype(np.float32)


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
                    bias=jnp.zeros(3 * MEMORY), out=layer(keys[3], MEMORY, 1)[:, 0], out_bias=jnp.zeros(1))

    def scores(net, rows):
        words = net["table"][rows].reshape(*rows.shape[:2], -1) @ net["inputs"] + net["bias"]
        there = (rows[:, :, 0] != PADDING)[..., None]

        def read(memory, word):
            values, there = word
            old = memory @ net["memory"]
            update = jax.nn.sigmoid(values[:, :MEMORY] + old[:, :MEMORY])
            reset = jax.nn.sigmoid(values[:, MEMORY:2 * MEMORY] + old[:, MEMORY:2 * MEMORY])
            new = jnp.tanh(values[:, 2 * MEMORY:] + reset * old[:, 2 * MEMORY:])
            return jnp.where(there, memory + update * (new - memory), memory), None

        memory, _ = jax.lax.scan(read, jnp.zeros((len(rows), MEMORY)), (words.swapaxes(0, 1), there.swapaxes(0, 1)))
        return memory @ net["out"] + net["out_bias"]

    def loss(net, rows, are_questions):
        return optax.sigmoid_binary_cross_entropy(scores(net, rows), are_questions).mean()

    net = start(jax.random.PRNGKey(0))
    rate = optax.warmup_cosine_decay_schedule(0, LEARNING_RATE, WARM_UP, STEPS, LEARNING_RATE / 100)
    optimizer = optax.chain(optax.clip_by_global_norm(1.0), optax.adam(rate))
    state = optimizer.init(net)

    @jax.jit
    def step(net, state, rows, are_questions):
        value, gradient = jax.value_and_grad(loss)(net, rows, are_questions)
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


def write(output, net):
    """Writes the file that marks.rs reads. The rows are stored as single bytes, each row with its own scale."""
    with open(output, "wb") as file:
        file.write(b"FlkMrk01")
        file.write(struct.pack("<3I", ROWS, WIDTH, MEMORY))
        for name in ("table", "inputs", "memory"):
            matrix = net[name]
            scale = np.abs(matrix).max(1) / 127
            scale[scale == 0] = 1
            file.write(scale.astype("<f4").tobytes())
            file.write(np.rint(matrix / scale[:, None]).astype(np.int8).tobytes())
        for name in ("bias", "out", "out_bias"):
            file.write(net[name].astype("<f4").tobytes())


def main(output, *paths):
    numbers = Numbers()
    files = []
    for path in paths:
        files.append(read(path, numbers))
        shares = np.bincount(files[-1][2], minlength=len(MARKS)) / len(files[-1][2])
        print(f"{path}: {len(files[-1][2])} sentences,", ", ".join(f"{a} {b:.1%}" for a, b in zip(MARKS, shares)), flush=True)
    write(output, train(Batches(files, numbers)))


if __name__ == "__main__":
    main(*sys.argv[1:])
