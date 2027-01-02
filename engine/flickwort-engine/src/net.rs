// SPDX-License-Identifier: GPL-3.0-only
//! A small neural network that says how well a word fits between the words around it.
//!
//! [`Context`](crate::Context) counts how often two or three words follow each other. This sees more of the sentence:
//! up to eight words before and three behind, and words that are used alike look alike to it. It was trained to tell
//! words from the ones that people write for them by mistake.
//!
//! The file is made by `tools/build_net.py`. It starts with [`MAGIC`] and six numbers: words, how many numbers stand
//! for a word, the size of the layers in between, how many words are looked at before and behind, and bytes of text.
//! After that come four tables, each with a scale for every row and then the rows in single bytes: the numbers of each
//! word, and three layers of weights. Then what to add to the score of each word and to the first two layers, and at
//! last the sorted words, one per line. The first is empty and stands for the start or the end of a sentence.

use std::sync::Arc;

use crate::data::Data;
use crate::recent::Recent;
use crate::text::{self, Token};

const MAGIC: &[u8; 8] = b"TapNet01";
const SENTENCE_EDGE: usize = 0;
/// The largest whole number when all words are compared at once.
const FINEST: f32 = 2047.0;
/// How many of the likeliest words after a text to keep in order. The word that is being typed is looked for there.
pub(crate) const EXPECTED: usize = 2000;

/// Rows of small numbers, each with its own scale.
pub(crate) struct Table {
    scales: Vec<f32>,
    /// Where the rows start in the file.
    start: usize,
    width: usize,
}

impl Table {
    /// How many rows there are.
    pub fn len(&self) -> usize {
        self.scales.len()
    }

    /// The numbers of a row, where `data` is the whole file.
    pub fn row<'a>(&self, data: &'a [u8], index: usize) -> impl Iterator<Item = f32> + use<'a> {
        let start = self.start + index * self.width;
        let scale = self.scales[index];
        data[start..start + self.width].iter().map(move |&byte| f32::from(byte as i8) * scale)
    }

    /// Adds the rows from `first` on to `output`, each as often as `inputs` says.
    pub fn add(&self, data: &[u8], first: usize, output: &mut [f32], inputs: impl Iterator<Item = f32>) {
        for (index, input) in inputs.enumerate() {
            if input != 0.0 {
                let start = self.start + (first + index) * self.width;
                add_bytes(output, &data[start..start + self.width], self.scales[first + index], input);
            }
        }
    }
}

/// Adds `input` times a row of bytes, each times `scale`. The networks spend most of their time here.
fn add_bytes(output: &mut [f32], row: &[u8], scale: f32, input: f32) {
    #[inline(always)]
    fn add(output: &mut [f32], row: &[u8], scale: f32, input: f32) {
        output.iter_mut().zip(row).for_each(|(output, &byte)| *output += input * (f32::from(byte as i8) * scale));
    }
    // The same steps with the same results, but for processors that take eight numbers at once. Not all with x86-64 do.
    #[cfg(target_arch = "x86_64")]
    {
        #[target_feature(enable = "avx2")]
        fn add_fast(output: &mut [f32], row: &[u8], scale: f32, input: f32) {
            add(output, row, scale, input);
        }
        if std::arch::is_x86_feature_detected!("avx2") {
            // SAFETY: the processor has it
            return unsafe { add_fast(output, row, scale, input) };
        }
    }
    add(output, row, scale, input);
}

pub struct Net {
    data: Data,
    words: usize,
    left: usize,
    right: usize,
    /// The numbers of each word, both as a neighbor and as the word in question.
    words_table: Table,
    /// The weights of each layer, one row for each input.
    layers: [Table; 3],
    bias: Vec<f32>,
    layer_biases: [Vec<f32>; 2],
    lines: Lines,
    /// The latest places, by the numbers of the words around them. Each word of a sentence has one, and only the last few
    /// change when the sentence goes on.
    places: Recent<Vec<usize>, Place, 256>,
    /// The same for what may come next, by the text before it.
    expected: Recent<String, Arc<Expected>, 4>,
}

/// What the words around a place in the text say about it.
#[derive(Clone)]
pub(crate) struct Place(Vec<f32>);

/// What may come next after a text.
pub(crate) struct Expected {
    /// How likely each word is, by its number, as a logarithm. All of them together are certain.
    pub logs: Vec<f32>,
    /// The likeliest words, best first.
    pub likeliest: Vec<usize>,
}

/// Reads the parts of a file one after the other. All return `None` where it is too short.
pub(crate) struct Reader<'a> {
    data: &'a [u8],
    at: usize,
}

