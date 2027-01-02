# SPDX-License-Identifier: GPL-3.0-only
"""Takes texts apart into words and marks, in the same way as grammar.rs."""
import re

ABBREVIATIONS = set(
    "z.b d.h u.a o.ä bzw usw ca dr mr mrs ms nr vs st prof inkl evtl ggf vgl etc e.g i.e sog mio mrd tel str bspw jr approx "
    "sr sra srta dra ud uds av avda núm pág aprox p.ej ee.uu "
    "asb bv mnr mev mej ds ens nl nm vm vgl sg skr jl ll mv ev bl afd adv sers n.m v.m m.a.w d.w.s o.a a.g.v i.p.v d.m.v i.v.m "
    "t.o.v n.a.v o.l.v m.b.t t.w v.c n.c s.g s.k m.i "
    "т.е т.к т.д т.п т.н н.э др пр гг вв г в ул руб тыс млн млрд стр см напр проф".split()
)
AFTER_SLASH = r"/(?:or|oder)(?!\w)"
PART = r"[^\W_]+(?:['’ʼ][^\W\d_]+)*"
PIECE = re.compile(rf"{AFTER_SLASH}|{PART}(?:(?!{AFTER_SLASH})[.@/:&_]{PART})*|\.\.+|…|[!?]+|\n|[^\w\s]|_")
WORD = re.compile(r"/?[^\W\d_]+(?:'[^\W\d_]+)*")

# The first rows of the table, in the order of `Kind` in grammar.rs. The first one is for unknown words.
KINDS = ["", "<number>", "<other>", ",", ";", ":", ".", "?", "!", "…", "-", "–", "(", ")", "<open>", "<close>", "<end>", "<more>"]
FIRST_WORD = len(KINDS)
# Spanish sentences also have marks where they start. They count as words, so that they have rows of their own.
OPENING = "¿¡"
# how a word is written
LOWER, STARTS_UPPER, UPPER = 0, 1, 2


def pieces(text):
    """Yields each word in lowercase or what a mark is, how it is written, and where it starts and ends. A new line is one
    of them."""
    for match in PIECE.finditer(text):
        piece, (start, end) = match[0], match.span()
        first = piece[0]
        spaced_before = start == 0 or text[start - 1].isspace()
        spaced_after = end == len(text) or text[end].isspace()
        case = LOWER
        if first == "\n":
            kind = "\n"
        elif first.isalnum() or first == "/" and len(piece) > 1:
            word = piece.replace("’", "'").replace("ʼ", "'")
            if WORD.fullmatch(word):
                kind = word.lower().replace("ё", "е")
                if word != word.lower():
                    case = UPPER if len(word) > 1 and word == word.upper() else STARTS_UPPER
            else:
                kind = "<number>" if first.isdigit() else "<other>"
        elif first in '"“”„«»‟':
            is_open_side = spaced_before or text[start - 1] in "(-–—"
            kind = "<open>" if first == "„" or not spaced_after and is_open_side else "<close>"
        elif first == ".":
            kind = "." if len(piece) == 1 else "…"
        elif first in "!?":
            kind = "?" if "?" in piece else "!"
        elif first in ",;:()…" or first in OPENING:
            kind = first
        elif first == "-":
            kind = "–" if spaced_before and spaced_after else "-"
        elif first in "–—":
            kind = "–"
        elif first in "'’‘*_~":
            continue
        else:
            kind = "<other>"
        yield kind, case, start, end


def sentences(text):
    """Yields the pieces of each sentence."""
    sentence, has_ended = [], False
    for piece in pieces(text):
        kind = piece[0]
        if kind == "\n":
            if sentence:
                yield sentence
            sentence, has_ended = [], False
            continue
        if has_ended and kind not in ("<close>", ")", ".", "?", "!", "…"):
            yield sentence
            sentence, has_ended = [], False
        sentence.append(piece)
        if has_ended or kind not in (".", "?", "!", "…"):
            continue
        last = text[sentence[-2][2] : sentence[-2][3]].lower() if len(sentence) > 1 else ""
        is_date = last.isdigit() and len(last) < 3 and piece[3] < len(text) - 1
        has_ended = kind != "." or not (last in ABBREVIATIONS or is_date)
    if sentence:
        yield sentence
