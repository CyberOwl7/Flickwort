// SPDX-License-Identifier: GPL-3.0-only
//! Judges how much a string looks like a word of the language, for words that are not in the list.
//!
//! "Kaelyn" is a likely name and "hwllo" is not, which shows in how often their letters follow each other.

use std::collections::HashMap;

/// Stands for the start and the end of a word.
const EDGE: usize = 0;
/// How much of the estimate comes from shorter sequences of letters.
const SMOOTHING: f32 = 2.0;

#[derive(Default)]
pub(crate) struct Spelling {
    letters: HashMap<char, usize>,
    /// The cost of each letter after each two others.
    costs: Vec<f32>,
}

impl Spelling {
    pub fn of(words: &[Vec<char>]) -> Self {
        let mut letters = HashMap::new();
        for &letter in words.iter().flatten() {
            let next = letters.len() + 1;
            letters.entry(letter).or_insert(next);
        }
        let size = letters.len() + 1;
        let mut triples = vec![0f32; size * size * size];
        let mut pairs = vec![0f32; size * size];
        let mut singles = vec![0f32; size];
        for word in words {
            let (mut first, mut second) = (EDGE, EDGE);
            for third in word.iter().map(|letter| letters[letter]).chain([EDGE]) {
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
        Spelling { letters, costs }
    }

    /// The cost of spelling something this way. High for strings that don't look like words.
    pub fn cost(&self, word: &str) -> f32 {
        let size = self.letters.len() + 1;
        let unknown = (size as f32).ln() + 3.0;
        let (mut first, mut second) = (EDGE, EDGE);
        let mut cost = 0.0;
        for third in word.chars().map(|letter| self.letters.get(&letter).copied()).chain([Some(EDGE)]) {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn likely_words_cost_less_than_typos() {
        let words = ["hello", "yellow", "mellow", "shell", "well", "low", "help", "hollow"];
        let spelling = Spelling::of(&words.map(|word| word.chars().collect()));
        assert!(spelling.cost("bellow") > spelling.cost("hellow"));
        assert!(spelling.cost("hwllo") > spelling.cost("hello") + 3.0);
        assert!(spelling.cost("🙂").is_finite());
        assert!(Spelling::default().cost("a").is_finite());
    }
}
