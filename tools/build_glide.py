#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds glide.bin and strokes.bin in engine/flickwort-engine/src, small neural networks that say which keys a gliding
finger meant, and when.

usage: build_glide.py prepare <output.npz> <layouts> <input.jsonl> [--language en] [--not-language de]
                              [--part 0/2] [--without <input.jsonl>]... [--strokes [--seed 5]]
       build_glide.py train <output> <input.npz>... [--check <input.npz>]... [--passes 3] [--from <output>]
                            [--size teacher] [--teacher <output>]...

Needs numpy and torch. The recordings are https://huggingface.co/datasets/futo-org/swipe.futo.org (MIT license), and
<layouts> is a folder with the files of swipe-5/layouts there. The file in the app learned from train.jsonl, swipe-4,
one half of the people of swipe-3 (--part 0/2) and all of swipe-5 that is not German. The people in swipe-2, in the
German part of swipe-5 and in the other half of swipe-3 are left out everywhere (--without), because gliding is tuned
and tested with them. It is what the network was after 35 of 100 minutes with four cores, in the first pass over the
recordings: after that it only got better with the glides that it learned from.

strokes.bin is the same network after 45 more minutes (--from glide.bin --rate 1e-3 --batch 128) with strokes of several
words, which --strokes joins from the glides of a sentence, together with single words. They are from the first 1.6 GB
of train.jsonl and from the same other files, without the same people. It finds the words of a stroke much better, but
is a little worse for single words, so each has its own.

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
KERNEL = 7
MAGIC = b"TapGld01"

# The same for strokes of several words, see stroke.rs.
STROKE_POINTS_PER_KEY, LONGEST_PAUSE_MS = 3.0, 150
STEP_MS = 8
MOST_WORDS = 6  # in one stroke, to learn from

# The width of a network, of the layers in between, and how far apart the points are that each block looks at. The teacher
# never leaves the computer.
SIZES = {
    "phone": (128, 256, [1, 2, 4, 8, 1, 2, 4, 8]),
    "small": (96, 192, [1, 2, 4, 8, 1, 2]),
    "teacher": (384, 768, [1, 2, 4, 8] * 4),
}
DROPPED = 0.1  # of what the teacher sees in each block, so that it does not learn the recordings by heart
TAUGHT = 0.8  # how much of what a network learns is from its teachers, if it has some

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


def points_along(x, y, t, by_time=True, is_stroke=False):
    """Points along a path, evenly spaced in the average of time and distance, so that there are some where the finger
    is slow and some where it is fast. Returns x, y and the share of the time that has passed."""
    distance = np.append(0, np.cumsum(np.hypot(np.diff(x), np.diff(y))))
    length = distance[-1]
    if is_stroke:
        t = np.append(0, np.cumsum(np.minimum(np.diff(t), LONGEST_PAUSE_MS)))
        count = max(FEWEST, math.ceil(length * STROKE_POINTS_PER_KEY) + MORE_POINTS)
    else:
        count = int(np.clip(math.ceil(length * POINTS_PER_KEY) + MORE_POINTS, FEWEST, MOST))
    share = distance / length
    passed = t / t[-1] if by_time and t[-1] > 0 else share
    place = (share + passed) / 2
    at = np.linspace(0, 1, count)
    return np.stack([np.interp(at, place, x), np.interp(at, place, y), np.interp(at, place, passed)], 1)


def parse(line):
    """The recording, the layout, its keys by number, the letters as places, and the path in keys."""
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
    return swipe, places, keys, x, y, t


def numbers_of(keys, places):
    number = {place: index for index, place in enumerate(sorted(set(places.values())))}
    return np.array([number[key] for key in keys], np.uint8)


def read_swipe(line):
    parsed = parse(line)
    if not parsed:
        return None
    swipe, places, keys, x, y, t = parsed
    # keyboards that send no times must work too
    points = points_along(x, y, t, by_time=zlib.crc32(line[:60].encode()) % 10 != 0)
    if len(points) < len(keys):
        return None
    return points.astype(np.float32), numbers_of(keys, places), swipe.get("layout", "qwerty")


def read_part(line):
    """A swipe as a part of a stroke: at equal steps of time."""
    parsed = parse(line)
    if not parsed:
        return None
    swipe, places, keys, x, y, t = parsed
    steps = np.arange(0, t[-1] + 1, STEP_MS)
    path = np.stack([np.interp(steps, t, x), np.interp(steps, t, y)], 1).astype(np.float32)
    return swipe["session"], swipe["sentence"], swipe["word_idx"], swipe.get("layout", "qwerty"), keys, path