impl<'a> Reader<'a> {
    pub fn new(data: &'a [u8]) -> Self {
        Reader { data, at: 0 }
    }

    pub fn at(&self) -> usize {
        self.at
    }

    pub fn is_at_end(&self) -> bool {
        self.at == self.data.len()
    }

    pub fn number(&mut self) -> Option<usize> {
        Some(u32::from_le_bytes(self.bytes(4)?.try_into().ok()?) as usize)
    }

    pub fn bytes(&mut self, count: usize) -> Option<&'a [u8]> {
        let start = self.at;
        self.at = self.at.checked_add(count)?;
        self.data.get(start..self.at)
    }

    pub fn floats(&mut self, count: usize) -> Option<Vec<f32>> {
        Some(
            self.bytes(count.checked_mul(4)?)?
                .as_chunks::<4>()
                .0
                .iter()
                .map(|&bytes| f32::from_le_bytes(bytes))
                .collect(),
        )
    }

    pub fn table(&mut self, rows: usize, width: usize) -> Option<Table> {
        let scales = self.floats(rows)?;
        let start = self.at;
        self.bytes(rows.checked_mul(width)?)?;
        Some(Table { scales, start, width })
    }

    pub fn weights(&mut self, rows: usize, width: usize) -> Option<Vec<f32>> {
        let table = self.table(rows, width)?;
        let data = &self.data[table.start..];
        Some((0..rows * width).map(|at| f32::from(data[at] as i8) * table.scales[at / width]).collect())
    }
}

/// The sorted words of a file, one per line. They are the last thing in it.
pub(crate) struct Lines {
    /// Where each word starts, and one end.
    starts: Vec<u32>,
}

impl Lines {
    /// Reads `count` words from `start` to the end. `None` if there are more or fewer.
    pub fn read(data: &[u8], start: usize, count: usize) -> Option<Self> {
        let mut starts = vec![start as u32];
        starts.extend((start..data.len()).filter(|&at| data[at] == b'\n').map(|at| at as u32 + 1));
        starts.push(data.len() as u32 + 1);
        starts.shrink_to_fit();
        (starts.len() == count + 1).then_some(Lines { starts })
    }

    fn len(&self) -> usize {
        self.starts.len() - 1
    }

    pub fn get<'a>(&self, data: &'a [u8], index: usize) -> &'a [u8] {
        &data[self.starts[index] as usize..self.starts[index + 1] as usize - 1]
    }

    /// The number of a word. The first line is not a word.
    pub fn find(&self, data: &[u8], key: &str) -> Option<usize> {
        let index = search(1, self.len(), |index| self.get(data, index) < key.as_bytes());
        (index < self.len() && self.get(data, index) == key.as_bytes()).then_some(index)
    }
}

