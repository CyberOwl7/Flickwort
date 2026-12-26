// SPDX-License-Identifier: GPL-3.0-only
//! Finds the two words that a glide may mean if they are written as one, like "changelog".
//!
//! People make such words all the time, so no list has them all. The search in [`crate::glide`] knows every word that
//! ends somewhere along the path. This one goes on from there with a second word, in the same way and with the same
//! costs. It takes longer, because every pair has to be followed by itself.

use std::collections::HashSet;

use crate::glide::{Keys, Path, Place};
use crate::text;
use crate::words::{Entry, ROOT, Words};

/// The cost of writing two words as one that no list has, and how much of what each costs by itself comes on top. Tuned
/// with real glides of such words.
const JOINED: f32 = 11.0;
const PARTS: f32 = 0.6;
/// What it costs in addition if the first word has an ending, because it is "bookshelf" and not "booksshelf".
const FIRST_WITH_ENDING: f32 = 4.0;
/// The letter that joins two words in German, as in "Synchronisationsfehler".
const JOINT: char = 's';

/// How many words that end at a point to go on from.
const MOST_FIRST: usize = 10;
/// How many partial pairs to keep at each point.
const BEAM: usize = 200;
/// Partial pairs that cost this much more than the best one are given up.
const WORST: f32 = 11.0;
/// How many pairs to return.
const MOST_PAIRS: usize = 20;

/// A word that ends before the path does: at which point, on which key, and what the path costs up to there.
pub(crate) struct End {
    pub index: usize,
    pub node: u32,
    pub here: Place,
    pub path: f32,
}

/// Two words that a path can mean if they are written as one.
#[derive(Clone, Copy)]
pub(crate) struct Pair<'a> {
    pub words: [Entry<'a>; 2],
    pub has_joint: bool,
    /// What it costs to write such a word, whatever the sentence is.
    pub cost: f32,
    /// What the path costs if it was meant.
    pub taps: f32,
}

impl<'a> Pair<'a> {
    pub fn new(words: &Words, [first, second]: [Entry<'a>; 2], has_joint: bool, taps: f32) -> Self {
        let cost = JOINED + cost_of_first(words, &first) + PARTS * second.cost;
        Pair { words: [first, second], has_joint, cost, taps }
    }

    /// Both words as one, as it is looked up.
    pub fn key(&self) -> String {
        let [first, second] = self.words;
        let joint = if self.has_joint { JOINT.to_string() } else { String::new() };
        [first.key, &joint, second.key].concat()
    }

    /// Both words as one, as it is written. German nouns keep their capital.
    pub fn text(&self) -> String {
        let is_noun = self.words[1].text().starts_with(char::is_uppercase);
        if is_noun { text::capitalized(&self.key()) } else { self.key() }
    }
}

/// What the first word adds to the cost.
fn cost_of_first(words: &Words, entry: &Entry) -> f32 {
    // in German, the ending is often what joins them
    let has_ending = !words.joins_words() && words.has_ending(entry.key);
    PARTS * entry.cost + if has_ending { FIRST_WITH_ENDING } else { 0.0 }
}

/// What it costs to write `key` if it is two words that are written as one, or `None` if it can't be that.
pub(crate) fn cost_of(words: &Words, key: &str) -> Option<f32> {
    let part = |part: &str| words.find(part).filter(|entry| words.can_be_joined(entry));
    let costs = key.char_indices().skip(1).filter_map(|(middle, _)| {
        let (first, second) = key.split_at(middle);
        Some(Pair::new(words, [part(first)?, part(second)?], false, 0.0).cost)
    });
    costs.min_by(f32::total_cmp)
}

/// The first of two words.
#[derive(Clone, Copy)]
struct First {
    number: u32,
    has_joint: bool,
    /// What it adds to the cost, see [`cost_of_first`].
    cost: f32,
}

/// A pair whose second word is not finished. If its node is [`ROOT`], the [`JOINT`] comes next.
#[derive(Clone, Copy)]
struct State {
    /// The lowest cost any pair can have that starts this way.
    total: f32,
    /// The cost of the path so far.
    path: f32,
    first: First,
    node: u32,
    from: Place,
    to: Place,
}

impl State {
    /// Two states where this is the same are the same partial pair.
    fn id(&self) -> u64 {
        u64::from(self.first.number) << 33 | u64::from(self.first.has_joint) << 32 | u64::from(self.node)
    }
}

struct Search<'a, 'k> {
    words: &'a Words,
    keys: &'k Keys,
    path: &'k Path,
    /// The first letters of all words.
    starts: Vec<(usize, Place)>,
    /// All partial pairs at one point of the path. New ones can be there several times until they are pruned.
    states: Vec<State>,
    ended: Vec<Pair<'a>>,
    /// Pairs that cost more than this are given up.
    limit: f32,
}

/// Returns pairs for `path`, in no useful order. `ends` has the words that end along the way, from start to end.
pub(crate) fn search<'a>(words: &'a Words, keys: &Keys, path: &Path, ends: Vec<End>) -> Vec<Pair<'a>> {
    let starts = words.children(ROOT).filter_map(|(node, letter)| Some((node, keys.find(letter)?))).collect();
    let mut search = Search { words, keys, path, starts, states: Vec::new(), ended: Vec::new(), limit: f32::INFINITY };
    let mut ends = ends.into_iter().peekable();
    for index in 0..path.len() {
        if index > 0 {
            for state in &mut search.states {
                state.path += path.travel(index, state.from, state.to);
                state.total = total(words, &state.first, state.node, state.path);
            }
            search.prune();
            for slot in 0..search.states.len() {
                let State { first, node, to, path: cost, .. } = search.states[slot];
                if let Some(miss) = path.miss(index, to) {
                    search.reach(index, first, node as usize, to, cost + miss);
                }
            }
        }
        search.start(index, std::iter::from_fn(|| ends.next_if(|end| end.index == index)));
    }
    let mut pairs = search.ended;
    let total = |pair: &Pair| pair.taps + pair.cost;
    pairs.sort_by(|a, b| total(a).total_cmp(&total(b)));
    let mut seen = HashSet::new();
    pairs.retain(|pair| seen.len() < MOST_PAIRS && seen.insert(pair.key()));
    pairs
}

