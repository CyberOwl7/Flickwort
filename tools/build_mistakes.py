#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/mistakes/mistakes_<code>.tsv, the lists of mistakes that are known word by word.

usage: build_mistakes.py <folder with rules> <folder with right texts> <folder for the results>

The lists start with tools/known_mistakes_<code>.tsv. Mistakes that are missing in what the engine finds go there.

The rest comes from the rules of LanguageTool, which the first folder needs as en.xml and de.xml. They are grammar.xml in
languagetool-language-modules/<code>/src/main/resources/org/languagetool/rules/<code> of
https://github.com/languagetool-org/languagetool. Only the rules that name all words themselves can be used, and none of
the ones about style.

The second folder has a folder for each language with .txt files of right sentences, one in each line. A rule that finds
something there, or in one of the sentences that LanguageTool knows to be right, is wrong too often and left out. What is
in the lists comes from the Universal Dependencies treebanks, Europarl, the Brown corpus and Project Gutenberg. Needs lxml.
"""
import itertools
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

from lxml import etree

try:
    from re import _parser as regex
except ImportError:
    import sre_parse as regex

TOOLS = Path(__file__).parent
WORDS = TOOLS.parent / "engine" / "words"
# The most ways to fill one rule, one of its words and the part that is replaced.
MOST_WORDS = 300
MOST_REPLACED = 240
# How many of the most common words are tried where a rule only describes a word.
TRIED_WORDS = 40000
# A rule is left out if it is wrong this often, or in this share of its phrases.
MOST_HITS = 25
MOST_WRONG = 0.25

# What people choose on purpose, or what other checkers and dictionaries see differently.
NO_CATEGORIES = set("""TYPOGRAPHY PROPER_NOUNS REDUNDANCY STYLE COLLOQUIALISMS CREATIVE_WRITING PLAIN_ENGLISH WIKIPEDIA
    GENDER_NEUTRALITY CORRESPONDENCE AMERICAN_ENGLISH_STYLE""".split())
NO_RULES = set("""
    TEUFELSKREISLAUF MASSEUSE FREIVERKÄUFLICH_GETRENNT RIESEN_DANK HUMANEXPERIMENT FUENF_MINUTEN_TAKT N_TEILIG
    AUSGESCHRIEBENE_ZAHLEN_NEU DOPPELTE_VERNEINUNG ZU_RECHT RUNDE_ECKEN AGENDAS ZWINGENDERMASSEN_SPELLING_RULE
    CHAMPIGNON_CHAMPION DIN_A_4 DIN_A4 DUDEN_MENTOR_HYPHEN LANGUAGE_TOOL FINANZTIP_SPELLING_RULE ANGANG_ANFANG TEILNAME
    DR_FRAU EIN_ZWEI_FRAGEN_KOMMA FUNKEN_ANSTAND KEIN_EIN ZEIT_VERRENNT GEHANGEN_GEHAENGT BURN_DOWN_CHART
    EINE_ORIGINAL_RECHNUNG_TEST GUENTER_GUENTHER APRIL_APRIL

    HAVE_A_VBN BE_CAUSE IVE_CONTRACTION IN_LONG_BEACH IN_LONG_ISLAND ROYAL_MAIL ROYAL_AIR_FORCE SOFTWARES HARDWARES
    COMPRISED_OF BUTTLOAD BUILD_OFF_OF AS_TIME_PROGRESSED DISCUSSIONS_AROUND HISTORIC_RECORD SAFETY_DEPOSIT_BOX
    PLAYS_A_FACTOR COULD_GIVE_A_DAMN PAWN_OFF TO_THE_MANOR_BORN WANT_BE SPECIFIC_POSSESSIVE_APOSTROPHE
    GESTURE_OF_GREETING ACCORDING_TO_ME BELIVE_BELIEVE LED UNDOS NIGGER_BIGGER WOLFS MANEGE COMPERE MATERIEL WIEN BAYERN
    OPERATION_SYSTEM LAUGHING_STOCK DROP_SHIP_HYPHEN WORST_COMES_TO_WORST BRING_PUN_ON_THE_AGENDA RESPECTFUL_AGAINST
    GLAD_WITH_ABOUT NEAR_FROM_TO ON_IN_THE_CORNER ON_IN_THE_CORNER_2 MARRIAGE_ANNIVERSARY NORTH_POLE STATE_OF_THE_UNION
    HAPPY_EASTER RB_RB_COMMA IN_JANUARY URINE_ANALYSIS ROAD_TO_MARKET TEEM_TEAM A_INSTALL IF_YOU_FURTHER_QUESTIONS
    AN_A_PRIORY OUT_COME WAS_ALOUD COPY_PASTE A_SCISSOR TIRED_OF_FROM BOLD_FACED TESTES RETARDS_REGARDS PAST_TIME
