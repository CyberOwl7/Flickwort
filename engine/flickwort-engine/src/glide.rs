// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that a finger may have drawn by gliding from letter to letter.
//!
//! A small network says for each point of the path how likely it is that each key is meant there, see
//! [`crate::glide_net`]. The search goes along the path and walks down the word list at the same time. For each partial
//! word it adds up how likely all ways are to pass its letters in their order. Partial words are always compared at the
//! same point of the path, so the unlikely ones can be given up early. What is left is compared once more with the whole
//! path, as an ideal line through all the letters.
//!
//! A path can also begin or end on the space bar, if the finger glides several words without lifting. Then the way from
//! there and back belongs to it, and the space bar is one more key that has to be passed.
//!
//! If no word is close to the path, it may mean two that are written as one, see [`crate::joined`].

use crate::decode::{Match, plain};
use crate::glide_net::Meant;
use crate::joined::{self, End, Pair};
use crate::recent::Recent;
use crate::words::{ROOT, Words};
use crate::{Keyboard, Point};

/// A place on the keyboard, in keys: the width of a key across, and [`ROW`] for its height down.
type Place = (f32, f32);

// These numbers were tuned with a few thousand real glides, see `tools/swipes.py`.

/// What it costs for each letter that a word has less than the path seems to have, and saves for each one more. All ways
/// to pass many letters are less likely together than those to pass a few, even if the many were meant.
pub(crate) const LETTER: f32 = 4.0;
/// Leaving out something that has no key, like an apostrophe.
const NO_KEY: f32 = 0.5;
/// Gliding over the plain letter although there is a key for the one with its mark, like "s" for "ß". Many people are
/// used to keyboards without it.
const PLAIN_KEY: f32 = 1.5;
/// The cost of the average distance between the whole path and the ideal one, squared.
const OFF_SHAPE: f32 = 0.45;
/// People are more precise up and down than across.
const ROW: f32 = 1.15;

/// A path that costs less than this for a word is not taken for two of them.
const CLOSE: f32 = 5.0;

/// How many partial words to keep at each point.
const BEAM: usize = 300;
/// Partial words that cost this much more than the best one are given up.
const WORST: f32 = 14.0;
/// How many words to compare with the whole path, and how many points of it.
const MOST_WORDS: usize = 60;
const SHAPE_POINTS: usize = 40;

/// The latest glides with their keyboards.
type Glide = (Vec<Point>, Keyboard);
/// What they can mean: the number of each word and what the path costs.
pub(crate) type RecentGlides = Recent<Glide, Vec<(u32, f32)>, 8>;
/// The same for pairs, with whether they have a joint.
pub(crate) type RecentPairs = Recent<Glide, Vec<([u32; 2], bool, f32)>, 8>;

/// Returns words for `path`, in no useful order.
pub(crate) fn decode<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Match<'a>> {
    let found = words.recent_glides.answer((path.to_vec(), keyboard.clone()), |(path, keyboard)| {
        search(words, keyboard, path).into_iter().map(|found| (found.entry.number, found.taps)).collect()
    });
    found.into_iter().map(|(number, taps)| Match { entry: words.entry(number as usize), taps }).collect()
}

/// Returns two words for `path` that are written as one, in no useful order.
pub(crate) fn decode_pairs<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Pair<'a>> {
    let found = words.recent_pairs.answer((path.to_vec(), keyboard.clone()), |(path, keyboard)| {
        let pairs = search_pairs(words, keyboard, path).into_iter();
        pairs.map(|pair| (pair.words.map(|word| word.number), pair.has_joint, pair.taps)).collect()
    });
    let entries = |numbers: [u32; 2]| numbers.map(|number| words.entry(number as usize));
    found.into_iter().map(|(numbers, has_joint, taps)| Pair::new(words, entries(numbers), has_joint, taps)).collect()
}

/// Whether a path that costs this much for the closest word may mean two of them.
pub(crate) fn may_be_pair(closest: f32) -> bool {
    closest > CLOSE
}

