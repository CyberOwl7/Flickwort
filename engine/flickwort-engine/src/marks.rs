// SPDX-License-Identifier: GPL-3.0-only
//! Tells questions from other sentences, so that nobody has to look for the question mark.
//!
//! A small recurrent network reads the sentence word by word. It knows all languages at once, also mixed, and needs no
//! word list: every word and its last letters stand for a row of numbers each, by their hash.
//!
//! The file is made by `tools/build_marks.py`. It starts with [`MAGIC`] and three numbers: rows, how many numbers a row
//! has, and how many the network remembers. After that come three tables, each with a scale for every row and then the
//! rows in single bytes: the words, what the network makes of them, and what it makes of its memory. Then what to add to
//! that, how much each part of the memory speaks for a question, and what to add there.

use crate::data::Data;
use crate::net::{Reader, Table, add};
use crate::text::{self, Token};

const MAGIC: &[u8; 8] = b"FlkMrk01";
/// The first rows are not for words.
const COMMA: usize = 1;
const NUMBER: usize = 2;
const FIRST_WORD: usize = 3;
/// How many words before the end are read, as many as in training.
const LONGEST: usize = 32;
/// How many letters the end of a word has.
const ENDING: usize = 3;

/// How certain it must be that a sentence is a question. A wrong question mark is worse than a missing one. Tuned on
/// chat messages.
const CERTAIN: f32 = 0.93;

/// A period after these does not end the sentence, or nobody can tell.
const ABBREVIATIONS: [&str; 34] = [
    "approx", "bspw", "bzgl", "bzw", "ca", "dr", "etc", "evtl", "fr", "ggf", "hr", "hrn", "inkl", "jr", "lt", "max",
    "min", "mr", "mrs", "ms", "nr", "prof", "sog", "sr", "st", "std", "str", "tel", "usw", "uvm", "vgl", "vs", "zb",
    "zzgl",
];
/// Single letters that people write for a word.
const LETTER_WORDS: [&str; 4] = ["i", "u", "r", "y"];
/// With a period, a number after these is a date, like in "am 5. Januar".
const BEFORE_DATES: [&str; 8] = ["am", "dem", "den", "der", "die", "vom", "zum", "das"];
/// The last day of a month.
const LAST_DAY: u32 = 31;

pub struct Marks {
    data: Data,
    rows: Table,
    memory: usize,
    /// The weights of the words and of the memory, one row for each input. Each row has the numbers for what to forget,
    /// for what to look at, and for what to remember instead.
    inputs: Vec<f32>,
    memories: Vec<f32>,
    bias: Vec<f32>,
    out: Vec<f32>,
    out_bias: f32,
}

