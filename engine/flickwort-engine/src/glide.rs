// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that a finger may have drawn by gliding from letter to letter.
//!
//! A small network says for each point of the path how likely it is that each key is meant there, see
//! [`crate::glide_net`]. The search goes along the path and walks down the word list at the same time. For each partial
//! word it adds up how likely all ways are to pass its letters in their order. Partial words are always compared at the
//! same point of the path, so the unlikely ones can be given up early. What is left is compared once more with the whole
//! path, as an ideal line through all the letters.
//!
//! If no word is close to the path, it may mean two that are written as one, see [`crate::joined`], or one that no list has,
//! see [`crate::spell`].

use crate::decode::{Match, plain};
use crate::glide_net::Meant;
use crate::joined::{self, End, Pair};
use crate::map::{Map, Step};
use crate::recent::Recent;
use crate::spell::{self, Spelled};
use crate::words::Words;
use crate::{Keyboard, Point};

/// A place on the keyboard, in keys: the width of a key across, and [`ROW`] for its height down.
type Place = (f32, f32);

// These numbers were tuned with a few thousand real glides, see `tools/swipes.py`.

/// What it costs for each letter that a word has less than the path seems to have, and saves for each one more. All ways
/// to pass many letters are less likely together than those to pass a few, even if the many were meant.
pub(crate) const LETTER: f32 = 4.0;
/// The cost of the average distance between the whole path and the ideal one, squared.
const OFF_SHAPE: f32 = 0.45;
/// People are more precise up and down than across.
const ROW: f32 = 1.15;

/// A path that costs less than this for a word is not taken for two of them, or for one that no list has.
const CLOSE: f32 = 5.0;

/// How many partial words to keep at each point.
const BEAM: usize = 300;
/// Partial words that cost this much more than the best one are given up.
const WORST: f32 = 14.0;
/// How many words to compare with the whole path, and how many points of it.
const MOST_WORDS: usize = 60;
const SHAPE_POINTS: usize = 40;

/// The latest glides with their keyboards.
pub(crate) type Glide = (Vec<Point>, Keyboard);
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

/// Returns what `path` spells if no list has the word, best first.
pub(crate) fn spell(words: &Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Spelled> {
    let Some(meant) = Meant::new(keyboard, path) else { return Vec::new() };
    let (letters, shape) = (LETTER * meant.count(), Shape::new(keyboard, path));
    let mut spelled = spell::spell(&words.spelling, &meant);
    for word in &mut spelled {
        word.taps += letters + shape.cost_of(&word.key);
    }
    spelled
}

/// Whether a path that costs this much for the closest word may mean something else than a listed word.
pub(crate) fn may_be_unlisted(closest: f32) -> bool {
    closest > CLOSE
}

fn search<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Match<'a>> {
    let Some(meant) = Meant::new(keyboard, path) else { return Vec::new() };
    let mut found = follow(words, &meant, None);
    found.sort_by(|a, b| a.entry.number.cmp(&b.entry.number).then(a.taps.total_cmp(&b.taps)));
    found.dedup_by_key(|found| found.entry.number);
    found.sort_by(|a, b| (a.taps + a.entry.cost).total_cmp(&(b.taps + b.entry.cost)));
    found.truncate(MOST_WORDS);
    let (letters, shape) = (LETTER * meant.count(), Shape::new(keyboard, path));
    for word in &mut found {
        word.taps += letters + shape.cost_of(word.entry.key);
    }
    found
}

fn search_pairs<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Pair<'a>> {
    let Some(meant) = Meant::new(keyboard, path) else { return Vec::new() };
    let mut ends = Vec::new();
    follow(words, &meant, Some(&mut ends));
    let mut pairs = joined::search(words, &meant, &ends);
    let (letters, shape) = (LETTER * meant.count(), Shape::new(keyboard, path));
    for pair in &mut pairs {
        pair.taps += letters + shape.cost_of(&pair.key());
    }
    pairs
}