def without_pause(path, random):
    """Often the finger hesitates before it is lifted, and after it is put down. In a stroke it may not."""
    for _ in range(2):
        away = np.hypot(*(path - path[0]).T) > random.uniform(0, 0.35)
        first = int(np.argmax(away)) if away.any() else 0
        if random.random() < 0.6 and len(path) - first > 5:
            path = np.concatenate([path[:1], path[first:]])
        path = path[::-1]
    return path


def join(parts, places, random):
    """One stroke through all parts, each with its keys and its path."""
    speed = max(0.05, sum(np.hypot(*np.diff(path, axis=0).T).sum() for _, path in parts) /
                max(1, sum(len(path) - 1 for _, path in parts)))
    line, keys = None, []
    for more, path in parts:
        path = without_pause(path, random)
        if line is None:
            line = path
        else:
            start, way = line[-1], path[0] - line[-1]
            count = max(1, math.ceil(math.hypot(*way) / (speed * random.uniform(0.7, 1.6))))
            share = np.arange(1, count)[:, None] / count
            bend = random.normal(0, 0.12) * np.sin(math.pi * share) * way[::-1] * [1, -1]
            line = np.concatenate([line, start + way * share + bend, path])
        keys += more[1:] if keys and keys[-1] == more[0] else more
    reach = int(random.integers(2, 6))
    index = np.arange(len(line))
    reaches = np.minimum(reach, np.minimum(index, len(line) - 1 - index))
    sums = np.concatenate([np.zeros((1, 2)), np.cumsum(line, 0, dtype=np.float64)])
    line = (sums[index + reaches + 1] - sums[index - reaches]) / (2 * reaches + 1)[:, None]
    points = points_along(line[:, 0], line[:, 1], index * float(STEP_MS), random.random() < 0.95, is_stroke=True)
    if len(points) < len(keys) or not np.isfinite(points).all():
        return None
    return points.astype(np.float32), numbers_of(keys, places)


def strokes(parts):
    """Joins the swipes of each sentence that follow each other into strokes of a few words."""
    random = np.random.default_rng(settings.seed)
    run, last, wanted = [], None, 1

    def finish():
        stroke = join(run, layouts[last[3]][2], random) if run else None
        return [(*stroke, last[3])] if stroke else []

    # the people took turns, and some tried a word again
    sentences = {}
    for part in filter(None, parts):
        sentences.setdefault((part[0], part[1], part[3]), {})[part[2]] = part
    for part in (part for sentence in sentences.values() for _, part in sorted(sentence.items())):
        session, sentence, index, layout, keys, path = part
        places = layouts[layout][2]
        words = sentence.split()
        goes_on = last and last[:2] == (session, sentence) and last[3] == layout and len(run) < wanted
        between = []
        if goes_on and index == last[2] + 2 and index - 1 < len(words):
            # words of a single key are not recorded
            place = places.get(words[index - 1].strip(".,").lower())
            if place and place != run[-1][0][-1]:
                between = [([place], (np.array([place]) + random.normal(0, 0.2, 2)).astype(np.float32))]
        if not goes_on or index != last[2] + 1 and not between:
            yield from finish()
            run, wanted = [], int(random.integers(1, MOST_WORDS + 1))
        run += between + [(keys, path)]
        last = (session, sentence, index, layout)
    yield from finish()


def set_up(*values):
    """Each process needs these, and not every system hands them on."""
    global settings, layouts, without
    settings, layouts, without = values


def prepare(args):
    global settings, layouts, without
    settings, layouts, without = args, read_layouts(args.layouts), set()
    settings.part, settings.parts = map(int, args.part.split("/"))
    for path in args.without:
        with open(path, encoding="utf-8") as source:
            without |= {json.loads(line)["session"] for line in source if line.endswith("\n")}
    with open(args.input, encoding="utf-8") as source, multiprocessing.Pool(
            initializer=set_up, initargs=(settings, layouts, without)) as pool:
        if args.strokes:
            swipes = list(strokes(pool.imap(read_part, source, chunksize=500)))
        else:
            swipes = [swipe for swipe in pool.imap(read_swipe, source, chunksize=500) if swipe]
    names = sorted(layouts)
    np.savez(args.output, points=np.concatenate([swipe[0] for swipe in swipes]),
             lengths=np.array([len(swipe[0]) for swipe in swipes]), words=np.concatenate([swipe[1] for swipe in swipes]),
             word_lengths=np.array([len(swipe[1]) for swipe in swipes]),
             layouts=np.array([names.index(swipe[2]) for swipe in swipes]), names=np.array(names),
             **{f"keys_{name}": np.array(sorted(set(layouts[name][2].values())), np.float32) for name in names})
    print(f"{len(swipes)} swipes")


