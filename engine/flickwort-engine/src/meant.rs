// SPDX-License-Identifier: GPL-3.0-only
//! Finds right words that are not the ones that were meant, like "bet" in "he has to stay in bet".
//!
//! The network for the grammar, the one for the next word and the counts of words in a row all have an opinion about these,
//! but often none of them is sure enough alone. This asks them together.

use std::collections::HashMap;
use std::ops::Range;

use crate::correct::{Judge, starts_sentence};
use crate::grammar::{Change, Edit, Grammar, Kind, Piece};
use crate::words::Entry;
use crate::{check, text};

/// How much better another word must fit before the slow questions are asked, and for how many of them.
const WORTH_ASKING: f32 = 1.0;
const MOST_ASKED: usize = 3;
/// The least common word that is ever put in, as a cost.
const RAREST: f32 = 12.5;
/// How likely a word next to it must be missing to leave it alone.
const MISSING: f32 = 0.6;
const LETTERS: &str = "abcdefghijklmnopqrstuvwxyz";

/// Letters that people mix up because they sound alike.
const SOUNDS: [&str; 8] = ["td", "bp", "fv", "szc", "gkcq", "mn", "aeiou", "yi"];

const FACTS: usize = 13;
/// Which fact is what the grammar has against the new word.
const OBJECTION: usize = 4;
/// How much each of the facts in [`candidates`] counts. This is a logistic regression on 9,000 chat messages and sentences
/// of Tatoeba. The last one, for sounds, was set by hand, because none of them had such mistakes.
const WEIGHTS: [f32; FACTS] =
    [-1.953, 0.304, 0.327, 0.218, -0.230, -0.256, 0.135, 0.136, -2.185, -3.946, -0.432, 0.374, -1.6];

/// Another word that could be meant.
#[derive(Clone, Debug)]
pub(crate) struct Meant {
    pub range: Range<usize>,
    pub key: String,
    pub likelihood: f32,
}

/// How two words differ.
#[derive(Clone, Copy, PartialEq)]
enum Slip {
    /// One letter is a key next to the right one.
    Near,
    /// One letter is another one that sounds much like it, like "bet" and "bed".
    Sound,
    /// One letter is another one.
    Other,
    /// Two letters changed places.
    Swapped,
    Missing,
    Extra,
    /// People mix them up for another reason.
    Confused,
}

/// Whether both are the same word, as the British and the Americans write it.
fn are_same(one: &str, other: &str) -> bool {
    let american = |word: &str| {
        let word = word.replace("our", "or").replace("yse", "yze").replace("ogue", "og").replace("ll", "l");
        let word = word.replace("is", "iz").replace("tre", "ter").replace("ence", "ense").replace("grey", "gray");
        word.replace("ae", "e")
    };
    american(one) == american(other)
}

/// Whether it is only ever written with a capital, like a name.
fn is_name(entry: &Entry) -> bool {
    entry.text().starts_with(char::is_uppercase) && entry.other().is_none() && entry.key != "i"
}

/// A word that could be meant, before the grammar was asked.
struct Scored {
    word: String,
    slip: Slip,
    gain: f32,
    counted: f32,
    edit: f32,
    new: String,
}

/// All listed words that are one letter away from `key`.
fn neighbors(judge: &Judge, key: &str) -> HashMap<String, Slip> {
    let mut found = HashMap::new();
    let letters: Vec<char> = key.chars().collect();
    let place = |letter: char| judge.keyboard.keys.iter().find(|other| other.0 == letter).map(|key| (key.1, key.2));
    let width = judge.keyboard.key_width;
    let is_near = |a: char, b: char| {
        place(a).zip(place(b)).is_some_and(|(a, b)| (a.0 - b.0).hypot((a.1 - b.1) * 0.7) < 1.3 * width)
    };
    let mut add = |word: String, slip: Slip| {
        let fits = |entry: Entry| !entry.hidden && entry.cost <= RAREST && !is_name(&entry);
        if word != key && word.len() > 1 && judge.find(&word).is_some_and(fits) {
            let old = found.entry(word).or_insert(slip);
            if slip != Slip::Other {
                *old = slip;
            }
        }
    };
    for at in 0..=letters.len() {
        let (start, end) = letters.split_at(at);
        let with = |middle: &str, skipped: usize| -> String {
            start.iter().copied().chain(middle.chars()).chain(end[skipped..].iter().copied()).collect()
        };
        for letter in LETTERS.chars() {
            add(with(&letter.to_string(), 0), Slip::Missing);
            if let Some(&old) = end.first() {
                let sounds = SOUNDS.iter().any(|sounds| sounds.contains(old) && sounds.contains(letter));
                let slip = match is_near(old, letter) {
                    true => Slip::Near,
                    false if sounds => Slip::Sound,
                    false => Slip::Other,
                };
                add(with(&letter.to_string(), 1), slip);
            }
        }
        if !end.is_empty() {
            add(with("", 1), Slip::Extra);
        }
        if let [a, b, ..] = end {
            add(with(&format!("{b}{a}"), 2), Slip::Swapped);
        }
    }
    found
}

