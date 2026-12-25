#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Takes everyday chat messages from the logs of Ubuntu's chat channels, which are in the public domain, for
build_context.py and build_net.py. People chat there the way they type on their phones, with "u", "ur" and "thx".

usage: chat.py <words_en.txt> <words_de.txt> <output.json.gz> <ubuntu-chat-dolma-*.json.gz>...

The logs are the files of https://huggingface.co/datasets/common-pile/ubuntu_irc_filtered. Each line of the output is a
day of one channel, with one message per line. Only English channels are read, because there is hardly any German in
these logs. Messages are left out if they have commands, paths, addresses or numbers in them, mention someone, or have
fewer than three words or words that are not in the English word list, or too many German ones. The name of the person
a message is for is taken off. Of the days with messages, every third one is kept, which is plenty.
"""
import gzip
import json
import re
import sys
from multiprocessing import Pool

import sentences

LINE = re.compile(r"^\[\d\d:\d\d\] <([^>]+)> (.*)$")
TECHNICAL = re.compile(r"[/\\=$`{}|<>_@#~*\[\]]|\d\.\d|https?|www\.|\.(com|org|net|deb|conf|sh|py|txt|iso)\b", re.I)
# channels of a country with another language, like "#ubuntu-fr"
OTHER_LANGUAGE = re.compile(r"-([a-z][a-z])(?:-|$)")
ENGLISH_COUNTRIES = {"uk", "us", "za", "au", "ca", "ie", "nz"}
# how many words must be in the English list, and how many fewer in the German one
LISTED = 0.9
FEWER_GERMAN = 0.2
FEWEST_WORDS = 3
KEPT_DAYS = 3


def listed(path):
    words = set()
    for line in open(path, encoding="utf-8"):
        word = line.split("\t")[0]
        if word and word not in "=~!+":
            words.add(sentences.key(word))
    return words


def start(english_path, german_path):
    global ENGLISH, GERMAN
    ENGLISH, GERMAN = listed(english_path), listed(german_path)


def messages(day):
    """Returns the messages of a day of one channel that are everyday English."""
    channel = day["metadata"].get("channel", "").lower()
    country = OTHER_LANGUAGE.search(channel)
    if country and country.group(1) not in ENGLISH_COUNTRIES:
        return []
    names = set(day["metadata"].get("authors", []))
    found = []
    for line in day["text"].split("\n"):
        match = LINE.match(line)
        if not match:
            continue
        text = match.group(2).strip()
        # "name: ..." or "name, ..." is for someone
        addressed = re.match(r"^([^\s:,]+)[:,]\s+", text)
        if addressed and (addressed.group(1) in names or sentences.key(addressed.group(1)) not in ENGLISH):
            text = text[addressed.end():]
        if TECHNICAL.search(text) or any(name in text for name in names if len(name) > 2):
            continue
        words = [sentences.key(word) for word in sentences.WORD.findall(text)]
        if len(words) < FEWEST_WORDS:
            continue
        english = sum(word in ENGLISH for word in words) / len(words)
        german = sum(word in GERMAN for word in words) / len(words)
        if english >= LISTED and german < english - FEWER_GERMAN:
            found.append(text)
    return found


def days(paths):
    for path in paths:
        with gzip.open(path, "rt", encoding="utf-8") as file:
            try:
                for line in file:
                    yield json.loads(line)
            except (EOFError, json.JSONDecodeError):
                pass  # the file is only a part


def main(english_path, german_path, output, *paths):
    words = kept = 0
    with (Pool(initializer=start, initargs=(english_path, german_path)) as pool,
          gzip.open(output, "wt", encoding="utf-8") as file):
        for found in pool.imap(messages, days(paths), chunksize=50):
            if found:
                if kept % KEPT_DAYS == 0:
                    file.write(json.dumps({"text": "\n".join(found)}, ensure_ascii=False) + "\n")
                    words += sum(len(text.split()) for text in found)
                kept += 1
    print(f"{words} words")


if __name__ == "__main__":
    main(*sys.argv[1:])
