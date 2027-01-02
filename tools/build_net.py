#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/net_<code>.bin, a small neural network that says how well a word fits the words around it.

usage: build_net.py <code> <words_<code>.txt> <confused_<code>.txt> <output> <text>...

Needs numpy, jax and optax, and pyarrow for .parquet files. It runs on the processor and takes about an hour with four
cores. The texts are read like in build_context.py. The files in the app are made from:
- English: eng_sentences.tsv.bz2, the first 250 MB of youtube-commons-0000.json.gz from common-pile/youtube_filtered,
  and every third day of chat that chat.py takes from common-pile/ubuntu_irc_filtered
- German: deu_sentences.tsv.bz2 and both files of the source MOSEL from coral-nlp/german-commons
- Dutch: nld_sentences.tsv.bz2, and from FBK-MT/mosel nl/ytc.tsv and the first 500 MB of nl/voxpopuli.tsv
- Spanish, Russian and Afrikaans: the same texts as for their contexts

The network sees up to eight words before a place and three behind it, as many as have been typed. Each word stands for
a row of numbers, and two layers turn those of the words around into one row that is compared with the row of each word
that could be there. It learns from the texts in two ways at once: to tell the word that was there from the words that
look alike or are mixed up with it, which is what correcting needs, and to tell it from common words in general, so that
its scores mean the same for every word. Now and then a word around is replaced by a look-alike, because what was typed
before can be wrong too.

