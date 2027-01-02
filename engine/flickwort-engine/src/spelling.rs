// SPDX-License-Identifier: GPL-3.0-only
//! Judges how much a string looks like a word of the language, for words that are not in the list.
//!
//! "Kaelyn" is a likely name and "hwllo" is not, which shows in how often their letters follow each other.

use std::collections::HashSet;

use crate::net::Reader;

/// Stands for the start and the end of a word.
pub(crate) const EDGE: usize = 0;
/// How much of the estimate comes from shorter sequences of letters.
const SMOOTHING: f32 = 2.0;

pub(crate) struct Spelling {
    /// All letters that words have, by their number. The first one stands for the edge.
    letters: Vec<char>,
    /// The number of each letter, by its code. Zero for those that no word has.
    numbers: Vec<u16>,
    /// The cost of each letter after each two others.
    costs: Vec<f32>,
}

impl Spelling {
    /// Learns from the words that `words` returns each time it is called.
    pub fn of<'a, Iter: Iterator<Item = &'a [char]>>(words: impl Fn() -> Iter) -> Self {
        let mut letters: Vec<char> = words().flatten().copied().collect::<HashSet<char>>().into_iter().collect();
        letters.sort_unstable();
        letters.insert(EDGE, '\0');
        let numbers = numbers(&letters);
        let size = letters.len();
        let mut triples = vec![0f32; size * size * size];
        let mut pairs = vec![0f32; size * size];
        let mut singles = vec![0f32; size];
        for word in words() {
            let (mut first, mut second) = (EDGE, EDGE);
            for third in word.iter().map(|letter| numbers[*letter as usize] as usize).chain([EDGE]) {
                triples[(first * size + second) * size + third] += 1.0;
                pairs[second * size + third] += 1.0;
                singles[third] += 1.0;
                (first, second) = (second, third);
            }
        }
        let total: f32 = singles.iter().sum();
        let share = |count: f32, sum: f32, shorter: f32| (count + SMOOTHING * shorter) / (sum + SMOOTHING);
        let mut costs = vec![0.0; triples.len()];
        for second in 0..size {
            let pair_sum: f32 = pairs[second * size..][..size].iter().sum();
            let after_second: Vec<f32> = (0..size)
                .map(|third| {
                    let alone = share(singles[third], total, 1.0 / size as f32);
                    share(pairs[second * size + third], pair_sum, alone)
                })
                .collect();
            for first in 0..size {
                let start = (first * size + second) * size;
                let sum: f32 = triples[start..][..size].iter().sum();
                for third in 0..size {
                    costs[start + third] = -share(triples[start + third], sum, after_second[third]).ln();
                }
            }
        }
        Spelling { letters, numbers, costs }
    }

    /// Reads what [`Spelling::store`] has written, with `count` letters.
    pub fn read(reader: &mut Reader, count: usize) -> Option<Self> {
        let codes = reader.bytes(count.checked_mul(4)?)?.as_chunks::<4>().0;
        let letters: Vec<char> =
            codes.iter().map(|&code| char::from_u32(u32::from_le_bytes(code))).collect::<Option<_>>()?;
        let costs = reader.floats(count.checked_pow(3)?)?;
        Some(Spelling { numbers: numbers(&letters), letters, costs })
    }

    /// Adds the letters and the costs to a file.
    pub fn store(&self, bytes: &mut Vec<u8>) {
        bytes.extend(self.letters.iter().flat_map(|&letter| u32::from(letter).to_le_bytes()));
        bytes.extend(self.costs.iter().flat_map(|cost| cost.to_le_bytes()));
    }

    pub fn letters(&self) -> &[char] {
        &self.letters
    }

    /// The letter with this number.
    pub fn letter(&self, number: usize) -> char {
        self.letters.get(number).copied().unwrap_or_default()
    }

    pub fn number(&self, letter: char) -> Option<usize> {
        self.numbers.get(letter as usize).map(|&number| usize::from(number)).filter(|&number| number != 0)
    }

    /// What it costs if the letter with the number `next` follows the two with the numbers `before`.
    pub fn cost_after(&self, before: [usize; 2], next: usize) -> f32 {
        let size = self.letters.len();
        self.costs.get((before[0] * size + before[1]) * size + next).copied().unwrap_or(f32::INFINITY)
    }

    /// The cost of spelling something this way. High for strings that don't look like words.
    pub fn cost(&self, word: &str) -> f32 {
        let size = self.letters.len();
        let unknown = (size as f32).ln() + 3.0;
        let (mut first, mut second) = (EDGE, EDGE);
        let mut cost = 0.0;
        for third in word.chars().map(|letter| self.number(letter)).chain([Some(EDGE)]) {
            let Some(third) = third else {
                cost += unknown;
                (first, second) = (EDGE, EDGE);
                continue;
            };
            cost += self.costs.get((first * size + second) * size + third).copied().unwrap_or(unknown);
            (first, second) = (second, third);
        }
        cost
    }
}

/// The number of each letter, by its code.
fn numbers(letters: &[char]) -> Vec<u16> {
    let last = letters.iter().max().map_or(0, |&letter| letter as usize);
    let mut numbers = vec![0; last + 1];
    letters.iter().enumerate().for_each(|(number, &letter)| numbers[letter as usize] = number as u16);
    numbers
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn likely_words_cost_less_than_typos() {
        let words = ["hello", "yellow", "mellow", "shell", "well", "low", "help", "hollow"];
        let words = words.map(|word| word.chars().collect::<Vec<char>>());
        let spelling = Spelling::of(|| words.iter().map(Vec::as_slice));
        assert!(spelling.cost("bellow") > spelling.cost("hellow"));
        assert!(spelling.cost("hwllo") > spelling.cost("hello") + 3.0);
        assert!(spelling.cost("🙂").is_finite());
        assert!(Spelling::of(std::iter::empty).cost("a").is_finite());
    }
}
