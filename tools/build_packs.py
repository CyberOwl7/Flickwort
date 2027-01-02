#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds app/src/main/assets/pack_<pack>_<code>.txt, the word packs that people can turn on for each language.

usage: build_packs.py <train-00000-of-00001.parquet> <folder for the results>

The words are in tools/packs, chosen by hand: <pack>.txt for all languages and <pack>_<code>.txt for one. The first
argument has messages from Twitch's chat, from https://huggingface.co/datasets/lparkourer10/twitch_chat. It is only used
to count how many messages have a word, and none of the messages end up in the result. For everything else, wordfreq says
how common a word is, and for Afrikaans, which it does not know, the language's own list does. Needs wordfreq==3.1.1 and pyarrow.

To see which emotes are worth adding, run it with --emotes instead. That asks 7TV, FrankerFaceZ and BetterTTV for the ones
that are used most.

Each output line is a word as it is written, its Zipf frequency, and "rude" if it is. Words that the language's own list
offers already, written the same way, are left out unless they are rare there, and so are words in Latin letters for Russian.
"""
import json
import math
import re
import sys
import urllib.request
from collections import Counter
from pathlib import Path

TOOLS = Path(__file__).parent
LANGUAGES = ["en", "de", "nl", "es", "ru", "af"]
PACKS = ["gaming", "twitch", "internet", "anime", "tech"]
# Whoever turns on a pack uses its words more than others do, but still far less than "the". A word that is too common here
# would replace other words.
RAREST, MOST_COMMON = 3.0, 4.6
# How much rarer a word is in what someone types than in Twitch's chat, as a power of ten.
OUTSIDE_TWITCH = 1.7
WORD = re.compile(r"(?<![\w@/.:!])[^\W\d_](?:[^\W_]|['’](?=\w))*(?![\w/@])")


def count_chat(path):
    """Returns the Zipf frequency of each word in different messages, so that spam counts once."""
    import pyarrow.parquet as parquet

    messages, counts, total = set(), Counter(), 0
    for batch in parquet.ParquetFile(path).iter_batches(200_000):
        messages.update(message[:300] for message in batch.column(0).to_pylist() if message)
    for message in messages:
        words = set(WORD.findall(message))
        counts.update(words)
        total += len(words)
    return {word: math.log10(count / total * 1e9) for word, count in counts.items() if count >= 15}


def read_words(path):
    """Returns the words of a list with whether each is rude."""
    words = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("#"):
            continue
        is_rude = line.startswith("* ")
        for word in line.removeprefix("* ").split():
            if not re.fullmatch(r"[^\W\d_]+(?:'[^\W\d_]+)*", word):
                sys.exit(f"{path.name}: {word} is not made of letters")
            words[word] = is_rude
    return words


def read_listed(code):
    """Returns the Zipf frequency of all words that the language's own list offers."""
    listed = {}
    for line in (TOOLS.parent / f"engine/words/words_{code}.txt").read_text(encoding="utf-8").splitlines():
        fields = line.split("\t")
        if len(fields) == 2 and len(fields[0]) > 1:
            listed[fields[0]] = float(fields[1])
    return listed


def build(chat, output):
    from wordfreq import zipf_frequency

    def common(word, code):
        return listed.get(word, 0) if code == "af" else zipf_frequency(word, code)

    chat = count_chat(chat)
    for code in LANGUAGES:
        listed = read_listed(code)
        keys = {word.lower() for word in listed}
        for pack in PACKS:
            words = read_words(TOOLS / f"packs/{pack}.txt") | read_words(TOOLS / f"packs/{pack}_{code}.txt")
            if code == "ru":  # its keys have no other letters
                words = {word: is_rude for word, is_rude in words.items() if re.fullmatch("[а-яё]+", word.lower())}
            lines = []
            for word, is_rude in sorted(words.items(), key=lambda item: (item[0].lower(), item[0])):
                if listed.get(word, 0) >= RAREST:
                    continue
                # wordfreq only knows lowercase, so it says nothing about "HoT" next to "hot", or about emotes
                is_other_way = word.lower() in keys and word not in listed
                is_emote = pack == "twitch" and word != word.lower()
                zipf = 0 if is_other_way or is_emote else common(word, code)
                if any(other.lower() == word for other in words if other != word):
                    zipf = max(zipf, zipf_frequency(word, "en") - 1)  # "based" is not always the emote, in German too
                zipf = max(zipf, chat.get(word, 0) - OUTSIDE_TWITCH)
                zipf = min(max(zipf, RAREST), MOST_COMMON)
                lines.append(f"{word}\t{zipf:.2f}" + ("\trude" if is_rude else "") + "\n")
            (output / f"pack_{pack}_{code}.txt").write_text("".join(lines), encoding="utf-8")
            print(f"{pack}_{code}: {len(lines)} of {len(words)} words")


def ask(url, data=None):
    body = json.dumps(data).encode() if data else None
    headers = {"Content-Type": "application/json", "User-Agent": "emote-names"}
    with urllib.request.urlopen(urllib.request.Request(url, body, headers), timeout=30) as answer:
        return json.load(answer)


def print_emotes():
    names = Counter()
    for page in range(1, 5):
        query = (
            f'{{emotes{{search(query:"",page:{page},perPage:100,sort:{{sortBy:TOP_ALL_TIME,order:DESCENDING}})'
            "{items{defaultName}}}}"
        )
        found = ask("https://7tv.io/v4/gql", {"query": query})["data"]["emotes"]["search"]["items"]
        names.update(emote["defaultName"] for emote in found)
        found = ask(f"https://api.frankerfacez.com/v1/emoticons?sort=count-desc&per_page=100&page={page}")["emoticons"]
        names.update(emote["name"] for emote in found)
    names.update(emote["code"] for emote in ask("https://api.betterttv.net/3/cached/emotes/global"))
    known = read_words(TOOLS / "packs/twitch.txt")
    print("\n".join(name for name in names if name not in known))


if __name__ == "__main__":
    if sys.argv[1:] == ["--emotes"]:
        print_emotes()
    elif len(sys.argv) == 3:
        build(sys.argv[1], Path(sys.argv[2]))
    else:
        sys.exit(__doc__)
