// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that explain a series of taps best.

use std::cmp::Ordering;
use std::collections::BinaryHeap;

use crate::words::{COST_PER_MISSING_LETTER, ROOT, Words};
use crate::{Candidate, Keyboard, Touch};

/// How far taps usually land from the center of the key they were meant for, in key sizes.
const TAP_SPREAD: f32 = 0.5;
/// Letters further away from the tap than this, in key sizes, are not considered.
const REACH: f32 = 1.45;
/// Extra cost of a letter that is not the one the keyboard typed.
const OTHER_LETTER: f32 = 1.2;
/// Cost of leaving out an apostrophe, as in "dont".
const MISSING_APOSTROPHE: f32 = 0.5;
/// How many partial words to keep after each tap.
const BEAM: usize = 400;

/// A word that is partly or completely matched. The best one is the greatest, as [`BinaryHeap`] needs it.
#[derive(Clone, Copy)]
struct State {
    /// The lowest cost any word can have that starts this way.
    total: f32,
    /// The cost of the taps so far.
    taps: f32,
    node: usize,
    /// Whether this stands for the word that ends at `node`, not for all the words that go on from there.
    complete: bool,
}

impl Ord for State {
    fn cmp(&self, other: &Self) -> Ordering {
        // the node makes the order of equally good words stable
        other.total.total_cmp(&self.total).then(other.node.cmp(&self.node)).then(self.complete.cmp(&other.complete))
    }
}

impl PartialOrd for State {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl PartialEq for State {
    fn eq(&self, other: &Self) -> bool {
        self.cmp(other) == Ordering::Equal
    }
}

impl Eq for State {}

pub(crate) fn decode(words: &Words, keyboard: &Keyboard, touches: &[Touch], limit: usize) -> Vec<Candidate> {
    if touches.is_empty() || limit == 0 {
        return Vec::new();
    }
    let mut states = vec![State { total: 0.0, taps: 0.0, node: ROOT, complete: false }];
    for touch in touches {
        let letters = letter_costs(keyboard, touch);
        let mut next = Vec::with_capacity(states.len() * 2);
        for state in &states {
            advance(words, state, &letters, &mut next);
        }
        next.sort_unstable_by(|a, b| b.cmp(a));
        next.truncate(BEAM);
        if next.is_empty() {
            return Vec::new();
        }
        states = next;
    }
    complete(words, states, limit)
}

/// Adds every way to go on from `state` with one tap that means one of `letters`.
fn advance(words: &Words, state: &State, letters: &[(char, f32)], next: &mut Vec<State>) {
    for (child, letter) in words.children(state.node) {
        if let Some((_, cost)) = letters.iter().find(|(candidate, _)| *candidate == letter) {
            let taps = state.taps + cost;
            next.push(State { total: taps + words.best(child), taps, node: child, complete: false });
        } else if letter == '\'' {
            let skipped = State { taps: state.taps + MISSING_APOSTROPHE, node: child, ..*state };
            advance(words, &skipped, letters, next);
        }
    }
}

/// The letters a tap can mean, and what each of them costs.
fn letter_costs(keyboard: &Keyboard, touch: &Touch) -> Vec<(char, f32)> {
    let typed = touch.typed.to_lowercase().next().unwrap_or(touch.typed);
    let on_letter_key = keyboard.keys.iter().any(|key| key.0 == typed);
    if !on_letter_key || keyboard.key_width <= 0.0 || keyboard.key_height <= 0.0 {
        // from another page or a long press: the position says nothing about the letters around it
        return vec![(typed, 0.0)];
    }
    keyboard
        .keys
        .iter()
        .filter_map(|&(letter, x, y)| {
            let dx = (touch.x - x) / keyboard.key_width;
            let dy = (touch.y - y) / keyboard.key_height;
            let squared = dx * dx + dy * dy;
            let cost = squared / (2.0 * TAP_SPREAD * TAP_SPREAD);
            if letter == typed {
                Some((letter, cost))
            } else if squared <= REACH * REACH {
                Some((letter, cost + OTHER_LETTER))
            } else {
                None
            }
        })
        .collect()
}

/// Follows the best partial words to their ends, best first, until there are `limit` words.
fn complete(words: &Words, states: Vec<State>, limit: usize) -> Vec<Candidate> {
    let mut queue = BinaryHeap::from(states);
    let mut found: Vec<Candidate> = Vec::with_capacity(limit);
    while let Some(state) = queue.pop() {
        if state.complete {
            if let Some((word, _)) = words.word(state.node)
                && found.iter().all(|candidate| candidate.word != word)
            {
                found.push(Candidate { word: word.to_owned(), cost: state.total });
                if found.len() == limit {
                    break;
                }
            }
            continue;
        }
        if let Some((_, cost)) = words.word(state.node) {
            queue.push(State { total: state.taps + cost, complete: true, ..state });
        }
        let taps = state.taps + COST_PER_MISSING_LETTER;
        for (child, _) in words.children(state.node) {
            queue.push(State { total: taps + words.best(child), taps, node: child, complete: false });
        }
    }
    found
}
