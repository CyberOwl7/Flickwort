# SPDX-License-Identifier: GPL-3.0-only
"""Puts mistakes into right sentences, as often as people make them, and says how to take them back."""
from collections import Counter, defaultdict
from bisect import bisect

import numpy as np

from choices import ACCENTS
from pieces import FIRST_WORD, KINDS, OPENING, STARTS_UPPER

# what each word can become: itself, up to 14 others, or nothing
CHOICES = 16
# how many rows there are for the starts of words, and as many for their ends
PARTS = 4096
FARTHEST = 6
# the marks and words that can be missing
MARKS = [",", ".", "?", "!", "<open>", "<close>", ":", "-"]
WORDS = {
    "en": "a an the to of in on at for it is are was were be been have has had do does did will would can i you we they he she "
    "that and with not if as from by there about so my your his her their this up out but or",
    "de": "ein eine einen einem einer der die das den dem des zu es ist sind war hat habe haben wird werden wurde kann ich du "
    "wir sie er man sich mich mir dich uns dass und in im an auf für mit von um so auch als nicht aber wenn am zum",
    "es": "el la los las un una de del a al en que y no se lo le les me te nos es son está están hay ha he han por para con su "
    "mi tu si como más muy pero cuando ya",
    "ru": "в на с к и а что не я ты он она мы вы они это бы же ли по за у о из от для до как так но то есть был была было "
    "были если чтобы уже его мне меня тебя тебе все",
    "af": "die n het is was nie te om dat en in op van vir met na by aan as wat ek jy hy sy ons julle hulle dit my jou sal kan "
    "moet wil word se so ook maar daar toe want al geen",
}
# more words that can be too much, whatever was counted
REMOVABLE = {"en": "more most than too very about with from no not into me him you it the"}
# "phone's" and all other words like it that have no row of their own share this one, which is also what a plural can
# become, and the second one is the way back
SHORT_IS, PLURAL = "'s", "-'s"
# how often "phone is" becomes "phone's", how often "my" before it goes away, how often "phones" is written for that,
# for any other "phone's", and "phone's" for "phones"
SHORTENED, BARE, WRONG_SHORT, WRONG_OWNER, WRONG_PLURAL = 0.3, 0.5, 0.6, 0.03, 0.004
# labels for words that stay, and for those that are too much
KEEP, REMOVE = -1, -2
# how often a word is one of its others, whatever was counted
LEAST_WRONG = {"en": 0.0012, "de": 0.0025, "es": 0.002, "ru": 0.002, "af": 0.0025}
# the pairs of the others come from learners, who make more mistakes
COUNTED = {"en": 1.0, "de": 0.5, "es": 0.25, "ru": 0.5, "af": 0.25}
# how often an accent is missing in Spanish. Many people write none in chats.
NO_ACCENT = 0.03
# how often the marks at the start are missing in a Spanish sentence
NO_OPENING = 0.5
# how often one mark is written for another, the wrong one first
WRONG_MARKS = {".?": 0.25, ".!": 0.03, "?.": 0.004, "!.": 0.004, ",.": 0.004, ".,": 0.004}
# "or" becomes "and/or" in some sentences, because people rarely write that. It is often written as one of the last two.
SLASHES = {"en": ("or", "and", "/or", "or", "our"), "de": ("oder", "und", "/oder", "oder", "oder")}
NO_SLASHES = ("",) * 5
SLASHED, WRONG_SLASHES = {"en": 0.08, "de": 0.02, "es": 0.02, "ru": 0.02, "af": 0.02}, 0.85
# Words that are right with and without them. Teachers take them out, but that is style.
OPTIONAL = {"es": {"yo", "tú", "él", "ella", "ellos", "ellas", "nosotros", "nosotras", "usted", "ustedes"}}
# how often each of these is in a wrong sentence: another word, a missing word, a word too much, a comma too much. The
# rest are words in the wrong place.
OTHER, MISSING, EXTRA, EXTRA_COMMA = 0.66, 0.81, 0.89, 0.91
# how often two sentences have nothing between them, and how often the second one starts with a small letter then. "I" is
# less often written small.
JOINED = {"en": 0.09, "de": 0.05, "es": 0.05, "ru": 0.05, "af": 0.05}
LOWER_AFTER, KEPT_LOWER = {"en": 0.85, "de": 0.5, "es": 0.5, "ru": 0.5, "af": 0.5}, 0.3
# what people leave out at the start of messages, and how often
LEFT_UNSAID = {"i am", "are you", "do you", "it is", "that is", "did you", "i will", "i have", "that was", "it was", "i'm", "i",
               "it's", "i'll", "that's", "you", "i've", "we", "we're", "they're"}
