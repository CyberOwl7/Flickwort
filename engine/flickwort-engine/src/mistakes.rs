// SPDX-License-Identifier: GPL-3.0-only
//! Mistakes that are known word by word, such as "bare with me" and "seid gestern". The network has not learned these, or
//! is not sure enough about them.
//!
//! The lists in `engine/mistakes` are made by `tools/build_mistakes.py`. Each line has the wrong words, what is right, and
//! why, with tabs between them. Square brackets show which of the words to replace. "|" is between words that can all be
//! there, "^" means that a sentence must start there, and "=" before the right word that its capitals count.

use std::collections::HashMap;
use std::ops::Range;
use std::sync::OnceLock;

use crate::rules::{self, Knows};

/// Something that is certainly wrong, and what it should be.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Mistake {
    /// What to replace, in bytes.
    pub range: Range<usize>,
    pub right: String,
    /// Why, in the language of the sentence. Empty if there is nothing to say.
    pub reason: &'static str,
}

/// Finds the known mistakes in a `line` that is German or English, in order. None of them overlap. `knows` says whether a
/// word is spelled right.
pub fn mistakes(line: &str, is_german: bool, knows: Knows) -> Vec<Mistake> {
    static LISTS: [OnceLock<Phrases>; 2] = [const { OnceLock::new() }; 2];
    let phrases = LISTS[usize::from(is_german)].get_or_init(|| {
        Phrases::parse(if is_german {
            include_str!("../../mistakes/mistakes_de.tsv")
        } else {
            include_str!("../../mistakes/mistakes_en.tsv")
        })
    });
    let mut found = phrases.find(line);
    for mistake in rules::find(line, is_german, knows) {
        let is_free =
            |other: &Mistake| other.range.end <= mistake.range.start || mistake.range.end <= other.range.start;
        if found.iter().all(is_free) {
            found.push(mistake);
        }
    }
    found.sort_by_key(|mistake| mistake.range.start);
    found
}

struct Phrase {
    /// What each of the words can be.
    words: Vec<Vec<&'static str>>,
    starts_sentence: bool,
    replaced: Range<usize>,
    right: &'static str,
    /// Take `right` as it is, because the capitals are what is wrong.
    is_exact: bool,
    reason: &'static str,
}

struct Phrases {
    all: Vec<Phrase>,
    /// The places in `all` of the phrases that can start with a word, the longest first.
    by_first: HashMap<&'static str, Vec<u32>>,
}

impl Phrases {
    fn parse(list: &'static str) -> Self {
        let mut all: Vec<Phrase> = list.lines().filter_map(Self::phrase).collect();
        all.sort_by_key(|phrase| std::cmp::Reverse(phrase.words.len()));
        let mut by_first: HashMap<&str, Vec<u32>> = HashMap::new();
        for (index, phrase) in all.iter().enumerate() {
            for word in &phrase.words[0] {
                by_first.entry(word).or_default().push(index as u32);
            }
        }
        Self { all, by_first }
    }

    fn phrase(line: &'static str) -> Option<Phrase> {
        let mut cells = line.split('\t');
        let (wrong, right) = (cells.next()?, cells.next()?);
        let after_start = wrong.strip_prefix("^ ");
        let pieces: Vec<&str> = after_start.unwrap_or(wrong).split(' ').collect();
        let from = pieces.iter().position(|piece| piece.starts_with('['))?;
        let to = pieces.iter().position(|piece| piece.ends_with(']'))?;
        let words = pieces.iter().map(|piece| piece.trim_matches(['[', ']']).split('|').collect()).collect();
        let exact = right.strip_prefix('=');
        Some(Phrase {
            words,
            starts_sentence: after_start.is_some(),
            replaced: from..to + 1,
            right: exact.unwrap_or(right),
            is_exact: exact.is_some(),
            reason: cells.next().unwrap_or(""),
        })
    }

    fn find(&self, line: &str) -> Vec<Mistake> {
        let words = words(line);
        let mut found: Vec<Mistake> = Vec::new();
        for at in 0..words.len() {
            let phrases = self.by_first.get(words[at].key.as_str()).into_iter().flatten();
            let mistake = phrases.map(|&index| &self.all[index as usize]).find_map(|phrase| {
                let here = words.get(at..at + phrase.words.len())?;
                let fits = phrase.words.iter().zip(here).all(|(wanted, word)| wanted.contains(&word.key.as_str()))
                    && here[1..].iter().all(|word| word.follows_space)
                    && (!phrase.starts_sentence || here[0].starts_sentence);
                let replaced = here.get(phrase.replaced.clone()).filter(|_| fits)?;
                let range = replaced[0].range.start..replaced[replaced.len() - 1].range.end;
                let wrong = &line[range.clone()];
                let right = if !phrase.is_exact {
                    like(wrong, phrase.right)
                } else if replaced[0].starts_sentence || is_all_upper(wrong) {
                    return None;
                } else {
                    phrase.right.to_owned()
                };
                (right != wrong).then_some(Mistake { range, right, reason: phrase.reason })
            });
            let end = found.last().map_or(0, |last| last.range.end);
            found.extend(mistake.filter(|mistake| mistake.range.start >= end));
        }
        found
    }
}

pub(crate) struct Word {
    pub range: Range<usize>,
    /// In small letters, with a straight apostrophe.
    pub key: String,
    /// Whether there is nothing but spaces between it and the word before.
    pub follows_space: bool,
    pub starts_sentence: bool,
}

pub(crate) fn words(line: &str) -> Vec<Word> {
    let is_part = |c: char| c.is_alphanumeric() || matches!(c, '\'' | '’' | '-');
    let mut words = Vec::new();
    let mut end = 0;
    while let Some(skip) = line[end..].find(is_part) {
        let start = end + skip;
        let gap = &line[end..start];
        let length = line[start..].find(|c| !is_part(c)).unwrap_or(line.len() - start);
        words.push(Word {
            range: start..start + length,
            key: line[start..start + length].to_lowercase().replace('’', "'"),
            follows_space: gap.chars().all(|c| c == ' '),
            starts_sentence: words.is_empty() || gap.contains(['.', '!', '?', ':', '…']),
        });
        end = start + length;
    }
    words
}

fn is_all_upper(text: &str) -> bool {
    text.chars().filter(|c| c.is_alphabetic()).all(char::is_uppercase) && text.chars().count() > 1
}

/// Gives `right` the capitals of what it replaces.
pub(crate) fn like(wrong: &str, right: &str) -> String {
    if is_all_upper(wrong) && wrong.contains(char::is_alphabetic) {
        return right.to_uppercase();
    }
    let mut letters = right.chars();
    match letters.next() {
        Some(first) if wrong.chars().find(|c| c.is_alphabetic()).is_some_and(char::is_uppercase) => {
            first.to_uppercase().chain(letters).collect()
        }
        _ => right.to_owned(),
    }
}
