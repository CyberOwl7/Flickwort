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
mod map;
mod marian;
mod marks;
mod meant;
mod mistakes;
mod net;
mod next;
mod offer;
mod outlook;
mod phrasing;
mod proofread;
mod recent;
mod recurrent;
mod rejoin;
mod revise;
mod rules;
mod slip;
mod spell;
mod spelling;
mod stroke;
pub mod text;
mod translate;
mod words;

pub use check::{Checked, Verdict, check};
pub use commas::Commas;
pub use context::Context;
pub use data::Data;
pub use grammar::Grammar;
pub use habits::Habits;
pub use languages::Languages;
pub use marks::Marks;
pub use mistakes::{Mistake, mistakes};
pub use net::Net;
pub use proofread::{Fix, FixKind, Reader, language_of, mend, prefer, proofread};
pub use revise::{Finished, Input};
pub use stroke::{Sentence, StrokeWord};
pub use translate::Translator;
pub use words::Words;

use std::collections::HashSet;

use check::RecentRuns;
use correct::Judge;
use outlook::Levels;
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

/// A word that people write when they talk about something, like "respawn" or "KEKW".
struct PackWord {
    key: String,
    text: String,
    cost: f32,
    offered: Offered,
    /// This is how the word list writes it, and not the pack.
    is_common: bool,
}

/// Everything needed to answer one key press, for one language.
pub struct Engine {
    words: Words,
    /// The user's own words and the ones of the packs that they turned on.
    learned: Words,
    /// The words that `learned` is made of.
    own: Vec<String>,
    pack: Vec<PackWord>,
    /// The keys of words that are only in `learned` because a pack has them, but that `words` offers as well.
    common: HashSet<String>,
    hidden: Vec<String>,
    allows_rude: bool,
    context: Option<Context>,
    net: Option<Net>,
    /// Only right until the words change.
    levels: Levels,
    keyboard: Keyboard,
    /// How many languages the user would rather write in.
    rank: u8,
    /// Only right as long as nothing above changes.
    recent: RecentRuns,
}

impl Engine {
    /// Makes an engine from a word list. Without `context` it only looks at the word itself.
    pub fn new(words: Words, context: Option<Context>, net: Option<Net>) -> Self {
        Engine {
            words,
            learned: Words::default(),
            own: Vec::new(),
            pack: Vec::new(),
            common: HashSet::new(),
            hidden: Vec::new(),
            allows_rude: false,
            context,
            net,
            levels: Levels::default(),
            keyboard: Keyboard::default(),
            rank: 0,
            recent: RecentRuns::default(),
        }
    }

    pub fn set_keyboard(&mut self, keyboard: Keyboard) {
        self.recent = RecentRuns::default();
        self.keyboard = keyboard;
    }

    /// Says how many other languages the user would rather write in. Together with their engines, this one then needs
    /// clearer signs that a text or a word is in its language. If all have the same rank, none is preferred.
    pub fn set_rank(&mut self, rank: u8) {
        self.recent = RecentRuns::default();
        self.rank = rank;
    }

