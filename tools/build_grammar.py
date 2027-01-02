#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/grammar.bin, a small neural network that finds mistakes in the grammar of a sentence, and the
same for one more language in each grammar_<code>.bin.

usage: build_grammar.py [--teacher] <output> <millions> <codes> <forms> <mistakes>... <code>:<share>:<millions>:<text>...

The codes are "en,de", "es", "ru" or "af". There is one file with mistakes for each of them, and one with the forms of all German,
Spanish or Russian words. Afrikaans needs none, as grammar/choices.py makes them by rules.

The millions after the output are how many words and marks it learns from, with new mistakes each time. On a graphics card
that is about 500,000 each second, and far less without one. With --teacher, a network that is far larger and never leaves
the computer learns from half as many first. The one for the phone then learns from the right answers and from how likely
the large one finds all the others.

Needs numpy, torch and lemminflect, and pyarrow for .parquet files. The texts are read like in build_context.py: the share
says how much of what the network learns in a language is from that text, and the millions how many words of it are read.

The network learns from right sentences that this script puts mistakes into, see grammar/corrupt.py. How often people
make which mistake was counted in pairs of wrong and right sentences, see grammar/mistakes.py. In English, more mistakes
follow rules, such as "I look forward to meet you", see grammar/typical.py. In English and German, other mistakes are
real words that a slip of a finger makes of the right one, such as "gears" for "years". A part of what it learns are the
pairs themselves, see grammar/pairs.py.

grammar.bin was made with --teacher on a graphics card, in about seven hours with all that comes before. The teacher
learned from 1,200 million words and marks. The network for the phone learned from as many without it, and then went on with
2,400 million and what the teacher says. It is from:
- forms of German words: german-pos-dict 1.2.1 by LanguageTool, from Maven Central, turned into text by
  grammar/DumpForms.java
- mistakes_en: the first 1.6 GB of data.zip from liweili/c4_200m on Hugging Face, which has the pairs of C4_200M
- mistakes_de: train_combined.jsonl from culverscruple/falko_merlin_wiki on Hugging Face, with the pairs of Falko-MERLIN:
  sentences of people who learn German, and their corrections, put together by Boyd (2018)
- en:32:14:eng_sentences.tsv.bz2, and from Common Pile the first 600 MB of stackexchange-dolma-0000.json.gz (en:24:22) and
  the first 400 MB of stackexchange-dolma-0002.json.gz (en:13:12), both from common-pile/stackexchange_filtered, the first
  400 MB of youtube-commons-0000.json.gz from common-pile/youtube_filtered (en:14:12), and news-dolma-0000.json.gz from
  common-pile/news_filtered (en:17:12)
- de:42:14:deu_sentences.tsv.bz2, and from coral-nlp/german-commons German Political Speeches (de:17:10), Plenarprotokolle
  des Bundestages (de:10:14), part-0001.parquet of MOSEL (de:13:12), Wikivoyage (de:9:8) and Wikinews (de:9:8)

grammar_es.bin and grammar_ru.bin took an hour and a quarter each, with four layers and only the counts of the pairs, from:
- forms of Spanish words: spanish-pos-dict 2.5 by Softcatalà, from Maven Central, turned into text like the German one
- forms of Russian words: the dictionary of OpenCorpora in pymorphy3-dicts-ru, turned into text by grammar/dump_forms_ru.py
- mistakes_es: the pairs of COWS-L2H, essays of people who learn Spanish and their corrections, one {"src", "tgt"} per line
- mistakes_af: tools/grammar/mistakes_af.jsonl, which was written for this, as there are no such pairs for Afrikaans
- mistakes_ru: the same from alexanderpl/ru_gec_v1 on Hugging Face, without the sources that are only single words
- es:40:9:spa_sentences.tsv.bz2, and the Spanish Wikipedia (es:25:9) and captions (es:35:9) as open_texts.py writes them
- ru:45:9:rus_sentences.tsv.bz2, and the same in Russian (ru:25:9 and ru:30:9)

