# SPDX-License-Identifier: GPL-3.0-only
"""Puts the mistakes into right English sentences that people make because of a rule, like "I look forward to meet you" or
"me and him goes". Mistakes that only follow how often words are mixed up hardly ever make these, see corrupt.py."""
from collections import defaultdict

from corrupt import KEEP, REMOVE
from pieces import FIRST_WORD, STARTS_UPPER


def words(text):
    return set(text.split())


OBJECTS = {"i": "me", "he": "him", "she": "her", "we": "us", "they": "them"}
SUBJECTS = {other: one for one, other in OBJECTS.items()}
PRONOUNS = words("i you he she it we they")
BE = words("is are am was were")
SHORT_BE = words("i'm you're he's she's it's we're they're that's there's isn't aren't wasn't weren't")
MODAL = words("will would can could should must may might shall can't won't couldn't wouldn't shouldn't cannot i'll you'll he'll "
              "she'll it'll we'll they'll")
DO = words("do does did don't doesn't didn't")
HAVE = words("have has had haven't hasn't hadn't i've you've we've they've")
# what verbs that end with "ing" follow
BEFORE_ING = words("of in at for without by about from before after on with against despite instead besides")
BEFORE_TO_ING = words("forward used accustomed addition committed object opposed dedicated devoted close addicted")
VERBS_BEFORE_ING = words("enjoy enjoys enjoyed avoid avoids avoided suggest suggests suggested finish finished finishes mind keep "
                         "keeps kept consider considered considering recommend recommended recommends imagine practice admit "
                         "admitted deny denied risk miss missed quit worth busy")
BEFORE_TO = words("want wants wanted need needs needed decide decided decides hope hoped hopes plan planned plans able try tried "
                  "trying promised promise agreed agree refuse refused learn learned expect expected wish ready happy glad "
                  "going supposed have has had wait allowed forgot forget offered seems seem afraid sorry nice easy hard "
                  "difficult important time way me him her us them") | PRONOUNS
ASKING = words("what where when why how who which")
AUXILIARIES = words("is are was were do does did can could will would should have has had am don't doesn't didn't isn't aren't "
                    "can't won't")
NEGATIVE = words("not never don't doesn't didn't can't won't isn't aren't wasn't weren't couldn't wouldn't shouldn't haven't "
                 "hasn't hadn't cannot nobody without")
DOUBLED = dict(any="no", anything="nothing", anybody="nobody", anyone="nobody", ever="never", anywhere="nowhere")
PAST = words("yesterday ago last earlier when")
MONTHS = words("january february march april may june july august september october november december")
DAYS = words("monday tuesday wednesday thursday friday saturday sunday mondays fridays sundays saturdays")
SPANS = words("days years hours weeks months minutes while year long time")
OFTEN = words("always never often usually already just still sometimes probably also ever")
AGREEMENT = dict(zip("is are was were has have doesn't don't does do isn't aren't wasn't weren't hasn't haven't".split(),
                     "are is were was have has don't doesn't do does aren't isn't weren't wasn't haven't hasn't".split()))
MANY = words("many these those few two three four five several both all some of <number> new")
ONE = words("a an this every each one another")
QUANTITIES = dict(many="much", much="many", these="this", those="that", this="these", few="little", little="few")
STARTS_CLAUSE = words(", that when if because so and but . while then")
# words, what follows them, and what people put there instead. "" is nothing.
FOLLOWED = [(words(before), right, wrong.split(" ")) for before, right, wrong in (line.split(":") for line in """
depend depends depended depending dependent:on:of from in at
relies rely reliant:on:in at of
married engaged:to:with
interested:in:on at for about by
good bad great better terrible:at:in on with
afraid scared proud aware full capable jealous tired sick fond:of:from for about with to
arrive arrived arrives arriving:at:to in
arrive arrived arrives arriving:in:to at
listen listens listened listening:to: at
wait waiting waited waits:for: on to
different:from:of to than
agree agrees agreed disagree:with:to of
responsible sorry famous:for:of from about
similar:to:with as of
belong belongs belonged:to: with for
born:in:at on
believe believes believed succeed participate:in:to on at of
think thinking thought:about:in on
look looking looked looks:at:to on in
look looking looked looks:for:to after at
focus focused focusing concentrate:on:in at of to
worried worry excited angry:about:for of from with
suffer suffering suffers suffered prevent:from:of by with
congratulations congratulate:on:for to
reason need demand cure:for:of to
apologize apply applied:for:about of to
spend spent:on:for in to
invited welcome addicted allergic according due close:to:in with of at from
bored covered filled satisfied familiar:with:of from by at
laugh laughing laughed:at:about of on
pay paid paying:for: of
ask asked asking asks:for: about
talk talking talked speak:to: at
talk talking talked speak:about:of on for
dream:of:from with
think heard:of:from for""".strip().split("\n"))]
# words that nothing follows, and what people put behind them
NOT_FOLLOWED = [(words(before), wrong.split()) for before, wrong in (
    ("discuss discussed discussing mention mentioned", "about of"),
    ("tell told ask asked call called help helped answer answered marry married contact join thank reach", "to with"),
    ("enter entered entering", "to in into"), ("lack lacks need needs", "of for"))]