/// Everything that is at least as likely as `least` to be meant instead of the words of a sentence. `text` is all of the text, and `pieces` are the
/// words and marks of the sentence in it.
pub(crate) fn candidates(
    judge: &Judge,
    grammar: &Grammar,
    text: &str,
    pieces: &[Piece],
    objection: &dyn Fn(&str, usize) -> f32,
    least: f32,
) -> Vec<Meant> {
    let Some(net) = judge.net else { return Vec::new() };
    let (Some(first), Some(last)) = (pieces.first(), pieces.last()) else { return Vec::new() };
    let (start, end) = (first.range.start, last.range.end);
    let edits: Vec<Edit> = grammar.edits(text, pieces, true, 0.02);
    let cost_of =
        |sentence: &str| -> f32 { check::sentences(sentence).iter().map(|runs| judge.cost_of_sentence(runs)).sum() };
    let cost = cost_of(&text[start..end]);
    let mut all = Vec::new();
    for (at, piece) in pieces.iter().enumerate() {
        let word = &text[piece.range.clone()];
        let key = text::key(word);
        let starts_upper = word.starts_with(char::is_uppercase);
        let is_first = at == 0 || starts_sentence(&text[..piece.range.start]);
        let is_open = piece.kind == Kind::Word
            && key.chars().count() > 1
            && !(starts_upper && !is_first)
            && judge.is_listed(&key)
            && !judge.is_wanted(&key);
        let Some(entry) = judge.find(&key).filter(|entry| is_open && !is_name(entry)) else { continue };
        let place = net.place(&text[..piece.range.start], &text[piece.range.end..], true);
        let own = net.score(&place, &key);
        let mut words = neighbors(judge, &key);
        for (other, _) in judge.words.confused(&key) {
            words.insert(other.key.to_owned(), Slip::Confused);
        }
        // "ready go" lacks a word, and "go" is right
        let is_missing = |edit: &Edit| {
            matches!(&edit.change, Change::Insert(new) if new.starts_with(char::is_alphabetic))
                && (at..=at + 1).contains(&edit.at)
                && edit.likelihood >= MISSING
        };
        if edits.iter().any(is_missing) {
            continue;
        }
        let edit_to = |key: &str| {
            let is_it = |edit: &&Edit| edit.at == at && matches!(&edit.change, Change::Replace(new) if new == key);
            edits.iter().find(is_it).map_or(0.0, |edit| edit.likelihood)
        };
        for edit in edits.iter().filter(|edit| edit.at == at) {
            if let Change::Replace(new) = &edit.change
                && !new.starts_with(['/', '\'', '-'])
            {
                words.entry(new.clone()).or_insert(Slip::Confused);
            }
        }
        let mut scored: Vec<Scored> = words
            .into_iter()
            .filter(|(word, _)| !are_same(word, &key))
            .filter_map(|(word, slip)| {
                let score = net.score(&place, &word)?;
                let edit = edit_to(&word);
                // most words in any place are far less likely than the ones that are there
                if own.is_some_and(|own| score - own < WORTH_ASKING) && edit < 0.1 {
                    return None;
                }
                let new = format!("{}{word}{}", &text[start..piece.range.start], &text[piece.range.end..end]);
                let counted = cost - cost_of(&new);
                // the network knows nothing about rare words
                let gain = own.map_or(counted, |own| score - own);
                Some(Scored { word, slip, gain, counted, edit, new })
            })
            .collect();
        let rank = |scored: &Scored| {
            0.35 * scored.gain + 0.2 * scored.counted + 0.2 * logit(scored.edit)
                - if scored.slip == Slip::Other { 4.0 } else { 0.0 }
        };
        scored.sort_by(|a, b| rank(b).total_cmp(&rank(a)).then_with(|| a.word.cmp(&b.word)));
        scored.truncate(MOST_ASKED);
        for Scored { word, slip, gain, counted, edit, new } in scored {
            let Some(other) = judge.find(&word) else { continue };
            let whole = format!("{}{new}{}", &text[..start], &text[end..]);
            let flag = |is: bool| f32::from(u8::from(is));
            let mut facts = [
                1.0,
                logit(edit),
                gain,
                counted,
                logit(0.0),
                entry.cost,
                other.cost,
                key.chars().count() as f32,
                flag(slip == Slip::Confused),
                flag(slip == Slip::Other),
                flag(matches!(slip, Slip::Missing | Slip::Extra)),
                flag(slip == Slip::Swapped),
                flag(slip == Slip::Sound),
            ];
            // the grammar is only asked if the rest is likely enough, because that takes the longest
            if likelihood_of(&facts) < least {
                continue;
            }
            facts[OBJECTION] = logit(objection(&whole, piece.range.start));
            let likelihood = likelihood_of(&facts);
            if likelihood >= least {
                all.push(Meant { range: piece.range.clone(), key: word, likelihood });
            }
        }
    }
    all
}

fn likelihood_of(facts: &[f32; FACTS]) -> f32 {
    let sum: f32 = facts.iter().zip(WEIGHTS).map(|(fact, weight)| fact * weight).sum();
    1.0 / (1.0 + (-sum).exp())
}

/// A likelihood as a number that can be added to others.
fn logit(likelihood: f32) -> f32 {
    let likelihood = likelihood.clamp(0.01, 0.99);
    (likelihood / (1.0 - likelihood)).ln()
}
