# SPDX-License-Identifier: GPL-3.0-only
"""Reads right sentences from many texts, for the network to learn from."""
import re
import sys
from array import array
from itertools import batched
from multiprocessing import Pool
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parents[1]))
import build_context
from pieces import KINDS, OPENING, UPPER, sentences
from workers import in_order

SHORTEST, LONGEST = 3, 46
CODE = re.compile(r"[{}<>=\\$#|]|https?:|_\w")
ENDS = {".", "?", "!", "<close>", "…", ")"}
MOST_CHARACTERS = 200_000


def is_good(sentence, text):
    words = [piece[0] for piece in sentence]
    if not SHORTEST <= len(words) <= LONGEST or words[-1] not in ENDS:
        return False
    # what was cut anywhere
    first = next((piece for piece in sentence if piece[0] not in OPENING), sentence[0])
    # after the Afrikaans "'n", the next word has the capital
    if first[0] == "n" and first is not sentence[-1]:
        first = sentence[sentence.index(first) + 1]
    if first[1] == 0 and first[0] not in ("<open>", "<number>", "("):
        return False
    if words[0] == "<close>" or words.count("<open>") != words.count("<close>") or words.count("(") != words.count(")"):
        return False
    if words.count("¿") > words.count("?") or words.count("¡") > words.count("!"):
        return False
    # tables, code and the old German spelling
    strange = words.count("<other>") + words.count("<number>")
    if strange > len(words) // 5 + 1 or "daß" in words or "muß" in words or CODE.search(text[sentence[0][2] : sentence[-1][3]]):
        return False
    return sum(piece[1] == UPPER for piece in sentence) <= len(sentence) // 3


def read_batch(texts):
    found = []
    for text in texts:
        text = text[:MOST_CHARACTERS]
        good = (sentence for sentence in sentences(text) if is_good(sentence, text))
        found += [("\t".join(piece[0] for piece in sentence), bytes(piece[1] for piece in sentence)) for sentence in good]
    return found


class Texts:
    """All sentences of a language, one after the other.

    words: the words, the number of each piece in them (`numbers`) and how it is written (`cases`)
    starts: where each sentence starts, and one end
    files: which of the files each sentence is from
    """

    def __init__(self, paths, most):
        """Reads up to `most` words and marks from each of `paths`. `most` has as many numbers as there are paths."""
        number_of = {kind: number for number, kind in enumerate(KINDS)}
        numbers, cases, lengths, files = array("i"), bytearray(), array("i"), bytearray()
        with Pool() as pool:
            for file, (path, limit) in enumerate(zip(paths, most)):
                seen, count = set(), 0
                batches = batched(build_context.read_text(path), 20_000 if path.endswith(".tsv.bz2") else 50)
                for found in in_order(pool, read_batch, batches):
                    for key, written in found:
                        if hash(key) in seen:
                            continue
                        seen.add(hash(key))
                        words = key.split("\t")
                        numbers.extend([number_of.setdefault(word, len(number_of)) for word in words])
                        cases += written
                        lengths.append(len(words))
                        files.append(file)
                        count += len(words)
                    if count > limit:
                        break
                print(f"{path}: {len(seen)} sentences, {count} words and marks", flush=True)
        self.words = list(number_of)
        self.numbers, self.cases = np.frombuffer(numbers, np.int32), np.frombuffer(cases, np.uint8)
        self.starts = np.append(0, np.cumsum(np.frombuffer(lengths, np.int32), dtype=np.int64))
        self.files = np.frombuffer(files, np.int8)
