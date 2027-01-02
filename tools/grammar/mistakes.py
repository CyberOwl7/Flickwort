# SPDX-License-Identifier: GPL-3.0-only
"""Counts which words people write in place of which others, in pairs of wrong and right sentences."""
import json
import re
import struct
import zlib
from collections import Counter
from difflib import SequenceMatcher
from itertools import batched, islice
from multiprocessing import Pool

from workers import in_order

TOKEN = re.compile(r"[^\W_]+(?:['’ʼ./@&-][^\W_]+)*|[^\w\s]")
# what is longer was written in another way, not wrong
LONGEST = 2


def tokens(sentence):
    return [token.lower().replace("’", "'") for token in TOKEN.findall(sentence)]


def count_batch(pairs):
    changes, words = Counter(), 0
    for wrong, right in pairs:
        wrong, right = tokens(wrong), tokens(right)
        words += len(right)
        if wrong == right:
            continue
        for kind, start, end, new_start, new_end in SequenceMatcher(None, wrong, right, autojunk=False).get_opcodes():
            if kind != "equal" and end - start <= LONGEST and new_end - new_start <= LONGEST:
                changes[" ".join(wrong[start:end]), " ".join(right[new_start:new_end])] += 1
    return changes, words


def read_pairs(path):
    """Yields wrong and right sentences: from lines of JSON with "src" and "tgt" (.jsonl), or from the start of a .zip file
    with one table inside."""
    if path.endswith(".jsonl"):
        with open(path, encoding="utf-8") as file:
            for line in file:
                pair = json.loads(line)
                yield pair["src"], pair["tgt"]
        return
    with open(path, "rb") as file:
        name, extra = struct.unpack("<HH", file.read(30)[26:])
        file.read(name + extra)
        unzip, rest = zlib.decompressobj(-15), b""
        while part := file.read(1 << 22):
            *lines, rest = (rest + unzip.decompress(part)).split(b"\n")
            for line in lines:
                pair = line.decode("utf-8", "replace").split("\t")
                if len(pair) == 2:
                    yield pair


def count(path, most):
    """Returns how often each pair of up to two wrong and right words is in the first `most` sentences, and how many words
    there are."""
    changes, words = Counter(), 0
    with Pool() as pool:
        for found, count in in_order(pool, count_batch, batched(islice(read_pairs(path), most), 5000)):
            changes.update(found)
            words += count
    return changes, words