fn search<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Match<'a>> {
    let Some(meant) = Meant::new(keyboard, path) else { return Vec::new() };
    let mut found = follow(words, &meant, None);
    found.sort_by(|a, b| a.entry.number.cmp(&b.entry.number).then(a.taps.total_cmp(&b.taps)));
    found.dedup_by_key(|found| found.entry.number);
    found.sort_by(|a, b| (a.taps + a.entry.cost).total_cmp(&(b.taps + b.entry.cost)));
    found.truncate(MOST_WORDS);
    let shape = Shape::new(keyboard, path, &meant);
    for word in &mut found {
        word.taps += LETTER * meant.count() + shape.cost_of(word.entry.key);
    }
    found
}

fn search_pairs<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Pair<'a>> {
    let Some(meant) = Meant::new(keyboard, path) else { return Vec::new() };
    let mut ends = Vec::new();
    follow(words, &meant, Some(&mut ends));
    let mut pairs = joined::search(words, &meant, &ends);
    let shape = Shape::new(keyboard, path, &meant);
    for pair in &mut pairs {
        pair.taps += LETTER * meant.count() + shape.cost_of(&pair.key());
    }
    pairs
}

/// A partial word whose last letter the path has reached.
#[derive(Clone, Copy)]
struct State {
    node: u32,
    /// The place of the last letter, as [`Meant`] counts them.
    place: usize,
    /// What the letters cost by themselves.
    extra: f32,
    /// The lowest cost of a word that starts this way, whatever the path is.
    word: f32,
    /// How likely the path up to here is if this letter is meant at this point, and if it was meant before.
    now: f32,
    before: f32,
}

impl State {
    fn chance(&self) -> f32 {
        self.now + self.before
    }

    fn cost(&self) -> f32 {
        self.extra - self.chance().max(f32::MIN_POSITIVE).ln()
    }

    fn total(&self) -> f32 {
        self.cost() + self.word
    }

    /// The same partial word at the next point.
    fn after(self, chances: &[f32]) -> Self {
        State { now: self.now * chances[self.place + 1], before: self.chance() * chances[0], ..self }
    }
}

/// Calls `visit` with the nodes behind `node` that take the finger to another place than `here`, with that place and
/// what it costs in addition. The same key twice looks like once.
pub(crate) fn children(
    words: &Words,
    meant: &Meant,
    node: usize,
    here: Option<usize>,
    extra: f32,
    visit: &mut impl FnMut(usize, usize, f32),
) {
    for (child, letter) in words.children(node) {
        for (place, cost) in ways(meant, letter) {
            match place {
                Some(place) if Some(place) != here => visit(child, place, extra + cost - LETTER),
                _ => children(words, meant, child, here, extra + cost, visit),
            }
        }
    }
}

/// Calls `visit` with the words that end at `node` or behind it without leaving the place `here`, and what that costs in
/// addition.
pub(crate) fn ends(
    words: &Words,
    meant: &Meant,
    node: usize,
    here: usize,
    extra: f32,
    visit: &mut impl FnMut(usize, f32),
) {
    if words.is_word(node) {
        visit(node, extra);
    }
    for (child, letter) in words.children(node) {
        for (_, cost) in ways(meant, letter).filter(|way| way.0.is_none_or(|place| place == here)) {
            ends(words, meant, child, here, extra + cost, visit);
        }
    }
}

/// The places that `letter` can be glided over, and what each costs. An apostrophe needs none.
fn ways(meant: &Meant, letter: char) -> impl Iterator<Item = (Option<usize>, f32)> {
    let own = meant.place(letter);
    let other = Some(plain(letter)).filter(|plain| *plain != letter).and_then(|plain| meant.place(plain));
    let own_way = own.map(|place| (Some(place), 0.0));
    let other_way = other.map(|place| (Some(place), if own.is_some() { PLAIN_KEY } else { 0.0 }));
    let no_way = (letter == '\'').then_some((None, NO_KEY));
    own_way.into_iter().chain(other_way).chain(no_way)
}

/// All partial words at one point of the path.
struct Search {
    states: Vec<State>,
    /// Where to find each node in `states`, plus one. Only right if the state there has that node.
    slots: Vec<u32>,
}

