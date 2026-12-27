#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/glide.bin, a small neural network that says which keys a gliding finger meant, and when.

usage: build_glide.py prepare <output.npz> <layouts> <input.jsonl> [--language en] [--not-language de]
                              [--part 0/2] [--without <input.jsonl>]...
       build_glide.py train <output.bin> <input.npz>... [--check <input.npz>] [--minutes 100]

Needs numpy and torch. The recordings are https://huggingface.co/datasets/futo-org/swipe.futo.org (MIT license), and
<layouts> is a folder with the files of swipe-5/layouts there. The file in the app learned from train.jsonl, swipe-4,
one half of the people of swipe-3 (--part 0/2) and all of swipe-5 that is not German. The people in swipe-2, in the
German part of swipe-5 and in the other half of swipe-3 are left out everywhere (--without), because gliding is tuned
and tested with them. It is what the network was after 35 of 100 minutes with four cores, in the first pass over the
recordings: after that it only got better with the glides that it learned from.

The network goes along the path and only sees how the finger moves, not where on the keyboard it is. For each point it
says how likely every place around the finger is the key that was meant there, or that none was. So it does not care
which letter is where, and learns nothing about words: that is left to the word lists. It works for any layout and any
language, although most of the recordings are English. It is trained to make the sum of all ways to pass the letters of
the word in their order as likely as possible (connectionist temporal classification).

