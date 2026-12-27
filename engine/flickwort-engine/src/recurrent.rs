// SPDX-License-Identifier: GPL-3.0-only
//! A small network that reads a sentence word by word and remembers what matters in one row of numbers.
//!
//! It knows all languages at once, also mixed, and needs no word list: every word and its last letters stand for a row of
//! numbers each, by their hash.

use crate::net::{Reader, Table, add};
use crate::text;

/// How many letters the end of a word has.
const ENDING: usize = 3;

pub(crate) struct Recurrent {
    rows: Table,
    /// The first row that is for words.
    first_word: usize,
    /// How many numbers it remembers.
    size: usize,
    /// The weights of the words and of the memory, one row for each input. Each row has the numbers for what to forget,
    /// for what to look at, and for what to remember instead.
    inputs: Vec<f32>,
    memories: Vec<f32>,
    bias: Vec<f32>,
}

impl Recurrent {
    /// Reads three tables, each with a scale for every row and then the rows in single bytes: `count` words with `width`
    /// numbers, what the network makes of them, and what it makes of its memory of `size` numbers. After that comes what
    /// to add to that.
    pub fn read(reader: &mut Reader, count: usize, width: usize, size: usize, first_word: usize) -> Option<Self> {
        let rows = reader.table(count, width)?;
        let layer = size.checked_mul(3)?;
        let inputs = reader.weights(width.checked_mul(2)?, layer)?;
        let memories = reader.weights(size, layer)?;
        let bias = reader.floats(layer)?;
        let is_usable = count > first_word && size > 0;
        is_usable.then_some(Recurrent { rows, first_word, size, inputs, memories, bias })
    }

    /// The memory before the first word.
    pub fn start(&self) -> Vec<f32> {
        vec![0.0; self.size]
    }

    /// Reads one more word, which is in `data`.
    pub fn remember(&self, data: &[u8], memory: &mut [f32], word: [usize; 2]) {
        let mut values = self.bias.clone();
        add(&mut values, &self.inputs, word.iter().flat_map(|&row| self.rows.row(data, row)));
        let mut old = vec![0.0; values.len()];
        add(&mut old, &self.memories, memory.iter().copied());
        for (index, memory) in memory.iter_mut().enumerate() {
            let [update, reset, new] = [0, 1, 2].map(|part| index + part * self.size);
            let look = sigmoid(values[reset] + old[reset]);
            let new = (values[new] + look * old[new]).tanh();
            *memory += sigmoid(values[update] + old[update]) * (new - *memory);
        }
    }

    /// The rows of a word: one for itself, and one for its end.
    pub fn rows_of(&self, word: &str) -> [usize; 2] {
        let key = text::key(word);
        let end = key.char_indices().rev().take(ENDING).last().map_or(0, |(index, _)| index);
        let ending = format!("-{}", &key[end..]);
        [key, ending].map(|text| {
            let hash =
                text.bytes().fold(0x811C_9DC5_u32, |hash, byte| (hash ^ u32::from(byte)).wrapping_mul(0x0100_0193));
            self.first_word + (hash ^ (hash >> 15)) as usize % (self.rows.len() - self.first_word)
        })
    }
}

pub(crate) fn sigmoid(value: f32) -> f32 {
    1.0 / (1.0 + (-value).exp())
}