    /// Replaces the user's own words. They are never changed, and are offered like common words.
    pub fn set_learned<'a>(&mut self, words: impl IntoIterator<Item = &'a str>) {
        self.own = words.into_iter().filter(|word| !word.is_empty()).map(str::to_owned).collect();
        self.learn();
    }

    /// Replaces the words of the packs that the user turned on. Each line has a word, a tab, and its Zipf frequency, and
    /// maybe another tab and "rude". Everything else is skipped. They are offered as often as that says, and not
    /// changed into others, unless they are ordinary words too.
    pub fn set_packs(&mut self, text: &str) {
        self.pack.clear();
        let mut seen: HashSet<String> = HashSet::new();
        for line in text.lines() {
            let mut fields = line.split('\t');
            let (Some(word), Some(Ok(zipf))) = (fields.next(), fields.next().map(|zipf| zipf.trim().parse::<f32>()))
            else {
                continue;
            };
            if word.is_empty() || !zipf.is_finite() {
                continue;
            }
            let is_rude = fields.next().is_some_and(|kind| kind.trim() == "rude");
            let key = text::key(word);
            let listed = self.words.offered(&key);
            let offered = match listed {
                Offered::Always | Offered::IfJoined if is_rude => Offered::IfRudeIsAllowed,
                Offered::IfJoined => Offered::Always,
                _ => listed,
            };
            let mut add = |text: String, cost: f32, offered: Offered, is_common: bool| {
                self.pack.push(PackWord { key: key.clone(), text, cost, offered, is_common });
            };
            add(word.to_owned(), cost_of(zipf), offered, false);
            // how the word list writes the same word, because "stare" is not always the emote "Stare"
            if listed == Offered::Always
                && let Some(entry) = self.words.find(&key)
                && seen.insert(key.clone())
            {
                let (mut alone, other) = (entry.cost, entry.other());
                if let Some((other, cost)) = other {
                    // the cost of a word is the one for both ways to write it
                    alone = -((-entry.cost).exp() - (-cost).exp()).max(f32::MIN_POSITIVE).ln();
                    add(other, cost, listed, true);
                }
                add(entry.text(), alone, listed, true);
            }
        }
        self.learn();
    }

    /// Makes one list of the user's own words and the ones of their packs.
    fn learn(&mut self) {
        self.recent = RecentRuns::default();
        let own_keys: HashSet<String> = self.own.iter().map(|word| text::key(word)).collect();
        let own = self.own.iter().map(|word| {
            let key = text::key(word);
            let listed = self.words.find(&key);
            // the user knows better than the texts that it is a word
            let offered = Some(self.words.offered(&key)).filter(|offered| *offered != Offered::IfJoined);
            Word {
                text: word,
                cost: cost_of(LEARNED_ZIPF).min(listed.map_or(f32::INFINITY, |listed| listed.cost)),
                offered: offered.unwrap_or_default(),
            }
        });
        // they have decided how to write their own words
        let pack = || self.pack.iter().filter(|word| !own_keys.contains(&word.key));
        let all = own.chain(pack().map(|word| Word { text: &word.text, cost: word.cost, offered: word.offered }));
        self.learned = Words::new(all.collect());
        self.common = pack().filter(|word| word.is_common).map(|word| word.key.clone()).collect();
        self.learned.allow_rude(self.allows_rude);
        self.learned.hide(&self.hidden);
        self.levels = Levels::default();
    }

    /// Whether to treat rude words like all others. Until this is called they are neither offered nor changed.
    pub fn allow_rude(&mut self, allowed: bool) {
        self.recent = RecentRuns::default();
        self.allows_rude = allowed;
        self.words.allow_rude(allowed);
        self.learned.allow_rude(allowed);
        self.levels = Levels::default();
    }

    /// Replaces the words that the user does not want to see. They are neither offered nor changed.
    pub fn set_hidden<'a>(&mut self, words: impl IntoIterator<Item = &'a str>) {
        self.recent = RecentRuns::default();
        self.hidden = words.into_iter().map(text::key).collect();
        self.words.hide(&self.hidden);
        self.learned.hide(&self.hidden);
        self.levels = Levels::default();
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
        Languages::new(&[self]).glide(path, capitals, before, limit)
    }

    /// Whether `word` is in the word list or one of the user's own.
    pub fn knows(&self, word: &str) -> bool {
        self.judge().is_listed(&text::key(word))
    }

    fn judge(&self) -> Judge<'_> {
        Judge {
            words: &self.words,
            learned: &self.learned,
            common: &self.common,
            context: self.context.as_ref(),
            net: self.net.as_ref(),
            levels: &self.levels,
            keyboard: &self.keyboard,
            rank: self.rank,
            recent: &self.recent,
            expects_plain: true,
        }
    }
}
