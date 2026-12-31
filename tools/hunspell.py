# SPDX-License-Identifier: GPL-3.0-only
"""Writes out all words of a dictionary for the Hunspell spelling checker, with every form that its rules make.

Only what the Russian and the Spanish dictionaries use is understood: flags of one letter, prefixes and suffixes,
suffixes on top of others, and a prefix together with suffixes.
"""
import re
from collections import defaultdict
from pathlib import Path


def read_rules(path):
    """Returns the prefixes and the suffixes of each flag: what to take away, what to add, and to which words."""
    rules, crosses, patterns = {"PFX": defaultdict(list), "SFX": defaultdict(list)}, {}, {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        kind, *fields = line.split() or [""]
        if kind not in rules:
            continue
        if len(fields) == 3:
            crosses[kind, fields[0]] = fields[1] == "Y"
            continue
        flag, taken, added, condition = fields[:4]
        added, _, more = added.partition("/")
        # "0" stands for nothing
        taken, added = ("" if part == "0" else part for part in (taken, added))
        if (kind, condition) not in patterns:
            patterns[kind, condition] = re.compile(f"^{condition}" if kind == "PFX" else f"{condition}$")
        rules[kind][flag].append((taken, added, more, patterns[kind, condition]))
    return rules, crosses


def with_suffixes(word, flags, rules, crosses):
    """Yields every form of a word with suffixes, and whether it can have a prefix as well."""
    for flag in flags:
        for taken, added, more, pattern in rules["SFX"].get(flag, ()):
            if word.endswith(taken) and pattern.search(word):
                form = word[:len(word) - len(taken)] + added
                yield form, crosses["SFX", flag]
                if more:
                    yield from with_suffixes(form, more, rules, crosses)


def forms(word, flags, rules, crosses):
    """Yields every form of a word."""
    suffixed = [(word, True), *with_suffixes(word, flags, rules, crosses)]
    yield from (form for form, _ in suffixed)
    for flag in flags:
        for taken, added, _, pattern in rules["PFX"].get(flag, ()):
            for form, can_cross in suffixed:
                if form.startswith(taken) and pattern.search(form) and (form == word or can_cross and crosses["PFX", flag]):
                    yield added + form[len(taken):]


def read(folder):
    """Yields each entry of index.dic in the folder with a list of its forms."""
    rules, crosses = read_rules(Path(folder, "index.aff"))
    for line in Path(folder, "index.dic").read_text(encoding="utf-8").splitlines()[1:]:
        word, _, flags = line.split("\t")[0].strip().partition("/")
        if word:
            yield word, list(dict.fromkeys(forms(word, flags, rules, crosses)))