/// The first number from `start` to `end` that `is_before` is false for.
pub(crate) fn search(start: usize, end: usize, is_before: impl Fn(usize) -> bool) -> usize {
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

impl Net {
    /// Reads a file made by `tools/build_net.py`. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let mut reader = Reader::new(&data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let (words, width, layer) = (reader.number()?, reader.number()?, reader.number()?);
        let (left, right, text) = (reader.number()?, reader.number()?, reader.number()?);
        // after the words come one that stands for unknown ones and one for those that are not there yet
        let words_table = reader.table(words + 2, width)?;
        let layers = [
            reader.table(left.checked_add(right)?.checked_mul(width)?, layer)?,
            reader.table(layer, layer)?,
            reader.table(layer, width)?,
        ];
        let bias = reader.floats(words)?;
        let layer_biases = [reader.floats(layer)?, reader.floats(layer)?];
        let start = reader.at;
        reader.bytes(text)?;
        let lines = Lines::read(&data, start, words)?;
        reader.is_at_end().then_some(Net {
            words,
            left,
            right,
            words_table,
            layers,
            bias,
            layer_biases,
            lines,
            places: Recent::default(),
            expected: Recent::default(),
            data,
        })
    }

    /// The word with the number `index`, as it is looked up.
    pub(crate) fn key(&self, index: usize) -> &str {
        str::from_utf8(self.lines.get(&self.data, index)).unwrap_or_default()
    }

    pub(crate) fn find(&self, key: &str) -> Option<usize> {
        self.lines.find(&self.data, key)
    }

    /// Looks at the place between the text `before` and the text `behind`. If the sentence `ends` after that, that says
    /// something too, otherwise more words may follow.
    pub(crate) fn place(&self, before: &str, behind: &str, ends: bool) -> Place {
        self.places.answer(self.around(before, behind, ends), |around| self.read_place(around))
    }

    /// The numbers of the words that [`Net::place`] looks at.
    fn around(&self, before: &str, behind: &str, ends: bool) -> Vec<usize> {
        let unknown = self.words;
        let number = |token: &Token| match token {
            Token::Word(word) => self.find(&text::key(word)).unwrap_or(unknown),
            _ => unknown,
        };
        let mut left: Vec<Token> = Vec::new();
        for token in text::tokens(before) {
            match token {
                Token::Break => left.clear(),
                token => left.push(token),
            }
        }
        let mut around = vec![SENTENCE_EDGE; self.left.saturating_sub(left.len())];
        around.extend(left[left.len().saturating_sub(self.left)..].iter().map(number));
        let mut is_end = ends;
        for token in text::tokens(behind).take(self.right) {
            if token == Token::Break {
                is_end = true;
                break;
            }
            around.push(number(&token));
        }
        // the words that are not typed yet have a number of their own
        around.resize(self.left + self.right, if is_end { SENTENCE_EDGE } else { unknown + 1 });
        around
    }

    fn read_place(&self, around: &[usize]) -> Place {
        let mut first = self.layer_biases[0].clone();
        for (place, &word) in around.iter().enumerate() {
            let start = place * self.words_table.width;
            self.layers[0].add(&self.data, start, &mut first, self.words_table.row(&self.data, word));
        }
        first.iter_mut().for_each(|value| *value = value.max(0.0));
        let mut second = self.layer_biases[1].clone();
        self.layers[1].add(&self.data, 0, &mut second, first.iter().copied());
        second.iter_mut().zip(&first).for_each(|(value, first)| *value = value.max(0.0) + first);
        let mut out = vec![0.0; self.words_table.width];
        self.layers[2].add(&self.data, 0, &mut out, second.iter().copied());
        Place(out)
    }

    /// How well `key` fits there: a logarithm that only means something compared to others. `None` if it is not known.
    pub(crate) fn score(&self, place: &Place, key: &str) -> Option<f32> {
        let word = self.find(key)?;
        Some(self.bias[word] + self.words_table.row(&self.data, word).zip(&place.0).map(|(a, b)| a * b).sum::<f32>())
    }

    /// What may come after the text `before`, when nothing behind it is known.
    pub(crate) fn expect(&self, before: &str) -> Arc<Expected> {
        self.expected.answer(before.to_owned(), |before| {
            let logs = self.likelihoods(&self.place(before, "", false));
            let mut likeliest: Vec<usize> = (1..logs.len()).collect();
            if likeliest.len() > EXPECTED {
                likeliest.select_nth_unstable_by(EXPECTED, |&a, &b| logs[b].total_cmp(&logs[a]));
                likeliest.truncate(EXPECTED);
            }
            likeliest.sort_unstable_by(|&a, &b| logs[b].total_cmp(&logs[a]).then(a.cmp(&b)));
            Arc::new(Expected { logs, likeliest })
        })
    }

    /// How likely each word is there, see [`Expected::logs`].
    fn likelihoods(&self, place: &Place) -> Vec<f32> {
        let Table { scales, start, width } = &self.words_table;
        let rows = self.data[*start..].chunks_exact(*width);
        // whole numbers are much faster to add up, and these are fine enough and never too large for that
        let largest = place.0.iter().fold(f32::MIN_POSITIVE, |largest, value| value.abs().max(largest));
        let step = largest / FINEST;
        let values: Vec<i16> = place.0.iter().map(|value| (value / step) as i16).collect();
        let mut logs: Vec<f32> = rows
            .zip(scales)
            .zip(&self.bias)
            .map(|((row, scale), bias)| bias + scale * step * fit(row, &values) as f32)
            .collect();
        let most = logs.iter().copied().fold(f32::NEG_INFINITY, f32::max);
        let sum: f32 = logs.iter().map(|log| (log - most).exp()).sum();
        logs.iter_mut().for_each(|log| *log -= most + sum.ln());
        logs
    }
}

/// Multiplies the bytes of a row with `values` and adds everything up.
fn fit(row: &[u8], values: &[i16]) -> i32 {
    // in parts of a fixed size, which compilers turn into much faster code
    let ((parts, rest), (value_parts, value_rest)) = (row.as_chunks::<16>(), values.as_chunks::<16>());
    let add = |row: &[u8], values: &[i16]| -> i32 {
        row.iter().zip(values).map(|(&a, &b)| i32::from(a as i8) * i32::from(b)).sum()
    };
    parts.iter().zip(value_parts).map(|(row, values)| add(row, values)).sum::<i32>() + add(rest, value_rest)
}

/// How much the counted words and the network each count, when a word's cost is made from them and the taps.
#[derive(Clone, Copy)]
pub(crate) struct Mix {
    pub counted: f32,
    pub scored: f32,
}

