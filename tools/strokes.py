#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Joins recorded swipes of the words of a sentence into one long stroke, as if the finger never left the keys, because
nobody has recorded such strokes yet. Writes the format of swipes.py, with several words instead of one.

usage: strokes.py <input.jsonl> <output.txt> [--language de] [--layout qwertz] [--part 0/2] [--most 5000]
                  [--words 8] [--text messages.txt]

The way from the end of a word to the start of the next one is straight, at the usual speed of this finger, and the
corners are smoothed. Words of a single key are not recorded, so the finger only passes that key. Where another word is
missing, a new stroke begins. --text is explained in swipes.py.
"""
import argparse
import json
import math
import random
import zlib

import swipes

STEP_MS = 8
SMOOTH = 4  # steps before and after


def places(swipe, columns):
    """Where the finger is, in keys, at equal steps of time."""
    data = swipe["data"]
    line, at = [], 0
    for time in range(data[0]["t"], data[-1]["t"] + 1, STEP_MS):
        while data[at]["t"] < time:
            at += 1
        line.append((data[at]["x"] * columns, data[at]["y"] * 3))
    return line


def length(line):
    return sum(math.dist(a, b) for a, b in zip(line, line[1:]))


def join(parts, speed):
    """One line through all parts. `speed` is in keys for each step."""
    line = list(parts[0])
    for part in parts[1:]:
        (x, y), (to_x, to_y) = line[-1], part[0]
        steps = max(1, math.ceil(math.hypot(to_x - x, to_y - y) / speed))
        line += [(x + (to_x - x) * step / steps, y + (to_y - y) * step / steps) for step in range(1, steps)]
        line += part
    smoothed = []
    for index in range(len(line)):
        reach = min(SMOOTH, index, len(line) - 1 - index)
        near = line[index - reach : index + reach + 1]
        smoothed.append((sum(x for x, _ in near) / len(near), sum(y for _, y in near) / len(near)))
    return smoothed


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("input")
    parser.add_argument("output")
    parser.add_argument("--language", choices=swipes.USUAL, default="en")
    parser.add_argument("--layout", choices=swipes.LAYOUTS, help="the usual one of the language if left out")
    parser.add_argument("--part", default="0/1")
    parser.add_argument("--words", type=int, default=100, help="the most words in a stroke")
    parser.add_argument("--most", type=int, default=1_000_000)
    parser.add_argument("--text", help="write these sentences instead of the recorded ones")
    args = parser.parse_args()
    layout = args.layout or swipes.USUAL[args.language]
    part, parts = map(int, args.part.split("/"))
    rows = swipes.LAYOUTS[layout]
    columns = max(map(len, rows))
    indents = {"german": [0, 0, 2]}.get(layout, [0, 0.5, 1.5])
    keys = {letter: (column + indent + 0.5, row + 0.5)
            for row, (letters, indent) in enumerate(zip(rows, indents)) for column, letter in enumerate(letters)}

    sentences = {}
    with open(args.input, encoding="utf-8") as source:
        for line in source:
            swipe = json.loads(line)
            if swipe.get("language", "en") != args.language or swipe.get("layout", "qwerty") != layout:
                continue
            if swipe.get("dual_finger") or (swipe.get("distance") or 0) >= swipes.FAILED or len(swipe["data"]) < 2:
                continue
            if zlib.crc32(swipe["session"].encode()) % parts == part:
                sentences.setdefault((swipe["session"], swipe["sentence"]), {})[swipe["word_idx"]] = swipe

    if args.text:
        recorded = {}
        for (_, sentence), found in sentences.items():
            words = sentence.split()
            for index, swipe in found.items():
                if index < len(words):
                    recorded.setdefault(words[index].strip(swipes.MARKS).lower(), []).append(swipe)
        sentences = {(line, " ".join(words)): found
                     for line, (words, found) in enumerate(swipes.written_with(recorded, args.text))}

    strokes = []
    chance = random.Random(3)
    for (_, sentence), recorded in sentences.items():
        words = [word.strip(swipes.MARKS) for word in sentence.split()]
        lines = {index: places(swipe, columns) for index, swipe in recorded.items()}
        steps = sum(len(line) - 1 for line in lines.values())
        speed = max(0.05, sum(map(length, lines.values())) / max(1, steps))
        runs = [[]]
        for index, word in enumerate(words):
            letters = {letter if letter in keys else letter.translate(swipes.PLAIN)
                       for letter in word.lower() if letter not in "'’"}
            if letters and letters <= set(keys) and index in lines and len(letters) > 1:
                runs[-1].append((index, lines[index]))
            elif len(letters) == 1 and letters <= set(keys):
                x, y = keys[letters.pop()]
                runs[-1].append((index, [(x + chance.gauss(0, 0.2), y + chance.gauss(0, 0.2))]))
            else:
                runs.append([])
        runs = [run[start:start + args.words] for run in runs for start in range(0, len(run), args.words)]
        for run in runs:
            if len(run) < 2:
                continue
            path, last = [], None
            for step, (x, y) in enumerate(join([line for _, line in run], speed)):
                place = f"{x:.2f},{y:.2f}"
                if place != last:
                    path.append(f"{place},{step * STEP_MS}")
                last = place
            first = run[0][0]
            before = " ".join(words[:first]) + " " if first else ""
            strokes.append((" ".join(words[index] for index, _ in run), before, " ".join(path)))
    # from as many people as possible
    if len(strokes) > args.most:
        strokes = random.Random(3).sample(strokes, args.most)
    with open(args.output, "w", encoding="utf-8") as output:
        for stroke in strokes:
            print(*stroke, sep="\t", file=output)
    print(f"{len(strokes)} strokes, {sum(stroke[0].count(' ') + 1 for stroke in strokes)} words")


if __name__ == "__main__":
    main()