Common words are learned from less often than rare ones. Their scores are corrected for that, so that they stay true.
"""
import sys
import struct
import time
from itertools import islice

import numpy as np

import build_context
import sentences
import tables

# how many words the network knows, how many numbers stand for each, and the size of the layers in between
WORDS, WIDTH, LAYER = 40_000, 128, 384
# words that were seen fewer times than this are not known
FEWEST = 5
# how many words it looks at before and behind
BEFORE, BEHIND = 8, 3
# how many look-alikes of each word it learns to tell apart
LOOK_ALIKES = 16
# how often a word around is replaced by a look-alike
SLIPS = 0.03
# how many of the words behind have been typed: none, one, two or three
TYPED_BEHIND = [0.1, 0.3, 0.3, 0.3]
# how common a word may be before it is learned from less often
COMMON = 1e-3
BATCH, STEPS, COMMON_WORDS = 2048, 24_000, 1024
LEARNING_RATE, WARM_UP = 2e-3, 500
START, UNKNOWN = 0, 1

# The keys of each language, with how many keys each row is indented.
ROWS = {"en": [("qwertyuiop", 0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
        "de": [("qwertzuiopü", 0), ("asdfghjklöä", 0), ("yxcvbnmß", 1.5)],
        "nl": [("qwertyuiop", 0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
        "es": [("qwertyuiop", 0), ("asdfghjklñ", 0), ("zxcvbnm", 1.5)],
        "af": [("qwertyuiop", 0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
        "ru": [("йцукенгшщзх", 0), ("фывапролджэ", 0), ("ячсмитьбю", 1)]}
# The same endings as in the word lists, and forms that people mix up, on top of confused_<code>.txt. Only for learning.
ENDINGS = {"en": ["", "s", "es", "ed", "d", "ing"], "de": ["", "e", "en", "er", "em", "es", "n", "t", "st", "te", "r", "m"],
           "nl": ["", "e", "en", "er", "s", "t", "te", "ten", "de", "den", "n", "je", "jes"],
           "es": ["", "s", "es", "a", "as", "o", "os", "e", "en", "an", "n", "r", "do", "da", "ndo", "ó", "é", "á"],
           "ru": ["", "а", "у", "ы", "е", "и", "ой", "ом", "ам", "ах", "о", "ов", "ю", "я", "ь", "л", "ла", "ло", "ли", "т",
                  "ть", "ет", "ит", "ый", "ая", "ое", "ые", "ого", "ую", "тся", "ться"],
           "af": ["", "e", "s", "te", "de", "er", "ste", "'s", "ie", "ies", "jie", "jies", "tjie", "tjies"]}
FORMS = {"en": ["have has had", "is are was were", "a an", "this these", "do does did", "go goes went", "me my",
                "send sent", "he his him", "she her", "they them their"],
         "de": ["bin bist ist", "den dem der die das", "ein eine einen einem einer", "mich mir", "dich dir",
                "hat habe haben hast", "ihn ihm", "und uns", "auf auch", "mit mir", "kein keine keinen",
                "sein seine seinen", "mein meine meinen"],
         "nl": ["ben bent is zijn", "de het een", "heb hebt heeft hebben", "me mij mijn", "je jij jou jouw", "ze zij",
                "we wij", "hem hen hun", "dit dat die deze", "en een", "kan kun kunt kunnen", "wil wilt willen",
                "zal zult zullen", "ga gaat gaan", "doe doet doen", "moet moeten", "was waren", "geen niet"],
         "af": ["is was het", "ek my myne", "jy jou joune julle", "hy hom sy", "sy haar", "ons ens", "hulle hul",
                "kan kon", "sal sou", "wil wou", "moet moes", "mag mog", "dit dis dat", "hierdie daardie", "en n een", "nie nee"],
         # the ones in confused_es.txt and confused_ru.txt are all there is
         "es": [], "ru": []}


def read(code, words_path, texts):
    """Returns the words of the texts as numbers, how much each counts, the known words and how often each was seen."""
    words, _, lowercase, row, _, weight = build_context.read_texts(texts, build_context.read_words(words_path))
    seen = np.bincount(row[row >= 0], minlength=lowercase)[:lowercase]
    seen[0] = 0
    order = np.argsort(-seen)[:WORDS - 2]
    order = order[seen[order] >= FEWEST]
    # the start of a sentence stays 0, and all other words are unknown
    number = np.full(len(words) + 1, UNKNOWN, np.int32)
    number[0] = START
    number[order] = np.arange(2, 2 + len(order))
    known = ["", "<unknown>"] + [words[index] for index in order]
    return number[row].astype(np.int32), weight, known, np.append([1, 1], seen[order]).astype(np.float64)


def neighbors(code):
    """The keys next to each key."""
    scale = 10 / max(len(keys) for keys, _ in ROWS[code])
    place = {key: ((column + indent) * scale, row) for row, (keys, indent) in enumerate(ROWS[code])
             for column, key in enumerate(keys)}
    return {key: [other for other in place if other != key and abs(place[key][0] - place[other][0]) <= 1.01
                  and abs(place[key][1] - place[other][1]) <= 1 and np.hypot(place[key][0] - place[other][0],
                                                                         place[key][1] - place[other][1]) < 1.2]
            for key in place}


def look_alikes(code, known, confused_path):
    """For each known word, the numbers of the known words that it can be mistaken for, most common first."""
    groups = FORMS[code] + [line.replace(" > ", " ").lower() for line in open(confused_path, encoding="utf-8")
                            if line[0] != "#"]
    near = neighbors(code)
    number = {word: index for index, word in enumerate(known)}
    found = [set() for _ in known]
    for index, word in enumerate(known[2:], 2):
        others = set()
        # a slip of one letter: a key next to it, one too few or too many, or two the wrong way round
        for at, letter in enumerate(word):
            others.update(word[:at] + other + word[at + 1:] for other in near.get(letter, []))
            others.add(word[:at] + word[at + 1:])
            others.add(word[:at] + letter + word[at:])
            if at + 1 < len(word):
                others.add(word[:at] + word[at + 1] + letter + word[at + 2:])
        others = {other for other in others if len(other) > 1}
        for ending in ENDINGS[code]:
            if word.endswith(ending) and len(word) - len(ending) >= 2:
                others.update(word[:len(word) - len(ending)] + other for other in ENDINGS[code])
        for group in groups:
            if word in group.split():
                others.update(group.split())
        for other in others - {word}:
            if other in number:
                found[index].add(number[other])
                found[number[other]].add(index)
    table = np.zeros((len(known), LOOK_ALIKES), np.int32)
    for index, others in enumerate(found):
        others = sorted(others)[:LOOK_ALIKES]
        table[index, :len(others)] = others
    return table


def train(words, weight, alike, seen):
    import jax
    import jax.numpy as jnp
    import optax

    count = len(alike)
    rng = np.random.default_rng(0)
    places = np.flatnonzero(words > UNKNOWN)
    share = seen / seen.sum()
    rate = np.minimum(1, (COMMON / np.maximum(share, 1e-12)) ** 0.5)
    log_rate = jnp.asarray(np.log(rate), jnp.float32)
    chance = rate[words[places]] * weight[places] / build_context.TATOEBA_WEIGHT
    drawn = seen ** 0.5
    drawn[:2] = 0
    drawn /= drawn.sum()
    log_drawn = jnp.asarray(np.log(np.maximum(COMMON_WORDS * drawn, 1e-30)), jnp.float32)

    def batches():
        while True:
            chosen = places[rng.random(len(places)) < chance]
            rng.shuffle(chosen)
            for start in range(0, len(chosen) - BATCH, BATCH):
                yield chosen[start:start + BATCH]

    def batch(at):
        around = np.zeros((BATCH, BEFORE + BEHIND), np.int32)
        ended = np.zeros(BATCH, bool)
        for step in range(1, BEFORE + 1):
            word = words[np.maximum(at - step, 0)]
            ended |= word == START
            around[:, BEFORE - step] = np.where(ended, START, word)
        ended[:] = False
        typed = rng.choice(len(TYPED_BEHIND), BATCH, p=TYPED_BEHIND)
        for step in range(1, BEHIND + 1):
            word = words[np.minimum(at + step, len(words) - 1)]
            ended |= word == START
            # one more number stands for a word that is not typed yet
            around[:, BEFORE + step - 1] = np.where(step > typed, count, np.where(ended, START, word))
        slip = alike[np.minimum(around, count - 1), rng.integers(0, LOOK_ALIKES, around.shape)]
        around = np.where((rng.random(around.shape) < SLIPS) & (slip > 0) & (around < count), slip, around)
        word = words[at]
        return around, np.concatenate([word[:, None], alike[word]], 1)

    def start(key):
        keys = jax.random.split(key, 6)
        layer = lambda key, rows, columns: jax.random.normal(key, (rows, columns)) / np.sqrt(rows)
        return dict(E=jax.random.normal(keys[0], (count + 1, WIDTH)) * 0.3,
                    b=jnp.asarray(np.log(share + (share == 0)), jnp.float32),
                    W1=layer(keys[1], (BEFORE + BEHIND) * WIDTH, LAYER) * 1.4, b1=jnp.zeros(LAYER),
                    W2=layer(keys[2], LAYER, LAYER) * 1.4, b2=jnp.zeros(LAYER), W3=layer(keys[3], LAYER, WIDTH))

    def place(net, around):
        rows = net["E"][around].reshape(around.shape[0], -1)
        first = jax.nn.relu(rows @ net["W1"] + net["b1"])
        return (first + jax.nn.relu(first @ net["W2"] + net["b2"])) @ net["W3"]

    def loss(net, around, candidates, common):
        at = place(net, around)
        scores = jnp.einsum("bd,bkd->bk", at, net["E"][candidates]) + net["b"][candidates] + log_rate[candidates]
        scores = jnp.where(candidates == 0, -1e9, scores)
        has = candidates[:, 1] > 0
        alikes = (-jax.nn.log_softmax(scores)[:, 0] * has).sum() / has.sum()
        right = scores[:, :1] - log_drawn[candidates[:, :1]]
        others = at @ net["E"][common].T + net["b"][common] + log_rate[common] - log_drawn[common]
        others = jnp.where(candidates[:, :1] == common[None], -1e9, others)
        general = -jax.nn.log_softmax(jnp.concatenate([right, others], 1))[:, 0].mean()
        return alikes + general, (alikes, ((scores.argmax(1) == 0) * has).sum() / has.sum())

    stream = batches()
    tests = [batch(at) for at in islice(stream, 8)]
    common = rng.choice(count, (512, COMMON_WORDS), p=drawn)
    net = start(jax.random.PRNGKey(0))
    optimizer = optax.inject_hyperparams(optax.adam)(learning_rate=LEARNING_RATE)
    state = optimizer.init(net)

    @jax.jit
    def step(net, state, around, candidates, common):
        (_, _), gradient = jax.value_and_grad(loss, has_aux=True)(net, around, candidates, common)
        updates, state = optimizer.update(gradient, state)
        return optax.apply_updates(net, updates), state

    measure = jax.jit(lambda net, around, candidates: loss(net, around, candidates, jnp.arange(2, 10))[1])
    began = last = time.time()
    for number, at in enumerate(islice(stream, STEPS)):
        progress = number / STEPS
        state.hyperparams["learning_rate"] = jnp.asarray(
            LEARNING_RATE * min(1, (number + 1) / WARM_UP) * (1 - progress) + 1e-5)
        net, state = step(net, state, *batch(at), common[number % len(common)])
        if time.time() - last > 60 or number == STEPS - 1:
            last = time.time()
            loss_now, right = np.mean([[float(value) for value in measure(net, *test)] for test in tests], 0)
            print(f"{progress:.0%} after {last - began:.0f} s: {loss_now:.3f}, {right:.1%} of look-alikes told apart",
                  flush=True)
    return {name: np.asarray(value, np.float32) for name, value in net.items()}


def write(output, net, known):
    """Writes the file that net.rs reads. The rows are stored as single bytes, each row with its own scale."""
    count = len(known)
    # sorted, so that net.rs can find words
    order = sorted((index for index in range(count) if index != UNKNOWN), key=lambda index: known[index].encode())
    rows = np.concatenate([net["E"][order], net["E"][UNKNOWN:UNKNOWN + 1], net["E"][count:count + 1]])
    bias = net["b"][order].copy()
    bias[0] = -30  # the start of a sentence is never the word in question
    text = "\n".join(known[index] for index in order).encode()

    with open(output, "wb") as file:
        file.write(b"TapNet01")
        file.write(struct.pack("<6I", len(order), WIDTH, LAYER, BEFORE, BEHIND, len(text)))
        for matrix in (rows, net["W1"], net["W2"], net["W3"]):
            file.write(tables.rows(matrix))
        for vector in (bias, net["b1"], net["b2"]):
            file.write(tables.floats(vector))
        file.write(text)


def main(code, words_path, confused_path, output, *texts):
    words, weight, known, seen = read(code, words_path, texts)
    print(f"{len(words)} words, {len(known)} known")
    alike = look_alikes(code, known, confused_path)
    write(output, train(words, weight, alike, seen), known)


if __name__ == "__main__":
    main(*sys.argv[1:])