impl Mix {
    /// For the word that is being typed, when only the words before it are known. Tuned on simulated taps.
    pub const TYPING: Mix = Mix { counted: 0.5, scored: 0.5 };
    /// For a glide. Tuned on real glides.
    pub const GLIDE: Mix = Mix { counted: 0.5, scored: 0.5 };
    /// For words that have words behind them, or that end a sentence. Tuned on slips in chat messages.
    pub const FINISHED: Mix = Mix { counted: 0.7, scored: 0.7 };
}

impl Net {
    /// New costs for the meanings of one word at `place`. Each meaning has its key, its cost so far, and the part of
    /// that cost that has nothing to do with the sentence. Words that the network does not know change as much as
    /// the others do on average.
    pub(crate) fn mix(&self, place: &Place, meanings: &[(&str, f32, f32)], mix: Mix) -> Vec<f32> {
        let changes: Vec<Option<f32>> = meanings
            .iter()
            .map(|&(key, cost, taps)| {
                let score = self.score(place, key)?;
                Some(taps + mix.counted * (cost - taps) - mix.scored * score - cost)
            })
            .collect();
        let best = meanings.iter().map(|meaning| meaning.1).fold(f32::INFINITY, f32::min);
        let (mut total, mut weight) = (0.0, 0.0);
        for (change, meaning) in changes.iter().zip(meanings) {
            if let Some(change) = change {
                let share = (best - meaning.1).exp();
                total += change * share;
                weight += share;
            }
        }
        let average = if weight > 0.0 { total / weight } else { 0.0 };
        changes.iter().zip(meanings).map(|(change, meaning)| meaning.1 + change.unwrap_or(average)).collect()
    }
}

/// Adds the rows of `weights`, each as often as `inputs` says.
pub(crate) fn add(output: &mut [f32], weights: &[f32], inputs: impl Iterator<Item = f32>) {
    for (row, input) in weights.chunks_exact(output.len()).zip(inputs) {
        if input != 0.0 {
            output.iter_mut().zip(row).for_each(|(output, weight)| *output += input * weight);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn table(data: &mut Vec<u8>, rows: usize, width: usize) {
        (0..rows).for_each(|_| data.extend(0.01f32.to_le_bytes()));
        data.extend((0..rows * width).map(|at| (at % 7) as u8 * 30));
    }

    /// A network for the words "a" and "b" that looks at one word on each side.
    fn tiny() -> Vec<u8> {
        let (words, width, layer, left, right, text) = (3, 2, 4, 1, 1, b"\na\nb");
        let mut data = MAGIC.to_vec();
        for number in [words, width, layer, left, right, text.len()] {
            data.extend((number as u32).to_le_bytes());
        }
        table(&mut data, words + 2, width);
        table(&mut data, (left + right) * width, layer);
        table(&mut data, layer, layer);
        table(&mut data, layer, width);
        (0..words + 2 * layer).for_each(|at| data.extend((at as f32 / 10.0).to_le_bytes()));
        data.extend(text);
        data
    }

    #[test]
    fn reads_only_whole_files() {
        let data = tiny();
        assert!(Net::read(data.clone()).is_some());
        for end in 0..data.len() {
            assert!(Net::read(data[..end].to_vec()).is_none(), "cut off after {end} bytes");
        }
        assert!(Net::read([&data[..], b"\n"].concat()).is_none());
        let mut other = data.clone();
        other[0] = b'X';
        assert!(Net::read(other).is_none());
        let mut huge = data;
        huge[MAGIC.len() + 12..MAGIC.len() + 16].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(Net::read(huge).is_none());
    }

    #[test]
    fn scores_known_words_and_moves_the_others_with_them() {
        let net = Net::read(tiny()).unwrap();
        let place = net.place("x a", "b. c", false);
        let (a, b) = (net.score(&place, "a").unwrap(), net.score(&place, "b").unwrap());
        assert!(a.is_finite() && b.is_finite());
        assert_eq!(net.score(&place, "c"), None);
        assert_eq!(net.score(&place, ""), None);
        let logs = net.likelihoods(&place);
        assert!((logs.iter().map(|log| log.exp()).sum::<f32>() - 1.0).abs() < 1e-5);
        assert!((logs[2] - logs[1] - (b - a)).abs() < 1e-3);
        let costs = net.mix(&place, &[("a", 1.0, 0.5), ("b", 1.0, 0.5), ("c", 1.0, 0.5)], Mix::FINISHED);
        assert!((costs[2] - (costs[0] + costs[1]) / 2.0).abs() < 1e-5);
    }
}
