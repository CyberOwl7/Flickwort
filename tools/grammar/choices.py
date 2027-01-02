# SPDX-License-Identifier: GPL-3.0-only
"""Decides for each word what it could be instead: other forms of it, and words that people mix up with it."""
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).parents[2]
# the most others for one word
MOST = 15
# how common a word must be at least, as a Zipf frequency
LEAST_COMMON = {"en": 2.3, "de": 2.0, "es": 2.3, "ru": 2.5, "af": 2.3}
# How often a mistake must have been seen. There are far fewer sentences in the other languages.
LEAST_SEEN = {"en": 40, "de": 3, "es": 3, "ru": 5, "af": 1}
# the tags of german-pos-dict for words that change their form. Participles belong to their verb.
CHANGING = {"SUB": "SUB", "VER": "VER", "ADJ": "ADJ", "PRO": "PRO", "ART": "ART", "PA1": "PA1", "PA2": "VER"}
# the same for what grammar/dump_forms_ru.py writes
CHANGING_RUSSIAN = {"NOUN": "N", "ADJF": "A", "ADJS": "A", "COMP": "A", "VERB": "V", "INFN": "V", "GRND": "V", "PRTF": "P",
                    "PRTS": "P", "NPRO": "R", "NUMR": "U"}
# what Afrikaans verbs can start with that goes before the "ge"
SEPARABLE = "aan af agter by deur in mee na neer om onder oor op saam teen terug toe uit vas voor weg".split()
ACCENTS = str.maketrans("áéíóú", "aeiou")
# where the letters are on the keyboard, for the slips that make another word, and letters that sound alike
ROWS = {"en": ("qwertyuiop", "asdfghjkl", "zxcvbnm"), "de": ("qwertzuiopü", "asdfghjklöä", "yxcvbnm")}
SOUNDS = {"en": ("td", "bp", "fv", "szc", "gkc", "mn"), "de": ("td", "bp", "fvw", "sz", "gk", "mn", "eä")}
# how common the word that was meant must be, and the other one, how many a word gets, and how long its list can be then
SLIP_MEANT, SLIP_WRITTEN, MOST_SLIPS, FULL = 3.9, 3.0, 5, 12


def read_words(code):
    """Returns how common each word is, in lowercase."""
    common = {}
    for line in open(ROOT / f"engine/words/words_{code}.txt", encoding="utf-8"):
        word, frequency = (line.rstrip("\n").split("\t") + [""])[:2]
        if word[:1] in "~=!/#+>-":
            continue
        try:
            word = word.lower().replace("ё", "е").lstrip("'")
            common[word] = max(float(frequency), common.get(word, 0))
        except ValueError:
            continue
    return common


def read_groups(code):
    """Returns the groups of words that are mixed up, from here and from confused_<code>.txt."""
    groups = []
    for path in (ROOT / f"tools/grammar/groups_{code}.txt", ROOT / f"tools/confused_{code}.txt"):
        if not path.exists():
            continue
        lines = open(path, encoding="utf-8")
        groups += [line.replace(" > ", " ").lower().split() for line in lines if not line.startswith("#")]
    return groups


def spanish_kinds(tags):
    """Yields what the words with these tags of spanish-pos-dict have in common with other forms of the same one: verbs have
    more of them than a word can have choices."""
    if tags[0] in "NADP":
        yield tags[0]
    elif tags[0] == "V" and ":" not in tags:
        mood, person = tags[2:4], tags[4:6]
        yield mood
        if mood[0] in "GN" or tags[2:6] in ("IP3S", "IP1S", "IS3S") or tags[2:7] == "P00SM":
            yield "short"
        for tenses in (("IP", "SP"), ("II", "IS"), ("IF", "IC"), ("SI", "IC"), ("IP", "IS")):
            if mood in tenses:
                yield tenses, person


def with_e(word):
    """Yields how an Afrikaans word may be written with an "e" at its end: "grote", "manne", "briewe", "hoë", "goeie"."""
    yield word + "e"
    yield word + "te"
    start, last, before = word[:-1], word[-1], word[-3:-1]
    if before in ("aa", "ee", "oo", "uu"):
        yield word[:-2] + last + "e"
        yield word[:-2] + {"g": "ë" if before != "aa" else "e", "d": "ë"}.get(last, "we" if last == "f" else last + "e")
    elif last not in "aeiouy" and before[-1:] in tuple("aeiou"):
        yield word + last + "e"
        yield start + "wwe"
    if last == "f":
        yield start + "we"
    if last == "g":
        yield start + ("e" if before[-1:] == "a" else "ë")
    if last == "d":
        yield from (start, start + "e", start + "ie")