impl Marks {
    /// Reads a file made by `tools/build_marks.py`. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let mut reader = Reader::new(&data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let (count, width, memory) = (reader.number()?, reader.number()?, reader.number()?);
        let rows = reader.table(count, width)?;
        let layer = memory.checked_mul(3)?;
        let inputs = reader.weights(width.checked_mul(2)?, layer)?;
        let memories = reader.weights(memory, layer)?;
        let bias = reader.floats(layer)?;
        let out = reader.floats(memory)?;
        let out_bias = reader.floats(1)?[0];
        let is_whole = reader.is_at_end() && count > FIRST_WORD && memory > 0;
        is_whole.then_some(Marks { rows, memory, inputs, memories, bias, out, out_bias, data })
    }

    /// Whether the last sentence of `text` is certainly a question. `text` ends before the mark.
    pub fn is_question(&self, text: &str) -> bool {
        !may_go_on(text) && self.likelihood(text) > CERTAIN
    }

    /// How likely the last sentence of `text` is a question, from 0 to 1.
    pub fn likelihood(&self, text: &str) -> f32 {
        let mut words: Vec<[usize; 2]> = Vec::new();
        for (index, part) in text.split(',').enumerate() {
            if index > 0 {
                words.push([COMMA; 2]);
            }
            for token in text::tokens(part) {
                match token {
                    Token::Word(word) => words.push(self.rows_of(&text::key(word))),
                    Token::Other => words.push([NUMBER; 2]),
                    Token::Break => words.clear(),
                }
            }
        }
        if words.iter().all(|&word| word == [COMMA; 2]) {
            return 0.0;
        }
        let mut memory = vec![0.0; self.memory];
        for word in &words[words.len().saturating_sub(LONGEST)..] {
            self.remember(&mut memory, word);
        }
        sigmoid(self.out_bias + memory.iter().zip(&self.out).map(|(a, b)| a * b).sum::<f32>())
    }

    /// Reads one more word.
    fn remember(&self, memory: &mut [f32], word: &[usize; 2]) {
        let mut values = self.bias.clone();
        add(&mut values, &self.inputs, word.iter().flat_map(|&row| self.rows.row(&self.data, row)));
        let mut old = vec![0.0; values.len()];
        add(&mut old, &self.memories, memory.iter().copied());
        for (index, memory) in memory.iter_mut().enumerate() {
            let [update, reset, new] = [0, 1, 2].map(|part| index + part * self.memory);
            let look = sigmoid(values[reset] + old[reset]);
            let new = (values[new] + look * old[new]).tanh();
            *memory += sigmoid(values[update] + old[update]) * (new - *memory);
        }
    }

    /// The rows of a word: one for itself, and one for its end.
    fn rows_of(&self, key: &str) -> [usize; 2] {
        let end = key.char_indices().rev().take(ENDING).last().map_or(0, |(index, _)| index);
        [key.to_owned(), format!("-{}", &key[end..])].map(|text| {
            let hash =
                text.bytes().fold(0x811C_9DC5_u32, |hash, byte| (hash ^ u32::from(byte)).wrapping_mul(0x0100_0193));
            FIRST_WORD + (hash ^ (hash >> 15)) as usize % (self.rows.len() - FIRST_WORD)
        })
    }
}

/// Whether the sentence may go on after a period behind `text`, because that belongs to an abbreviation or a date.
fn may_go_on(text: &str) -> bool {
    let words: Vec<&str> = text.split_whitespace().rev().take(2).collect();
    let Some(last) = words.first() else { return false };
    let last = text::key(last.trim_start_matches(|c: char| !c.is_alphanumeric()));
    if let Ok(number) = last.parse::<u32>() {
        let before = words.get(1).map(|word| text::key(word)).unwrap_or_default();
        return number <= LAST_DAY && BEFORE_DATES.contains(&before.as_str());
    }
    let is_letter = last.chars().count() == 1 && last.chars().all(char::is_alphabetic);
    is_letter && !LETTER_WORDS.contains(&last.as_str()) || ABBREVIATIONS.contains(&last.as_str())
}

fn sigmoid(value: f32) -> f32 {
    1.0 / (1.0 + (-value).exp())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn waits_where_a_period_does_not_end_the_sentence() {
        for text in ["do you know Dr", "kommst du am 5", "habt ihr Milch, Eier usw", "is it 5 p", "hast du z"] {
            assert!(may_go_on(text), "{text}");
        }
        for text in ["", "how are you", "are you coming at 5", "kommst du um 5", "how are u", "bist du am 45"] {
            assert!(!may_go_on(text), "{text}");
        }
    }

    #[test]
    fn reads_only_whole_files() {
        let (rows, width, memory) = (5usize, 2usize, 2usize);
        let mut data = MAGIC.to_vec();
        for number in [rows, width, memory] {
            data.extend((number as u32).to_le_bytes());
        }
        for (rows, width) in [(rows, width), (2 * width, 3 * memory), (memory, 3 * memory)] {
            (0..rows).for_each(|_| data.extend(0.01f32.to_le_bytes()));
            data.extend((0..rows * width).map(|at| (at % 7) as u8 * 30));
        }
        (0..3 * memory + memory + 1).for_each(|at| data.extend((at as f32 / 10.0).to_le_bytes()));
        let marks = Marks::read(data.clone()).unwrap();
        assert!((0.0..=1.0).contains(&marks.likelihood("a b, c")));
        assert_eq!(marks.likelihood("done. "), 0.0);
        assert_eq!(marks.likelihood(""), 0.0);
        for end in 0..data.len() {
            assert!(Marks::read(data[..end].to_vec()).is_none(), "cut off after {end} bytes");
        }
        assert!(Marks::read([&data[..], b"\0"].concat()).is_none());
        data[MAGIC.len()..MAGIC.len() + 4].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(Marks::read(data).is_none());
    }
}
