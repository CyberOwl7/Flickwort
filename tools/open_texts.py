#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Takes texts out of open collections, to learn Russian and Spanish from. The output is read like in build_context.py.

usage: open_texts.py captions <code> <folder> <written.json.gz> <loose.json.gz>
       open_texts.py articles <words> <output.json.gz> <file.parquet>...

captions: the folder has files from data/<code>000/text of espnet/yodas on Hugging Face, which are captions of YouTube
videos under CC BY 3.0. Each line is an id and a few words. The lines of a video are put together again. Many people
write captions without periods, so those go to the second file, in lowercase. They show which words follow each other, but
not where a sentence ends.

articles: takes about that many words from Wikipedia (wikimedia/wikipedia on Hugging Face, CC BY-SA), needs pyarrow. Only
paragraphs with whole sentences are kept, and from each article only the first ones.
"""
import gzip
import json
import re
import sys
from itertools import groupby
from pathlib import Path

# a video with fewer marks than one for so many words is not written with periods
WORDS_PER_MARK = 25
# the share of words that must be among the most common ones of the language, or of letters that must be Cyrillic
COMMON = {"es": (r"\b(?:de|que|la|el|en|y|es|no|un|los|se|por|lo)\b", 0.15)}
CYRILLIC = 0.8
# "[музыка]", "(risas)" and who speaks
NOTES = re.compile(r"\[[^\]]*\]|\([^)]*\)|\*[^*]*\*|^\s*(?:>>|--?|–|—)\s*", re.MULTILINE)
STRESS = "\u0301"
PARAGRAPHS = 4


def is_language(code, text):
    if code == "ru":
        letters = re.findall(r"[^\W\d_]", text)
        return sum("а" <= letter.lower() <= "ё" for letter in letters) > CYRILLIC * max(len(letters), 1)
    pattern, share = COMMON[code]
    return len(re.findall(pattern, text.lower())) > share * len(text.split())


def videos(folder):
    for path in sorted(Path(folder).glob("*.txt")):
        with open(path, encoding="utf-8", errors="replace", newline="\n") as file:
            lines = (line.rstrip("\n").partition(" ") for line in file)
            # the id of a video has 11 characters, and what follows is where in the video the words are
            for _, parts in groupby(lines, key=lambda line: line[0][:11]):
                yield " ".join(NOTES.sub(" ", words).strip() for _, _, words in parts)


def write(file, text):
    file.write(json.dumps({"text": text}, ensure_ascii=False) + "\n")


def captions(code, folder, written, loose):
    counts = [0, 0]
    with gzip.open(written, "wt", encoding="utf-8") as first, gzip.open(loose, "wt", encoding="utf-8") as second:
        for text in videos(folder):
            text = re.sub(r"\s+", " ", text.replace(STRESS, "")).strip()
            words = len(text.split())
            if not words or not is_language(code, text):
                continue
            is_written = len(re.findall(r"[.?!…](?=\s|$)", text)) * WORDS_PER_MARK >= words
            write(first if is_written else second, text if is_written else text.lower())
            counts[not is_written] += words
    print(f"{counts[0]} words with periods, {counts[1]} without")


def articles(most, output, *paths):
    import pyarrow.parquet
    count = 0
    # evenly from all articles, which are in the order in which they were started
    share = int(most) / len(paths)
    with gzip.open(output, "wt", encoding="utf-8") as file:
        for path in paths:
            table = pyarrow.parquet.ParquetFile(path)
            limit = count + share
            for group in range(table.num_row_groups):
                for text in table.read_row_group(group, columns=["text"])["text"].to_pylist():
                    text = text.replace(STRESS, "").replace("\xa0", " ")
                    whole = [line.strip() for line in text.split("\n") if re.search(r"[.?!].*[.?!]$", line.strip())]
                    if whole and count < limit:
                        write(file, "\n".join(whole[:PARAGRAPHS]))
                        count += sum(len(line.split()) for line in whole[:PARAGRAPHS])
    print(f"{count} words")


if __name__ == "__main__":
    {"captions": captions, "articles": articles}[sys.argv[1]](*sys.argv[2:])