impl Search {
    /// Adds a new way to get to a partial word.
    fn reach(&mut self, new: State) {
        let slot = self.slots[new.node as usize] as usize;
        match slot.checked_sub(1).and_then(|slot| self.states.get_mut(slot)).filter(|old| old.node == new.node) {
            Some(old) if old.place == new.place => old.now += new.now,
            // the same letter on another key: only the likelier one goes on
            Some(old) if old.cost() <= new.cost() => {}
            Some(old) => *old = new,
            None => {
                self.states.push(new);
                self.slots[new.node as usize] = self.states.len() as u32;
            }
        }
    }

    fn prune(&mut self) {
        let mut states: Vec<(f32, State)> = self.states.iter().map(|state| (state.total(), *state)).collect();
        let best = states.iter().map(|state| state.0).fold(f32::INFINITY, f32::min);
        states.retain(|state| state.0 <= best + WORST);
        if states.len() > BEAM {
            states.select_nth_unstable_by(BEAM, |a, b| a.0.total_cmp(&b.0).then(a.1.node.cmp(&b.1.node)));
            states.truncate(BEAM);
        }
        self.states.clear();
        self.states.extend(states.into_iter().map(|state| state.1));
        for (index, state) in self.states.iter().enumerate() {
            self.slots[state.node as usize] = index as u32 + 1;
        }
    }
}

/// Goes along the path and returns the words that end with it. The ones that could end before go to `early`.
fn follow<'a>(words: &'a Words, meant: &Meant, mut early: Option<&mut Vec<End>>) -> Vec<Match<'a>> {
    let mut search = Search { states: Vec::new(), slots: vec![0; words.node_count()] };
    // how likely it is that no letter was meant so far
    let mut nothing = 1.0;
    // the chances are divided by the greatest one again and again, or they would become too small. This makes up for it.
    let mut scale = 0.0;
    let mut reached: Vec<State> = Vec::new();
    let mut found = Vec::new();
    let stops = meant.stops();
    // the space bar costs nothing by itself, like any letter
    let space = if meant.to_space.is_some() { -LETTER } else { 0.0 };
    let mut finish = |states: &[State], stop: f32, scale: f32| {
        for state in states.iter().filter(|_| stop > 0.0) {
            let cost = state.cost() + scale + space - stop.ln();
            ends(words, meant, state.node as usize, state.place, cost, &mut |node, taps| {
                found.extend(words.word(node).map(|entry| Match { entry, taps }));
            });
        }
    };
    for (index, chances) in meant.chances().iter().enumerate() {
        finish(&search.states, stops[index], scale);
        reached.clear();
        // most ways lead to something that is too unlikely to look at any closer
        let limit =
            search.states.iter().map(|state| state.after(chances).total()).fold(f32::INFINITY, f32::min) + WORST;
        let mut go_on = |node: usize, here: Option<usize>, extra: f32, chance: f32| {
            children(words, meant, node, here, extra, &mut |child, place, extra| {
                let now = chance * chances[place + 1];
                let state = State { node: child as u32, place, extra, word: words.best(child), now, before: 0.0 };
                if state.total() <= limit {
                    reached.push(state);
                }
            });
        };
        if nothing > 0.0 && meant.from_space.is_none() {
            go_on(ROOT, None, 0.0, nothing);
        }
        for state in &mut search.states {
            go_on(state.node as usize, Some(state.place), state.extra, state.chance());
            *state = state.after(chances);
        }
        if let Some(place) = meant.from_space {
            let (word, now) = (words.best(ROOT), nothing * chances[place + 1]);
            reached.push(State { node: ROOT as u32, place, extra: -LETTER, word, now, before: 0.0 });
        }
        reached.iter().for_each(|&state| search.reach(state));
        nothing *= chances[0];
        let most = search.states.iter().map(State::chance).fold(nothing, f32::max).max(f32::MIN_POSITIVE);
        for state in &mut search.states {
            state.now /= most;
            state.before /= most;
        }
        nothing /= most;
        scale -= most.ln();
        search.prune();
        if let Some(early) = &mut early {
            for state in &search.states {
                ends(words, meant, state.node as usize, state.place, state.cost() + scale, &mut |node, cost| {
                    early.push(End { index, node: node as u32, here: state.place, cost });
                });
            }
        }
    }
    finish(&search.states, stops[stops.len() - 1], scale);
    found
}

/// The whole path, to compare it with ideal ones.
struct Shape {
    points: Vec<Place>,
    keys: Vec<(char, Place)>,
    /// Where it leaves the space bar, and where it gets back there.
    from_space: Option<Place>,
    to_space: Option<Place>,
}

