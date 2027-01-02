// SPDX-License-Identifier: GPL-3.0-only
//! Spells what a finger has glided if no list has the word, like the name of a person or a place.
//!
//! The search goes along the path like the one for listed words in [`crate::glide`], but any letter can follow any other.
//! Only how often letters follow each other in the language helps to choose between keys that are close to each other.

use crate::glide::{LETTER, Trail, best_after, keep_best};
use crate::glide_net::Meant;
use crate::map::NumberMap;
use crate::spelling::{EDGE, Spelling};

/// How many spellings to keep at each point, and how many to return.
const BEAM: usize = 100;
const MOST: usize = 10;
/// Spellings that cost this much more than the best one are given up.
const WORST: f32 = 12.0;
/// How much it counts how often the letters follow each other, compared to the path.
const LETTERS: f32 = 0.7;

/// The start of a word.
struct Start {
    /// The one without the last letter, as a number in the list of all.
    parent: u32,
    letter: usize,
    /// What its letters cost in this order.
    cost: f32,
}

/// A start whose last letter the path has reached.
#[derive(Clone, Copy)]
struct State {
    start: u32,
    trail: Trail,
}

/// What a path may spell, with what the path and the order of the letters cost.
pub(crate) struct Spelled {
    pub key: String,
    pub taps: f32,
    pub letters: f32,
}

/// All starts of words that were found. The first one is empty.
struct Starts<'a> {
    spelling: &'a Spelling,
    all: Vec<Start>,
    /// The number of each one, by its parent and its last letter.
    numbers: NumberMap<(u32, u32), u32>,
}

impl Starts<'_> {
    /// What it costs if `letter` comes next.
    fn cost(&self, start: u32, letter: usize) -> f32 {
        let Start { parent, letter: last, cost } = self.all[start as usize];
        cost + LETTERS * self.spelling.cost_after([self.all[parent as usize].letter, last], letter)
    }

    fn longer(&mut self, parent: u32, letter: usize, cost: f32) -> u32 {
        *self.numbers.entry((parent, letter as u32)).or_insert_with(|| {
            self.all.push(Start { parent, letter, cost });
            self.all.len() as u32 - 1
        })
    }

    fn text(&self, mut start: u32) -> String {
        let mut letters = Vec::new();
        while start != 0 {
            letters.push(self.spelling.letter(self.all[start as usize].letter));
            start = self.all[start as usize].parent;
        }
        letters.iter().rev().collect()
    }
}

/// Returns the likeliest spellings for a path, best first.
pub(crate) fn spell(spelling: &Spelling, meant: &Meant) -> Vec<Spelled> {
    let letters = spelling.letters().iter().enumerate().skip(1);
    let keys: Vec<(usize, usize)> =
        letters.filter_map(|(number, &letter)| Some((number, meant.place(letter)?))).collect();
    let empty = Start { parent: 0, letter: EDGE, cost: 0.0 };
    let mut starts = Starts { spelling, all: vec![empty], numbers: NumberMap::default() };
    let mut states: Vec<State> = Vec::new();
    let mut slots: NumberMap<u32, usize> = NumberMap::default();
    // see `follow` in `glide.rs`
    let (mut nothing, mut scale) = (1.0, 0.0);
    for chances in meant.chances() {
        let limit = best_after(states.iter().map(|state| state.trail), chances) + WORST;
        let mut reached: Vec<State> = Vec::new();
        let mut go_on = |start: u32, here: Option<usize>, extra: f32, chance: f32| {
            for &(letter, place) in keys.iter().filter(|key| Some(key.1) != here) {
                let now = chance * chances[place + 1];
                let trail = |least: f32| Trail { place, extra: extra - LETTER, least, now, before: 0.0 };
                let once = trail(starts.cost(start, letter));
                if once.total() > limit {
                    continue;
                }
                let number = starts.longer(start, letter, once.least);
                reached.push(State { start: number, trail: once });
                // the same letter twice looks like once
                let twice = trail(starts.cost(number, letter));
                if twice.total() <= limit {
                    reached.push(State { start: starts.longer(number, letter, twice.least), trail: twice });
                }
            }
        };
        go_on(0, None, 0.0, nothing);
        for State { start, trail } in &mut states {
            go_on(*start, Some(trail.place), trail.extra, trail.chance());
            *trail = trail.after(chances);
        }
        slots.clear();
        slots.extend(states.iter().enumerate().map(|(slot, state)| (state.start, slot)));
        for new in reached {
            match slots.get(&new.start) {
                Some(&slot) => states[slot].trail.now += new.trail.now,
                None => {
                    slots.insert(new.start, states.len());
                    states.push(new);
                }
            }
        }
        nothing *= chances[0];
        let most = states.iter().map(|state| state.trail.chance()).fold(nothing, f32::max).max(f32::MIN_POSITIVE);
        states.iter_mut().for_each(|state| state.trail.divide(most));
        nothing /= most;
        scale -= most.ln();
        keep_best(&mut states, WORST, BEAM, |state| state.trail, |state| state.start);
    }
    let spelled = |state: &State| {
        let letters = starts.cost(state.start, EDGE);
        Spelled { key: starts.text(state.start), taps: state.trail.cost() + scale, letters }
    };
    let mut found: Vec<Spelled> = states.iter().map(spelled).collect();
    found.sort_by(|a, b| (a.taps + a.letters).total_cmp(&(b.taps + b.letters)).then_with(|| a.key.cmp(&b.key)));
    found.truncate(MOST);
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Keyboard, Point};

    fn spelled(line: &[(f32, i64)]) -> Vec<Spelled> {
        let words = ["abc", "abbc", "cab", "bac"].map(|word| word.chars().collect::<Vec<char>>());
        let spelling = Spelling::of(|| words.iter().map(Vec::as_slice));
        let keys = vec![('a', 0.5, 0.5), ('b', 2.5, 0.5), ('c', 4.5, 0.5)];
        let keyboard = Keyboard { keys, key_width: 1.0, key_height: 1.0 };
        let path: Vec<Point> = line.iter().map(|&(x, time_ms)| Point { x, y: 0.5, time_ms }).collect();
        Meant::new(&keyboard, &path).map(|meant| spell(&spelling, &meant)).unwrap_or_default()
    }

    #[test]
    fn follows_the_path_through_the_letters() {
        // to the right, and all the way back
        let there = (0..40).map(|index| (0.5 + index as f32 / 10.0, index * 8));
        let back = (0..=40).map(|index| (4.5 - index as f32 / 10.0, (40 + index) * 8));
        let found = spelled(&there.chain(back).collect::<Vec<_>>());
        assert!(found.len() <= MOST && found.iter().any(|word| word.key == "aca"));
        assert!(found.iter().all(|word| word.key.starts_with('a') && word.key.ends_with('a')));
        assert!(found.is_sorted_by(|a, b| a.taps + a.letters <= b.taps + b.letters));
    }

    #[test]
    fn nothing_is_spelled_without_a_path() {
        assert!(spelled(&[]).is_empty());
        assert!(spelled(&[(0.5, 0)]).is_empty());
    }
}
