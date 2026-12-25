// SPDX-License-Identifier: GPL-3.0-only
//! Tells unknown words that are probably mistakes from those that are worth learning, like names.
//!
//! Someone who doesn't know how to spell a word types it the same way every time, so how often that happens says
//! nothing. What does is whether it is only a mistake or two away from a common word.

use crate::correct::{Judge, Typed, starts_sentence};
use crate::decode::{self, Tap};
use crate::languages::Languages;
use crate::words::cost_of;

/// The most that the taps may cost if a common word was meant, and how common that must be. The shorter a word is, the
/// more others are close to it by chance.
struct Limits {
    taps: f32,
    zipf: f32,
}

/// Up to four letters: one mistake that people make a lot.
const SHORT: Limits = Limits { taps: 8.5, zipf: 4.5 };
/// Up to seven letters: any one mistake.
const MEDIUM: Limits = Limits { taps: 10.5, zipf: 3.5 };
/// Two mistakes.
const LONG: Limits = Limits { taps: 18.0, zipf: 3.5 };

impl Languages<'_> {
    /// Whether `word`, which is in no list, is probably a mistake for a common one. `before` is the text before it.
    pub fn is_slip(&self, word: &str, before: &str) -> bool {
        let typed = Typed::of(word.to_owned());
        !self.judges.iter().any(|judge| judge.words.is_compound(&typed.key))
            && self.judges.iter().any(|judge| judge.is_slip(&typed, before))
    }
}

impl Judge<'_> {
    fn is_slip(&self, typed: &Typed, before: &str) -> bool {
        // a capital that the sentence does not explain makes it a name, unless the common word has one as well
        let may_be_name = typed.is_upper || typed.starts_upper && !starts_sentence(before);
        let taps: Vec<Tap> = self.perfect_taps(&typed.key).iter().map(|tap| Tap::new(self.keyboard, tap)).collect();
        let limits = match taps.len() {
            ..=4 => SHORT,
            5..=7 => MEDIUM,
            _ => LONG,
        };
        decode::decode(self.words, &taps).whole.iter().any(|found| {
            let entry = found.entry;
            found.taps <= limits.taps
                && entry.cost <= cost_of(limits.zipf)
                && !entry.hidden
                && !(may_be_name && !entry.text().starts_with(char::is_uppercase))
        })
    }
}