UNSAID = 0.12
# how often a sentence gets a word that is a slip of a finger away, where these are known
SLIPPED = 0.1
# how often a sentence gets a mistake from typical.py, and how often a second one
TYPICAL, SECOND_TYPICAL = 0.5, 0.12
DISTANCES = [1, 1, 1, 1, 2, 2, 3, 3, 4, 5, 6, -2, -2, -3, -4]


def hash_of(text):
    """FNV-1a, the same as in recurrent.rs."""
    value = 0x811C9DC5
    for byte in text.encode():
        value = (value ^ byte) * 0x01000193 & 0xFFFFFFFF
    return value ^ value >> 15


def is_plural(word, others, known):
    """Whether an English word could also be a shorter one and "is"."""
    stem = word[:-1]
    return (word[-1] == "s" and word[-2:] != "ss" and len(word) > 3 and word.isalpha() and len(others) < CHOICES - 2
            and stem in others and stem + SHORT_IS not in others and {word, stem} <= known)


class Vocabulary:
    """The words of all languages. Those before `known` have their own row in the table."""

    def __init__(self, texts, choices, common):
        counts, counts_of = Counter(), {}
        for code, text in texts.items():
            seen = np.bincount(text.numbers, minlength=len(text.words)).tolist()
            counts_of[code] = dict(zip(text.words, seen))
            counts.update(counts_of[code])
        known = {"/or", "/oder"}
        for code in texts:
            known |= {word for word in choices[code] if counts_of[code].get(word, 0) >= 6 or common[code].get(word, 0) >= 3}
        known |= {word for word, count in counts.items() if count >= 60}
        # the English plurals, and each with an apostrophe
        english = choices.get("en", {})
        self.shorts = {word: word[:-1] + SHORT_IS for word, others in english.items() if is_plural(word, others, known)}
        known -= {short for short in self.shorts.values() if not english.get(short)}
        known |= {SHORT_IS, PLURAL}
        self.words = KINDS + sorted(known - set(KINDS))
        self.known = len(self.words)
        self.number = {word: number for number, word in enumerate(self.words)}
        self.words += [word for word in counts if word not in self.number]
        self.words += sorted(set(self.shorts.values()) - set(self.words))
        self.number = {word: number for number, word in enumerate(self.words)}
        self.counts = counts_of
        # the rows of the table for each word, and for its end and its start
        self.rows = np.zeros((len(self.words), 3), np.int32)
        shared = self.number[SHORT_IS]
        self.row = np.array([number if number < self.known else shared if word.endswith(SHORT_IS) else 0
                             for number, word in enumerate(self.words)])
        for number, word in enumerate(self.words):
            if number < FIRST_WORD:
                self.rows[number, 0] = number
            else:
                end, start = 1 + hash_of("-" + word[-3:]) % (PARTS - 1), PARTS + hash_of(word[:3] + "-") % PARTS
                self.rows[number] = self.row[number], end, start
        words = sorted({word for code in texts for word in WORDS[code].split()})
        # what can be missing. The first one is nothing.
        self.missing = ["", *MARKS, *(mark for mark in OPENING if "es" in texts), *words]
        self.missing_number = {self.number[word]: at for at, word in enumerate(self.missing) if at}


