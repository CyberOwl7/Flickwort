// SPDX-License-Identifier: GPL-3.0-only
//! Where a gliding finger can go next in a word list, for each partial word and each place where the finger is.
//!
//! Most partial words are looked at again at every point of a path, and always go on in the same ways. So these are only
//! looked up once for each path.

use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};

use crate::decode::plain;
use crate::glide::LETTER;
use crate::glide_net::Meant;
use crate::words::{ROOT, Words};

/// Leaving out something that has no key, like an apostrophe.
const NO_KEY: f32 = 0.5;
/// Gliding over the plain letter although there is a key for the one with its mark, like "s" for "ß". Many people are
/// used to keyboards without it.
const PLAIN_KEY: f32 = 1.5;

/// A node that takes the finger to another place.
#[derive(Clone, Copy)]
pub(crate) struct Step {
    pub node: usize,
    pub place: usize,
    /// What it costs in addition.
    pub extra: f32,
    /// The least that a word costs that starts like this.
    pub best: f32,
}

/// Where a partial word can go on, and the words that end there.
pub(crate) struct Onward {
    /// The least that a word costs that starts like this.
    pub best: f32,
    pub steps: Vec<Step>,
    /// The nodes of the words, and what each costs in addition.
    pub ends: Vec<(usize, f32)>,
}

pub(crate) struct Map<'a> {
    words: &'a Words,
    meant: &'a Meant,
    /// By the node and the place where the finger is.
    known: NumberMap<(u32, u32), Onward>,
}

impl<'a> Map<'a> {
    pub fn new(words: &'a Words, meant: &'a Meant) -> Self {
        Map { words, meant, known: NumberMap::default() }
    }

    /// The ways to begin a word.
    pub fn beginnings(&self) -> Vec<Step> {
        let mut steps = Vec::new();
        self.add_steps(ROOT, None, 0.0, &mut steps);
        steps
    }

    /// Where the word can go on that is at `node` while the finger is `here`.
    pub fn onward(&mut self, node: usize, here: usize) -> &Onward {
        let key = (node as u32, here as u32);
        if !self.known.contains_key(&key) {
            let (mut steps, mut ends) = (Vec::new(), Vec::new());
            self.add_steps(node, Some(here), 0.0, &mut steps);
            self.add_ends(node, here, 0.0, &mut ends);
            self.known.insert(key, Onward { best: self.words.best(node), steps, ends });
        }
        &self.known[&key]
    }

    /// Adds the nodes behind `node` that take the finger to another place than `here`. The same key twice looks like
    /// once.
    fn add_steps(&self, node: usize, here: Option<usize>, extra: f32, steps: &mut Vec<Step>) {
        for (node, letter) in self.words.children(node) {
            for (place, cost) in ways(self.meant, letter) {
                match place {
                    Some(place) if Some(place) != here => {
                        steps.push(Step { node, place, extra: extra + cost - LETTER, best: self.words.best(node) });
                    }
                    _ => self.add_steps(node, here, extra + cost, steps),
                }
            }
        }
    }

    /// Adds the words that end at `node` or behind it without leaving the place `here`.
    fn add_ends(&self, node: usize, here: usize, extra: f32, ends: &mut Vec<(usize, f32)>) {
        if self.words.is_word(node) {
            ends.push((node, extra));
        }
        for (node, letter) in self.words.children(node) {
            for (_, cost) in ways(self.meant, letter).filter(|way| way.0.is_none_or(|place| place == here)) {
                self.add_ends(node, here, extra + cost, ends);
            }
        }
    }
}

/// The places that `letter` can be glided over, and what each costs. An apostrophe needs none.
pub(crate) fn ways(meant: &Meant, letter: char) -> impl Iterator<Item = (Option<usize>, f32)> {
    let own = meant.place(letter);
    let other = Some(plain(letter)).filter(|plain| *plain != letter).and_then(|plain| meant.place(plain));
    let own_way = own.map(|place| (Some(place), 0.0));
    let other_way = other.map(|place| (Some(place), if own.is_some() { PLAIN_KEY } else { 0.0 }));
    let no_way = (letter == '\'').then_some((None, NO_KEY));
    own_way.into_iter().chain(other_way).chain(no_way)
}

/// What a few small numbers stand for.
pub(crate) type NumberMap<Key, Value> = HashMap<Key, Value, BuildHasherDefault<Mixer>>;

/// Mixes a few small numbers. Much faster than what protects from attackers.
#[derive(Default)]
pub(crate) struct Mixer(u64);

impl Hasher for Mixer {
    fn finish(&self) -> u64 {
        self.0 ^ self.0 >> 32
    }

    fn write(&mut self, bytes: &[u8]) {
        bytes.iter().for_each(|&byte| self.write_u32(byte.into()));
    }

    fn write_u32(&mut self, number: u32) {
        self.0 = (self.0.rotate_left(5) ^ u64::from(number)).wrapping_mul(0x517c_c1b7_2722_0a95);
    }
}
