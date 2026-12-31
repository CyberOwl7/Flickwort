// SPDX-License-Identifier: GPL-3.0-only
//! Which words someone writes after each other, learned from what they type.
//!
//! For each word it counts how often it was written at all, after the word before it, and after the two words before
//! it. The past fades: what someone writes these days counts more than what they wrote long ago. Only words that are in
//! a word list or were learned are kept, never numbers, codes or anything else that could be a secret.

use std::collections::{HashMap, HashSet};
use std::fmt::Write;

use crate::text::{self, Token};

/// After how many more words a use counts half.
const HALF_LIFE: f32 = 20_000.0;
/// How many uses the general language model is worth when someone's own words are mixed in: against how often they use
/// a word at all, after the word before it, and after the two words before it. Tuned on people's blogs and messages.
const WORTH: [f32; 3] = [20_000.0, 100.0, 6.0];
/// How many different words after others are kept, and how many remain when the faintest are dropped.
const MOST: usize = 30_000;
const KEPT: usize = 24_000;

/// Stands for the start of a sentence, and for no word where only one or none is looked at.
const SENTENCE_START: u32 = 0;
const ANY: u32 = u32::MAX;

#[derive(Clone, Copy, Debug)]
struct Use {
    word: u32,
    /// How often it was used, as it counted at the time `last`.
    count: f32,
    last: u32,
}

/// The words that someone writes, and after which others.
#[derive(Default)]
pub struct Habits {
    /// The words by their number. The first one is empty and stands for the start of a sentence.
    words: Vec<String>,
    numbers: HashMap<String, u32>,
    /// What follows the last two words, the last word, or anything.
    after: HashMap<[u32; 2], Vec<Use>>,
    /// How many words were learned so far.
    now: u32,
}

/// The words before a place, if they are known.
pub(crate) type Before = [Option<u32>; 2];

impl Habits {
    /// Reads what [`Habits::store`] wrote. Lines that make no sense are skipped.
    pub fn read(stored: &str) -> Self {
        let mut habits = Habits::default();
        let mut lines = stored.lines();
        habits.now = lines.next().and_then(|line| line.parse().ok()).unwrap_or(0);
        for line in lines {
            let mut parts = line.split('\t');
            let Some(before) = parts.next() else { continue };
            let mut before = before.split(' ').map(|word| match word {
                "*" => Some(ANY),
                "." => Some(SENTENCE_START),
                word => is_storable(word).then(|| habits.number(word)),
            });
            let (Some(Some(first)), Some(Some(second)), None) = (before.next(), before.next(), before.next()) else {
                continue;
            };
            let mut uses: Vec<Use> = Vec::new();
            for part in parts {
                let mut fields = part.split(' ');
                let word = fields.next().filter(|word| is_storable(word));
                let count = fields.next().and_then(|count| count.parse().ok());
                let last = fields.next().and_then(|last| last.parse::<u32>().ok());
                if let (Some(word), Some(count), Some(last)) = (word, count, last)
                    && f32::is_finite(count)
                    && count > 0.0
                {
                    let word = habits.number(word);
                    if uses.iter().all(|other| other.word != word) {
                        uses.push(Use { word, count, last: last.min(habits.now) });
                    }
                }
            }
            if !uses.is_empty() {
                habits.after.insert([first, second], uses);
            }
        }
        habits
    }

    /// Writes everything down as text: how many words were learned, and then for each two words the ones after them,
    /// with how often and when they were used. "." is the start of a sentence and "*" is any word.
    pub fn store(&self) -> String {
        let name = |number: u32| match number {
            ANY => "*",
            SENTENCE_START => ".",
            number => &self.words[number as usize],
        };
        let mut rows: Vec<_> = self.after.iter().collect();
        rows.sort_by_key(|row| row.0); // so that the order says nothing, and tests can compare
        let mut stored = format!("{}\n", self.now);
        for ([first, second], uses) in rows {
            let _ = write!(stored, "{} {}", name(*first), name(*second));
            for Use { word, count, last } in uses {
                let _ = write!(stored, "\t{} {count:.2} {last}", name(*word));
            }
            stored.push('\n');
        }
        stored
    }

    pub fn is_empty(&self) -> bool {
        self.after.is_empty()
    }

