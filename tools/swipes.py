#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Turns recorded swipes from https://huggingface.co/datasets/futo-org/swipe.futo.org (MIT license) into the format that
the gliding tests of the engine read: the word, the text before it, and the path in keys from the top left letter.

usage: swipes.py <input.jsonl> <output.txt> [--language de] [--layout qwertz] [--part 0/2]
                 [--most 5000] [--text messages.txt | --alone]

--part 0/2 takes the first half of the people, and 1/2 the other one, so that nobody is in both.

People glided sentences from books, reviews and websites, which are not free to copy. So for files that are published,
--text puts recorded words together to sentences of your own, one per line, and --alone leaves out the text before the
word.
"""
import argparse
import json
import random
import zlib

# The keys that people saw. The German layout of the collection has no "ß", which they glided as "s".
LAYOUTS = {
    "qwerty": ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    "qwertz": ["qwertzuiop", "asdfghjkl", "yxcvbnm"],
    "german": ["qwertzuiopü", "asdfghjklöä", "yxcvbnm"],
}
USUAL = {"en": "qwerty", "de": "german"}
PLAIN = str.maketrans("äöüß", "aous")
FAILED = 100_000  # the collection's mark for swipes that did not work
MARKS = ".,!?;:\"“”„()…"


def arguments():
    """A parser for what strokes.py can be asked for in the same way."""
    parser = argparse.ArgumentParser()
    parser.add_argument("input")
    parser.add_argument("output")
    parser.add_argument("--language", choices=USUAL, default="en")
    parser.add_argument("--layout", choices=LAYOUTS, help="the usual one of the language if left out")
    parser.add_argument("--part", default="0/1")
    parser.add_argument("--most", type=int, default=1_000_000)
    parser.add_argument("--text", help="write these sentences instead of the recorded ones")
    return parser


def layout_of(args):
    return args.layout or USUAL[args.language]


def is_wanted(swipe, args):
    """Whether a recording worked, with one finger, and is of the language, the layout and the people in `args`."""
    if swipe.get("language", "en") != args.language or swipe.get("layout", "qwerty") != layout_of(args):
        return False
    if swipe.get("dual_finger") or (swipe.get("distance") or 0) >= FAILED:
        return False
    part, parts = map(int, args.part.split("/"))
    return zlib.crc32(swipe["session"].encode()) % parts == part


def written_with(recorded, text):
    """The words of each line of `text` with one of their recordings each, which may be from different people.

    `recorded` has a list of recordings for each word in small letters. Returns the words of a line and the recordings by
    the places of their words."""
    chance = random.Random(3)
    with open(text, encoding="utf-8") as lines:
        for line in lines:
            words = line.split()
            if not words or line.startswith("#"):
                continue
            found = ((index, recorded.get(word.strip(MARKS).lower())) for index, word in enumerate(words))
            yield words, {index: chance.choice(choices) for index, choices in found if choices}


def main():
    parser = arguments()
    parser.add_argument("--alone", action="store_true", help="leave out the text before the word")
    args = parser.parse_args()
    rows = LAYOUTS[layout_of(args)]
    columns = max(map(len, rows))
    letters = set("".join(rows))

    count = 0
    recorded = {}
    with open(args.input, encoding="utf-8") as source, open(args.output, "w", encoding="utf-8") as output:
        for line in source:
            try:
                swipe = json.loads(line)
            except json.JSONDecodeError:
                continue  # the end of a file that was only downloaded in part
            if not is_wanted(swipe, args):
                continue
            words = swipe["sentence"].split()
            index = swipe["word_idx"]
            if index >= len(words):
                continue
            word = words[index].strip(MARKS)
            keys = [letter if letter in letters else letter.translate(PLAIN) for letter in word.lower() if letter != "'"]
            if not set(keys) <= letters or len(set(keys)) < 2:
                continue  # not a word, or a single key
            path, last = [], None
            for point in swipe["data"]:
                place = f"{point['x'] * columns:.2f},{point['y'] * 3:.2f}"
                if place != last:
                    path.append(f"{place},{point['t'] - swipe['data'][0]['t']}")
                last = place
            if args.text:
                recorded.setdefault(word.lower(), []).append(" ".join(path))
                continue
            before = " ".join(words[:index]) + " " if index and not args.alone else ""
            print(word, before, " ".join(path), sep="\t", file=output)
            count += 1
            if count == args.most:
                break
        for words, paths in written_with(recorded, args.text) if args.text else []:
            for index, path in list(paths.items())[:args.most - count]:
                before = " ".join(words[:index]) + " " if index else ""
                print(words[index].strip(MARKS), before, path, sep="\t", file=output)
                count += 1
    print(f"{count} swipes")


if __name__ == "__main__":
    main()
