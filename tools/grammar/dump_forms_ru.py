#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Writes the Russian dictionary of OpenCorpora as text: each word, its stem and what kind of word it is.

usage: dump_forms_ru.py <output>

Needs pymorphy3 and pymorphy3-dicts-ru. See build_grammar.py.
"""
import sys

import pymorphy3


def main(output):
    found = set()
    for word, tag, stem, *_ in pymorphy3.MorphAnalyzer(lang="ru").dictionary.iter_known_words():
        if tag.POS and not {"Surn", "Name", "Patr", "Abbr"} & tag.grammemes:
            # "лучший" is another word than "хороший"
            stem = f"{stem}!" if "Supr" in tag.grammemes else stem
            found.add(f"{word}\t{stem}\t{tag.POS}\n".replace("ё", "е"))
    with open(output, "w", encoding="utf-8") as file:
        file.writelines(sorted(found))


if __name__ == "__main__":
    main(sys.argv[1])