    /// Learns from `text` as it was left, but only the words that were `typed`, not what was there before or was pasted.
    /// `knows` says which words may be kept.
    pub fn study(&mut self, text: &str, typed: &[&str], knows: impl Fn(&str) -> bool) {
        let mut typed: Vec<String> = typed.iter().flat_map(|word| text::tokens(word)).filter_map(key_of).collect();
        let tokens: Vec<Token> = text::tokens(text).collect();
        // the words that were typed last are at the end
        let mut is_new = vec![false; tokens.len()];
        for (token, is_new) in tokens.iter().zip(&mut is_new).rev() {
            let Some(key) = key_of(*token) else { continue };
            if let Some(index) = typed.iter().rposition(|word| *word == key) {
                typed.remove(index);
                *is_new = true;
            }
        }
        let mut before: Before = [None, Some(SENTENCE_START)];
        for (token, is_new) in tokens.into_iter().zip(is_new) {
            if token == Token::Break {
                before = [None, Some(SENTENCE_START)];
                continue;
            }
            let key = key_of(token).filter(|key| is_storable(key) && knows(key));
            let word = match key {
                Some(key) if is_new => Some(self.number(&key)),
                Some(key) => self.numbers.get(&key).copied(),
                None => None,
            };
            if let Some(word) = word.filter(|_| is_new) {
                self.now += 1;
                for row in rows(before).into_iter().flatten() {
                    self.count(row, word);
                }
            }
            before = [before[1], word];
        }
        if self.after.values().map(Vec::len).sum::<usize>() > MOST {
            self.drop_faintest();
        }
    }

    /// Forgets everything about `words`.
    pub fn forget<'a>(&mut self, words: impl IntoIterator<Item = &'a str>) {
        let numbers: HashSet<u32> =
            words.into_iter().filter_map(|word| self.numbers.get(&text::key(word)).copied()).collect();
        if numbers.is_empty() {
            return;
        }
        self.after.retain(|row, uses| {
            uses.retain(|used| !numbers.contains(&used.word));
            !row.iter().any(|number| numbers.contains(number)) && !uses.is_empty()
        });
        self.renumber();
    }

    /// Reads the text before a place.
    pub(crate) fn before(&self, text: &str) -> Before {
        text::tokens(text).fold([None, Some(SENTENCE_START)], |before, token| match token {
            Token::Break => [None, Some(SENTENCE_START)],
            token => [before[1], key_of(token).and_then(|key| self.numbers.get(&key).copied())],
        })
    }

    /// The words that were written before after what is before this place.
    pub(crate) fn followers(&self, before: Before) -> impl Iterator<Item = &str> {
        let rows = rows(before).into_iter().flatten().skip(1); // the first has everything
        rows.filter_map(|row| self.after.get(&row)).flatten().map(|used| self.words[used.word as usize].as_str())
    }

    /// Changes how likely each word is after `before`, from how likely it is for anyone to how likely it is for this
    /// person. Each word can only be there once.
    pub(crate) fn adapt<'a>(&self, before: Before, words: impl Iterator<Item = (&'a str, &'a mut f32)>) {
        let mut words: Vec<(Option<u32>, &mut f32)> =
            words.map(|(key, likely)| (self.numbers.get(key).copied(), likely)).collect();
        words.sort_unstable_by_key(|word| word.0);
        for (row, worth) in rows(before).into_iter().zip(WORTH) {
            let mut total = worth;
            words.iter_mut().for_each(|(_, likely)| **likely *= worth);
            for used in row.and_then(|row| self.after.get(&row)).into_iter().flatten() {
                let weight = self.weight(used);
                total += weight;
                if let Ok(index) = words.binary_search_by_key(&Some(used.word), |word| word.0) {
                    *words[index].1 += weight;
                }
            }
            words.iter_mut().for_each(|(_, likely)| **likely /= total);
        }
    }

    fn number(&mut self, word: &str) -> u32 {
        if self.words.is_empty() {
            self.words.push(String::new());
        }
        if let Some(&number) = self.numbers.get(word) {
            return number;
        }
        let number = self.words.len() as u32;
        self.words.push(word.to_owned());
        self.numbers.insert(word.to_owned(), number);
        number
    }

    fn count(&mut self, row: [u32; 2], word: u32) {
        let now = self.now;
        let uses = self.after.entry(row).or_default();
        match uses.iter_mut().find(|used| used.word == word) {
            Some(used) => *used = Use { word, count: weight(used, now) + 1.0, last: now },
            None => uses.push(Use { word, count: 1.0, last: now }),
        }
    }

    /// How often a word was used, with less for what is long ago.
    fn weight(&self, used: &Use) -> f32 {
        weight(used, self.now)
    }

    fn drop_faintest(&mut self) {
        let mut weights: Vec<f32> = self.after.values().flatten().map(|used| self.weight(used)).collect();
        let dropped = weights.len().saturating_sub(KEPT);
        let (_, &mut least, _) = weights.select_nth_unstable_by(dropped, f32::total_cmp);
        let now = self.now;
        self.after.retain(|_, uses| {
            uses.retain(|used| weight(used, now) > least);
            !uses.is_empty()
        });
        self.renumber();
    }

    /// Lets go of the words that nothing is known about any more.
    fn renumber(&mut self) {
        *self = Habits::read(&self.store());
    }
}

