# SPDX-License-Identifier: GPL-3.0-only
"""Turns pairs of wrong and right sentences into what the network learns. What it can't change, because the right word is
none of the choices for the wrong one, is made right before."""
import re
from itertools import batched
from multiprocessing import Pool

import numpy as np

from corrupt import FARTHEST, KEEP, REMOVE
from mistakes import read_pairs
from pieces import FIRST_WORD, sentences
from workers import in_order

NO_SENTENCE = re.compile(r"[{}<>=\\$#|]|https?:|_\w")
# how many words and marks a pair can have
SHORTEST, LONGEST = 3, 44
MOST_CHANGES = 6
# how many of the pairs without a change are kept
UNCHANGED = 0.3
# what it costs to change something. The ones that can't be learned cost more, and words that only look alike less.
LEARNED, NOT_LEARNED, ALIKE, OTHER, OTHER_KIND = 1.0, 1.3, 1.5, 1.9, 2.7


def compare(wrong, right, vocabulary, corruptor):
    """Returns the items for a sentence like Corruptor.corrupt, how many changes there are, and how many were made before.
    Both sentences are lists of words with their case."""
    known = vocabulary.known
    old, new = ([vocabulary.number.get(word, 0) for word, _ in sentence] for sentence in (wrong, right))
    missing = [vocabulary.missing_number.get(number, 0) if number else 0 for number in new]
    can_go = [0 < number < known and bool(corruptor.removable[number]) for number in old]
    others = [set(corruptor.choices[number, 1:].tolist()) - {0} if 0 < number < known else set() for number in old]

    def cost_of(at, to):
        one, other = wrong[at][0], right[to][0]
        if one == other:
            return 0.0
        if new[to] in others[at]:
            return LEARNED
        if one[:1].isalpha() != other[:1].isalpha():
            return OTHER_KIND
        return ALIKE if one[:2] == other[:2] else OTHER

    remove = [LEARNED if can else NOT_LEARNED for can in can_go]
    insert = [LEARNED if can else NOT_LEARNED for can in missing]
    costs = np.zeros((len(wrong) + 1, len(right) + 1))
    costs[1:, 0], costs[0, 1:] = np.cumsum(remove), np.cumsum(insert)
    costs = costs.tolist()
    for at in range(1, len(wrong) + 1):
        for to in range(1, len(right) + 1):
            costs[at][to] = min(costs[at - 1][to - 1] + cost_of(at - 1, to - 1), costs[at - 1][to] + remove[at - 1],
                                costs[at][to - 1] + insert[to - 1])
    steps, at, to = [], len(wrong), len(right)
    is_from = lambda before, cost: abs(costs[at][to] - before - cost) < 1e-6
    while at or to:
        if at and to and is_from(costs[at - 1][to - 1], cost_of(at - 1, to - 1)):
            at, to = at - 1, to - 1
            steps.append(("stay", at, to))
        elif at and is_from(costs[at - 1][to], remove[at - 1]):
            at -= 1
            steps.append(("remove", at, to))
        else:
            to -= 1
            steps.append(("insert", at, to))
    steps.reverse()

    # words that are only in another place
    is_same = lambda step: step[0] == "stay" and wrong[step[1]][0] == right[step[2]][0] and wrong[step[1]][0][:1].isalpha()
    moved = {}
    for start, (kind, at, _) in enumerate(steps):
        if kind != "remove" or old[at] < FIRST_WORD:
            continue
        for end, (other_kind, _, to) in enumerate(steps):
            if other_kind == "insert" and end not in moved.values() and wrong[at][0] == right[to][0]:
                between = steps[min(start, end) + 1 : max(start, end)]
                if 0 < len(between) <= FARTHEST and all(map(is_same, between)):
                    moved[start] = end
                    break

    items, changes, done, lacks = [], 0, 0, 0
    for index, (kind, at, to) in enumerate(steps):
        if index in moved.values():
            continue
        if kind == "insert":
            if missing[to] and not lacks:
                lacks = missing[to]
                changes += 1
            else:
                items.append([new[to], right[to][1], KEEP, lacks, 0])
                lacks, done = 0, done + 1
            continue
        number, case, meant, distance = old[at], wrong[at][1], KEEP, 0
        if index in moved:
            distance = moved[index] - index
            distance -= 1 if distance > 0 else -1
        elif kind == "remove":
            if not can_go[at]:
                done += 1
                continue
            meant = REMOVE
        elif wrong[at][0] != right[to][0]:
            if new[to] in others[at]:
                meant = new[to]
            else:
                number, case, done = new[to], right[to][1], done + 1
        changes += meant != KEEP or distance != 0
        items.append([number, case, meant, lacks, distance])
        lacks = 0
    items.append([vocabulary.number["<end>"], 0, KEEP, lacks, 0])
    return items, changes, done


def is_usable(right, text, vocabulary):
    """Whether a corrected sentence is good enough to learn from."""
    if NO_SENTENCE.search(text) or not (text[:1].isupper() or text[:1] == '"'):
        return False
    kinds = [piece[0] for piece in right]
    if not SHORTEST <= len(right) <= LONGEST or kinds[-1] not in (".", "?", "!", "<close>"):
        return False
    count = lambda *names: sum(map(kinds.count, names))
    unknown = sum(not 0 < vocabulary.number.get(kind, 0) < vocabulary.known for kind in kinds)
    capitals = [piece[1] for piece in right]
    return (count("<other>", "<number>") <= len(right) // 5 + 1 and count("<open>") == count("<close>")
            and capitals[1:].count(1) <= len(right) // 4 + 1 and capitals.count(2) <= 2 and unknown <= max(1, len(right) // 8))


def start_worker(vocabulary, corruptor):
    global shared
    shared = vocabulary, corruptor


def learn_batch(pairs):
    vocabulary, corruptor = shared
    found = []
    for number, (wrong_text, right_text) in pairs:
        right = [piece for sentence in sentences(right_text) for piece in sentence]
        wrong = [piece for sentence in sentences(wrong_text) for piece in sentence]
        if not is_usable(right, right_text, vocabulary) or not 2 <= len(wrong) <= LONGEST + 2:
            continue
        if wrong[-1][0] not in (".", "?", "!") and right[-1][0] == ".":
            wrong.append(right[-1])  # nobody has to end a message with a period
        items, changes, done = compare([piece[:2] for piece in wrong], [piece[:2] for piece in right], vocabulary, corruptor)
        is_kept = changes > 0 or number % 100 < 100 * UNCHANGED
        if is_kept and changes <= MOST_CHANGES and done <= max(2, len(right) // 4):
            found.append(np.array(items, np.int32))
    return np.concatenate(found or [np.zeros((0, 5), np.int32)]), [len(items) for items in found]


class Pairs:
    """The items of many sentences. Those of number n are from starts[n] to starts[n + 1]."""

    def __init__(self, path, most, vocabulary, corruptor):
        found, lengths = [], []
        with Pool(initializer=start_worker, initargs=(vocabulary, corruptor)) as pool:
            for items, counts in in_order(pool, learn_batch, batched(enumerate(read_pairs(path)), 2000)):
                found.append(items)
                lengths += counts
                if len(lengths) >= most:
                    break
        self.items = np.concatenate(found)
        self.starts = np.append(0, np.cumsum(lengths))

    def pick(self, rng):
        sentence = rng.randrange(len(self.starts) - 1)
        return self.items[self.starts[sentence] : self.starts[sentence + 1]].tolist()
