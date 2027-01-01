#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Takes texts out of open collections, to learn Russian, Spanish and Afrikaans from. The output is read like in
build_context.py.

usage: open_texts.py captions <code> <folder> <written.json.gz> <loose.json.gz>
       open_texts.py articles <words> <output.json.gz> <file.parquet>...
       open_texts.py web <words> <told.json.gz> <reported.json.gz> <measured.json.gz> <file.parquet>...

captions: the folder has files from data/<code>000/text of espnet/yodas on Hugging Face, which are captions of YouTube
videos under CC BY 3.0. Each line is an id and a few words. The lines of a video are put together again. Many people
write captions without periods, so those go to the second file, in lowercase. They show which words follow each other, but
not where a sentence ends.

articles: takes about that many words from Wikipedia (wikimedia/wikipedia on Hugging Face, CC BY-SA), needs pyarrow. Only
paragraphs with whole sentences are kept, and from each article only the first ones.

web: takes up to that many words for each of the first two files from the Afrikaans websites in HuggingFaceFW/fineweb-2 on
Hugging Face (ODC-BY 1.0), needs pyarrow. There are no open captions or chats in Afrikaans, but many blogs and letters where
people talk about themselves and to each other. Those go to the first file, and news and the like to the second one. Only
sites from South Africa and Namibia and blogs are read, because most others were translated by machines. One text in
MEASURED is left out and goes to the third file, for measuring.
"""
import gzip
import json
import multiprocessing
import re
import sys
import unicodedata
import zlib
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
# the sites that Afrikaans speakers write, and the words that show who talks
SITES = re.compile(r"https?://(?:[^/]*\.)?(?:[^/.]+\.(?:za|na)|(?:blogspot|wordpress|netwerk24|news24)\.[a-z.]+)(?::\d+)?/")
TALKING = set("ek jy my jou julle joune myne jouself myself".split())
# there are so many sermons that these words would seem far more common than they are
PREACHING = set("god here jesus christus heilige gees bybel gebed gebede sonde sondes kerk genade evangelie".split())
# what is left of common words if someone leaves out all marks, which would teach that "se" is right for "sê"
WITHOUT_MARKS = set("he le more gese wereld reen oe vroeer belgie".split())
LEAST_TALKING, MOST_TALKING_IN_NEWS, MOST_PREACHING = 0.045, 0.02, 0.006
COMMON["af"] = (r"\b(?:die|nie|het|is|en|van|in|vir|ek|dit|wat|sy|te|om|met)\b", 0.22)
SHORTEST_TEXT, LONGEST_TEXT, MEASURED = 40, 3000, 100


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


def web_texts(job):
    """Returns the texts of some groups of rows, each with the file that it goes to and how many words it has."""
    import pyarrow.parquet
    path, groups = job
    table, found = pyarrow.parquet.ParquetFile(path), []
    for group in groups:
        for row in table.read_row_group(group, columns=["text", "url", "id"]).to_pylist():
            if not SITES.match(row["url"]):
                continue
            # the lines without a mark are titles, menus and lists
            lines = (unicodedata.normalize("NFC", line).replace("\xa0", " ").strip() for line in row["text"].split("\n"))
            text = "\n".join(line for line in lines if re.search(r"[.?!…][\"”’')]*$", line))
            words = re.findall(r"[^\W\d_]+", text.lower())
            if not SHORTEST_TEXT <= len(words) <= LONGEST_TEXT or not is_language("af", text):
                continue
            if not WITHOUT_MARKS.isdisjoint(words) or sum(word in PREACHING for word in words) > MOST_PREACHING * len(words):
                continue
            talking = sum(word in TALKING for word in words) / len(words)
            if zlib.crc32(row["id"].encode()) % MEASURED == 0:
                found.append((2, len(words), text))
            elif talking >= LEAST_TALKING or talking <= MOST_TALKING_IN_NEWS:
                found.append((int(talking < LEAST_TALKING), len(words), text))
    return found


def web(most, *paths):
    import pyarrow.parquet
    outputs, sources = paths[:3], paths[3:]
    counts = [0, 0, 0]
    # in an order that has all parts of the files early on
    jobs = [(path, range(start, pyarrow.parquet.ParquetFile(path).num_row_groups, 200)) for path in sources
            for start in range(200)]
    files = [gzip.open(path, "wt", encoding="utf-8", compresslevel=3) for path in outputs]
    with multiprocessing.Pool() as pool:
        for found in pool.imap(web_texts, jobs):
            for kind, words, text in found:
                if counts[kind] < int(most):
                    write(files[kind], text)
                    counts[kind] += words
    for file in files:
        file.close()
    print(f"{counts[0]} words where people talk, {counts[1]} from news and the like, {counts[2]} left out")


if __name__ == "__main__":
    {"captions": captions, "articles": articles, "web": web}[sys.argv[1]](*sys.argv[2:])