class Corruptor:
    """Makes mistakes in the sentences of one language."""

    def __init__(self, code, text, vocabulary, choices, groups, changes, counted_words, slips=()):
        self.code, self.vocabulary = code, vocabulary
        number = vocabulary.number
        self.numbers = np.array([number[word] for word in text.words], np.int32)[text.numbers]
        self.cases, self.starts = text.cases, text.starts
        # texts in other languages can have these marks too, but nothing is said about them there
        self.opening = {number[mark] for mark in OPENING if number.get(mark) in vocabulary.missing_number}
        self.comma, self.period, self.question, self.exclamation, self.open, self.close, self.end, self.more = (
            number[kind] for kind in (",", ".", "?", "!", "<open>", "<close>", "<end>", "<more>"))
        self.slashes = [number.get(word, -1) for word in SLASHES.get(code, NO_SLASHES)]
        counts, total = vocabulary.counts[code], len(text.numbers)
        size, known = len(vocabulary.words), vocabulary.known
        is_known = lambda word: number.get(word, known) < known
        share = lambda word: max(counts.get(word, 0), 1) / total

        others = {number[word]: [number[other] for other in found if is_known(other)][: CHOICES - 2]
                  for word, found in choices.items() if is_known(word)}
        for word, found in dict(slips).items():
            if is_known(word):
                others.setdefault(number[word], []).extend(number[other] for other in found if is_known(other))
        short_is, plural = number[SHORT_IS], number[PLURAL]
        # what each plural is with an apostrophe, and the other way round, and the plural of each word
        self.shorts, self.plurals, self.plural_of = {}, {}, {}
        if code == "en":
            self.shorts = {number[word]: number[short] for word, short in vocabulary.shorts.items()}
            self.plurals = {short: word for word, short in self.shorts.items() if short >= known}
            self.plural_of = {number[word[:-1]]: number[word] for word in vocabulary.shorts}
            for word in self.shorts:
                others[word].append(short_is)
            others[short_is] = [plural]
        self.is_word, self.short_is, self.plural = number.get("is"), short_is, plural
        for one, other in ((".", "?"), (".", "!"), (",", "."), (",", ";"), (",", ":")):
            others.setdefault(number[one], []).append(number[other])
            others.setdefault(number[other], []).append(number[one])
        self.choices = np.zeros((known, CHOICES - 1), np.int32)
        self.choices[:, 0] = np.arange(known)
        for word, found in others.items():
            self.choices[word, 1 : 1 + len(found[: CHOICES - 2])] = found[: CHOICES - 2]

        own = [number[word] for word in WORDS[code].split()]
        extra = Counter({word: count for (word, right), count in changes.items()
                         if right == "" and len(word) > 1 and word[0].isalpha() and is_known(word) and word not in OPTIONAL.get(code, ())})
        removable = {*own, *(number[word] for word, _ in extra.most_common(90))}
        removable |= {number[word] for word in REMOVABLE.get(code, "").split()}
        self.removable = np.zeros(known, bool)
        self.removable[[*removable, self.comma]] = True
        self.has_choice = (self.choices[:, 1] > 0) | self.removable

        # how often each word is written as one of the others
        grouped = {(one, other) for group in groups for one in group for other in group}
        written = defaultdict(list)
        for wrong, found in others.items():
            for right in found:
                if right in (short_is, plural):
                    continue  # see mix_up_plurals
                pair = vocabulary.words[wrong], vocabulary.words[right]
                if wrong < FIRST_WORD:
                    rate = WRONG_MARKS.get("".join(pair), 0.001)
                else:
                    rate = changes[pair] / counted_words / share(pair[1])
                    if code == "es" and pair[0] != pair[1] and pair[0] == pair[1].translate(ACCENTS):
                        rate += NO_ACCENT / COUNTED[code]
                    rate = min(rate, 0.15 if code == "es" else 0.05) * COUNTED[code] + LEAST_WRONG[code] + (0.002 if pair in grouped else 0)
                written[right].append((wrong, rate))
        if code == "en":
            written[number["a"]].append((number["an"], 0.012))
            written[number["an"]].append((number["a"], 0.05))
        for slash in (number["/or"], number["/oder"]):
            if slash in written:
                written[slash] = [(wrong, 5 * rate) for wrong, rate in written[slash]]
        # what is written for each word by a slip
        self.slips = defaultdict(list)
        for wrong, meant in dict(slips).items():
            for right in meant:
                if is_known(wrong) and is_known(right) and number[right] in self.choices[number[wrong], 1:]:
                    self.slips[number[right]].append(number[wrong])
        self.slips = dict(self.slips)
        self.wrong = {right: ([wrong for wrong, _ in found], np.cumsum([rate for _, rate in found]).tolist())
                      for right, found in written.items()}
        self.other_rate = np.zeros(size)
        for right, (_, rates) in self.wrong.items():
            self.other_rate[right] = min(rates[-1], 0.4)
        self.missing_rate = np.zeros(size)
        for word in own:
            name = vocabulary.words[word]
            rate = changes["", name] / counted_words / share(name) * (1 if code == "en" else 0.6)
            self.missing_rate[word] = min(0.2, rate + 0.002)
        self.extra = sorted(removable)
        self.extra_rates = np.cumsum([changes[vocabulary.words[word], ""] + (150 if code == "en" else 4) for word in self.extra]).tolist()
        self.is_common = np.zeros(size, bool)
        top = sorted(counts, key=lambda word: -counts[word])[:400]
        self.is_common[[number[word] for word in top if word[:1].isalpha()]] = True

    def corrupt(self, sentence, rng, typical=None, kind=None):
        """Returns what is written in place of the sentence with this number: for each word and mark its number, its case,
        what it should be ([KEEP], [REMOVE] or a number), what is missing before it, and how far it has to move.
        `typical` makes some of the mistakes, and always one of this `kind` if there is one."""
        missing, chance = self.vocabulary.missing_number, rng.random
        start, end = self.starts[sentence], self.starts[sentence + 1]
        numbers, cases = self.numbers[start:end].tolist(), self.cases[start:end].tolist()
        is_short = self.code == "en" and kind is None and chance() < UNSAID and self.leave_unsaid(numbers, cases, rng)
        after = int(self.starts[sentence + 2]) if sentence + 2 < len(self.starts) else 0
        joint = None
        if after and not is_short and chance() < JOINED[self.code] and numbers[-1] == self.period and after - start < 44 and self.open not in numbers:
            # two sentences with nothing between them
            if self.numbers[end] >= FIRST_WORD:
                joint = len(numbers) - 1
                numbers[-1:] = self.numbers[end:after].tolist()
                cases[-1:] = self.cases[end:after].tolist()
                if chance() < (KEPT_LOWER if self.is_i(numbers[joint]) else LOWER_AFTER[self.code]):
                    cases[joint] = 0
        short = self.shorten(numbers, cases, rng) if joint is None else None
        slash = self.add_slash(numbers, cases, rng) if joint is None else None
        items = [[number, case, KEEP, 0, 0] for number, case in zip(numbers, cases)] + [[self.end, 0, KEEP, 0, 0]]
        if slash is not None and chance() < WRONG_SLASHES:
            items[slash][0], items[slash][2] = rng.choice(self.slashes[3:]), items[slash][0]
        if joint is not None:
            items[joint][3] = missing[self.period]
        self.mix_up_plurals(items, short, rng)
        self.drop_marks(items, rng)
        is_typical = typical is not None and (kind or chance() < TYPICAL) and typical.change(items, rng, kind)
        if is_typical and chance() < SECOND_TYPICAL:
            typical.change(items, rng)
        if chance() > (0.75 if is_typical else 0.38):
            few = chance()
            count = 1 if few < 0.55 else 2 if few < 0.82 else 3
            if len(items) > 25:
                count += chance() < 0.5
            for _ in range(count):
                if len(items) < 3:
                    break
                self.change_word(items, rng)
        if self.slips and kind is None and chance() < SLIPPED:
            self.slip(items, rng)
        if len(items) > 4 and chance() < 0.16:  # the user still writes
            del items[rng.randrange(3, len(items)) :]
            items.append([self.more, 0, KEEP, 0, 0])
            for at, item in enumerate(items):
                if at + item[4] >= len(items) - 1:
                    item[4] = 0  # its place is not there yet
        few = chance()
        if few < 0.12:
            for item in items:
                item[1] = 0
        elif few < 0.18:
            items[0][1] = 0
        if chance() < 0.12:
            # words that nobody knows are everywhere
            item = items[rng.randrange(len(items) - 1)]
            if item[0] >= FIRST_WORD and item[2] == KEEP:
                item[0] = rng.randrange(self.vocabulary.known, len(self.vocabulary.words))
        return items

    def leave_unsaid(self, numbers, cases, rng):
        """Turns "I am sending it now" into "Sending it now", which is no mistake in a chat."""
        words = [self.vocabulary.words[number] for number in numbers[:3]]
        count = 2 if " ".join(words[:2]) in LEFT_UNSAID else int(words[0] in LEFT_UNSAID)
        if len(numbers) < 5 or not count or numbers[count] < FIRST_WORD or count == 1 and words[1] in ("is", "was", "am", "are"):
            return False
        del numbers[:count], cases[:count]
        if rng.random() < 0.6:
            cases[0] = STARTS_UPPER
        return True

    def is_i(self, number):
        return self.vocabulary.words[number].split("'")[0] == "i"

    def shorten(self, numbers, cases, rng):
        """Turns "the phone is ringing" into "the phone's ringing" now and then, and returns the number of that word."""
        if not self.plural_of or self.is_word not in numbers or rng.random() >= SHORTENED:
            return None
        for at in range(1, len(numbers) - 2):
            if numbers[at] != self.is_word or numbers[at - 1] not in self.plural_of or numbers[at + 1] < FIRST_WORD:
                continue
            short = self.shorts[self.plural_of[numbers[at - 1]]]
            if short < self.vocabulary.known:
                return None
            numbers[at - 1 : at + 1] = [short]
            del cases[at]
            if at == 2 and rng.random() < BARE:
                # "Phone's ringing"
                case = cases[0]
                del numbers[0], cases[0]
                cases[0] = max(cases[0], case)
            return short
        return None

    def mix_up_plurals(self, items, short, rng):
        for item in items:
            if item[2] != KEEP:
                continue
            word = item[0]
            if word in self.plurals:
                if rng.random() < (WRONG_SHORT if word == short else WRONG_OWNER):
                    item[0], item[2] = self.plurals[word], self.short_is
            elif self.shorts.get(word, 0) >= self.vocabulary.known and rng.random() < WRONG_PLURAL:
                item[0], item[2] = self.shorts[word], self.plural

    def add_slash(self, numbers, cases, rng):
        """Turns "or" into "and/or" now and then, and returns where that is."""
        one, *both = self.slashes[:3]
        if one not in numbers or rng.random() >= SLASHED[self.code]:
            return None
        at = numbers.index(one)
        if not 0 < at < len(numbers) - 1 or min(numbers[at - 1], numbers[at + 1]) < FIRST_WORD:
            return None
        numbers[at : at + 1], cases[at : at + 1] = both, [0, 0]
        return at + 1

    def drop_marks(self, items, rng):
        missing, chance = self.vocabulary.missing_number, rng.random
        drops_all, drops_some = chance() < 0.25, chance() < 0.4
        at = 0
        while at < len(items):
            is_comma = items[at][0] == self.comma and items[at][3] == 0 and at + 1 < len(items)
            if is_comma and (drops_all or drops_some and chance() < 0.4):
                items[at + 1][3] = missing[self.comma]
                del items[at]
            else:
                at += 1
        if any(item[0] in self.opening for item in items) and chance() < NO_OPENING:
            for at in reversed(range(len(items) - 1)):
                if items[at][0] in self.opening and items[at][3] == items[at + 1][3] == 0:
                    items[at + 1][3] = missing[items[at][0]]
                    del items[at]
        quotes = [at for at, item in enumerate(items) if item[0] in (self.open, self.close)]
        if quotes and chance() < 0.6:
            if chance() < 0.25:
                quotes = [rng.choice(quotes)]
            for at in reversed(quotes):
                if items[at][3] == items[at + 1][3] == 0:
                    is_open = items[at][0] == self.open
                    items[at + 1][3] = missing[items[at][0]]
                    del items[at]
                    if not is_open or self.code != "en" or at == 0:
                        continue
                    # he said I love you, she asked are you okay
                    if items[at][1] == STARTS_UPPER and chance() < 0.6 and not self.is_i(items[at][0]):
                        items[at][1] = 0
                    if items[at - 1][0] == self.comma and items[at - 1][3] == 0 and chance() < 0.4:
                        del items[at - 1]
        if len(items) > 2 and items[-2][0] in (self.period, self.question, self.exclamation) and items[-1][3] == items[-2][3] == 0:
            few, mark = chance(), items[-2][0]
            if few < 0.22:
                items[-1][3] = missing[mark]
                del items[-2]
            elif few < 0.40 and mark == self.question:
                items[-2][0], items[-2][2] = self.period, mark
            elif few < 0.225:
                items[-2][0], items[-2][2] = self.exclamation if mark == self.question else self.question, mark

    def slip(self, items, rng):
        """Writes "gears" for "years"."""
        places = [item for item in items if item[2] == KEEP and item[4] == 0 and item[0] in self.slips]
        if places:
            item = rng.choice(places)
            item[0], item[2] = rng.choice(self.slips[item[0]]), item[0]

    def change_word(self, items, rng):
        """Makes one mistake, or none if it does not fit here."""
        missing, chance = self.vocabulary.missing_number, rng.random
        kind, count = chance(), len(items) - 1
        is_word = lambda item: item[0] >= FIRST_WORD and item[0] not in self.opening
        if kind < OTHER:
            rates = [self.other_rate[item[0]] if item[2] == KEEP and item[4] == 0 else 0 for item in items]
            if sum(rates) <= 0:
                return
            item = rng.choices(items, rates)[0]
            words, sums = self.wrong[item[0]]
            item[2] = item[0]
            item[0] = words[min(bisect(sums, chance() * sums[-1]), len(words) - 1)]
        elif kind < MISSING:
            is_free = lambda at: items[at][2] == KEEP and items[at][3] == items[at][4] == items[at + 1][3] == 0
            rates = [self.missing_rate[items[at][0]] if is_free(at) else 0 for at in range(count)]
            if sum(rates) <= 0:
                return
            at = rng.choices(range(count), rates)[0]
            items[at + 1][3] = missing[items[at][0]]
            if at == 0 and items[1][1] == 0 and is_word(items[1]):
                items[1][1] = items[0][1]
            del items[at]
        elif kind < EXTRA:
            at = rng.randrange(1, count + 1)
            word = self.extra[min(bisect(self.extra_rates, chance() * self.extra_rates[-1]), len(self.extra) - 1)]
            if items[at][3] == 0 and word not in (items[at - 1][0], items[at][0]):
                items.insert(at, [word, 0, REMOVE, 0, 0])
        elif kind < EXTRA_COMMA:
            at = rng.randrange(1, count + 1)
            if items[at][3] == 0 and is_word(items[at]) and is_word(items[at - 1]):
                items.insert(at, [self.comma, 0, REMOVE, 0, 0])
        else:
            is_free = lambda item: self.is_common[item[0]] and item[2] == KEEP and item[3] == item[4] == 0
            places = [at for at in range(count) if is_free(items[at])]
            if not places:
                return
            at, distance = rng.choice(places), rng.choice(DISTANCES)
            to = at + distance
            if not 0 <= to < count:
                return
            passed = items[min(at, to) : max(at, to) + 1]
            behind = [items[to + 1]] if distance > 0 else []
            if any(item[3] or item[4] for item in passed + behind) or not all(map(is_word, passed)) or items[at][0] == items[to][0]:
                return
            item = items.pop(at)
            if at == 0:
                item[1] = 0
            items.insert(to, item)
            item[4] = -distance