""".split())
# These find old spellings and real mistakes in the texts.
RIGHT_RULES = set("""MORGEN_SUBST ZUVIEL_SPELLING_RULE ANS_ARTIKEL DIENSTAG_ABEND ZU_GUTER_LETZT DANK_SUBST
    IN_ALLEN_BELANGEN COMP_THAN CONFUSION_OF_THEN_THAN THEY_WARE""".split())
RIGHT_PHRASES = {"[its] had|been|got", "[its] not", "[any thing]"}

WORD = re.compile(r"[^\W_]+(?:-[^\W_]+)*")
PART = re.compile(r"(?:[^\W_]|['’\-])+")


class Unusable(Exception):
    """The rule needs more than words."""


def read_rules(path):
    parser = etree.XMLParser(resolve_entities=True, load_dtd=True, no_network=True, huge_tree=True, remove_comments=True)
    return etree.parse(str(path), parser).getroot()


def expand(pattern, limit=400):
    """All texts that fit a regular expression."""
    def sequence(items):
        texts = [""]
        for kind, value in items:
            kind = str(kind)
            if kind == "LITERAL":
                choices = [chr(value)]
            elif kind == "IN":
                choices = []
                for part, what in value:
                    if str(part) == "LITERAL":
                        choices.append(chr(what))
                    elif str(part) == "RANGE" and what[1] - what[0] < 30:
                        choices += map(chr, range(what[0], what[1] + 1))
                    else:
                        raise Unusable
            elif kind == "SUBPATTERN":
                choices = sequence(value[3])
            elif kind == "BRANCH":
                choices = [text for branch in value[1] for text in sequence(branch)]
            elif kind in ("MAX_REPEAT", "MIN_REPEAT") and value[1] != regex.MAXREPEAT and value[1] <= 3:
                once = sequence(value[2])
                times = range(value[0], value[1] + 1)
                choices = ["".join(parts) for count in times for parts in itertools.product(once, repeat=count)]
            else:
                raise Unusable
            texts = [text + choice for text in texts for choice in choices]
            if len(texts) > limit:
                raise Unusable
        return texts
    return list(dict.fromkeys(sequence(regex.parse(pattern))))


class Converter:
    def __init__(self, words):
        self.common = words[:TRIED_WORDS]
        self.known = set(words)
        self.known_small = {word.lower() for word in words}

    def choices(self, token):
        """The words that a token of a rule stands for."""
        rest = {key for key in token.attrib if key not in ("case_sensitive", "regexp", "spacebefore", "min")}
        if rest - {"max"} or token.get("max", "1") != "1":
            raise Unusable
        text = (token.text or "").strip()
        if not text:
            raise Unusable
        if token.get("regexp") == "yes":
            try:
                words = expand(text)
            except (Unusable, re.error):
                try:
                    pattern = re.compile(text, 0 if token.get("case_sensitive") == "yes" else re.I)
                except re.error:
                    raise Unusable from None
                words = [word for word in self.common if pattern.fullmatch(word)]
        else:
            words = [text]
        for exception in token.findall("exception"):
            if set(exception.attrib) - {"regexp", "case_sensitive"}:
                raise Unusable
            pattern = exception.text or ""
            pattern = re.compile(pattern if exception.get("regexp") == "yes" else re.escape(pattern), re.I)
            words = [word for word in words if not pattern.fullmatch(word)]
        words = [word for word in words if word]
        if not 0 < len(words) <= MOST_WORDS or not all(WORD.fullmatch(word) for word in words):
            raise Unusable
        return words

    def suggestion(self, element, chosen, choices):
        def word(number):
            index = int(number) - 1
            if index in chosen:
                return chosen[index]
            if len(choices.get(index, [])) == 1:
                return choices[index][0]
            raise Unusable

        def fill(text):
            return re.sub(r"\\(\d)", lambda match: word(match.group(1)), text or "")

        text = fill(element.text)
        for match in element:
            if match.tag != "match" or set(match.attrib) - {"no", "regexp_match", "regexp_replace", "case_conversion"}:
                raise Unusable
            value = word(match.get("no"))
            if match.get("regexp_match"):
                new = re.sub(r"\$(\d)", r"\\\1", match.get("regexp_replace", ""))
                try:
                    value = re.sub(match.get("regexp_match"), new, value)
                except re.error:
                    raise Unusable from None
            value = {
                "alllower": value.lower(),
                "allupper": value.upper(),
                "startlower": value[:1].lower() + value[1:],
                "startupper": value[:1].upper() + value[1:],
            }.get(match.get("case_conversion"), value)
            text += value + fill(match.tail)
        return " ".join(text.split())

    def is_known(self, right, wrong):
        words = [word.strip("'’.,!?") for word in right.split()]
        return all(
            word.lower() in self.known_small or word in wrong or "-" in word or word[:1].isupper() or not word.isalpha()
            for word in words
        )

    def phrases(self, rule, name, category):
        """Pairs of wrong and right words, written as in the lists."""
        pattern = rule.find("pattern")
        if pattern is None or rule.find("filter") is not None:
            raise Unusable
        tokens, marked = [], []
        for child in pattern:
            for token in [child] if child.tag == "token" else child:
                if token.tag != "token" or child.tag not in ("token", "marker"):
                    raise Unusable
                tokens.append(token)
                marked.append(child.tag == "marker")
        if not tokens:
            raise Unusable
        used = list(range(len(tokens)))
        starts = tokens[0].get("postag") == "SENT_START" and not (tokens[0].text or "").strip()
        if starts:
            if marked[0]:
                raise Unusable
            used = used[1:]
        if not any(marked):
            marked = [True] * len(tokens)
        optional = [index for index in used if tokens[index].get("min") == "0"]
        suggestions = rule.findall(".//message/suggestion") + rule.findall("suggestion")
        if len(optional) > 2 or not suggestions:
            raise Unusable
        choices = {index: self.choices(tokens[index]) for index in used}
        found = []
        for left_out in itertools.chain.from_iterable(
            itertools.combinations(optional, count) for count in range(len(optional) + 1)
        ):
            here = [index for index in used if index not in left_out]
            replaced = [index for index in here if marked[index]]
            if not replaced:
                continue
            total = 1
            for index in replaced:
                total *= len(choices[index])
            if total > MOST_REPLACED:
                raise Unusable
            # small letters first, because they say more about the right capitals
            fillings = itertools.product(*(choices[index] for index in replaced))
            for wrong in sorted(fillings, key=lambda words: words[0][:1].isupper()):
                right = self.right(suggestions, wrong, dict(zip(replaced, wrong)), choices)
                if right is None:
                    continue
                if category == "CASING" and right.islower() and right == " ".join(wrong).lower():
                    right = "=" + right
                elif "COMPOUND" in name and right[:1].isupper() and wrong[0].islower():
                    first = right.split()[0]
                    if first.lower() in self.known and first not in self.known:
                        right = right[:1].lower() + right[1:]
                small = [word.lower() for word in wrong]
                if right.lstrip("=") == " ".join(small) and not right.startswith("="):
                    continue
                small[0] = "[" + small[0]
                small[-1] += "]"

                def around(indexes):
                    return ["|".join(dict.fromkeys(word.lower() for word in choices[index])) for index in indexes]

                before = around(index for index in here if index < replaced[0])
                after = around(index for index in here if index > replaced[-1])
                found.append((" ".join(["^"] * starts + before + small + after), right))
        return found

    def right(self, suggestions, wrong, chosen, choices):
        for element in suggestions:
            try:
                right = self.suggestion(element, chosen, choices)
            except Unusable:
                continue
            if right and "\\" not in right and right != " ".join(wrong) and self.is_known(right, wrong):
                first = right.split()[0]
                if wrong[0][:1].isupper() and first[:1].lower() + first[1:] in self.known:
                    right = right[:1].lower() + right[1:]
                return right
        return None


def is_used(rule, category):
    group = rule.getparent() if rule.getparent().tag == "rulegroup" else None
    parents = [part for part in (rule, group, category) if part is not None]
    if category.get("id") in NO_CATEGORIES or category.get("default") == "off":
        return False
    return not any(part.get("default") for part in parents[:-1]) and all("picky" not in part.get("tags", "") for part in parents)


def name_of(rule):
    return rule.get("id") or rule.getparent().get("id")


def right_examples(root):
    for rule in root.iter("rule"):
        for example in rule.findall("example"):
            if example.get("correction") is None:
                yield " ".join("".join(example.itertext()).split())


def convert(root, words):
    converter = Converter(words)
    found = {}
    for category in root.findall("category"):
        for rule in category.iter("rule"):
            name = name_of(rule)
            if name in NO_RULES or not is_used(rule, category):
                continue
            try:
                for wrong, right in converter.phrases(rule, name, category.get("id")):
                    # "direkt Hilfe bekommen" is right
                    if "[direkt " not in wrong:
                        found.setdefault(wrong, (right, name))
            except Unusable:
                pass
    return found


def false_alarms(phrases, sentences):
    """How often each of the phrases is in right sentences. This does the same as mistakes.rs."""
    by_first = defaultdict(list)
    for wrong, (right, _) in phrases.items():
        parts = wrong.split(" ")
        starts = parts[0] == "^"
        parts = parts[starts:]
        first = next(index for index, part in enumerate(parts) if part.startswith("["))
        last = next(index for index, part in enumerate(parts) if part.endswith("]"))
        words = [frozenset(part.strip("[]").split("|")) for part in parts]
        for word in words[0]:
            by_first[word].append((wrong, words, first, last, starts, right))
    hits = Counter()
    for sentence in sentences:
        tokens, end = [], 0
        for match in PART.finditer(sentence):
            gap = sentence[end:match.start()]
            is_start = end == 0 or any(mark in gap for mark in ".!?:…")
            tokens.append((match, match.group().lower().replace("’", "'"), not gap.strip(" "), is_start))
            end = match.end()
        for at, (_, key, _, is_start) in enumerate(tokens):
            for wrong, words, first, last, starts, right in by_first.get(key, ()):
                here = tokens[at:at + len(words)]
                if len(here) < len(words) or starts and not is_start or not all(token[2] for token in here[1:]):
                    continue
                if not all(token[1] in choices for token, choices in zip(here, words)):
                    continue
                written = sentence[here[first][0].start():here[last][0].end()]
                if right.startswith("="):
                    is_wrong = written != right[1:] and not here[first][3]
                else:
                    is_wrong = written not in (right, right[:1].upper() + right[1:], right.upper())
                hits[wrong] += is_wrong
    return +hits


def without_false_alarms(phrases, hits):
    by_rule = defaultdict(list)
    for wrong, (_, name) in phrases.items():
        by_rule[name].append(wrong)
    kept = set()
    for name, all_wrong in by_rule.items():
        bad = [wrong for wrong in all_wrong if wrong in hits]
        if name in RIGHT_RULES:
            bad = []
        elif len(bad) > 1 and len(bad) > MOST_WRONG * len(all_wrong) or sum(hits[wrong] for wrong in bad) > MOST_HITS:
            bad = all_wrong
        kept.update(wrong for wrong in all_wrong if wrong not in bad or wrong in RIGHT_PHRASES)
    return kept


def main(rules, texts, results):
    for code in ("en", "de"):
        lines = (line.split("\t") for line in (WORDS / f"words_{code}.txt").read_text(encoding="utf-8").splitlines())
        frequencies = {}
        for cells in lines:
            try:
                frequencies[cells[0]] = float(cells[1])
            except (IndexError, ValueError):
                pass
        root = read_rules(Path(rules) / f"{code}.xml")
        phrases = convert(root, sorted(frequencies, key=lambda word: -frequencies[word]))

        def sentences():
            yield from right_examples(root)
            for path in sorted((Path(texts) / code).glob("*.txt")):
                with open(path, encoding="utf-8") as file:
                    yield from (line.rstrip("\n") for line in file)

        kept = without_false_alarms(phrases, false_alarms(phrases, sentences()))
        own = (TOOLS / f"known_mistakes_{code}.tsv").read_text(encoding="utf-8").splitlines()

        def plain(wrong):
            return wrong.replace("[", "").replace("]", "")

        known = {plain(line.split("\t")[0]) for line in own}
        new = [f"{wrong}\t{right}" for wrong, (right, _) in phrases.items() if wrong in kept and plain(wrong) not in known]
        Path(results, f"mistakes_{code}.tsv").write_text("\n".join(own + new) + "\n", encoding="utf-8")
        print(f"{code}: {len(own)} own mistakes, {len(new)} of {len(phrases)} from LanguageTool")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