/// What the path up to a point says about something partial whose last letter it has reached.
#[derive(Clone, Copy)]
pub(crate) struct Trail {
    /// The place of the last letter, as [`Meant`] counts them.
    pub place: usize,
    /// What the letters cost by themselves.
    pub extra: f32,
    /// The lowest cost of anything that starts this way, whatever the path is.
    pub least: f32,
    /// How likely the path up to here is if this letter is meant at this point, and if it was meant before.
    pub now: f32,
    pub before: f32,
}

impl Trail {
    pub fn chance(&self) -> f32 {
        self.now + self.before
    }

    pub fn cost(&self) -> f32 {
        self.extra + cost_of(self.chance())
    }

    /// The lowest cost of anything that starts this way, with the path.
    pub fn total(&self) -> f32 {
        self.cost() + self.least
    }

    /// Whether the total is not above `limit`.
    pub fn is_within(&self, limit: f32) -> bool {
        // most are far above it, and their logarithm is not needed for that
        let roughly = self.extra - most_log(self.chance()) + self.least;
        roughly <= limit + ROUGHNESS && self.total() <= limit
    }

    /// The same at the next point.
    pub fn after(self, chances: &[f32]) -> Self {
        Trail { now: self.now * chances[self.place + 1], before: self.chance() * chances[0], ..self }
    }

    /// Makes the chances larger, see `scale` in [`follow`].
    pub fn divide(&mut self, most: f32) {
        self.now /= most;
        self.before /= most;
    }
}

pub(crate) fn cost_of(chance: f32) -> f32 {
    -chance.max(f32::MIN_POSITIVE).ln()
}

/// A number that is never below the logarithm of `chance`, and at most 0.06 above it. It takes the number as it is
/// stored, which is a power of two and how far it is on the way to the next one.
fn most_log(chance: f32) -> f32 {
    const STEPS: f32 = (1 << 23) as f32;
    /// How far a logarithm to the base of two can be above the straight line between two powers.
    const BEND: f32 = 0.0861;
    (chance.max(f32::MIN_POSITIVE).to_bits() as f32 / STEPS - 127.0 + BEND) * std::f32::consts::LN_2
}

/// More than the rounding in [`Trail::is_within`] can change.
const ROUGHNESS: f32 = 0.01;

/// The lowest of all totals.
pub(crate) fn best_of(trails: impl Iterator<Item = Trail>) -> f32 {
    trails.fold(f32::INFINITY, |best, trail| if trail.is_within(best) { trail.total() } else { best })
}

/// The lowest total at the next point, before anything new is reached.
pub(crate) fn best_after(trails: impl Iterator<Item = Trail>, chances: &[f32]) -> f32 {
    best_of(trails.map(|trail| trail.after(chances)))
}

/// Keeps up to `beam` of the states, the ones with the lowest totals of their `trail`, and none that costs `worst` more
/// than the best. `id` decides between equal ones.
pub(crate) fn keep_best<S: Copy, I: Ord>(
    states: &mut Vec<S>,
    worst: f32,
    beam: usize,
    trail: impl Fn(&S) -> Trail,
    id: impl Fn(&S) -> I,
) {
    let limit = best_of(states.iter().map(&trail)) + worst;
    let good = states.iter().filter(|state| trail(state).is_within(limit));
    let mut totals: Vec<(f32, S)> = good.map(|state| (trail(state).total(), *state)).collect();
    if totals.len() > beam {
        totals.select_nth_unstable_by(beam, |a, b| a.0.total_cmp(&b.0).then_with(|| id(&a.1).cmp(&id(&b.1))));
        totals.truncate(beam);
    }
    states.clear();
    states.extend(totals.into_iter().map(|state| state.1));
}

/// A partial word.
#[derive(Clone, Copy)]
struct State {
    node: u32,
    trail: Trail,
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
            Some(old) if old.trail.place == new.trail.place => old.trail.now += new.trail.now,
            // the same letter on another key: only the likelier one goes on
            Some(old) if old.trail.cost() <= new.trail.cost() => {}
            Some(old) => *old = new,
            None => {
                self.states.push(new);
                self.slots[new.node as usize] = self.states.len() as u32;
            }
        }
    }

    fn prune(&mut self) {
        keep_best(&mut self.states, WORST, BEAM, |state| state.trail, |state| state.node);
        for (index, state) in self.states.iter().enumerate() {
            self.slots[state.node as usize] = index as u32 + 1;
        }
    }
}

