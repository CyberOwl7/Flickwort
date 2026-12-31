#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds engine/words/words_es.txt and words_ru.txt from wordfreq's word counts and spelling dictionaries.

usage: build_words_es_ru.py <es or ru> <wordfreq's large_<code>.msgpack.gz> <output> <folder>... <text>...

Needs the msgpack package for Python, and pymorphy3 with pymorphy3-dicts-ru for Russian. The folders have an index.aff and
an index.dic, as in the packages on npm:
- Spanish: dictionary-es, dictionary-es-mx, dictionary-es-ar, dictionary-es-co and dictionary-es-cl, all from RLA-ES
- Russian: dictionary-ru
The texts are read like in build_context.py and only show how often a word is written with a capital. The files in the app
were made with the sentences of Tatoeba, Wikipedia (open_texts.py), and FBK-MT/mosel for Spanish or captions for Russian.

wordfreq knows how common a word is, but it writes everything in lowercase, and it holds typos and foreign words. The
dictionaries know what is spelled correctly, with all forms of a word, but few names. So names are taken from the texts:
a word that no dictionary has is one if it is nearly always written with a capital. Forms that wordfreq does not have are
only listed if they are of a common word. Words that only wordfreq knows are marked as unsure if they are common: they are
not offered by themselves, but not changed into something else. The ones from rude_<code>.txt are marked as rude.

Russian is mostly written without the dots of "ё". The engine takes "е" and "ё" for the same letter, and a word that can
have the dots is listed both ways, but never as more common with them.