impl Shape {
    fn new(keyboard: &Keyboard, path: &[Point], meant: &Meant) -> Self {
        let place = |x: f32, y: f32| (x / keyboard.key_width, y / keyboard.key_height * ROW);
        let places = path.iter().map(|point| place(point.x, point.y));
        let places: Vec<Place> = places.filter(|place| place.0.is_finite() && place.1.is_finite()).collect();
        let keys = keyboard.keys.iter().map(|&(letter, x, y)| (letter, place(x, y))).collect();
        let from_space = meant.from_space.and_then(|_| places.first().copied());
        let to_space = meant.to_space.and_then(|_| places.last().copied());
        Shape { points: resample(&places, SHAPE_POINTS), keys, from_space, to_space }
    }

    fn find(&self, letter: char) -> Option<Place> {
        self.keys.iter().find(|key| key.0 == letter).map(|key| key.1)
    }

    /// The cost of the average squared distance between the path and the straight lines between the letters of a word,
    /// comparing points that are equally far along both.
    fn cost_of(&self, key: &str) -> f32 {
        let off = |letters: Vec<Place>| {
            let ideal: Vec<Place> = self.from_space.into_iter().chain(letters).chain(self.to_space).collect();
            let ideal = resample(&ideal, self.points.len());
            self.points.iter().zip(&ideal).map(|(&a, &b)| distance(a, b).powi(2)).sum::<f32>() / ideal.len() as f32
        };
        let own =
            off(key.chars().filter_map(|letter| self.find(letter).or_else(|| self.find(plain(letter)))).collect());
        let has_marks = key.chars().any(|letter| plain(letter) != letter && self.find(letter).is_some());
        let plain = || off(key.chars().filter_map(|letter| self.find(plain(letter))).collect());
        OFF_SHAPE * if has_marks { own.min(plain()) } else { own }
    }
}

fn distance(a: Place, b: Place) -> f32 {
    (a.0 - b.0).hypot(a.1 - b.1)
}

fn length(line: &[Place]) -> f32 {
    line.windows(2).map(|pair| distance(pair[0], pair[1])).sum()
}

/// Returns `count` points at equal distances along `line`, with both of its ends.
fn resample(line: &[Place], count: usize) -> Vec<Place> {
    let Some(&last) = line.last() else { return Vec::new() };
    let step = length(line) / (count - 1) as f32;
    let mut points = Vec::with_capacity(count);
    let mut passed = 0.0;
    for pair in line.windows(2) {
        let part = distance(pair[0], pair[1]);
        while points.len() + 1 < count && points.len() as f32 * step < passed + part {
            let share = (points.len() as f32 * step - passed) / part;
            let between = |a: f32, b: f32| a + (b - a) * share;
            points.push((between(pair[0].0, pair[1].0), between(pair[0].1, pair[1].1)));
        }
        passed += part;
    }
    points.resize(count, last);
    points
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resampling_keeps_both_ends_and_equal_steps() {
        let line = [(0.0, 0.0), (1.0, 0.0), (1.0, 0.0), (1.0, 3.0)];
        let points = resample(&line, 5);
        assert_eq!(points, [(0.0, 0.0), (1.0, 0.0), (1.0, 1.0), (1.0, 2.0), (1.0, 3.0)]);
        assert_eq!(resample(&[(2.0, 1.0)], 3), [(2.0, 1.0); 3]);
    }

    #[test]
    fn broken_paths_are_no_words() {
        let words = Words::parse("a\t5\n");
        let keyboard = Keyboard { keys: vec![('a', 5.0, 5.0)], key_width: 10.0, key_height: 10.0 };
        let point = |x: f32| Point { x, y: 5.0, time_ms: 0 };
        for path in [vec![], vec![point(1.0)], vec![point(f32::NAN), point(1.0)], vec![point(0.0), point(1e9)]] {
            assert!(decode(&words, &keyboard, &path).is_empty());
            assert!(decode_pairs(&words, &keyboard, &path).is_empty());
        }
        assert!(decode(&words, &Keyboard::default(), &[point(0.0), point(9.0)]).is_empty());
    }
}
