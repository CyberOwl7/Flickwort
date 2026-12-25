// SPDX-License-Identifier: GPL-3.0-only
//! How likely a word is after the one or two words before it.
//!
//! The file is made by `tools/build_context.py`. It starts with [`MAGIC`] and five lengths: words, bytes of text,
//! pairs, pairs that have triples, and triples. After that come these arrays:
//!
//! - for each word, where its pairs start, and one end
//! - the pairs, sorted: the second word, the cost of the pair, and the cost of having to fall back from it
//! - the numbers of the pairs that have triples, sorted, then where the triples of each start, and one end
//! - the triples, sorted: the third word and the cost
//! - for each word, the cost of falling back from it
//! - the sorted words, one per line. The first is empty and stands for the start of a sentence

use crate::data::Data;
use crate::text::{self, Token};

const MAGIC: &[u8; 8] = b"TapCtx01";
const LENGTHS: usize = 5;
/// Steps per natural logarithm in the stored costs.
const STEPS: f32 = 16.0;
/// Bits below the word in a pair or triple.
const WORD_SHIFT: u32 = 15;
const SENTENCE_START: u32 = 0;

/// What the words before the cursor say. Made once for each word that is typed.
#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Before {
    last: Option<u32>,
    /// The number of the pair that the last two words are.
    pair: Option<u32>,
    /// The cost of falling back from two words to one, and from there to none.
    from_pair: f32,
    from_last: f32,
}

pub struct Context {
    data: Data,
    pairs: usize,
    pair_starts: usize,
    pair_entries: usize,
    contexts: usize,
    context_pairs: usize,
    triple_starts: usize,
    triple_entries: usize,
    fallbacks: usize,
    /// Where each word starts in the text, and one end.
    word_starts: Vec<u32>,
}

impl Context {
    /// Reads a file made by `tools/build_context.py`. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let numbers = data.strip_prefix(MAGIC)?.get(..LENGTHS * 4)?;
        let mut lengths = numbers.as_chunks::<4>().0.iter().map(|&bytes| u32::from_le_bytes(bytes) as usize);
        let (words, text, pairs) = (lengths.next()?, lengths.next()?, lengths.next()?);
        let (contexts, triples) = (lengths.next()?, lengths.next()?);