/// The lowest cost of a pair that goes on from `node`.
fn total(words: &Words, first: &First, node: u32, path: f32) -> f32 {
    path + first.cost + PARTS * words.best(node as usize)
}

impl Search<'_, '_> {
    /// Starts second words behind the best of the words that end at the point `index`.
    fn start(&mut self, index: usize, ends: impl Iterator<Item = End>) {
        let words = self.words;
        let ends = ends
            .filter_map(|end| Some((words.word(end.node as usize).filter(|entry| words.can_be_joined(entry))?, end)));
        let mut firsts: Vec<(f32, Entry, End)> =
            ends.map(|(entry, end)| (cost_of_first(words, &entry), entry, end)).collect();
        firsts.sort_unstable_by(|a, b| (a.0 + a.2.path).total_cmp(&(b.0 + b.2.path)).then(a.1.number.cmp(&b.1.number)));
        for (cost, entry, end) in firsts.into_iter().take(MOST_FIRST) {
            let first = First { number: entry.number, has_joint: false, cost };
            self.reach(index, first, ROOT, end.here, end.path);
            // the words that have the letter anyway are listed with it, like "Verkehrs"
            if words.joins_words()
                && !entry.key.ends_with(JOINT)
                && let Some(to) = self.keys.find(JOINT)
            {
                self.head_for(index, First { has_joint: true, ..first }, ROOT, end.here, to, end.path);
            }
        }
    }

    /// Goes on from `node` in the word behind `first`. Its letter is at `here`, which the path has just reached.
    fn reach(&mut self, index: usize, first: First, node: usize, here: Place, path: f32) {
        let words = self.words;
        let is_end = index + 1 == self.path.len();
        if is_end && let Some(second) = words.word(node).filter(|entry| words.can_be_joined(entry)) {
            let pair = [words.entry(first.number as usize), second];
            self.ended.push(Pair::new(words, pair, first.has_joint, path));
        }
        let go_on = |search: &mut Self, child: usize, to: Place| {
            if to == here {
                search.reach(index, first, child, here, path); // the same key twice looks like once
            } else if !is_end {
                search.head_for(index, first, child, here, to, path);
            }
        };
        if node == ROOT {
            for start in 0..self.starts.len() {
                let (child, to) = self.starts[start];
                go_on(self, child, to);
            }
        } else {
            for (child, letter) in words.children(node) {
                if let Some(to) = self.keys.find(letter) {
                    go_on(self, child, to);
                }
            }
        }
    }

    fn head_for(&mut self, index: usize, first: First, node: usize, from: Place, to: Place, path: f32) {
        // unlike for single words, there are too many to find out on the way
        let node = node as u32;
        let total = total(self.words, &first, node, path);
        if total <= self.limit && self.path.returns_to(to, index) {
            self.states.push(State { total, path, first, node, from, to });
        }
    }

    fn prune(&mut self) {
        let best = self.states.iter().map(|state| state.total).fold(f32::INFINITY, f32::min);
        self.limit = best + WORST;
        self.states.retain(|state| state.total <= self.limit);
        // most are too unlikely to look for the ones that are there several times
        self.keep_best(2 * BEAM);
        self.states.sort_unstable_by(|a, b| a.id().cmp(&b.id()).then(a.path.total_cmp(&b.path)));
        self.states.dedup_by_key(|state| state.id());
        self.keep_best(BEAM);
    }

    fn keep_best(&mut self, count: usize) {
        if self.states.len() > count {
            self.states.select_nth_unstable_by(count, |a, b| a.total.total_cmp(&b.total).then(a.id().cmp(&b.id())));
            self.states.truncate(count);
        }
    }
}