grammar_af.bin was made in the same way, from af:3:1:afr_sentences.tsv.bz2, and what open_texts.py takes from FineWeb-2, what
is told (af:47:14) and the news (af:28:9), and from the Afrikaans Wikipedia (af:22:7).

Sentences of Tatoeba whose number ends with 00 are left out, for tests.

Every word gets a row of the table, and one each for its first and its last three letters, so that the network can tell
something about words it does not know. Layers of attention let each place of the sentence look at all the others. Then it
says for each place which of the word's choices belongs there (grammar/choices.py), what is missing before it, and how far
it has to move.
"""
import multiprocessing
import random
import struct
import sys
import time
from pathlib import Path
from typing import NamedTuple

import numpy as np
import torch
import torch.nn.functional as F
from torch import nn

sys.path.insert(0, str(Path(__file__).parent / "grammar"))
import choices
import corrupt
import mistakes
import pairs
import tables
import texts
import typical
from pieces import FIRST_WORD, KINDS

MAGIC = b"FlkGra01"
# how many languages a file has room for. In the first one, commas are often up to the writer, and in the second one not.
ROOM = 2
COMMAS_ARE_CLEAR = {"de", "ru", "af"}


class Size(NamedTuple):
    """Numbers for each word and each place in the sentence, heads, inner width and layers."""
    word: int
    width: int
    heads: int
    inner: int
    layers: int


# The phone's work grows with the first one. The second one is for --teacher.
PHONE, TEACHER = Size(96, 256, 4, 640, 6), Size(192, 640, 10, 2048, 8)
# how much of what the phone's network learns is from the teacher
TAUGHT = 0.8
# how far apart two words can be for their distance to matter
REACH = 12
MOVES = 2 * corrupt.FARTHEST + 1
MOST_PAIRS = 2_500_000
# how many places are read at once, in sentences of about the same length
BATCH, LENGTHS = 32768, (8, 12, 16, 20, 26, 32, 40, 52)
LEARNING_RATE, TEACHER_RATE, WARM_UP = 3e-3, 1.2e-3, 1000
# the network that is kept is the mean of the last ones, and this is how much of it stays in each step
STAYS = 0.9995
# how many processes make mistakes
FEEDERS = 3
DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
ENGLISH_SHARE = 0.7
# how many sentences are picked because they have quotation marks, which are rare otherwise
QUOTED = {"en": 0.08, "de": 0.04, "es": 0.04, "ru": 0.04, "af": 0.04}
# how many sentences are from the pairs, and how many of these are read
PAIRED, MOST_LEARNED = {"en": 0.22, "de": 0.1}, 3_000_000
# how many of the other English sentences are picked because they have a place for a rare kind of mistake, how many are
# looked for of each kind, up to which length, and how many a kind needs to be picked as often as the others
PICKED, MOST_PLACES, LONGEST_PICKED, ENOUGH_PLACES = 0.3, 160_000, 30, 3000
# how many of the words that are right are asked about, because most of them are easy
ASKED = 0.35


def start_finding(*arguments):
    global shared
    shared = arguments


def find_places(start):
    vocabulary, corruptor, maker, step = shared
    found = {kind: [] for kind in typical.RARE}
    for sentence in range(start, len(corruptor.starts) - 1, step):
        first, end = corruptor.starts[sentence : sentence + 2]
        if end - first <= LONGEST_PICKED:
            for kind in maker.kinds_in(corruptor.numbers[first:end].tolist()):
                found[kind].append(sentence)
    return found


def places_of(vocabulary, corruptor, maker):
    """Returns the sentences that have a place for each rare kind of mistake."""
    step = 2 * multiprocessing.cpu_count()
    with multiprocessing.Pool(initializer=start_finding, initargs=(vocabulary, corruptor, maker, step)) as pool:
        parts = pool.map(find_places, range(0, step, 2))
    found = {kind: sum((part[kind] for part in parts), [])[:MOST_PLACES] for kind in typical.RARE}
    return {kind: sentences for kind, sentences in found.items() if sentences}


def make_batches(queue, vocabulary, corruptors, files, shares, learned, maker, places, seed):
    """Puts batches into the queue for ever."""
    torch.set_num_threads(1)
    rng, numbers = random.Random(seed), np.random.default_rng(seed)
    sentences, weights, quoted = {}, {}, {}
    for code, corruptor in corruptors.items():
        lengths = np.diff(corruptor.starts)
        sentences[code] = [np.flatnonzero(files[code] == file) for file in range(len(shares[code]))]
        # so that a file with long sentences does not count more
        weights[code] = [share / lengths[own].mean() for share, own in zip(shares[code], sentences[code])]
        quotes = np.flatnonzero(corruptor.numbers == corruptor.open)
        quoted[code] = np.unique(np.searchsorted(corruptor.starts, quotes, "right") - 1)
    kinds, often = list(places), [min(1, len(found) / ENOUGH_PLACES) for found in places.values()]
    waiting = {length: [] for length in LENGTHS}
    while True:
        code = next(iter(corruptors))
        if len(corruptors) > 1 and rng.random() >= ENGLISH_SHARE:
            code = "de"
        if rng.random() < PAIRED.get(code, 0):
            items = learned[code].pick(rng)
        elif code == "en" and rng.random() < PICKED:
            kind = rng.choices(kinds, often)[0]
            items = corruptors[code].corrupt(rng.choice(places[kind]), rng, maker, kind)
        else:
            picks_quoted = rng.random() < QUOTED[code] and len(quoted[code])
            own = quoted[code] if picks_quoted else rng.choices(sentences[code], weights[code])[0]
            items = corruptors[code].corrupt(int(own[rng.randrange(len(own))]), rng, maker if code == "en" else None)
        length = next((length for length in LENGTHS if len(items) <= length), None)
        if length is None:
            continue
        waiting[length].append((items, code))
        if len(waiting[length]) * length >= BATCH:
            queue.put(batch_of(waiting[length], length, vocabulary, corruptors, numbers))
            waiting[length] = []


def batch_of(sentences, length, vocabulary, corruptors, rng):
    shape = len(sentences), length
    words, cases, right, missing, moves = np.zeros((5, *shape), np.int64)
    is_there = np.zeros(shape, bool)
    for row, (items, _) in enumerate(sentences):
        count = len(items)
        words[row, :count], cases[row, :count], right[row, :count], missing[row, :count], moves[row, :count] = np.array(items).T
        is_there[row, :count] = True
    codes = list(corruptors)
    languages = np.array([codes.index(code) for _, code in sentences])
    all_choices = np.stack([corruptor.choices for corruptor in corruptors.values()])
    removable = np.stack([corruptor.removable for corruptor in corruptors.values()])
    has_choice = np.stack([corruptor.has_choice for corruptor in corruptors.values()])
    known = vocabulary.row[words]
    can_change = has_choice[languages[:, None], known] & (known > 0) & is_there
    rows, places = np.nonzero(can_change & ((right != corrupt.KEEP) | (rng.random(shape) < ASKED)))
    own, language, meant = known[rows, places], languages[rows], right[rows, places]
    offered = all_choices[language, own]
    target = np.where(meant == corrupt.KEEP, 0,
                      np.where(meant == corrupt.REMOVE, corrupt.CHOICES - 1, (offered == meant[:, None]).argmax(1)))
    weight = np.where(meant == corrupt.KEEP, 1 / ASKED, 1).astype(np.float32)
    ignored = lambda values: np.where(is_there, values, -1)
    arrays = (vocabulary.rows[words].astype(np.int64), cases, is_there, rows * length + places,
              vocabulary.rows[offered].astype(np.int64), offered > 0, removable[language, own], target, weight,
              ignored(missing), ignored(moves + corrupt.FARTHEST))
    return tuple(map(torch.from_numpy, arrays))


class Scale(nn.Module):
    """Brings all places to the same size."""

    def __init__(self, width):
        super().__init__()
        self.weight = nn.Parameter(torch.ones(width))

    def forward(self, x):
        return x * self.weight * torch.rsqrt(x.pow(2).mean(-1, keepdim=True) + 1e-6)


class Layer(nn.Module):
    def __init__(self, size):
        super().__init__()
        self.size, width = size, size.width
        self.scale, self.inner_scale = Scale(width), Scale(width)
        self.look = nn.Linear(width, 3 * width, bias=False)
        self.out = nn.Linear(width, width, bias=False)
        self.distances = nn.Parameter(torch.zeros(size.heads, 2 * REACH + 1))
        self.inner = nn.Linear(width, size.inner)
        self.result = nn.Linear(size.inner, width, bias=False)
        small = (2 * size.layers) ** -0.5
        for table, size in ((self.look, 1), (self.inner, 1.4), (self.out, small), (self.result, small)):
            nn.init.normal_(table.weight, std=size / table.in_features**0.5)
        nn.init.zeros_(self.inner.bias)

    def forward(self, x, distances, mask):
        rows, places, _ = x.shape
        parts = self.look(self.scale(x)).view(rows, places, 3, self.size.heads, -1)
        query, key, value = parts.permute(2, 0, 3, 1, 4)
        mask = (self.distances[:, distances] + mask).to(query.dtype)
        found = F.scaled_dot_product_attention(query, key, value, attn_mask=mask)
        x = x + self.out(found.transpose(1, 2).reshape(rows, places, -1))
        return x + self.result(F.relu(self.inner(self.inner_scale(x))))


class Network(nn.Module):
    def __init__(self, known, missing, size):
        super().__init__()
        self.size, width = size, size.width
        self.words, self.parts, self.cases = (nn.Embedding(rows, size.word) for rows in (known, 2 * corrupt.PARTS, 3))
        for table in (self.words, self.parts, self.cases):
            nn.init.normal_(table.weight, std=0.05)
        self.word_bias = nn.Embedding(known, 1)
        nn.init.zeros_(self.word_bias.weight)
        self.input, self.input_scale = nn.Linear(size.word, width, bias=False), Scale(width)
        self.layers = nn.ModuleList(Layer(size) for _ in range(size.layers))
        self.output_scale, self.choose = Scale(width), nn.Linear(width, size.word, bias=False)
        self.keep, self.insert, self.shift = (nn.Linear(width, results) for results in (2, missing, MOVES))
        for table in (self.keep, self.insert, self.shift):
            nn.init.zeros_(table.weight)
            nn.init.zeros_(table.bias)
        with torch.no_grad():  # at first, everything is right
            self.insert.bias[0] = self.shift.bias[corrupt.FARTHEST] = 5
            self.keep.bias[:] = torch.tensor([3.0, -3.0])

    def look_up(self, rows):
        return self.words(rows[..., 0]) + self.parts(rows[..., 1:]).sum(-2)

    def forward(self, rows, cases, is_there, asked, offered, is_offered, removable):
        places = torch.arange(rows.shape[1], device=rows.device)
        distances = (places[None] - places[:, None]).clamp(-REACH, REACH) + REACH
        mask = torch.where(is_there[:, None, None], 0.0, -1e9)
        x = self.input_scale(self.input(self.look_up(rows) + self.cases(cases)))
        for layer in self.layers:
            x = layer(x, distances, mask)
        x = self.output_scale(x)
        own = x.flatten(0, 1)[asked]
        keep = self.keep(own).float()
        scores = (self.look_up(offered) @ self.choose(own).float()[..., None])[..., 0] + self.word_bias(offered[..., 0])[..., 0]
        scores = torch.cat([scores[:, :1] + keep[:, :1], scores[:, 1:]], 1).masked_fill(~is_offered, -1e9)
        scores = torch.cat([scores, keep[:, 1:].masked_fill(~removable[:, None], -1e9)], 1)
        return scores, self.insert(x).float(), self.shift(x).float()


def differ(scores, taught):
    """How far the likelihoods from `scores` are from those of the teacher, for each row."""
    taught = taught.log_softmax(-1)
    return (taught.exp() * (taught - scores.log_softmax(-1))).sum(-1)


def train(network, queue, millions, highest_rate, teacher=None):
    tables = [network.words.weight, network.parts.weight, network.word_bias.weight]
    rest = [weight for weight in network.parameters() if all(weight is not table for table in tables)]
    groups = [{"params": tables, "weight_decay": 0}, {"params": rest, "weight_decay": 0.01}]
    optimizer = torch.optim.AdamW(groups, lr=highest_rate, betas=(0.9, 0.98), foreach=True)
    weights = [weight.data for weight in network.parameters()]
    mean = [weight.clone() for weight in weights]
    last, count, step, losses = time.time(), 0, 0, []
    while count < millions * 1e6:
        *inputs, target, weight, missing, moves = (part.to(DEVICE, non_blocking=True) for part in queue.get())
        step += 1
        rate = highest_rate * min(1, step / WARM_UP) * max(0.01, (1 + np.cos(np.pi * count / millions / 1e6)) / 2)
        for group in optimizer.param_groups:
            group["lr"] = rate
        is_there = inputs[2]
        places = is_there.sum()
        with torch.autocast(DEVICE, torch.bfloat16):
            scores, insert, shift = network(*inputs)
            if teacher:
                with torch.no_grad():
                    taught = teacher(*inputs)
        choice_loss = (F.cross_entropy(scores, target, reduction="none") * weight).sum() / places
        insert_loss = F.cross_entropy(insert.flatten(0, 1), missing.flatten(), ignore_index=-1)
        shift_loss = F.cross_entropy(shift.flatten(0, 1), moves.flatten(), ignore_index=-1)
        loss = choice_loss + insert_loss + shift_loss
        if teacher:
            differences = (differ(scores, taught[0]) * weight).sum() + sum(
                differ(own[is_there], other[is_there]).sum() for own, other in ((insert, taught[1]), (shift, taught[2])))
            loss = (1 - TAUGHT) * loss + TAUGHT * differences / places
        optimizer.zero_grad()
        loss.backward()
        nn.utils.clip_grad_norm_(network.parameters(), 1.0)
        optimizer.step()
        torch._foreach_lerp_(mean, weights, 1 - min(STAYS, 1 - 10 / (step + 10)))
        count += int(places)
        with torch.no_grad():
            wrong = target > 0
            found = (scores.argmax(1) == target)[wrong].float().mean()
            losses.append(torch.stack([choice_loss, insert_loss, shift_loss, found]))
        if time.time() - last > 60 or count >= millions * 1e6:
            last = time.time()
            print(f"{count / millions / 1e6:.1%}: losses {torch.stack(losses).nanmean(0).cpu().numpy().round(4)}", flush=True)
            losses = []
    for weight, value in zip(weights, mean):
        weight.copy_(value)


def write(path, network, vocabulary, corruptors):
    """Writes the file that grammar.rs reads. The rows of a table are stored as single bytes, each row with its scale."""
    weights = {name: value.detach().float().cpu().numpy() for name, value in network.named_parameters()}
    known = vocabulary.known
    words = vocabulary.words[FIRST_WORD:known]
    assert words == sorted(words, key=str.encode)
    text = "\n".join([*vocabulary.missing, *words]).encode()
    lists = [[[other for other in row[1:].tolist() if other] for row in corruptor.choices] for corruptor in corruptors.values()]
    removable = [corruptor.removable for corruptor in corruptors.values()]
    if len(lists) < ROOM:
        # nothing for the language that is not there
        at = 0 if COMMAS_ARE_CLEAR & corruptors.keys() else 1
        lists.insert(at, [[] for _ in range(known)])
        removable.insert(at, np.zeros(known))
    with open(path, "wb") as file:
        numbers = lambda values: file.write(np.asarray(values, "<u4").tobytes())
        floats = lambda values: file.write(tables.floats(values))
        table = lambda values: file.write(tables.rows(values))

        file.write(MAGIC)
        numbers([known, *network.size, corrupt.PARTS, len(vocabulary.missing)])
        numbers([sum(map(len, own)) for own in lists] + [len(text)])
        for name in ("words", "parts", "cases"):
            table(weights[f"{name}.weight"])
        floats(weights["word_bias.weight"][:, 0])
        table(weights["input.weight"].T)
        floats(weights["input_scale.weight"])
        for layer in range(network.size.layers):
            own = lambda name: weights[f"layers.{layer}.{name}"]
            table(own("look.weight").T)
            table(own("out.weight").T)
            for name in ("distances", "scale.weight", "inner_scale.weight"):
                floats(own(name))
            table(own("inner.weight").T)
            floats(own("inner.bias"))
            table(own("result.weight").T)
        floats(weights["output_scale.weight"])
        table(weights["choose.weight"].T)
        for name in ("keep", "insert", "shift"):
            table(weights[f"{name}.weight"].T)
            floats(weights[f"{name}.bias"])
        for own, can_go in zip(lists, removable):
            numbers(np.append(0, np.cumsum([len(row) for row in own])))
            numbers([other for row in own for other in row])
            file.write(can_go.astype(np.uint8).tobytes())
        # how much more likely each word is in the second language
        shares = []
        for corruptor in corruptors.values():
            counts = np.bincount(corruptor.numbers, minlength=known)[:known]
            shares.append(counts / counts.sum() + 2e-7)
        if len(shares) == ROOM:
            leaning = np.log(shares[1] / shares[0])
            leaning[:FIRST_WORD] = 0
        else:
            leaning = np.full(known, 1 if COMMAS_ARE_CLEAR & corruptors.keys() else -1)
        file.write(np.clip(np.rint(leaning * 10), -60, 60).astype(np.int8).tobytes())
        file.write(text)


def main():
    arguments = sys.argv[1:]
    has_teacher = "--teacher" in arguments
    output, millions, codes, all_forms, *rest = (argument for argument in arguments if argument != "--teacher")
    codes = codes.split(",")
    paths, rest = dict(zip(codes, rest)), rest[len(codes):]
    sources = {code: [] for code in codes}
    for argument in rest:
        code, share, words, path = argument.split(":", 3)
        sources[code].append((path, float(share), float(words) * 1e6))
    read, found, common, groups, counted, slips = {}, {}, {}, {}, {}, {}
    for code, path in paths.items():
        read[code] = texts.Texts([source[0] for source in sources[code]], [source[2] for source in sources[code]])
        counted[code] = mistakes.count(path, MOST_PAIRS)
        common[code], groups[code] = choices.read_words(code), choices.read_groups(code)
        found[code] = choices.choices(code, common[code], groups[code], counted[code][0], all_forms)
        slips[code] = choices.slips(code, common[code], found[code])
    all_choices = {code: {word: found[code].get(word, []) + slips[code].get(word, []) for word in found[code] | slips[code]} for code in codes}
    vocabulary = corrupt.Vocabulary(read, all_choices, common)
    corruptors = {code: corrupt.Corruptor(code, read[code], vocabulary, found[code], groups[code], *counted[code], slips[code])
                  for code in codes}
    learned = {code: pairs.Pairs(path, MOST_LEARNED, vocabulary, corruptors[code]) for code, path in paths.items() if code in PAIRED}
    maker, places = None, {}
    if "en" in codes:
        maker = typical.Typical(vocabulary, corruptors["en"], groups["en"])
        places = places_of(vocabulary, corruptors["en"], maker)
    files = {code: read[code].files for code in codes}
    shares = {code: [source[1] for source in sources[code]] for code in codes}
    del read

    torch.manual_seed(0)
    network, teacher = (Network(vocabulary.known, len(vocabulary.missing), size).to(DEVICE) for size in (PHONE, TEACHER))
    queue = multiprocessing.Queue(24)
    arguments = queue, vocabulary, corruptors, files, shares, learned, maker, places
    workers = [multiprocessing.Process(target=make_batches, args=(*arguments, seed), daemon=True) for seed in range(FEEDERS)]
    for worker in workers:
        worker.start()
    if has_teacher:
        train(teacher, queue, float(millions) / 2, TEACHER_RATE)
    train(network, queue, float(millions), LEARNING_RATE, teacher.eval().requires_grad_(False) if has_teacher else None)
    for worker in workers:
        worker.terminate()
    write(output, network, vocabulary, corruptors)


if __name__ == "__main__":
    main()