The output is the same as the one of build_words_nl.py.
"""
import math
import re
import sys
from collections import Counter
from itertools import islice
from pathlib import Path

import build_context
import build_words_nl
import hunspell
from build_words_de import by_frequency, count_pairs, read_lines

HERE = Path(__file__).parent
LETTERS = {"es": set("abcdefghijklmnopqrstuvwxyzáéíóúüñ"), "ru": set("абвгдеёжзийклмнопрстуфхцчшщъыьэюя")}
# other forms of a word have these, or none
ENDINGS = {"es": "s es a as o os e en an n r do da dos das ndo mos",
           "ru": "а у ы е и ой ом ам ах о ов ю я ь л ла ло ли т ть ет ит ый ая ое ые ого ую тся ться"}
# The words with one letter, which can also be next to a missing space. No others are listed.
ONE_LETTER = {"es": "y a o e u", "ru": "я и в о к с у а"}
# letters that nobody hears, or hardly, and pairs of those that sound the same, so that people mix them up
SILENT = {"es": "h", "ru": "ь"}
ALIKE = {"es": "bv cs cz sz gj", "ru": "ао еи ея ий эе ьъ бп вф гк гх гв дт жш зс чш шщ"}
RAREST = 1.0
# how common a word must be for its forms to be listed that wordfreq does not have
COMMON_WORD = {"es": 3.5, "ru": 3.4}
# how common other forms must be. Russian has so many that the list would become too large
RAREST_FORM = {"es": 1.0, "ru": 1.3}
# how often a word must be in the texts, and how much of that with a capital, to take it for a name
SEEN, NAME = 12, 0.93
# the same for any other word that no dictionary has, and how common it must be
SEEN_OFTEN, RAREST_NEW = 25, 2.5
RAREST_NAME = 2.0
# with less than this share, a word with its capital is a mistake or part of a name
RAREST_SPELLING = 0.02
# The most that the way with "ё" gets of a word, and the least
MOST_DOTS, LEAST_DOTS = 0.2, 0.03
# how often a word with an accent must be in the texts to compare it with the one without, and how rare that one can be
# before it is taken for a mistake
LEAST_ACCENTED, RAREST_PLAIN = 30, 1 / 400
TEXTS = 1_000_000
UNLISTED_FREQUENCY, UNLISTED_LENGTH = 3.0, 3
COMMON_PAIR = 30
# Slurs against groups of people. They are listed as hidden, so that they are never offered, only left alone
SLURS = {"es": "maricón maricones marica maricas mariconazo maricona sudaca sudacas negrata negratas moraco moracos "
               "gitanaco panchito panchitos bollera bolleras travelo travelos machupichu nigger niggers nigga faggot tranny",
         "ru": "хохол хохла хохлы хохлов хохлушка москаль москали кацап кацапы жид жиды жида жидов жидовка жидовский чурка "
               "чурки чурок хач хачи хачей хачик хачики черножопый черножопые узкоглазый узкоглазые негритос негритосы ниггер "
               "ниггеры нигер нигга пидор пидоры пидора пидоров пидорас пидорасы пидорасов пидр пидрила педик педики педиков "
               "гомик гомики педрила чучмек чучмеки азер азеры чмо"}
# what can follow an infinitive and a gerund in Spanish, as in "hablarlo" and "diciéndome"
ENCLITICS = "me te se lo la los las le les nos os melo mela te telo tela selo sela selos selas".split()
ACCENTS = str.maketrans("áéíóúü", "aeiouu")
# rare words of the dictionaries that nearly always are typos of "a veces", "en serio", "o sea" and "excusa"
MISTAKES = {"es": "aveces enserió enserio ósea osea escusa escusas", "ru": "небыло научн"}


def without_dots(word):
    return word.replace("ё", "е").replace("Ё", "Е")


def with_pronoun(word, known):
    """Whether `word` is a Spanish infinitive, gerund or command with a pronoun. The accent of a command shows that."""
    for pronoun in ENCLITICS:
        verb = word.removesuffix(pronoun)
        if verb != word and (re.search("[aeiíáé]r$", verb) or verb.translate(ACCENTS) != verb):
            if verb in known or verb.translate(ACCENTS) in known:
                return True
    return False


def dictionary_words(code, folders, common):
    """Returns the spellings of each word that is spelled correctly, by the word in lowercase."""
    spellings = {}
    for folder in folders:
        for _, forms in hunspell.read(folder):
            is_common = max(common.get(form.lower(), 0) for form in forms) >= COMMON_WORD[code]
            for form in forms:
                if (is_common or common.get(form.lower(), 0) >= RAREST_FORM[code]) and set(form.lower()) <= LETTERS[code]:
                    spellings.setdefault(form.lower(), set()).add(form)
    if code == "es":
        for word in common:
            if word not in spellings and with_pronoun(word, spellings):
                spellings[word] = {word}
    else:
        import pymorphy3
        analyzer = pymorphy3.MorphAnalyzer()
        names, uppers = {"Name", "Surn", "Patr", "Geox", "Orgn", "Trad"}, {"Abbr"}
        for word, zipf in common.items():
            if word in spellings or zipf < RAREST_FORM[code] or not analyzer.word_is_known(word):
                continue
            found = set()
            for parse in analyzer.parse(word):
                kinds = parse.tag.grammemes
                found.add(word.upper() if kinds & uppers and len(word) < 6 else word.capitalize() if kinds & names else word)
            spellings[word] = found
    return spellings


def count_spellings(paths):
    counts = Counter()
    for path in paths:
        for text in islice(build_context.read_text(path), TEXTS):
            counts.update(re.findall(r"(?<=[^\W\d_,] )[^\W\d_]+(?![-./@:'’]\w)", text))
    return counts


def names_in_texts(common, counts, known):
    """Returns how to write the words that are nearly always written with a capital, and that are no English words."""
    english = {line.split("\t")[0] for line in read_lines(HERE.parent / "engine/words/words_en.txt") if line[1:2] != "\t"}
    written = {}
    for spelling, count in counts.items():
        written.setdefault(spelling.lower(), {})[spelling] = count
    names = {}
    for word, ways in written.items():
        total = sum(ways.values())
        best = max(sorted(ways), key=ways.get)
        # numbers like "XVII" are no names
        if (word not in known and word not in english and common.get(word, 0) >= RAREST_NAME and total >= SEEN
                and len(word) > 1 and 1 - ways.get(word, 0) / total >= NAME and not re.fullmatch("[IVXLCDM]+", best)):
            names[word] = best
    return names


def words_in_texts(common, counts, known):
    """Returns the words that no dictionary has although careful texts have them often, and not as a name or in English."""
    english = {line.split("\t")[0].lower() for line in read_lines(HERE.parent / "engine/words/words_en.txt")}
    return {word for word in common if word not in known and word not in english and len(word) >= UNLISTED_LENGTH
            and common[word] >= RAREST_NEW and counts[word] >= SEEN_OFTEN and counts[word] > counts[word.capitalize()]
            and not any(counts[other] > counts[word] for other in build_words_nl.one_change(word))}


def spell(key, spellings, counts):
    """Returns how to write the word `key`, and the share of each way."""
    # the dictionaries write some abbreviations like names
    spellings = {key.upper() if way != key and counts[key.upper()] > counts[way] else way for way in spellings}
    lower = counts[key]
    capital = max((way for way in sorted(spellings) if way != key), key=lambda way: counts[way], default=None)
    if capital is None or key not in spellings and not (lower >= 5 and lower > counts[capital]):
        return {capital or key: 1}
    # without any text, the word without a capital is meant
    share = (counts[capital] + 0.03) / (counts[capital] + lower + 1)
    if share < RAREST_SPELLING or capital != key.capitalize() and share < 0.5:
        return {key: 1}
    return {capital: 1} if share > 1 - RAREST_SPELLING else {key: 1 - share, capital: share}


def without_missing_accents(words, counts, confused):
    """Makes words rarer that are another one without its accent, like "dia". wordfreq counts chats, where many people leave
    the accents out. So the texts that are written with care say how much rarer they are."""
    accented = {}
    for word, zipf in words.items():
        plain = word.lower().translate(ACCENTS)
        if plain != word.lower() and zipf > accented.get(plain, ("", 0))[1]:
            accented[plain] = word, zipf
    result = {}
    for word, zipf in words.items():
        other, other_zipf = accented.get(word.lower(), ("", 0))
        if other and counts[other] >= LEAST_ACCENTED:
            share = (counts[word] + 0.1) / counts[other]
            if share < RAREST_PLAIN and word not in confused:
                continue
            zipf = min(zipf, max(other_zipf + math.log10(share), 0))
        result[word] = zipf
    return result


def merge_dots(words, common):
    """Lists each word with "ё" also without its dots, and makes that way the more common one."""
    groups = {}
    for word, zipf in words.items():
        groups.setdefault(without_dots(word).lower(), {})[word] = zipf
    result = {}
    for ways in groups.values():
        dotted = {way: zipf for way, zipf in ways.items() if "ё" in way.lower()}
        if not dotted:
            result |= ways
            continue
        plain = {}
        for way, zipf in ways.items():
            plain[without_dots(way)] = plain.get(without_dots(way), 0) + 10 ** zipf
        # the engine knows two ways to write a word, and a capital matters more
        best = max(plain, key=plain.get)
        total = sum(plain.values())
        if len(plain) > 1 and min(plain.values()) > 0.05 * total:
            result |= {way: math.log10(value) for way, value in plain.items()}
            continue
        dots = max(dotted, key=dotted.get)
        dots = dots.capitalize() if best == best.capitalize() else dots.lower() if best == best.lower() else dots
        share = min(max(10 ** max(dotted.values()) / total, LEAST_DOTS), MOST_DOTS)
        result[best] = math.log10(total * (1 - share))
        result[dots] = math.log10(total * share)
    return result


def main(code, frequencies, output, *sources):
    letters = LETTERS[code]
    common = {word: zipf for word, zipf in by_frequency(frequencies) if set(word) <= letters}
    folders = [path for path in sources if Path(path, "index.dic").exists()]
    texts = [path for path in sources if path not in folders]
    counts = count_spellings(texts)
    known = dictionary_words(code, folders, common)
    print(f"{len(known)} words in the dictionaries")
    names = names_in_texts(common, counts, known)
    print(f"{len(names)} names in the texts, such as", " ".join(sorted(names, key=common.get, reverse=True)[:40]))
    for key, name in names.items():
        known[key] = {name}
    build_words_nl.LETTERS = letters
    new = words_in_texts(common, counts, known)
    print(f"{len(new)} other words in the texts, such as", " ".join(sorted(new, key=common.get, reverse=True)[:300]))
    known |= {word: {word} for word in new}
    known = {word: spellings for word, spellings in known.items() if word not in MISTAKES[code].split()}
    common = {word: zipf for word, zipf in common.items() if word not in MISTAKES[code].split()}

    words = {}
    single = ONE_LETTER[code].split()
    for key, spellings in known.items():
        if len(key) > 1 or key in single:
            zipf = common.get(key, RAREST)
            words |= {way: max(zipf + math.log10(share), 0) for way, share in spell(key, spellings, counts).items()}
    if code == "es":
        # the words that people mix up are both right, however rare
        confused = {word for line in read_lines(HERE / "confused_es.txt") for word in line.split()}
        words = without_missing_accents(words, counts, confused)
        accented = {word.lower().translate(ACCENTS).replace("ñ", "n") for word in words}
        accented -= {word.lower() for word in words}
        common = {word: zipf for word, zipf in common.items() if word not in accented}
    extra = ["Flickwort" if code == "es" else "Фликворт",
             *(word for line in read_lines(HERE / f"extra_words_{code}.txt") for word in line.split())]
    rude = [word for line in read_lines(HERE / f"rude_{code}.txt") for word in line.split()]
    listed = {word.lower() for word in words}
    # a word with one letter is never offered, or corrected
    extra = [word for word in extra if len(word) > 1 and set(word.lower()) <= letters]
    words |= {word: common.get(word.lower(), RAREST) for word in extra if word.lower() not in listed}
    words |= {word: common.get(word, RAREST) for word in rude if word not in words}
    slurs = {word: common.get(word, RAREST) for word in SLURS[code].split()}
    words = {word: zipf for word, zipf in words.items() if word.lower() not in slurs}
    if code == "ru":
        words = merge_dots(words, common)
        rude += [word for word in words if without_dots(word) in rude]

    listed = {word.lower(): zipf for word, zipf in words.items()} | slurs
    pairs = count_pairs(texts[0])
    keys = {without_dots(word) for word in listed}
    unsure = {word: zipf for word, zipf in common.items()
              if without_dots(word) not in keys and zipf >= UNLISTED_FREQUENCY and len(word) >= UNLISTED_LENGTH
              and not build_words_nl.is_typo(word, zipf, listed, pairs)}
    rude = set(rude)
    lines = [f"{word}\t{zipf:.2f}" + "\tunsure" * (word in unsure) + "\trude" * (word in rude) + "\thidden" * (word in slurs)
             + "\n" for word, zipf in sorted((words | unsure | slurs).items(), key=lambda item: (item[0].lower(), item[0]))]
    groups = read_lines(HERE / f"confused_{code}.txt")
    # what is left of ">" does not have to be a word
    missing = {word for group in groups for word in group.split(">")[-1].split() if word.lower() not in listed}
    assert not missing, f"not in the word list: {missing}"
    traits = " ".join(f"{name}:{letters[code].replace(' ', '')}" for name, letters in
                      (("one-letter", ONE_LETTER), ("silent", SILENT), ("alike", ALIKE)))
    # Spanish is often written without its accents, as in "esta manana"
    traits = "skips-marks " * (code == "es") + traits
    rules = [f"~\t{ENDINGS[code]}\n", f"@\tother-endings {traits}\n",
             *(f"=\t{group}\n" for group in groups),
             *(f"!\t{line}\n" for line in read_lines(HERE / f"kept_{code}.txt")),
             *(f"/\t{line}\n" for line in read_lines(HERE / f"apart_{code}.txt"))]
    Path(output).write_text("".join(lines + rules), encoding="utf-8", newline="\n")
    print(f"{len(lines)} words, {len(unsure)} of them unsure, {len(slurs)} hidden, {len(rude)} rude")


if __name__ == "__main__":
    main(*sys.argv[1:])
