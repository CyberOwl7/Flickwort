# SPDX-License-Identifier: GPL-3.0-only
"""Decides for each word what it could be instead: other forms of it, and words that people mix up with it."""
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).parents[2]
# the most others for one word
MOST = 15
# how common a word must be at least, as a Zipf frequency
LEAST_COMMON = {"en": 2.3, "de": 2.0}
# How often a mistake must have been seen. There are far fewer German sentences.
LEAST_SEEN = {"en": 40, "de": 3}
# the tags of german-pos-dict for words that change their form. Participles belong to their verb.
CHANGING = {"SUB": "SUB", "VER": "VER", "ADJ": "ADJ", "PRO": "PRO", "ART": "ART", "PA1": "PA1", "PA2": "VER"}


def read_words(code):
    """Returns how common each word is, in lowercase."""
    common = {}
    for line in open(ROOT / f"engine/words/words_{code}.txt", encoding="utf-8"):
        word, frequency = (line.rstrip("\n").split("\t") + [""])[:2]
        if word[:1] in "~=!/#+>-":
            continue
        try:
            common[word.lower()] = max(float(frequency), common.get(word.lower(), 0))
        except ValueError:
            continue
    return common


def read_groups(code):
    """Returns the groups of words that are mixed up, from here and from confused_<code>.txt."""
    groups = []
    for path in (ROOT / f"tools/grammar/groups_{code}.txt", ROOT / f"tools/confused_{code}.txt"):
        lines = open(path, encoding="utf-8")
        groups += [line.replace(" > ", " ").lower().split() for line in lines if not line.startswith("#")]
    return groups


def forms(code, common, path):
    """Yields the sets of words that are forms of the same one. `path` is only needed for German."""
    sets = defaultdict(set)
    if code == "de":
        for line in open(path, encoding="utf-8"):
            word, stem, tags = line.rstrip("\n").lower().split("\t")
            kind = CHANGING.get(tags.split(":")[0].upper())
            if kind and common.get(word, 0) >= LEAST_COMMON[code]:
                sets[stem, kind].add(word)
    else:
        import lemminflect
        for word, frequency in common.items():
            if frequency >= LEAST_COMMON[code] and word.isalpha():
                for kind, stems in lemminflect.getAllLemmas(word).items():
                    for stem in stems:
                        sets[stem, kind].add(word)
    return sets.values()


def choices(code, common, groups, changes, path):
    """Returns the list of others for each word, the likeliest first. `changes` is from mistakes.py."""
    least = LEAST_COMMON[code]
    is_common = lambda word: common.get(word, 0) >= least
    scores = defaultdict(Counter)
    for words in forms(code, common, path):
        for word in words:
            for other in words - {word}:
                scores[word][other] = max(scores[word][other], 1 + common.get(other, 0) / 10)
    if code == "en":
        for word in filter(is_common, list(common)):
            if word.endswith("ly"):
                plain = word[:-2]
                if not is_common(plain) and plain.endswith("i"):
                    plain = plain[:-1] + "y"
                if is_common(plain) and len(plain) > 3:
                    scores[word][plain] = scores[plain][word] = 1.2
    totals = Counter()
    for (wrong, right), count in changes.items():
        if " " not in wrong + right:
            totals[wrong] += count
    for (wrong, right), count in changes.items():
        if count < LEAST_SEEN[code] or wrong == right or not (wrong[:1].isalpha() and right[:1].isalpha()) or " " in wrong + right:
            continue
        share = count / totals[wrong]
        if is_common(wrong) and is_common(right) and (share > 0.02 or right in scores[wrong]):
            # rare words are mostly misspelled ones, which are not for this network
            scores[wrong][right] += 30 * share + (2 if common[wrong] > 5 else 0)
    for group in groups:
        words = [word for word in group if word[0] == "/" or common.get(word, 0) > 1 or "'" in word]
        for word in words:
            for other in words:
                if word != other:
                    scores[word][other] += 3 + common.get(other, 3) / 10
    return {word: [other for other, _ in others.most_common(MOST)] for word, others in scores.items()}
