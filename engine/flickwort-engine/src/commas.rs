// SPDX-License-Identifier: GPL-3.0-only
//! Finds the places where a comma is missing, such as before "dass".
//!
//! A small network reads the sentence word by word, see [`Recurrent`]. After each word it says how likely a comma belongs
//! before that word, before the one before it, and so on. The later it is, the more it knows about what follows.
//!
//! The file is made by `tools/build_commas.py`. It starts with [`MAGIC`] and four numbers: rows, how many numbers a row
//! has, how many the network remembers, and before how many of the last words it looks for a place. After that comes the
//! network, a table with how much each part of its memory speaks for a comma at each of these places, and what to add
//! there.

use std::ops::Range;

use crate::data::Data;
use crate::net::{Reader, add};
use crate::recent::Recent;
use crate::recurrent::{Recurrent, sigmoid};
use crate::text::{self, Token};

const MAGIC: &[u8; 8] = b"FlkCom01";
/// The first rows are not for words.
const COMMA: usize = 1;
const NUMBER: usize = 2;
const FIRST_WORD: usize = 3;
/// How many words of a sentence are read. Longer ones were not in the training.
const LONGEST: usize = 48;

/// How certain it must be that a comma is missing. A wrong one is worse than a missing one. Tuned on chat messages.
const CERTAIN: f32 = 0.9;
/// The same as long as nothing is known behind the first word after it, as in "ich weiß was".
const CERTAIN_AT_ONCE: f32 = 0.97;

pub struct Commas {
    data: Data,
    network: Recurrent,
    /// How many places it looks at.
    looks: usize,
    out: Vec<f32>,
    out_bias: Vec<f32>,
    /// What it remembers after the latest words. While a sentence is typed, all but the last word stay the same.
    memories: Recent<Vec<[usize; 2]>, Vec<f32>, 8>,
}

/// A place in a text where a comma could be missing.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Place {
    /// Where the space is that the comma belongs before, in bytes.
    pub at: usize,
    /// How many words are known behind it, apart from the first one.
    pub look: usize,
    /// How likely a comma belongs there, from 0 to 1.
    pub likelihood: f32,
}

impl Place {
    fn is_certain(&self) -> bool {
        self.likelihood > if self.look == 0 { CERTAIN_AT_ONCE } else { CERTAIN }
    }
}

impl Commas {
    /// Reads a file made by `tools/build_commas.py`. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let mut reader = Reader::new(&data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let (count, width, size, looks) = (reader.number()?, reader.number()?, reader.number()?, reader.number()?);
        let network = Recurrent::read(&mut reader, count, width, size, FIRST_WORD)?;
        let out = reader.weights(size, looks)?;
        let out_bias = reader.floats(looks)?;
        let is_whole = reader.is_at_end() && looks > 0;
        is_whole.then_some(Commas { network, looks, out, out_bias, memories: Recent::default(), data })
    }

    /// Where a comma is certainly missing near the end of `text`, which ends with a finished word. Returns the places of
    /// the spaces that it belongs before, in bytes and in order.
    pub fn missing(&self, text: &str) -> Vec<usize> {
        let mut found: Vec<usize> =
            self.places(text).iter().filter(|place| place.is_certain()).map(|place| place.at).collect();
        found.sort_unstable();
        found
    }

    /// All places near the end of `text` that could need a comma.
    pub fn places(&self, text: &str) -> Vec<Place> {
        let mut words: Vec<[usize; 2]> = Vec::new();
        // where each word of the sentence is, without the commas
        let mut ranges: Vec<Range<usize>> = Vec::new();
        for (range, token) in text::spans(text) {
            let row = match token {
                Token::Word(word) => self.network.rows_of(word),
                Token::Other => [NUMBER; 2],
                Token::Break => {
                    words.clear();
                    ranges.clear();
                    continue;
                }
            };
            if let Some(last) = ranges.last() {
                let between = &text[last.end..range.start];
                if between.trim() == "," && between.ends_with(char::is_whitespace) {
                    words.push([COMMA; 2]);
                }
            }
            words.push(row);
            ranges.push(range);
        }
        words.drain(..words.len().saturating_sub(LONGEST));
        let mut scores = self.out_bias.clone();
        add(&mut scores, &self.out, self.memory_of(&words).into_iter());
        let pairs = ranges.windows(2).rev().take(self.looks).enumerate();
        pairs
            .filter(|(_, pair)| matches!(&text[pair[0].end..pair[1].start], " " | " '" | " ’"))
            .map(|(look, pair)| Place { at: pair[0].end, look, likelihood: sigmoid(scores[look]) })
            .collect()
    }

    /// What the network remembers after `words`.
    fn memory_of(&self, words: &[[usize; 2]]) -> Vec<f32> {
        let Some((&last, before)) = words.split_last() else { return self.network.start() };
        self.memories.answer(words.to_vec(), |_| {
            let mut memory = self.memory_of(before);
            self.network.remember(&self.data, &mut memory, last);
            memory
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A network that remembers two numbers and looks at two places.
    fn tiny() -> Vec<u8> {
        let (rows, width, memory, looks) = (6usize, 2usize, 2usize, 2usize);
        let mut data = MAGIC.to_vec();
        for number in [rows, width, memory, looks] {
            data.extend((number as u32).to_le_bytes());
        }
        let table = |data: &mut Vec<u8>, rows, width| {
            (0..rows).for_each(|_| data.extend(0.01f32.to_le_bytes()));
            data.extend((0..rows * width).map(|at| (at % 7) as u8 * 30));
        };
        let numbers = |data: &mut Vec<u8>, count| {
            (0..count).for_each(|at| data.extend((at as f32 / 10.0).to_le_bytes()));
        };
        table(&mut data, rows, width);
        table(&mut data, 2 * width, 3 * memory);
        table(&mut data, memory, 3 * memory);
        numbers(&mut data, 3 * memory);
        table(&mut data, memory, looks);
        numbers(&mut data, looks);
        data
    }

    #[test]
    fn looks_at_the_last_places_that_are_only_a_space() {
        let commas = Commas::read(tiny()).unwrap();
        let places = |text| commas.places(text).iter().map(|place| (place.at, place.look)).collect::<Vec<_>>();
        assert_eq!(places("one two three four"), [(13, 0), (7, 1)]);
        assert_eq!(places("one two, three"), [(3, 1)]);
        assert_eq!(places("one two. three"), []);
        assert_eq!(places("zwölf 12"), [(6, 0)]);
        assert_eq!(places("one 'n two"), [(6, 0), (3, 1)]);
        assert_eq!(places(""), []);
        assert!(commas.places("a b").iter().all(|place| (0.0..=1.0).contains(&place.likelihood)));
    }

    #[test]
    fn remembers_the_same_as_when_it_reads_everything() {
        let commas = Commas::read(tiny()).unwrap();
        let text = "one two, three four ".repeat(20);
        for end in text.match_indices(' ').map(|(at, _)| at) {
            assert_eq!(commas.places(&text[..end]), Commas::read(tiny()).unwrap().places(&text[..end]));
        }
    }

    #[test]
    fn reads_only_whole_files() {
        let mut data = tiny();
        assert!(Commas::read(data.clone()).is_some());
        for end in 0..data.len() {
            assert!(Commas::read(data[..end].to_vec()).is_none(), "cut off after {end} bytes");
        }
        assert!(Commas::read([&data[..], b"\0"].concat()).is_none());
        data[MAGIC.len()..MAGIC.len() + 4].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(Commas::read(data).is_none());
    }
}
