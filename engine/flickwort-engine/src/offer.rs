// SPDX-License-Identifier: GPL-3.0-only
//! Offers words for the one that is being typed.
//!
//! What the word is changed into has to be certain, so [`correction`] decides about that on its own. The offers only have
//! to be useful: they follow the sentence more closely, know what this person tends to write, and lean towards longer
//! words, which save more taps.

use std::collections::HashSet;

use crate::correct::{Judge, Meaning, Typed, WORTH_OFFERING, correction};
use crate::decode::{self, Tap};
use crate::languages::{Languages, merge};
use crate::net::EXPECTED;
use crate::outlook::Outlook;
use crate::{Suggestions, Touch, text};

/// What an unfinished word costs compared to words that fit as they are.
const UNFINISHED: f32 = 1.5;
/// How much less it costs for each letter that is missing.
const SAVED_LETTER: f32 = 0.2;
/// How much earlier to offer what was typed with a mark, like "café" for "cafe". It is hardly another word.
const ONLY_A_MARK: f32 = 3.0;
/// How many of the meanings that the taps are most likely to have can be offered, whole words and longer ones each.
const CONSIDERED: usize = 12;
/// How many of the words that are likely after the text to add for each language, if they start like the taps.
const ADDED: usize = 24;

impl Languages<'_> {
    /// Works like [`Engine::suggest`](crate::Engine::suggest), with words of all languages.
    pub fn suggest(&self, touches: &[Touch], before_text: &str, limit: usize) -> Suggestions {
        self.suggest_any(touches, before_text, limit, false)
    }

    fn suggest_any(&self, touches: &[Touch], before_text: &str, limit: usize, is_finished: bool) -> Suggestions {
        let typed = Typed::new(touches, self.judges[0].keyboard);
        // the cursor can be in an English word while the keys are Russian
        let is_other =
            || self.judges[0].is_in_other_letters(&touches.iter().map(|touch| touch.typed).collect::<String>());
        if touches.is_empty() || typed.is_code || is_other() {
            return Suggestions::default();
        }
        let taps: Vec<Tap> = touches.iter().map(|touch| Tap::new(self.judges[0].keyboard, touch)).collect();
        let (mut whole, mut longer) = (Vec::new(), Vec::new());
        let leans = self.leans(before_text);
        for (judge, lean) in self.judges.iter().zip(&leans) {
            let mut found = judge.meanings(&typed, &taps, &judge.before(before_text));
            judge.weigh_sentence(before_text, &mut found.0, &mut found.1);
            for (from, to) in [(found.0, &mut whole), (found.1, &mut longer)] {
                to.extend(from.into_iter().map(|meaning| Meaning { cost: meaning.cost + lean, ..meaning }));
            }
        }
        let (mut whole, mut longer) = (merge(whole), merge(longer));
        let correction = correction(&self.judges, &typed, &whole, before_text);
        for meanings in [&mut whole, &mut longer] {
            meanings.sort_by(|a, b| a.cost.total_cmp(&b.cost));
            meanings.truncate(CONSIDERED);
        }
        let outlook = Outlook::new(self, before_text, &leans);
        if is_finished {
            longer.clear();
        } else {
            add_expected(&outlook, &taps, &mut longer);
        }
        weigh(&outlook, &typed, &mut whole, &mut longer);
        offer(&typed, &whole, &longer, correction, limit, before_text)
    }
}

impl Judge<'_> {
    /// What a finished word may be meant to be.
    pub fn suggest_whole(&self, touches: &[Touch], before_text: &str, limit: usize) -> Suggestions {
        Languages { judges: vec![*self], habits: None }.suggest_any(touches, before_text, limit, true)
    }
}

/// Adds the words that start like the taps and are likely after the text. The search in the word list only finds the
/// ones that are common everywhere.
fn add_expected(outlook: &Outlook, taps: &[Tap], longer: &mut Vec<Meaning>) {
    let mut added: Vec<(&str, f32)> = Vec::new();
    for likeliest in outlook.likeliest(EXPECTED) {
        let mut found: Vec<(f32, &str, f32)> = likeliest
            .filter_map(|(key, log)| decode::cost_of_start(taps, key).map(|taps| (taps - log, key, taps)))
            .collect();
        found.sort_by(|a, b| a.0.total_cmp(&b.0));
        added.extend(found.into_iter().take(ADDED).map(|(_, key, taps)| (key, taps)));
    }
    added.extend(outlook.own().filter_map(|key| Some((key, decode::cost_of_start(taps, key)?))));
    let mut known: HashSet<String> = longer.iter().map(|meaning| meaning.key.clone()).collect();
    for (key, taps) in added {
        if !known.contains(key)
            && let Some((text, entry, alone)) = outlook.write(key)
        {
            known.insert(key.to_owned());
            // the cost comes when all are weighed
            let (key, alone, entry) = (key.to_owned(), Some(alone), Some(entry));
            longer.push(Meaning { text, key, cost: taps, taps, alone, entry });
        }
    }
}

/// Sets the costs to what counts for offering the words.
fn weigh(outlook: &Outlook, typed: &Typed, whole: &mut [Meaning], longer: &mut [Meaning]) {
    let length = |key: &str| key.chars().count() as f32;
    let typed_length = length(&typed.key);
    for (meanings, is_whole) in [(whole, true), (longer, false)] {
        // the others are not single words, and cost what they cost
        let mut words: Vec<&mut Meaning> = meanings.iter_mut().filter(|meaning| meaning.alone.is_some()).collect();
        let keys: Vec<&str> = words.iter().map(|meaning| meaning.key.as_str()).collect();
        let likely = outlook.likely(&keys);
        for (meaning, likely) in words.iter_mut().zip(likely) {
            meaning.cost = meaning.taps - likely.max(f32::MIN_POSITIVE).ln();
            if !is_whole {
                let missing = (length(&meaning.key) - typed_length).max(0.0);
                meaning.cost += UNFINISHED - SAVED_LETTER * missing;
            } else if meaning.key != typed.key && is_same_without_marks(&meaning.key, &typed.key) {
                meaning.cost -= ONLY_A_MARK;
            }
        }
    }
}

fn is_same_without_marks(one: &str, other: &str) -> bool {
    one.chars().map(decode::plain).eq(other.chars().map(decode::plain))
}

/// Picks the words with the lowest costs. The correction always comes first.
fn offer(
    typed: &Typed,
    whole: &[Meaning],
    longer: &[Meaning],
    correction: Option<String>,
    limit: usize,
    before_text: &str,
) -> Suggestions {
    let correction = correction.map(|text| text::written_after(before_text, text)).filter(|text| *text != typed.text);
    let mut offered: Vec<&Meaning> = whole.iter().chain(longer).collect();
    offered.sort_by(|a, b| a.cost.total_cmp(&b.cost));
    let mut words: Vec<String> = correction.iter().cloned().collect();
    for meaning in offered {
        let Some(known) = meaning.entry.as_ref().filter(|known| !known.hidden) else { continue };
        let other = known.other.as_ref().filter(|_| meaning.key == typed.key && known.sure < 1.0 - WORTH_OFFERING);
        for text in std::iter::once(&meaning.text).chain(other) {
            let text = text::written_after(before_text, typed.match_case(text));
            if words.len() < limit && text != typed.text && !words.contains(&text) {
                words.push(text);
            }
        }
    }
    words.truncate(limit);
    Suggestions { words, correction }
}