fn weight(used: &Use, now: u32) -> f32 {
    used.count * (-((now - used.last) as f32) / HALF_LIFE).exp2()
}

/// What to look at after these words: anything, the last word, and the last two.
fn rows([first, second]: Before) -> [Option<[u32; 2]>; 3] {
    let is_start = second == Some(SENTENCE_START);
    let both = first.zip(second).filter(|_| !is_start).map(|(first, second)| [first, second]);
    [Some([ANY, ANY]), second.map(|second| [ANY, second]), both]
}

fn key_of(token: Token) -> Option<String> {
    match token {
        Token::Word(word) => Some(text::key(word)),
        _ => None,
    }
}

fn is_storable(word: &str) -> bool {
    !word.is_empty() && word.chars().all(|c| c.is_alphabetic() || c == '\'')
}

#[cfg(test)]
mod tests {
    use super::*;

    fn studied(texts: &[&str]) -> Habits {
        let mut habits = Habits::default();
        for text in texts {
            habits.study(text, &text.split(' ').collect::<Vec<_>>(), |word| word != "xqz");
        }
        habits
    }

    fn followers(habits: &Habits, before: &str) -> Vec<String> {
        let mut words: Vec<String> = habits.followers(habits.before(before)).map(str::to_owned).collect();
        words.sort();
        words.dedup();
        words
    }

    #[test]
    fn learns_what_follows() {
        let habits = studied(&["See you soon. See you there!"]);
        assert_eq!(followers(&habits, "See you "), ["soon", "there"]);
        assert_eq!(followers(&habits, ""), ["see"]);
        assert_eq!(followers(&habits, "Soon. "), ["see"]);
        assert!(followers(&habits, "soon ").is_empty());
    }

    #[test]
    fn learns_only_what_was_typed() {
        let mut habits = Habits::default();
        habits.study("Dear reader, call me now", &["call", "me", "me"], |_| true);
        assert_eq!(followers(&habits, "call "), ["me"]);
        assert!(followers(&habits, "").is_empty());
        assert!(followers(&habits, "me ").is_empty());
        assert_eq!(habits.now, 2);
    }

    #[test]
    fn keeps_no_codes_or_unknown_words() {
        let habits = studied(&["the pin is 4711 and xqz or a1b2 is"]);
        assert_eq!(followers(&habits, "pin "), ["is"]);
        // nothing says that there was something between these
        assert!(followers(&habits, "is ").is_empty());
        assert!(["xqz", "4711", "a1b2"].iter().all(|secret| !habits.store().contains(secret)));
    }

    #[test]
    fn stores_and_forgets() {
        let mut habits = studied(&["see you soon", "don't call me", "see you soon"]);
        let stored = habits.store();
        let read = Habits::read(&stored);
        assert_eq!(followers(&read, "see you "), ["soon"]);
        assert_eq!(read.store().len(), stored.len());
        habits.forget(["You", "unknown"]);
        assert!(!habits.store().contains("you"));
        assert_eq!(followers(&habits, "don't "), ["call"]);
        habits.forget(["see", "call"]);
        assert!(["see", "call"].iter().all(|word| !habits.store().contains(word)));
        assert!(Habits::read("").is_empty());
        assert!(Habits::read("7\n. .\tx nan 1\ta\t\nx\n* * *\ty 1 1\n").is_empty());
    }

    #[test]
    fn forgets_the_past_slowly() {
        let mut habits = studied(&["good morning"]);
        habits.now += HALF_LIFE as u32;
        let mut likely = [0.0, 0.0];
        habits.study("good evening", &["good", "evening"], |_| true);
        let place = habits.before("good ");
        habits.adapt(place, ["morning", "evening"].into_iter().zip(&mut likely));
        assert!(likely[0] > 0.0 && likely[1] > 1.9 * likely[0]);
    }

    #[test]
    fn stays_small() {
        let letters: Vec<char> = ('a'..='z').collect();
        let word = |number: usize| -> String { (0..4).map(|at| letters[number / 26usize.pow(at) % 26]).collect() };
        let mut habits = Habits::default();
        for start in (0..20_000).step_by(20) {
            let words: Vec<String> = (start..start + 20).map(word).collect();
            habits.study(&words.join(" "), &words.iter().map(String::as_str).collect::<Vec<_>>(), |_| true);
        }
        let uses = habits.after.values().map(Vec::len).sum::<usize>();
        assert!((KEPT / 2..=MOST).contains(&uses), "{uses}");
        assert_eq!(followers(&habits, &word(19_998)), [word(19_999)]);
        assert!(followers(&habits, &word(5)).is_empty());
    }
}