AFTER_VERB = words("me him her us them you it this that the my your our his")
RATHER = dict(worst=["worse"], worse=["worst"], best=["better"], better=["best"], than=["then", "that", "as"], fewer=["less"],
              well=["good"], badly=["bad"], really=["real"])
MIXED_UP = {"its": ["it's"], "your": ["you're", "you", "yours"], "their": ["there", "they're"], "whose": ["who's"],
            "there": ["their", "they're"], "my": ["me", "mine", "i"], "mine": ["my"], "too": ["to", "two"], "than": ["then"],
            "then": ["than"], "yours": ["your"], "hers": ["her"], "off": ["of"], "of": ["off", "from"], "where": ["were"],
            "were": ["where", "was"], "know": ["no"], "hear": ["here"], "they're": ["their", "there"], "you're": ["your"],
            "it's": ["its"], "who's": ["whose"]}
# words that more often are something else than a verb
NO_VERBS = words("is are am was were be been being 's have has had do does did will can like well to not and or in on")
# how much less often than the others the most common kinds are picked
WEIGHTS = dict(confuse=0.2, agree=0.35, article=0.3, case=0.6, mix_up=0.8, number=0.6)
# kinds for which sentences are looked for, because few have a place for them
RARE = ("without_be after_modal without_subject case number agree both both_first you_and_me negative indirect indirect_time as_as done compare ing past_time rather question perfect "
        "when followed to_verb past not_followed after_be order adverb").split()
# more common words are left to corrupt.py
MOST_COMMON = 300_000


class Forms:
    """What the words are in English grammar."""

    def __init__(self, known):
        import lemminflect
        self.verbs, self.compared, self.nouns, self.adjectives = {}, {}, {}, set()
        known = {word for word in known if word.isalpha()}
        for word in sorted(known):
            stems = lemminflect.getAllLemmas(word)
            for stem in stems.get("VERB", ()) if word not in NO_VERBS else ():
                forms = lemminflect.getAllInflections(stem, upos="VERB")
                usual = {tag: found[0] for tag, found in forms.items() if found and found[0] in known}
                tags, _ = self.verbs.setdefault(word, (set(), usual))
                tags |= {tag for tag, found in forms.items() if word in found}
            for stem in stems.get("ADJ", ()):
                forms = lemminflect.getAllInflections(stem, upos="ADJ")
                for tag in ("JJR", "JJS"):
                    if word in forms.get(tag, ()) and stem != word and stem in known:
                        self.compared[word] = tag, stem
            if "ADJ" in stems:
                self.adjectives.add(word)
            if "NOUN" in stems:
                stem = stems["NOUN"][0]
                plural = (lemminflect.getAllInflections(word, upos="NOUN").get("NNS") or [""])[0]
                self.nouns[word] = ("plural", stem) if word != stem else ("singular", plural)