/// Goes along the path and returns the words that end with it. The ones that could end before go to `early`.
fn follow<'a>(words: &'a Words, meant: &Meant, mut early: Option<&mut Vec<End>>) -> Vec<Match<'a>> {
    let mut map = Map::new(words, meant);
    let beginnings = map.beginnings();
    let mut search = Search { states: Vec::new(), slots: vec![0; words.node_count()] };
    // how likely it is that no letter was meant so far
    let mut nothing = 1.0;
    // the chances are divided by the greatest one again and again, or they would become too small. This makes up for it.
    let mut scale = 0.0;
    let mut reached: Vec<State> = Vec::new();
    for (index, chances) in meant.chances().iter().enumerate() {
        reached.clear();
        // most ways lead to something that is too unlikely to look at any closer
        let limit = best_after(search.states.iter().map(|state| state.trail), chances) + WORST;
        let mut go_on = |steps: &[Step], extra: f32, chance: f32| {
            for step in steps {
                let now = chance * chances[step.place + 1];
                let trail = Trail { place: step.place, extra: extra + step.extra, least: step.best, now, before: 0.0 };
                if trail.is_within(limit) {
                    reached.push(State { node: step.node as u32, trail });
                }
            }
        };
        if nothing > 0.0 {
            go_on(&beginnings, 0.0, nothing);
        }
        for State { node, trail } in &mut search.states {
            go_on(&map.onward(*node as usize, trail.place).steps, trail.extra, trail.chance());
            *trail = trail.after(chances);
        }
        reached.iter().for_each(|&state| search.reach(state));
        nothing *= chances[0];
        let most =
            search.states.iter().map(|state| state.trail.chance()).fold(nothing, f32::max).max(f32::MIN_POSITIVE);
        search.states.iter_mut().for_each(|state| state.trail.divide(most));
        nothing /= most;
        scale -= most.ln();
        search.prune();
        if let Some(early) = &mut early {
            for State { node, trail } in &search.states {
                let cost = trail.cost() + scale;
                let ends = map.onward(*node as usize, trail.place).ends.iter();
                early.extend(ends.map(|&(node, extra)| End {
                    index,
                    node: node as u32,
                    here: trail.place,
                    cost: cost + extra,
                }));
            }
        }
    }

    let mut found = Vec::new();
    for State { node, trail } in &search.states {
        let cost = trail.cost() + scale;
        let ends = map.onward(*node as usize, trail.place).ends.iter();
        found.extend(ends.filter_map(|&(node, extra)| Some(Match { entry: words.word(node)?, taps: cost + extra })));
    }
    found
}

/// The whole path, to compare it with ideal ones.
struct Shape {
    points: Vec<Place>,
    keys: Vec<(char, Place)>,
}

impl Shape {
    fn new(keyboard: &Keyboard, path: &[Point]) -> Self {
        let place = |x: f32, y: f32| (x / keyboard.key_width, y / keyboard.key_height * ROW);
        let places = path.iter().map(|point| place(point.x, point.y));
        let places: Vec<Place> = places.filter(|place| place.0.is_finite() && place.1.is_finite()).collect();
        let keys = keyboard.keys.iter().map(|&(letter, x, y)| (letter, place(x, y))).collect();
        Shape { points: resample(&places, SHAPE_POINTS), keys }
    }

    fn find(&self, letter: char) -> Option<Place> {
        self.keys.iter().find(|key| key.0 == letter).map(|key| key.1)
    }

    /// The cost of the average squared distance between the path and the straight lines between the letters of a word,
    /// comparing points that are equally far along both.
    fn cost_of(&self, key: &str) -> f32 {
        let off = |ideal: Vec<Place>| {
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