        let mut end = MAGIC.len() + LENGTHS * 4;
        let mut array = |bytes: usize| {
            let start = end;
            end = end.checked_add(bytes)?;
            Some(start)
        };
        let pair_starts = array((words + 1) * 4)?;
        let pair_entries = array(pairs * 4)?;
        let context_pairs = array(contexts * 4)?;
        let triple_starts = array((contexts + 1) * 4)?;
        let triple_entries = array(triples * 4)?;
        let fallbacks = array(words)?;
        let word_text = array(text)?;
        if end != data.len() || words == 0 {
            return None;
        }
        let mut word_starts = vec![word_text as u32];
        word_starts.extend((word_text..end).filter(|&at| data[at] == b'\n').map(|at| at as u32 + 1));
        word_starts.push(end as u32 + 1);
        word_starts.shrink_to_fit();
        (word_starts.len() == words + 1).then_some(Context {
            data,
            pairs,
            pair_starts,
            pair_entries,
            contexts,
            context_pairs,
            triple_starts,
            triple_entries,
            fallbacks,
            word_starts,
        })
    }

    /// The number `index` of the array that starts at `array`. Zero for a broken file.
    fn number(&self, array: usize, index: usize) -> u32 {
        let start = array + index * 4;
        self.data.get(start..start + 4).map_or(0, |bytes| u32::from_le_bytes(bytes.try_into().unwrap()))
    }

    /// The first index from `start` to `end` that `is_before` is false for.
    fn search(start: usize, end: usize, is_before: impl Fn(usize) -> bool) -> usize {
        let (mut low, mut high) = (start, end.max(start));
        while low < high {
            let middle = low + (high - low) / 2;
            if is_before(middle) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        low
    }

    /// The number of a word, or `None` if it is unknown.
    pub(crate) fn find(&self, key: &str) -> Option<u32> {
        let word = |index: usize| {
            let range = self.word_starts[index] as usize..self.word_starts[index + 1] as usize - 1;
            &self.data[range]
        };
        let count = self.word_starts.len() - 1;
        let index = Self::search(0, count, |index| word(index) < key.as_bytes());
        (index < count && index as u32 != SENTENCE_START && word(index) == key.as_bytes()).then_some(index as u32)
    }

    /// Finds the entry for `word` in a sorted part of an array of pairs or triples.
    fn entry(&self, array: usize, start: u32, end: u32, word: u32) -> Option<(u32, u32)> {
        let (start, end) = (start as usize, end as usize);
        let index = Self::search(start, end, |index| self.number(array, index) >> WORD_SHIFT < word);
        let entry = self.number(array, index);
        (index < end && entry >> WORD_SHIFT == word).then_some((index as u32, entry))
    }

    fn pair(&self, first: u32, second: u32) -> Option<(u32, u32)> {
        let start = self.number(self.pair_starts, first as usize);
        let end = self.number(self.pair_starts, first as usize + 1).min(self.pairs as u32);
        self.entry(self.pair_entries, start, end, second)
    }

    /// Reads the text before the word that is being typed.
    pub(crate) fn before(&self, text: &str) -> Before {
        let mut words = [Some(SENTENCE_START); 2];
        for token in text::tokens(text) {
            words = match token {
                Token::Break => [Some(SENTENCE_START); 2],
                Token::Other => [words[1], None],
                Token::Word(word) => [words[1], self.find(&text::key(word))],
            };
        }
        self.between(words)
    }

    /// Goes on with the next word after `before`.
    pub(crate) fn after(&self, before: &Before, key: &str) -> Before {
        self.after_word(before, self.find(key))
    }

    /// The same for a word that was looked up already.
    pub(crate) fn after_word(&self, before: &Before, word: Option<u32>) -> Before {
        self.between([before.last, word])
    }

    /// What two words in a row say. A word is `None` if it is unknown.
    fn between(&self, words: [Option<u32>; 2]) -> Before {
        let mut before = Before { last: words[1], ..Before::default() };
        let Some(last) = before.last else { return before };
        before.from_last = f32::from(self.data[self.fallbacks + last as usize]) / STEPS;
        if last != SENTENCE_START
            && let Some((pair, entry)) = words[0].and_then(|first| self.pair(first, last))
        {
            before.pair = Some(pair);
            before.from_pair = (entry & 0x7f) as f32 / STEPS;
        }
        before
    }

    /// Whether `key` is known to follow the last word.
    pub(crate) fn knows_pair(&self, before: &Before, key: &str) -> bool {
        before.last.zip(self.find(key)).is_some_and(|(last, word)| self.pair(last, word).is_some())
    }

    /// The cost of `key` as the next word, where `alone` is what it costs without any context.
    pub(crate) fn cost(&self, before: &Before, key: &str, alone: f32) -> f32 {
        self.cost_of_word(before, self.find(key), alone)
    }

    /// The same for a word that was looked up already.
    pub(crate) fn cost_of_word(&self, before: &Before, word: Option<u32>, alone: f32) -> f32 {
        if let (Some(pair), Some(word)) = (before.pair, word) {
            let index = Self::search(0, self.contexts, |index| self.number(self.context_pairs, index) < pair);
            if index < self.contexts && self.number(self.context_pairs, index) == pair {
                let start = self.number(self.triple_starts, index);
                let end = self.number(self.triple_starts, index + 1);
                if let Some((_, entry)) = self.entry(self.triple_entries, start, end, word) {
                    return (entry & 0xff) as f32 / STEPS;
                }
            }
        }
        if let (Some(last), Some(word)) = (before.last, word)
            && let Some((_, entry)) = self.pair(last, word)
        {
            return before.from_pair + (entry >> 7 & 0xff) as f32 / STEPS;
        }
        before.from_pair + before.from_last + alone
    }
}