class Recordings:
    """Everything is on the graphics card, if there is one."""
    def __init__(self, paths, device):
        import torch
        files = [np.load(path) for path in paths]
        names = list(files[0]["names"])
        assert all(list(data["names"]) == names for data in files)
        self.device = device
        self.all_lengths = np.concatenate([data["lengths"] for data in files])
        # which file each is from, to show how well each is understood
        self.sources = np.repeat(np.arange(len(files)), [len(data["lengths"]) for data in files])

        def joined(name, kind):
            return torch.from_numpy(np.concatenate([data[name] for data in files]).astype(kind)).to(device)

        self.points, self.words = joined("points", np.float32), joined("words", np.int64)
        self.lengths, self.word_lengths = joined("lengths", np.int64), joined("word_lengths", np.int64)
        self.layouts = joined("layouts", np.int64)
        self.starts, self.word_starts = (sizes.cumsum(0) - sizes for sizes in (self.lengths, self.word_lengths))
        keys = [torch.from_numpy(files[0][f"keys_{name}"]) for name in names]
        self.real = torch.nn.utils.rnn.pad_sequence([torch.ones(len(places)) for places in keys], True).bool().to(device)
        self.keys = torch.nn.utils.rnn.pad_sequence(keys, True).to(device)

    def batches(self, size, random=None):
        """Swipes of about the same length together, in random order."""
        lengths = self.all_lengths
        order = np.argsort(lengths + (random.uniform(0, 4, len(lengths)) if random else 0), kind="stable")
        # as many points in each, so that long ones don't take much longer
        parts, start = [], 0
        while start < len(order):
            count = max(8, int(size * 40 / lengths[order[start]]))
            parts.append(order[start:start + count])
            start += count
        return [parts[index] for index in random.permutation(len(parts))] if random else parts

    def batch(self, which, changes=False):
        """Points, how many, keys and whether each is real, letters and how many. `changes` makes other swipes of them."""
        import torch
        which = torch.from_numpy(which).to(self.device)
        lengths, word_lengths, layouts = self.lengths[which], self.word_lengths[which], self.layouts[which]
        backwards = torch.rand(len(which), 1, device=self.device) < (0.1 if changes else 0)

        def places(starts, lengths):
            """Where the numbers of each row are. After its end the last one is repeated."""
            steps = torch.arange(int(lengths.max()), device=self.device)[None].minimum(lengths[:, None] - 1)
            return starts[which][:, None] + torch.where(backwards, lengths[:, None] - 1 - steps, steps)

        points = self.points[places(self.starts, lengths)]
        words = self.words[places(self.word_starts, word_lengths)]
        keys = self.keys[layouts]
        if changes:
            points = torch.where(backwards[..., None], points * points.new_tensor([1, 1, -1]) + points.new_tensor([0, 0, 1]), points)
            scales = torch.empty(len(which), 1, 2, device=self.device).uniform_(0.85, 1.15)
            scales *= torch.randint(0, 2, scales.shape, device=self.device) * 2 - 1
            points, keys = torch.cat([points[..., :2] * scales, points[..., 2:]], 2), keys * scales
        return points, lengths, keys, self.real[layouts], words, word_lengths


def inputs_of(points, lengths):
    """What the network sees of each point: where the finger came from and goes to, and how long it took."""
    import torch
    step = torch.zeros_like(points)
    step[:, 1:] = points[:, 1:] - points[:, :-1]
    after = torch.zeros_like(points)
    after[:, :-1] = step[:, 1:]
    time_share = (step[..., 2:] + after[..., 2:]) / 2 * (lengths[:, None, None] - 1)
    return torch.cat([step[..., :2], after[..., :2], time_share - 1], 2) * 2


def scores_of(points, keys, weights):
    """How well each key fits to the `weights` for where it lies around the finger."""
    import torch
    away = keys[:, None] - points[:, :, None, :2]
    x, y = away[..., 0], away[..., 1]
    far = torch.stack([x, y, x * x / 4, y * y / 4, x * y / 4], -1)
    places = torch.tensor(PLACES, device=points.device)
    across, down = (torch.exp(-(part[..., None] - places) ** 2) for part in (x, y))
    grid = weights[..., 5:].unflatten(-1, (len(PLACES), len(PLACES)))
    return (far @ weights[..., :5, None])[..., 0] + ((down @ grid) * across).sum(-1)


