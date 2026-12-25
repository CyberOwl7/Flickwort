#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Turns recorded swipes from https://huggingface.co/datasets/futo-org/swipe.futo.org (MIT license) into the format that
the gliding tests of the engine read: the word, the text before it, and the path in keys from the top left letter.

usage: swipes.py <input.jsonl> <output.txt> [--language de] [--part 0/2] [--most 5000]

--part 0/2 takes the first half of the people, and 1/2 the other one, so that nobody is in both.
"""
import argparse
import json
import zlib

ROWS = {"en": ["qwertyuiop", "asdfghjkl", "zxcvbnm"], "de": ["qwertzuiopü", "asdfghjklöä", "yxcvbnmß"]}
LAYOUTS = {"en": "qwerty", "de": "german"}
FAILED = 100_000  # the collection's mark for swipes that did not work


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("input")
    parser.add_argument("output")
    parser.add_argument("--language", choices=ROWS, default="en")
    parser.add_argument("--part", default="0/1")
    parser.add_argument("--most", type=int, default=1_000_000)
    args = parser.parse_args()
    part, parts = map(int, args.part.split("/"))
    columns = max(map(len, ROWS[args.language]))
    letters = set("".join(ROWS[args.language]))

    count = 0
    with open(args.input, encoding="utf-8") as source, open(args.output, "w", encoding="utf-8") as output:
        for line in source:
            try:
                swipe = json.loads(line)
            except json.JSONDecodeError:
                continue  # the end of a file that was only downloaded in part
            if swipe.get("language", "en") != args.language or swipe.get("layout", "qwerty") != LAYOUTS[args.language]:
                continue
            if swipe.get("dual_finger") or (swipe.get("distance") or 0) >= FAILED:
                continue
            if zlib.crc32(swipe["session"].encode()) % parts != part:
                continue
            words = swipe["sentence"].split()
            index = swipe["word_idx"]
            if index >= len(words):
                continue
            word = words[index].strip(".,!?;:\"“”„()…")
            keys = [letter for letter in word.lower() if letter != "'"]
            if not set(keys) <= letters or len(set(keys)) < 2:
                continue  # not a word, or a single key
            path, last = [], None
            for point in swipe["data"]:
                place = f"{point['x'] * columns:.2f},{point['y'] * 3:.2f}"
                if place != last:
                    path.append(f"{place},{point['t'] - swipe['data'][0]['t']}")
                last = place
            before = " ".join(words[:index]) + " " if index else ""
            print(word, before, " ".join(path), sep="\t", file=output)
            count += 1
            if count == args.most:
                break
    print(f"{count} swipes")


if __name__ == "__main__":
    main()