def afrikaans_forms(common):
    """Yields the sets of forms of the Afrikaans words, which follow from how they are written. Verbs only have one more, as
    in "gewerk" or "aangekom"."""
    found = {word for word, frequency in common.items() if frequency >= LEAST_COMMON["af"] and len(word) > 2 and word.isalpha()}
    for word in found:
        longer = [other for other in with_e(word) if other in found]
        ends = [word + end for end in ("s", "ste", "er", "der")] + [other + "r" for other in longer]
        own = {word, *longer, *(other for other in ends if other in found)}
        if len(own) > 1:
            yield own
        past = ["ge" + word, *(start + "ge" + word[len(start):] for start in SEPARABLE if word.startswith(start))]
        for other in past:
            if other in found:
                yield {word, other}
        if word.endswith("ie") and word + "s" in found:
            yield {word, word + "s"}


def forms(code, common, path):
    """Yields the sets of words that are forms of the same one. `path` is not needed for English and Afrikaans."""
    sets = defaultdict(set)
    if code == "af":
        return afrikaans_forms(common)
    if code == "de":
        for line in open(path, encoding="utf-8"):
            word, stem, tags = line.rstrip("\n").lower().split("\t")
            kind = CHANGING.get(tags.split(":")[0].upper())
            if kind and common.get(word, 0) >= LEAST_COMMON[code]:
                sets[stem, kind].add(word)
    elif code in ("es", "ru"):
        for line in open(path, encoding="utf-8"):
            word, stem, tags = line.rstrip("\n").split("\t")
            word = word.lower()
            if common.get(word, 0) >= LEAST_COMMON[code]:
                for kind in spanish_kinds(tags) if code == "es" else [CHANGING_RUSSIAN.get(tags)]:
                    if kind:
                        sets[stem.lower(), kind].add(word)
        if code == "ru":
            # "учит" and "учится"
            for word in common:
                if word[-2:] in ("ся", "сь") and common[word] >= LEAST_COMMON[code] <= common.get(word[:-2], 0):
                    sets[word, "ся"].update((word, word[:-2]))
    else:
        import lemminflect
        for word, frequency in common.items():
            if frequency >= LEAST_COMMON[code] and word.isalpha():
                for kind, stems in lemminflect.getAllLemmas(word).items():
                    for stem in stems:
                        sets[stem, kind].add(word)
    return sets.values()


def accent_pairs(common):
    """Yields the Spanish words that become another one without their accents, and that one."""
    for word in common:
        plain = word.translate(ACCENTS)
        if plain != word and min(common[word], common.get(plain, 0)) >= LEAST_COMMON["es"]:
            yield word, plain


def slips(code, common, found):
    """Returns for each word the common ones that are one slip of a finger or one letter with the same sound away, like
    "gears" for "years", without those that are in `found` already. Only English and German have them so far."""
    if code not in ROWS:
        return {}
    place = {letter: (column + 0.5 * row, row) for row, letters in enumerate(ROWS[code]) for column, letter in enumerate(letters)}
    near = {one: [other for other, (x, y) in place.items() if other != one and abs(x - at) <= 1 and abs(y - row) <= 1]
            for one, (at, row) in place.items()}
    for letters in SOUNDS[code]:
        for one in letters:
            near[one] = sorted({*near[one], *letters} - {one})
    written = defaultdict(list)
    for meant, frequency in common.items():
        if frequency < SLIP_MEANT or len(meant) < 3 or not set(meant) <= place.keys():
            continue
        wrong = set()
        for at, letter in enumerate(meant):
            start, end = meant[:at], meant[at + 1 :]
            wrong |= {start + end, start + letter + letter + end, start + end[:1] + letter + end[1:]}
            wrong |= {start + other + end for other in near[letter]}
            wrong |= {start + letter + other + end for other in near[letter]}
        for word in wrong - {meant}:
            if len(word) > 1 and common.get(word, 0) >= SLIP_WRITTEN:
                written[word].append(meant)
    result = {}
    for word, others in written.items():
        own = found.get(word, [])
        others = sorted(set(others) - set(own), key=lambda other: -common[other])
        if others := others[: max(0, min(MOST_SLIPS, FULL - len(own)))]:
            result[word] = others
    return result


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
    if code == "es":
        for word, plain in accent_pairs(common):
            scores[word][plain] += 4
            scores[plain][word] += 4
    for group in groups:
        words = [word for word in group if word[0] == "/" or common.get(word, 0) > 1 or "'" in word]
        for word in words:
            for other in words:
                if word != other:
                    scores[word][other] += 3 + common.get(other, 3) / 10
    return {word: [other for other, _ in others.most_common(MOST)] for word, others in scores.items()}
