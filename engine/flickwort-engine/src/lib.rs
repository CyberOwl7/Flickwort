// SPDX-License-Identifier: GPL-3.0-only
//! Turns taps and glides on a keyboard into the words that were meant.
//!
//! The engine knows nothing about Android. It gets the points that were touched and the text before the cursor, and
//! weighs three things: how well a word fits the taps, how common it is, and how well it fits the sentence. What was
//! literally typed takes part as well. It is only changed when another word is far more likely than everything else.

mod check;
mod commas;
mod context;
mod correct;
mod data;
mod decode;
mod glide;
mod glide_net;
mod grammar;
mod habits;
mod joined;
mod languages;
mod marks;
mod net;
mod next;
mod offer;
mod outlook;
mod proofread;
mod recent;
mod recurrent;
mod rejoin;
mod revise;
mod slip;
mod spelling;
mod stroke;
pub mod text;
mod words;

pub use check::{Checked, Verdict, check};
pub use commas::Commas;
pub use context::Context;
pub use data::Data;
pub use grammar::Grammar;
pub use habits::Habits;
pub use languages::Languages;
pub use marks::Marks;
pub use net::Net;
pub use proofread::{Fix, FixKind, mend, proofread};
pub use revise::{Finished, Input};
pub use stroke::{Sentence, StrokeWord};
pub use words::Words;

use correct::Judge;
use words::{Offered, Word, cost_of};

/// How common a learned word is taken to be, as a Zipf frequency.
const LEARNED_ZIPF: f32 = 5.0;

/// One tap: where it landed, when, and the character the keyboard typed for it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Touch {
    pub x: f32,
    pub y: f32,
    pub time_ms: i64,
    pub typed: char,
}

/// A place that a gliding finger passed, in the same units as [`Touch`].
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Point {
    pub x: f32,
    pub y: f32,
    pub time_ms: i64,
}

/// The capitals that a glided word gets, on top of the ones it always has.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Capitals {
    #[default]
    None,
    First,
    All,
}

/// The centers of the letter keys, in the same units as [`Touch`]. If there are digits above them, those can be here
/// too. Then a digit in a word may be a slip.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Keyboard {
    pub keys: Vec<(char, f32, f32)>,
    pub key_width: f32,
    pub key_height: f32,
}

impl Keyboard {
    /// Where the row of letters above the space bar is.
    fn lowest(&self) -> f32 {
        self.keys.iter().map(|key| key.2).fold(f32::MIN, f32::max)
    }
}

/// What the taps may mean.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Suggestions {
    /// Words other than what was typed, best first.
    pub words: Vec<String>,
    /// What the word should be changed into when it is finished. Also the first of `words`.
    pub correction: Option<String>,
}

/// Everything needed to answer one key press, for one language.
pub struct Engine {
    words: Words,
    learned: Words,
    allows_rude: bool,
    context: Option<Context>,
    net: Option<Net>,
    keyboard: Keyboard,
    /// How many languages the user would rather write in.
    rank: u8,
}

impl Engine {
    /// Makes an engine from a word list. Without `context` it only looks at the word itself.
    pub fn new(words: Words, context: Option<Context>, net: Option<Net>) -> Self {
        Engine {
            words,
            learned: Words::default(),
            allows_rude: false,
            context,
            net,
            keyboard: Keyboard::default(),
            rank: 0,
        }
    }

    pub fn set_keyboard(&mut self, keyboard: Keyboard) {
        self.keyboard = keyboard;
    }

    /// Says how many other languages the user would rather write in. Together with their engines, this one then needs
    /// clearer signs that a text or a word is in its language. If all have the same rank, none is preferred.
    pub fn set_rank(&mut self, rank: u8) {
        self.rank = rank;
    }

    /// Replaces the user's own words. They are never changed, and are offered like common words.
    pub fn set_learned<'a>(&mut self, words: impl IntoIterator<Item = &'a str>) {
        let entry = |word: &'a str| {
            let key = text::key(word);
            let listed = self.words.find(&key);
            // the user knows better than the texts that it is a word
            let offered = Some(self.words.offered(&key)).filter(|offered| *offered != Offered::IfJoined);
            Word {
                text: word,
                cost: cost_of(LEARNED_ZIPF).min(listed.map_or(f32::INFINITY, |listed| listed.cost)),
                offered: offered.unwrap_or_default(),
            }
        };
        let entries = words.into_iter().filter(|word| !word.is_empty()).map(entry).collect();
        self.learned = Words::new(entries);
        self.learned.allow_rude(self.allows_rude);
    }

    /// Whether to treat rude words like all others. Until this is called they are neither offered nor changed.
    pub fn allow_rude(&mut self, allowed: bool) {
        self.allows_rude = allowed;
        self.words.allow_rude(allowed);
        self.learned.allow_rude(allowed);
    }

    /// Replaces the words that the user does not want to see. They are neither offered nor changed.
    pub fn set_hidden<'a>(&mut self, words: impl IntoIterator<Item = &'a str>) {
        let keys: Vec<String> = words.into_iter().map(text::key).collect();
        self.words.hide(&keys);
        self.learned.hide(&keys);
    }

    /// Returns up to `limit` words for `touches`, where `before` is the text before the word being typed.
    pub fn suggest(&self, touches: &[Touch], before: &str, limit: usize) -> Suggestions {
        Languages::new(&[self]).suggest(touches, before, limit)
    }

    /// Judges the last words of a sentence again, after the last one of them has been finished. `before` is the text
    /// before the first one. Returns for each word what it should be, or `None` if it can stay as it is. That can also
    /// be what was typed, to take back a correction. The last word is only judged if the sentence `ends` after it.
    pub fn revise(&self, words: &[Finished], before: &str, ends: bool) -> Vec<Option<String>> {
        self.judge().revise(words, before, ends)
    }

    /// Reads two words again as if the `space` between them was a slip, like "ti me" or "th ecat". `before` is the text
    /// before the first one. Returns what to put in place of both, or `None` if they can stay two words as they are.
    pub fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before: &str) -> Option<String> {
        Languages::new(&[self]).rejoin(first, space, second, before)
    }

    /// Returns up to `limit` words that gliding along `path` can mean, best first.
    pub fn glide(&self, path: &[Point], capitals: Capitals, before: &str, limit: usize) -> Vec<String> {
        self.judge().glide(path, capitals, before, limit)
    }

    /// Whether `word` is in the word list or one of the user's own.
    pub fn knows(&self, word: &str) -> bool {
        self.judge().is_listed(&text::key(word))
    }

    fn judge(&self) -> Judge<'_> {
        Judge {
            words: &self.words,
            learned: &self.learned,
            context: self.context.as_ref(),
            net: self.net.as_ref(),
            keyboard: &self.keyboard,
            rank: self.rank,
        }
    }
}
