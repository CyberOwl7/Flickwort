// SPDX-License-Identifier: GPL-3.0-only
//! Finds the two words that a glide may mean if they are written as one, like "changelog".
//!
//! People make such words all the time, so no list has them all. The search in [`crate::glide`] knows every word that
//! ends somewhere along the path. This one goes on from there with a second word, in the same way and with the same
//! costs. It takes longer, because every pair has to be followed by itself.

use std::collections::HashSet;

use crate::glide::{self, LETTER};
use crate::glide_net::Meant;
use crate::text;
use crate::words::{Entry, ROOT, Words};

/// The cost of writing two words as one that no list has, and how much of what each costs by itself comes on top. Tuned
/// with real glides of such words.
const JOINED: f32 = 11.0;
const PARTS: f32 = 0.55;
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

/// A word that could end at a point of the path: its last node, the place of its last letter, and what the path costs up
/// to there.
pub(crate) struct End {
    pub index: usize,
    pub node: u32,
    pub here: usize,
    pub cost: f32,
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

/// A pair whose second word is not finished. If its node is [`ROOT`], the path has reached the [`JOINT`].
#[derive(Clone, Copy)]
struct State {
    first: First,
    node: u32,
    /// The place of the last letter.
    place: usize,
    /// What the letters of the second word cost by themselves.
    extra: f32,
    /// The lowest cost of both words, whatever the path is.
    words: f32,
    /// How likely the path up to here is if this letter is meant at this point, and if it was meant before.
    now: f32,
    before: f32,
}

impl State {
    /// Two states where this is the same are the same partial pair.
    fn id(&self) -> (u64, usize) {
        let first = u64::from(self.first.number) << 33 | u64::from(self.first.has_joint) << 32;
        (first | u64::from(self.node), self.place)
    }

    fn chance(&self) -> f32 {
        self.now + self.before
    }

    fn cost(&self) -> f32 {
        self.extra - self.chance().max(f32::MIN_POSITIVE).ln()
    }

    /// The lowest cost any pair can have that starts this way.
    fn total(&self) -> f32 {
        self.cost() + self.words
    }