class Typical:
    """Changes the items that Corruptor.corrupt works on. Each kind of mistake is a method that first says whether it fits
    at a place, and then makes it."""

    def __init__(self, vocabulary, corruptor, groups):
        self.vocabulary = vocabulary
        listed = vocabulary.words[: vocabulary.known]
        self.forms = Forms(listed)
        self.others = {word: {listed[other] for other in corruptor.choices[number, 1:] if other}
                       for number, word in enumerate(listed)}
        self.removable = {word for number, word in enumerate(listed) if corruptor.removable[number]}
        self.counts = vocabulary.counts["en"]
        self.grouped = defaultdict(list)
        for group in groups:
            for right in group:
                self.grouped[right] += [wrong for wrong in group if wrong != right and right in self.others.get(wrong, ())
                                        and "/" not in wrong + right]
        self.kinds = [name[5:] for name in dir(self) if name.startswith("make_")]

    def change(self, items, rng, only=None):
        """Makes one mistake, of the kind `only` if there is one. Returns whether there was a place for it."""
        self.items, self.rng = items, rng
        self.read()
        kinds = [only] if only else sorted(self.kinds, key=lambda kind: rng.random() ** (1 / WEIGHTS.get(kind, 1)), reverse=True)
        for kind in kinds:
            make = getattr(self, f"make_{kind}")
            places = [at for at in range(len(items) - 1) if self.is_free[at] and make(at, False)]
            rng.shuffle(places)
            if any(make(at, True) for at in places[:3]):
                return True
        return False

    def kinds_in(self, numbers):
        """Yields the RARE kinds that fit somewhere in a sentence."""
        self.items = [[number, 0, KEEP, 0, 0] for number in numbers] + [[self.vocabulary.number["<end>"], 0, KEEP, 0, 0]]
        self.read()
        for kind in RARE:
            make = getattr(self, f"make_{kind}")
            if any(make(at, False) for at in range(len(numbers))):
                yield kind

    def read(self):
        self.words = [self.vocabulary.words[item[0]] for item in self.items]
        self.is_free = [item[2] == KEEP and item[3] == item[4] == 0 for item in self.items]

    def word(self, at):
        return self.words[at] if 0 <= at < len(self.words) else ""

    def is_verb(self, at, tag):
        return tag in self.forms.verbs.get(self.word(at), ((),))[0]

    def form(self, at, *tags):
        return self.forms.verbs[self.words[at]][1].get(self.rng.choice(tags))

    def is_noun(self, at, kind=None):
        noun = self.forms.nouns.get(self.word(at))
        return noun is not None and kind in (None, noun[0])

    def replace(self, at, wrong):
        """Writes `wrong` at a place, if it can become the right word again."""
        right = self.words[at]
        if not wrong or wrong == right or right not in self.others.get(wrong, ()) or not self.is_free[at]:
            return False
        item = self.items[at]
        item[0], item[2] = self.vocabulary.number[wrong], item[0]
        is_i = lambda word: word == "i" or word.startswith("i'")
        if is_i(wrong):
            item[1] = STARTS_UPPER
        elif is_i(right) and at > 0:
            item[1] = 0
        self.words[at], self.is_free[at] = wrong, False
        return True

    def drop(self, at):
        missing = self.vocabulary.missing_number.get(self.items[at][0])
        after = self.items[at + 1]
        if missing is None or not self.is_free[at] or after[3] or not self.is_free[at + 1]:
            return False
        after[3] = missing
        if at == 0 and self.items[0][1] == STARTS_UPPER and after[1] == 0:
            after[1] = STARTS_UPPER if self.rng.random() < 0.7 else 0
        del self.items[at]
        self.read()
        return True

    def add(self, at, word):
        if word not in self.removable or self.items[at][3] or word in (self.word(at), self.word(at - 1)):
            return False
        self.items.insert(at, [self.vocabulary.number[word], 0, REMOVE, 0, 0])
        if at == 0:
            self.items[0][1], self.items[1][1] = self.items[1][1], 0
        self.read()
        return True

    def move(self, at, distance):
        to = at + distance
        if not 0 <= to < len(self.items) - 1:
            return False
        low, high = min(at, to), max(at, to)
        passed = self.items[low : high + 1]
        if (not all(self.is_free[low : high + 1]) or self.items[high + 1][3] or any(item[0] < FIRST_WORD for item in passed)
                or self.words[at] == self.words[to]):
            return False
        case = self.items[0][1]
        if low == 0:
            self.items[0][1] = 0
        item = self.items.pop(at)
        self.items.insert(to, item)
        item[4] = -distance
        if low == 0:
            self.items[0][1] = max(case, self.items[0][1])
        self.read()
        for item, word in zip(self.items, self.words):
            if word == "i":
                item[1] = STARTS_UPPER
        return True

    def make_ing(self, at, makes):
        """ "good at sing", "forward to meet", "enjoy to play" """
        before = self.word(at - 1)
        is_after_to = before == "to" and self.word(at - 2) in BEFORE_TO_ING
        is_after_feel = before == "like" and self.word(at - 2) in ("feel", "feels", "felt")
        is_after_verb, is_after_other = before in VERBS_BEFORE_ING, before in BEFORE_ING
        if not self.is_verb(at, "VBG") or not (is_after_to or is_after_feel or is_after_verb or is_after_other):
            return False
        if not makes:
            return True
        chance = self.rng.random()
        if not self.replace(at, self.form(at, "VB")):
            return False
        if is_after_verb and chance < 0.65 or is_after_other and chance < 0.2:
            self.add(at, "to")
        return True

    def make_to_verb(self, at, makes):
        """ "want go", "want going", "want to going" """
        if not (self.word(at) == "to" and self.is_verb(at + 1, "VB") and self.word(at - 1) in BEFORE_TO):
            return False
        if not makes:
            return True
        chance = self.rng.random()
        if chance < 0.3:
            return self.drop(at)
        if chance >= 0.6:
            return self.replace(at + 1, self.form(at + 1, "VBD", "VBZ", "VBG"))
        if not self.replace(at + 1, self.form(at + 1, "VBG")):
            return False
        after = self.items[at + 1]
        if self.rng.random() < 0.5 and after[3] == 0:
            after[3] = self.vocabulary.missing_number[self.items[at][0]]
            del self.items[at]
            self.read()
        return True

    def make_after_modal(self, at, makes):
        """ "didn't went", "you must to go", "she made me to cry" """
        before, further = self.word(at - 1), self.word(at - 2)
        helps = MODAL | DO
        fits = (before in helps or before in PRONOUNS | words("not your the my") and further in helps
                or before in SUBJECTS and further in ("let", "make", "made", "makes", "help"))
        if not (self.is_verb(at, "VB") and fits):
            return False
        if not makes:
            return True
        if self.rng.random() < 0.2 and before not in ("do", "does", "did"):
            return self.add(at, "to")
        return self.replace(at, self.form(at, "VBD", "VBD", "VBZ", "VBG", "VBN"))

    def make_perfect(self, at, makes):
        """ "has went", "have finish" """
        before, further = self.word(at - 1), self.word(at - 2)
        fits = before in HAVE or before in PRONOUNS | words("not never just already been ever") and further in HAVE
        if not (self.is_verb(at, "VBN") and fits):
            return False
        return not makes or self.replace(at, self.form(at, "VB", "VBD", "VBD", "VBG"))

    def make_done(self, at, makes):
        """ "I been there" """
        word = self.word(at)
        is_perfect = self.is_verb(at + 1, "VBN") and not self.is_verb(at + 1, "VBD") or self.word(at + 1) == "been"
        if word not in words("have has i've you've we've they've had he's she's") or not is_perfect:
            return False
        return not makes or (self.replace(at, word.split("'")[0]) if "'" in word else self.drop(at))

    def make_past(self, at, makes):
        """ "I seen that" """
        if not self.is_verb(at, "VBD") or self.is_verb(at, "VBN") or self.word(at - 1) in BE | HAVE:
            return False
        return not makes or self.replace(at, self.form(at, "VBN"))

    def make_past_time(self, at, makes):
        """ "yesterday I go" """
        before = self.word(at - 1)
        if not self.is_verb(at, "VBD") or not PAST & set(self.words) or before in BE | HAVE | SHORT_BE:
            return False
        if not (before in PRONOUNS or not self.is_verb(at, "VBN") or at > 1 and self.is_noun(at - 1)):
            return False
        return not makes or self.replace(at, self.form(at, "VB", "VB", "VBZ", "VBG"))

    def make_after_be(self, at, makes):
        """ "was cook", "was broke" """
        before, be = self.word(at - 1), BE | SHORT_BE
        if not (before in be | {"been", "be"} or before in PRONOUNS | words("not just always") and self.word(at - 2) in be):
            return False
        if self.is_verb(at, "VBG"):
            return not makes or self.replace(at, self.form(at, "VB", "VB", "VBD"))
        if self.is_verb(at, "VBN") and not self.is_verb(at, "VBD"):
            return not makes or self.replace(at, self.form(at, "VBD", "VBD", "VB"))
        return False

    def make_without_be(self, at, makes):
        """ "she happy", "I going" """
        word, after = self.word(at), self.word(at + 1)
        if not (self.is_verb(at + 1, "VBG") or after in self.forms.adjectives or after in ("not", "a", "the", "my")):
            return False
        if word in BE and at > 0 and self.word(at - 1)[:1].isalpha():
            return not makes or self.drop(at)
        if word in words("i'm you're he's she's it's we're they're that's"):
            return not makes or self.replace(at, word.split("'")[0])
        return False

    def make_with_be(self, at, makes):
        """ "I'm live here" """
        short = dict(i="i'm", you="you're", we="we're", they="they're").get(self.word(at))
        if not (short and self.is_verb(at + 1, "VB") and self.word(at + 1) not in self.forms.adjectives):
            return False
        return not makes or self.replace(at, short)

    def starts_clause(self, at):
        return at <= 0 or self.word(at - 1) in STARTS_CLAUSE

    def agree_with_one(self, at):
        """Lets a verb behind "me and him" be for one person now and then."""
        if self.rng.random() < 0.4 and at < len(self.words):
            verb = self.words[at]
            if verb in ("are", "were", "have"):
                self.replace(at, AGREEMENT[verb])
            elif self.is_verb(at, "VB"):
                self.replace(at, self.form(at, "VBZ"))

    def make_both(self, at, makes):
        """ "him and I", "Tom and me" in front of the verb"""
        one, other = self.word(at - 2), self.word(at)
        has_subject = other == "i" or one == "i" or one in OBJECTS and other in OBJECTS
        if self.word(at - 1) != "and" or not has_subject or not self.starts_clause(at - 2):
            return False
        if not makes:
            return True
        is_changed = one in OBJECTS and self.rng.random() < 0.9 and self.replace(at - 2, OBJECTS[one])
        if other in OBJECTS and (not is_changed or self.rng.random() < 0.8):
            is_changed |= self.replace(at, OBJECTS[other])
        if is_changed:
            self.agree_with_one(at + 1)
        return is_changed

    def make_both_first(self, at, makes):
        """ "me and him" for "he and I" """
        one, starts = self.word(at - 2), at == 2 and self.word(0).isalpha()
        if not (self.word(at) == "i" and self.word(at - 1) == "and" and (one in ("he", "she", "they") or starts)):
            return False
        if not self.starts_clause(at - 2):
            return False
        if not makes:
            return True
        if one not in OBJECTS:
            # "Tom and I" is just as good to learn it from
            one = self.words[0] = self.rng.choice(["he", "he", "she", "she", "they"])
            self.items[0][0] = self.vocabulary.number[one]
        if not (self.replace(at - 2, "me") and self.replace(at, OBJECTS[one])):
            return False
        self.items[at - 2][1], self.items[at][1] = STARTS_UPPER if at == 2 else 0, 0
        self.agree_with_one(at + 1)
        return True

    def make_you_and_me(self, at, makes):
        """ "between you and I" """
        if not (self.word(at) == "me" and self.word(at - 1) == "and"):
            return False
        return not makes or self.replace(at, "i")

    def make_case(self, at, makes):
        """ "her is", "to she" """
        word, before, has_next = self.word(at), self.word(at - 1), self.word(at + 1)[:1].isalpha()
        is_subject = word in OBJECTS and has_next and (at == 0 or before in (",", "that", "and", "but"))
        is_object = word in SUBJECTS and before in BEFORE_ING | words("to give tell gave told between") and not has_next
        if not (is_subject or is_object):
            return False
        return not makes or self.replace(at, OBJECTS.get(word) or SUBJECTS[word])

    def make_compare(self, at, makes):
        """ "more better", "more tall", "the most easy" """
        word = self.word(at)
        if word not in self.forms.compared or word in words("more most less least further later latter last"):
            return False
        if not makes:
            return True
        tag, plain = self.forms.compared[word]
        more, chance = "more" if tag == "JJR" else "most", self.rng.random()
        if chance < 0.4:
            return self.add(at, more)
        if not self.replace(at, plain):
            return False
        if chance < 0.85 and more in self.removable:
            self.items.insert(at, [self.vocabulary.number[more], self.items[at][1], REMOVE, 0, 0])
            self.read()
        return True

    def make_rather(self, at, makes):
        """ "the worse day", "bigger as", "I did good" """
        word = self.word(at)
        is_filler = word == "well" and (at == 0 or "," in (self.word(at - 1), self.word(at + 1)))
        if word not in RATHER or is_filler:
            return False
        return not makes or self.replace(at, self.rng.choice(RATHER[word]))

    def make_as_as(self, at, makes):
        """ "as good than" """
        if not (self.word(at) == self.word(at - 2) == "as" and self.word(at - 1) in self.forms.adjectives):
            return False
        return not makes or self.replace(at, self.rng.choice(["than", "like", "then"]))

    def make_adverb(self, at, makes):
        """ "she sings beautiful" """
        word = self.word(at)
        if not word.endswith("ly") or len(word) < 6 or word in OFTEN:
            return False
        plain = next((plain for plain in (word[:-2], word[:-3] + "y", word[:-1] + "e") if plain in self.forms.adjectives), None)
        return plain is not None and (not makes or self.replace(at, plain))

    def make_negative(self, at, makes):
        """ "don't have no" """
        word = self.word(at)
        if word not in DOUBLED or not NEGATIVE & set(self.words[max(0, at - 6) : at]):
            return False
        return not makes or self.replace(at, DOUBLED[word])

    def make_question(self, at, makes):
        """ "what you are doing?", "what you want?" """
        asks = "?" in self.words and (at == 0 or self.word(at - 1) in ASKING or self.word(at - 2) in ASKING)
        if not (self.word(at) in AUXILIARIES and self.word(at + 1) in PRONOUNS | {"this", "that", "there"} and asks):
            return False
        if not makes:
            return True
        if at == 0:
            return False
        return self.drop(at) if self.word(at) in ("do", "does", "did") and self.rng.random() < 0.5 else self.move(at, 1)

    def make_indirect(self, at, makes):
        """ "I know where is he" """
        is_subject = self.word(at - 1) in PRONOUNS | {"this", "that"}
        if not (self.word(at) in BE | {"can", "will", "should"} and is_subject and self.word(at - 2) in ASKING and at >= 3):
            return False
        return not makes or self.move(at, -1)

    def make_indirect_time(self, at, makes):
        """ "tell me what time is it" """
        asks = self.word(at - 3) in ("what", "which", "how") and at > 3
        if not (self.word(at) in BE and self.word(at - 1) in PRONOUNS and asks):
            return False
        return not makes or self.move(at, -1)

    def make_order(self, at, makes):
        """ "always I am late", "enough old", "a car red" """
        word, before, after = self.word(at), self.word(at - 1), self.word(at + 1)
        if word in OFTEN and at > 0:
            if not makes:
                return True
            goes_first = at < 4 and before in PRONOUNS | BE | MODAL | HAVE and word != "just" and self.rng.random() < 0.6
            return self.move(at, -at if goes_first else self.rng.choice([-1, 1, 1, 2]))
        if word == "enough" and before in self.forms.adjectives:
            return not makes or self.move(at, -1)
        is_plain_noun = self.is_noun(at + 1) and after not in self.forms.adjectives
        if word in self.forms.adjectives and is_plain_noun and before in words("a an the my his her this some"):
            return not makes or self.move(at, 1)
        return False

    def make_followed(self, at, makes):
        """ "depends of", "listen me" """
        wrong = next((wrong for before, right, wrong in FOLLOWED if self.word(at) == right and self.word(at - 1) in before), None)
        if not wrong:
            return False
        if not makes:
            return True
        word = self.rng.choice(wrong)
        return self.replace(at, word) if word else self.drop(at)

    def make_not_followed(self, at, makes):
        """ "discuss about it" """
        wrong = next((wrong for before, wrong in NOT_FOLLOWED if self.word(at) in before), None)
        if not wrong or self.word(at + 1) not in AFTER_VERB:
            return False
        return not makes or self.add(at + 1, self.rng.choice(wrong))

    def make_when(self, at, makes):
        """ "in Monday", "since three days" """
        word, after, further = self.word(at), self.word(at + 1), self.word(at + 2)
        wrong = None
        if word == "on" and after in DAYS:
            wrong = ["in", "at"]
        elif word == "in" and (after in MONTHS or after == "<number>" or after == "the" and further in ("morning", "evening", "afternoon")):
            wrong = ["on", "at", "at"]
        elif word == "at" and after in ("night", "home", "<number>"):
            wrong = ["in", "on"]
        elif word == "for" and SPANS & set(self.words[at + 1 : at + 4]):
            wrong = ["since", "since", "since", "from"]
        elif word == "since":
            wrong = ["for", "from"]
        return wrong is not None and (not makes or self.replace(at, self.rng.choice(wrong)))

    def make_agree(self, at, makes):
        """ "he go", "they goes", "the boxes was" """
        word, before = self.word(at), self.word(at - 1)
        if word in AGREEMENT and at > 0:
            return not makes or self.replace(at, AGREEMENT[word])
        is_one = before in words("he she it everyone everybody someone nobody who that") or self.is_noun(at - 1)
        if self.is_verb(at, "VBZ") and is_one:
            return not makes or self.replace(at, self.form(at, "VB"))
        are_many = before in words("i you we they who") or self.is_noun(at - 1, "plural")
        if self.is_verb(at, "VB") and are_many and self.word(at - 2) not in DO | MODAL | {"let", "to"}:
            return not makes or self.replace(at, self.form(at, "VBZ"))
        return False

    def make_number(self, at, makes):
        """ "three brother", "this shoes", "how much people" """
        word, after = self.word(at), self.word(at + 1)
        if word in QUANTITIES:
            return after[:1].isalpha() and after not in BE and (not makes or self.replace(at, QUANTITIES[word]))
        near = {self.word(at - 1), self.word(at - 2)}
        if not (self.is_noun(at, "plural") and near & MANY or self.is_noun(at, "singular") and near & ONE):
            return False
        return not makes or self.replace(at, self.forms.nouns[word][1])

    def make_confuse(self, at, makes):
        """Any two words that people mix up, also the ones that are rarer than the others."""
        others = self.grouped.get(self.word(at))
        if not others or self.counts.get(self.word(at), 0) > MOST_COMMON:
            return False
        return not makes or self.replace(at, self.rng.choice(others))

    def make_mix_up(self, at, makes):
        """ "your" for "you're", "should of" """
        word = self.word(at)
        wrong = ["of"] if word == "have" and self.word(at - 1) in MODAL else MIXED_UP.get(word)
        return wrong is not None and (not makes or self.replace(at, self.rng.choice(wrong)))

    def make_without_subject(self, at, makes):
        """ "is raining outside" """
        word = self.word(at)
        if at > 0 or word not in ("it", "i", "there") or not (word == "i" and self.word(1)[:1].isalpha() or self.word(1) in BE):
            return False
        return not makes or (word == "it" or self.rng.random() < 0.1) and self.drop(0)

    def make_article(self, at, makes):
        """ "a apple", "I am student", "the life is hard" """
        word = self.word(at)
        if word in ("a", "an", "the") and self.word(at + 1)[:1].isalpha():
            if not makes:
                return True
            chance = self.rng.random()
            if word != "the" and chance < 0.35:
                return self.replace(at, "an" if word == "a" else "a")
            if chance < 0.8:
                return self.drop(at)
            return self.replace(at, "the" if word != "the" else "a")
        if at == 0 and self.is_noun(0) and self.word(1) in BE | {"can", "has", "have"}:
            return not makes or self.add(0, "the")
        return False