The recordings are also mirrored, stretched and played backwards, so that no direction is special.
"""
import argparse
import json
import math
import multiprocessing
import pathlib
import struct
import time
import zlib

import numpy as np

# These have to be the same in glide_net.rs.
POINTS_PER_KEY, MORE_POINTS, FEWEST, MOST = 2.5, 6, 12, 160
PLACES = [-2.0, -1.0, 0.0, 1.0, 2.0]
INPUTS = 5
WIDTH, HIDDEN, KERNEL = 96, 192, 7
DILATIONS = [1, 2, 4, 8, 1, 2]
MAGIC = b"TapGld01"

FAILED = 100_000  # the collection's mark for swipes that did not work
PLAIN = str.maketrans("äöüßéèêëàâáíîïóôúùûçñąćęłńśźż", "aouseeeeaaaiiioouuucnacelnszz")
LONGEST_WORD = 40


def read_layouts(folder):
    """The letters of each layout and their places in keys."""
    layouts = {}
    for path in pathlib.Path(folder).glob("*.json"):
        keys = json.loads(path.read_text(encoding="utf-8"))["keys"]
        width, height = 2 * keys[0]["rx"], 2 * keys[0]["ry"]
        places = {key["letter"]: (key["cx"] / width, key["cy"] / height) for key in keys if key["letter"]}
        layouts[path.stem] = (1 / width, 1 / height, places)
    return layouts


def points_along(x, y, t, by_time=True):
    """Points along a path, evenly spaced in the average of time and distance, so that there are some where the finger
    is slow and some where it is fast. Returns x, y and the share of the time that has passed."""
    distance = np.append(0, np.cumsum(np.hypot(np.diff(x), np.diff(y))))
    length = distance[-1]
    count = int(np.clip(math.ceil(length * POINTS_PER_KEY) + MORE_POINTS, FEWEST, MOST))
    share = distance / length
    passed = t / t[-1] if by_time and t[-1] > 0 else share
    place = (share + passed) / 2
    at = np.linspace(0, 1, count)
    return np.stack([np.interp(at, place, x), np.interp(at, place, y), np.interp(at, place, passed)], 1)


def read_swipe(line):
    try:
        swipe = json.loads(line)
    except json.JSONDecodeError:
        return None
    if swipe.get("dual_finger") or (swipe.get("distance") or 0) >= FAILED:
        return None
    language = swipe.get("language", "en")
    if settings.language and language != settings.language or language == settings.not_language:
        return None
    if zlib.crc32(swipe["session"].encode()) % settings.parts != settings.part or swipe["session"] in without:
        return None
    layout = layouts.get(swipe.get("layout", "qwerty"))
    if not layout or not swipe.get("word"):
        return None
    columns, rows, places = layout
    keys = []
    for letter in swipe["word"].lower():
        place = places.get(letter) or places.get(letter.translate(PLAIN))
        if place is None:
            if letter.isalnum():
                return None
            continue
        if not keys or keys[-1] != place:  # the same key twice looks like once
            keys.append(place)
    if not 2 <= len(keys) <= LONGEST_WORD:
        return None
    x, y, t = (np.array([point[name] for point in swipe["data"]], np.float64) for name in "xyt")
    if len(x) < 3 or not np.isfinite(x + y + t).all():
        return None
    t = np.maximum.accumulate(t - t[0])
    x, y = x * columns, y * rows
    length = np.hypot(np.diff(x), np.diff(y)).sum()
    if not 0.3 < length < 100:
        return None
    # keyboards that send no times must work too
    points = points_along(x, y, t, by_time=zlib.crc32(line[:60].encode()) % 10 != 0)
    if len(points) < len(keys):
        return None
    all_keys = sorted(set(places.values()))
    number = {place: index for index, place in enumerate(all_keys)}
    return points.astype(np.float32), np.array([number[key] for key in keys], np.uint8), swipe.get("layout", "qwerty")


def prepare(args):
    global settings, layouts, without
    settings, layouts, without = args, read_layouts(args.layouts), set()
    settings.part, settings.parts = map(int, args.part.split("/"))
    for path in args.without:
        with open(path, encoding="utf-8") as source:
            without |= {json.loads(line)["session"] for line in source if line.endswith("\n")}
    with open(args.input, encoding="utf-8") as source, multiprocessing.Pool() as pool:
        swipes = [swipe for swipe in pool.imap(read_swipe, source, chunksize=500) if swipe]
    names = sorted(layouts)
    np.savez(args.output, points=np.concatenate([swipe[0] for swipe in swipes]),
             lengths=np.array([len(swipe[0]) for swipe in swipes]), words=np.concatenate([swipe[1] for swipe in swipes]),
             word_lengths=np.array([len(swipe[1]) for swipe in swipes]),
             layouts=np.array([names.index(swipe[2]) for swipe in swipes]), names=np.array(names),
             **{f"keys_{name}": np.array(sorted(set(layouts[name][2].values())), np.float32) for name in names})
    print(f"{len(swipes)} swipes")


class Recordings:
    def __init__(self, path):
        data = np.load(path)
        self.points, self.words = data["points"], data["words"].astype(np.int64)
        self.lengths, self.word_lengths = data["lengths"], data["word_lengths"]
        self.starts = np.append(0, np.cumsum(self.lengths))
        self.word_starts = np.append(0, np.cumsum(self.word_lengths))
        self.keys = [data[f"keys_{name}"] for name in data["names"]]
        self.layouts = data["layouts"]

    def batches(self, size, random=None):
        """Swipes of about the same length together, in random order."""
        order = np.argsort(self.lengths + (random.uniform(0, 4, len(self.lengths)) if random else 0), kind="stable")
        # as many points in each, so that long ones don't take much longer
        parts, start = [], 0
        while start < len(order):
            count = max(8, int(size * 40 / self.lengths[order[start]]))
            parts.append(order[start:start + count])
            start += count
        return [parts[index] for index in random.permutation(len(parts))] if random else parts

    def batch(self, which, random=None):
        """Points, how many, keys and whether each is real, letters and how many. `random` changes the swipes."""
        longest, most_keys = self.lengths[which].max(), max(len(self.keys[self.layouts[index]]) for index in which)
        points = np.zeros((len(which), longest, 3), np.float32)
        keys, real = np.zeros((len(which), most_keys, 2), np.float32), np.zeros((len(which), most_keys), bool)
        words = np.zeros((len(which), self.word_lengths[which].max()), np.int64)
        for row, index in enumerate(which):
            path = self.points[self.starts[index]:self.starts[index + 1]]
            word = self.words[self.word_starts[index]:self.word_starts[index + 1]]
            places = self.keys[self.layouts[index]]
            if random:
                if random.random() < 0.1:
                    path, word = path[::-1] * [1, 1, -1] + [0, 0, 1], word[::-1]
                scale = random.uniform(0.85, 1.15, 2) * random.choice([-1, 1], 2)
                path, places = path * np.append(scale, 1), places * scale
            points[row, :len(path)], points[row, len(path):] = path, path[-1]
            keys[row, :len(places)], real[row, :len(places)] = places, True
            words[row, :len(word)] = word
        return points, self.lengths[which], keys, real, words, self.word_lengths[which]


def inputs_of(points, lengths):
    """What the network sees of each point: where the finger came from and goes to, and how long it took."""
    import torch
    step = torch.zeros_like(points)
    step[:, 1:] = points[:, 1:] - points[:, :-1]
    after = torch.zeros_like(points)
    after[:, :-1] = step[:, 1:]
    time_share = (step[..., 2:] + after[..., 2:]) / 2 * (lengths[:, None, None] - 1)
    return torch.cat([step[..., :2], after[..., :2], time_share - 1], 2) * 2


def places_of(points, keys):
    """How each key lies around the finger, as numbers that a place can be described with."""
    import torch
    away = keys[:, None] - points[:, :, None, :2]
    x, y = away[..., 0], away[..., 1]
    grid = [torch.exp(-((x - a) ** 2 + (y - b) ** 2) / 1.0) for b in PLACES for a in PLACES]
    return torch.stack([x, y, x * x / 4, y * y / 4, x * y / 4, *grid], -1)


def make_network():
    import torch
    from torch import nn

    class Block(nn.Module):
        def __init__(self, dilation):
            super().__init__()
            self.along = nn.Conv1d(WIDTH, WIDTH, KERNEL, padding=dilation * (KERNEL // 2), dilation=dilation, groups=WIDTH)
            self.norm = nn.LayerNorm(WIDTH)
            self.wide = nn.Linear(WIDTH, 2 * HIDDEN)
            self.back = nn.Linear(HIDDEN, WIDTH)

        def forward(self, x, mask):
            y = self.along((x * mask).transpose(1, 2)).transpose(1, 2)
            a, b = self.wide(self.norm(y)).chunk(2, 2)
            return x + self.back(a * torch.sigmoid(b))

    class Network(nn.Module):
        def __init__(self):
            super().__init__()
            self.start = nn.Linear(INPUTS, WIDTH)
            self.blocks = nn.ModuleList(Block(dilation) for dilation in DILATIONS)
            self.norm = nn.LayerNorm(WIDTH)
            self.end = nn.Linear(WIDTH, 5 + len(PLACES) ** 2 + 1)

        def forward(self, points, lengths, keys, real):
            """The logarithm of how likely nothing and each key is meant at each point."""
            mask = (torch.arange(points.shape[1])[None] < lengths[:, None])[..., None].float()
            x = self.start(inputs_of(points, lengths))
            for block in self.blocks:
                x = block(x, mask)
            out = self.end(self.norm(x))
            some, place = out[..., :1], out[..., 1:]
            start = torch.zeros(place.shape[-1])
            start[2:4] = -4.0  # keys that are far away are unlikely from the beginning
            scores = (places_of(points, keys) * (place + start)[:, :, None]).sum(-1).masked_fill(~real[:, None], -1e9)
            sure = nn.functional.logsigmoid
            return torch.cat([sure(-some), sure(some) + torch.log_softmax(scores, 2)], 2)

    return Network()


def loss_of(network, batch):
    import torch
    points, lengths, keys, real, words, word_lengths = (torch.from_numpy(np.asarray(part)) for part in batch)
    logs = network(points, lengths, keys, real)
    return torch.nn.functional.ctc_loss(logs.transpose(0, 1), words + 1, lengths, word_lengths, reduction="none",
                                        zero_infinity=True)


class Batches:
    """Makes batches while the network learns."""
    def __init__(self, recordings, size, seed):
        self.recordings, self.size, self.seed = recordings, size, seed

    def __iter__(self):
        import torch
        worker = torch.utils.data.get_worker_info()
        number, count = (worker.id, worker.num_workers) if worker else (0, 1)
        # all shuffle in the same way, and each takes its own part
        shuffle, change = np.random.default_rng(self.seed), np.random.default_rng([self.seed, number])
        while True:
            for part in self.recordings.batches(self.size, shuffle)[number::count]:
                yield self.recordings.batch(part, change)


def save(network, path):
    """The size of each part is known, so the numbers follow each other: for each layer its weights, one row for each
    output, with a scale for each row in front, and then its bias."""
    def rows(weights):
        weights = weights.detach().numpy().reshape(weights.shape[0], -1)
        scales = np.maximum(np.abs(weights).max(1), 1e-9) / 127
        return scales.astype("<f4").tobytes() + np.round(weights / scales[:, None]).astype(np.int8).tobytes()

    def floats(values):
        return values.detach().numpy().astype("<f4").tobytes()

    def layer(part):
        return rows(part.weight) + floats(part.bias)

    def norm(part):
        return floats(part.weight) + floats(part.bias)

    data = MAGIC + struct.pack("<4I", WIDTH, HIDDEN, KERNEL, len(DILATIONS)) + struct.pack(f"<{len(DILATIONS)}I", *DILATIONS)
    data += layer(network.start)
    for block in network.blocks:
        data += layer(block.along) + norm(block.norm) + layer(block.wide) + layer(block.back)
    data += norm(network.norm) + layer(network.end)
    pathlib.Path(path).write_bytes(data)


def train(args):
    import copy

    import torch
    torch.manual_seed(1)
    parts = [Recordings(path) for path in args.inputs]
    recordings = parts[0]
    for part in parts[1:]:
        assert all(np.array_equal(a, b) for a, b in zip(part.keys, recordings.keys))
        for name in ["points", "words", "lengths", "word_lengths", "layouts"]:
            setattr(recordings, name, np.concatenate([getattr(recordings, name), getattr(part, name)]))
    recordings.starts = np.append(0, np.cumsum(recordings.lengths))
    recordings.word_starts = np.append(0, np.cumsum(recordings.word_lengths))
    check = Recordings(args.check) if args.check else None

    network = make_network()
    print(f"{len(recordings.lengths)} swipes, {sum(part.numel() for part in network.parameters())} weights", flush=True)
    average = copy.deepcopy(network)
    decays = [part for part in network.parameters() if part.ndim > 1]
    others = [part for part in network.parameters() if part.ndim <= 1]
    optimizer = torch.optim.AdamW([{"params": decays, "weight_decay": 0.01}, {"params": others, "weight_decay": 0}],
                                  lr=args.rate, betas=(0.9, 0.99))
    loader = torch.utils.data.DataLoader(iterable(Batches(recordings, args.batch, 1)), batch_size=None, num_workers=1,
                                         prefetch_factor=8)
    start, sum_, seen, step, shown = time.time(), 0.0, 0, 0, 0
    for batch in loader:
        done = (time.time() - start) / 60 / args.minutes
        if done >= 1:
            break
        rate = args.rate * min(1, (step + 1) / 300) * (0.02 + 0.98 * (1 + math.cos(math.pi * done)) / 2)
        for group in optimizer.param_groups:
            group["lr"] = rate
        loss = loss_of(network, batch)
        optimizer.zero_grad()
        # recordings of another word than they claim must not count for much
        loss.clamp(max=40).mean().backward()
        torch.nn.utils.clip_grad_norm_(network.parameters(), 1.0)
        optimizer.step()
        step += 1
        with torch.no_grad():
            keep = min(0.999, step / (step + 10))
            for old, new in zip(average.parameters(), network.parameters()):
                old.lerp_(new, 1 - keep)
        sum_, seen, shown = sum_ + float(loss.detach().sum()), seen + len(loss), shown + len(loss)
        if step % args.show == 0:
            text = f"{(time.time() - start) / 60:.1f} min, step {step}, {shown} swipes: {sum_ / seen:.3f}"
            if check:
                with torch.no_grad():
                    losses = torch.cat([loss_of(average, check.batch(part)) for part in check.batches(args.batch)])
                text += f", check {losses.mean():.3f}, median {losses.median():.3f}"
            print(text, flush=True)
            sum_, seen = 0.0, 0
            save(average, args.output)  # so that any of them can be tried
    save(average, args.output)


def iterable(batches):
    import torch

    class Dataset(torch.utils.data.IterableDataset):
        def __iter__(self):
            return iter(batches)

    return Dataset()


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    preparing = commands.add_parser("prepare")
    preparing.add_argument("output")
    preparing.add_argument("layouts")
    preparing.add_argument("input")
    preparing.add_argument("--language")
    preparing.add_argument("--not-language")
    preparing.add_argument("--part", default="0/1")
    preparing.add_argument("--without", action="append", default=[])
    training = commands.add_parser("train")
    training.add_argument("output")
    training.add_argument("inputs", nargs="+")
    training.add_argument("--check")
    training.add_argument("--minutes", type=float, default=100)
    training.add_argument("--batch", type=int, default=192)
    training.add_argument("--rate", type=float, default=2.5e-3)
    training.add_argument("--show", type=int, default=400)
    args = parser.parse_args()
    {"prepare": prepare, "train": train}[args.command](args)


if __name__ == "__main__":
    main()