    /// The same partial pair at the next point.
    fn after(self, chances: &[f32]) -> Self {
        State { now: self.now * chances[self.place + 1], before: self.chance() * chances[0], ..self }
    }
}

/// Returns pairs for a path, in no useful order. `ends` has the words that could end along the way, from start to end.
pub(crate) fn search<'a>(words: &'a Words, meant: &Meant, ends: &[End]) -> Vec<Pair<'a>> {
    let joint = words.joins_words().then(|| meant.place(JOINT)).flatten();
    // all partial pairs at one point of the path
    let mut states: Vec<State> = Vec::new();
    // the words that could end at the point before
    let mut firsts: Vec<(First, &End)> = Vec::new();
    // see `follow` in `glide.rs`
    let mut scale = 0.0;
    let mut ends = ends.iter().peekable();
    let mut pairs = Vec::new();
    let stops = meant.stops();
    let space = if meant.to_space.is_some() { -LETTER } else { 0.0 };
    let mut finish = |states: &[State], stop: f32, scale: f32| {
        for state in states.iter().filter(|state| stop > 0.0 && state.node != ROOT as u32) {
            let cost = state.cost() + scale + space - stop.ln();
            glide::ends(words, meant, state.node as usize, state.place, cost, &mut |node, taps| {
                let second = words.word(node).filter(|entry| words.can_be_joined(entry));
                let first = words.entry(state.first.number as usize);
                pairs.extend(second.map(|second| Pair::new(words, [first, second], state.first.has_joint, taps)));
            });
        }
    };
    for (index, chances) in meant.chances().iter().enumerate() {
        finish(&states, stops[index], scale);
        let mut reached: Vec<State> = Vec::new();
        // most ways lead to something that is too unlikely to look at any closer
        let limit = states.iter().map(|state| state.after(chances).total()).fold(f32::INFINITY, f32::min) + WORST;
        let mut go_on = |first: First, node: usize, here: usize, extra: f32, chance: f32| {
            glide::children(words, meant, node, Some(here), extra, &mut |child, place, extra| {
                let now = chance * chances[place + 1];
                let cost = first.cost + PARTS * words.best(child);
                let state = State { first, node: child as u32, place, extra, words: cost, now, before: 0.0 };
                if state.total() <= limit {
                    reached.push(state);
                }
            });
        };
        for (first, end) in &firsts {
            go_on(*first, ROOT, end.here, 0.0, (scale - end.cost).exp());
        }
        for state in &mut states {
            go_on(state.first, state.node as usize, state.place, state.extra, state.chance());
            *state = state.after(chances);
        }
        // the words that have the letter anyway are listed with it, like "Verkehrs"
        for (first, end) in &firsts {
            if let Some(place) = joint.filter(|&place| place != end.here) {
                let (first, now) = (First { has_joint: true, ..*first }, (scale - end.cost).exp() * chances[place + 1]);
                let cost = first.cost + PARTS * words.best(ROOT);
                reached.push(State { first, node: ROOT as u32, place, extra: -LETTER, words: cost, now, before: 0.0 });
            }
        }
        states.append(&mut reached);
        prune(&mut states);
        let most = states.iter().map(State::chance).fold(f32::MIN_POSITIVE, f32::max);
        if !states.is_empty() {
            for state in &mut states {
                state.now /= most;
                state.before /= most;
            }
            scale -= most.ln();
        }
        firsts = best_firsts(words, std::iter::from_fn(|| ends.next_if(|end| end.index == index)));
        if states.is_empty() {
            // nothing has this scale yet
            scale = firsts.iter().map(|first| first.1.cost).fold(f32::INFINITY, f32::min).min(f32::MAX);
        }
    }

    finish(&states, stops[stops.len() - 1], scale);
    let total = |pair: &Pair| pair.taps + pair.cost;
    pairs.sort_by(|a, b| total(a).total_cmp(&total(b)));
    let mut seen = HashSet::new();
    pairs.retain(|pair| seen.len() < MOST_PAIRS && seen.insert(pair.key()));
    pairs
}

/// The best of the words that end at a point, to go on with a second one.
fn best_firsts<'e>(words: &Words, ends: impl Iterator<Item = &'e End>) -> Vec<(First, &'e End)> {
    let ends =
        ends.filter_map(|end| Some((words.word(end.node as usize).filter(|entry| words.can_be_joined(entry))?, end)));
    let first = |entry: Entry| First { number: entry.number, has_joint: false, cost: cost_of_first(words, &entry) };
    let mut firsts: Vec<(First, &End)> = ends.map(|(entry, end)| (first(entry), end)).collect();
    let total = |(first, end): &(First, &End)| first.cost + end.cost;
    firsts.sort_unstable_by(|a, b| total(a).total_cmp(&total(b)).then(a.0.number.cmp(&b.0.number)));
    firsts.truncate(MOST_FIRST);
    firsts
}

/// Adds up the ways to get to the same partial pair, and gives up the unlikely ones.
fn prune(states: &mut Vec<State>) {
    states.sort_unstable_by_key(State::id);
    states.dedup_by(|new, old| {
        let is_same = new.id() == old.id();
        if is_same {
            old.now += new.now;
            old.before += new.before;
        }
        is_same
    });
    let mut totals: Vec<(f32, State)> = states.iter().map(|state| (state.total(), *state)).collect();
    let best = totals.iter().map(|state| state.0).fold(f32::INFINITY, f32::min);
    totals.retain(|state| state.0 <= best + WORST);
    if totals.len() > BEAM {
        totals.select_nth_unstable_by(BEAM, |a, b| a.0.total_cmp(&b.0).then(a.1.id().cmp(&b.1.id())));
        totals.truncate(BEAM);
    }
    states.clear();
    states.extend(totals.into_iter().map(|state| state.1));
}