def make_network(size):
    import torch
    from torch import nn
    width, hidden, dilations = SIZES[size]
    dropped = DROPPED if size == "teacher" else 0

    class Block(nn.Module):
        def __init__(self, dilation):
            super().__init__()
            self.dilation = dilation
            self.along = nn.Conv1d(width, width, KERNEL, padding=dilation * (KERNEL // 2), dilation=dilation, groups=width)
            self.norm = nn.LayerNorm(width)
            self.wide = nn.Linear(width, 2 * hidden)
            self.back = nn.Linear(hidden, width)

        def forward(self, x, mask):
            # the same as self.along, which is slow on processors
            reach = self.dilation * (KERNEL // 2)
            near = nn.functional.pad(x * mask, (0, 0, reach, reach))
            weights = self.along.weight[:, 0].T
            y = self.along.bias + near[:, :x.shape[1]] * weights[0]
            for index in range(1, KERNEL):
                y = torch.addcmul(y, near[:, index * self.dilation:][:, :x.shape[1]], weights[index])
            a, b = self.wide(self.norm(y)).chunk(2, 2)
            return x + nn.functional.dropout(self.back(a * torch.sigmoid(b)), dropped, self.training)

    class Network(nn.Module):
        def __init__(self):
            super().__init__()
            self.start = nn.Linear(INPUTS, width)
            self.blocks = nn.ModuleList(Block(dilation) for dilation in dilations)
            self.norm = nn.LayerNorm(width)
            self.end = nn.Linear(width, 5 + len(PLACES) ** 2 + 1)

        def forward(self, points, lengths, keys, real):
            """The logarithm of how likely nothing and each key is meant at each point."""
            mask = (torch.arange(points.shape[1], device=points.device)[None] < lengths[:, None])[..., None].float()
            x = self.start(inputs_of(points, lengths))
            for block in self.blocks:
                x = block(x, mask)
            x = self.norm(x.float())
            with torch.autocast(points.device.type, enabled=False):
                out = self.end(x)
            some, place = out[..., :1], out[..., 1:]
            start = torch.zeros(place.shape[-1], device=points.device)
            start[2:4] = -4.0  # keys that are far away are unlikely from the beginning
            scores = scores_of(points, keys, place + start).masked_fill(~real[:, None], -1e9)
            sure = nn.functional.logsigmoid
            return torch.cat([sure(-some), sure(some) + torch.log_softmax(scores, 2)], 2)

    return Network()


def loss_of(logs, batch):
    """How unlikely the right letters are."""
    import torch
    _, lengths, _, _, words, word_lengths = batch
    return torch.nn.functional.ctc_loss(logs.transpose(0, 1), words + 1, lengths, word_lengths, reduction="none",
                                        zero_infinity=True)


def differ(logs, taught, lengths):
    """How far what the network says about each point is from what its teachers say, added up for each swipe."""
    import torch
    mask = torch.arange(logs.shape[1], device=logs.device)[None] < lengths[:, None]
    return ((taught.exp() * (taught - logs).clamp(-50, 50)).sum(-1) * mask).sum(-1)


def save(network, size, path):
    """The size of each part is known, so the numbers follow each other: for each layer its weights, one row for each
    output, with a scale for each row in front, and then its bias."""
    width, hidden, dilations = SIZES[size]

    def rows(weights):
        weights = weights.detach().cpu().numpy().reshape(weights.shape[0], -1)
        scales = np.maximum(np.abs(weights).max(1), 1e-9) / 127
        return scales.astype("<f4").tobytes() + np.round(weights / scales[:, None]).astype(np.int8).tobytes()

    def floats(values):
        return values.detach().cpu().numpy().astype("<f4").tobytes()

    def layer(part):
        return rows(part.weight) + floats(part.bias)

    def norm(part):
        return floats(part.weight) + floats(part.bias)

    data = MAGIC + struct.pack("<4I", width, hidden, KERNEL, len(dilations)) + struct.pack(f"<{len(dilations)}I", *dilations)
    data += layer(network.start)
    for block in network.blocks:
        data += layer(block.along) + norm(block.norm) + layer(block.wide) + layer(block.back)
    data += norm(network.norm) + layer(network.end)
    pathlib.Path(path).write_bytes(data)


def load(path, device):
    """Returns what was trained before."""
    import torch
    data = torch.load(f"{path}.pt", map_location=device)
    network = make_network(data["size"]).to(device)
    network.load_state_dict(data["weights"])
    return network, data["size"]


def train(args):
    import copy

    import torch
    torch.manual_seed(args.seed)
    torch.set_flush_denormal(True)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    recordings, check = Recordings(args.inputs, device), Recordings(args.check, device) if args.check else None
    network, size = load(args.start, device) if args.start else (make_network(args.size).to(device), args.size)
    teachers = [load(path, device)[0].eval().requires_grad_(False) for path in args.teacher]
    print(f"{len(recordings.lengths)} swipes, {sum(part.numel() for part in network.parameters())} weights", flush=True)
    average = copy.deepcopy(network).eval().requires_grad_(False)
    decays = [part for part in network.parameters() if part.ndim > 1]
    others = [part for part in network.parameters() if part.ndim <= 1]
    optimizer = torch.optim.AdamW([{"params": decays, "weight_decay": args.decay}, {"params": others, "weight_decay": 0}],
                                  lr=args.rate, betas=(0.9, 0.99))
    random = np.random.default_rng(args.seed)
    start, step, done, total, best = time.time(), 0, 0, args.passes * len(recordings.lengths), math.inf
    shown, sums = 0, torch.zeros(3, device=device)

    def logs_of(network, batch):
        with torch.autocast(device.type, torch.bfloat16):
            return network(*batch[:4]).float()

    @torch.no_grad()
    def report():
        nonlocal best, sums, shown
        loss, apart, seen = sums.tolist()
        text = f"{(time.time() - start) / 60:.1f} min, pass {done / len(recordings.lengths):.2f}: {loss / seen:.3f}"
        if teachers:
            text += f", from the teachers {apart / seen:.3f}"
        sums, shown = torch.zeros(3, device=device), done
        if check:
            losses = np.zeros(len(check.all_lengths))
            for part in check.batches(args.batch):
                batch = check.batch(part)
                losses[part] = loss_of(logs_of(average, batch), batch).clamp(max=40).cpu().numpy()
            means = [losses[check.sources == source].mean() for source in range(len(args.check))]
            text += ", check " + " ".join(f"{mean:.3f}" for mean in means)
            best, is_best = min(best, np.mean(means)), np.mean(means) < best
        print(text, flush=True)
        if not check or is_best:
            torch.save({"size": size, "weights": average.state_dict()}, f"{args.output}.pt")
            if size != "teacher":
                save(average, size, args.output)

    while done < total:
        for part in recordings.batches(args.batch, random):
            if done >= total:
                break
            rate = args.rate * min(1, (step + 1) / 300) * (0.02 + 0.98 * (1 + math.cos(math.pi * done / total)) / 2)
            for group in optimizer.param_groups:
                group["lr"] = rate
            batch = recordings.batch(part, changes=True)
            logs = logs_of(network, batch)
            losses = loss_of(logs, batch)
            # recordings of another word than they claim must not count for much
            loss = losses.clamp(max=40).mean()
            apart = torch.zeros((), device=device)
            if teachers:
                with torch.no_grad():
                    taught = torch.stack([logs_of(teacher, batch) for teacher in teachers]).logsumexp(0)
                    taught -= math.log(len(teachers))
                apart = differ(logs, taught, batch[1]).mean()
                loss = (1 - TAUGHT) * loss + TAUGHT * apart
            optimizer.zero_grad()
            loss.backward()
            torch.nn.utils.clip_grad_norm_(network.parameters(), 1.0)
            optimizer.step()
            step, done = step + 1, done + len(part)
            with torch.no_grad():
                keep = min(0.999, step / (step + 10))
                torch._foreach_lerp_(list(average.parameters()), list(network.parameters()), 1 - keep)
                sums += torch.stack([losses.sum(), apart * len(part), torch.tensor(float(len(part)), device=device)])
            if done - shown >= args.show * len(recordings.lengths):
                report()
    if done > shown:
        report()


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
    preparing.add_argument("--strokes", action="store_true", help="join the words of each sentence")
    preparing.add_argument("--seed", type=int, default=5, help="joins them in another way")
    preparing.add_argument("--without", action="append", default=[])
    training = commands.add_parser("train")
    training.add_argument("output", help="the file for the app. What is needed to go on is next to it, as .pt")
    training.add_argument("inputs", nargs="+")
    training.add_argument("--check", action="append", default=[], help="keep what is best for these")
    training.add_argument("--from", dest="start", help="go on with this network")
    training.add_argument("--size", choices=SIZES, default="phone")
    training.add_argument("--teacher", action="append", default=[], help="learn what this one says")
    training.add_argument("--passes", type=float, default=3, help="how often to see each recording")
    training.add_argument("--batch", type=int, default=192)
    training.add_argument("--rate", type=float, default=2.5e-3)
    training.add_argument("--decay", type=float, default=0.01)
    training.add_argument("--seed", type=int, default=1)
    training.add_argument("--show", type=float, default=0.5, help="how often to check, in passes")
    args = parser.parse_args()
    {"prepare": prepare, "train": train}[args.command](args)


if __name__ == "__main__":
    main()
