// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that a finger may have drawn by gliding from letter to letter.
//!
//! The search follows the path from start to end and walks down the word list at the same time. At every point, each
//! partial word is on its way from one key to the next: the cost grows with the distance to the straight line between
//! the two, with moving in another direction, and with how far from the center each key is passed. Partial words are
//! always compared at the same point of the path, so the unlikely ones can be given up early. What is left is compared
//! once more with the whole path, as an ideal line through all the letters.

use crate::decode::{Match, plain};
use crate::recent::Recent;
use crate::words::{Entry, ROOT, Words};
use crate::{Keyboard, Point};

/// A place on the keyboard. All lengths are in keys: the width of a key across, and [`ROW`] for its height down.
type Place = (f32, f32);

// These numbers were tuned with a few thousand real glides, see `tools/swipes.py`. They are lower than chance alone
// would explain, because the points of a path are not independent of each other.

/// People are more precise up and down than across.
const ROW: f32 = 1.15;
/// The distance between two points that the path is reduced to.
const STEP: f32 = 0.25;
/// Longer paths than this are no words, in steps.
const MOST_STEPS: usize = 600;
/// How far from the center of a key the path passes it, for a letter it was meant for.
const SPREAD: f32 = 0.55;
/// The same where the path starts and ends. People aim well for the first letter.
const SPREAD_AT_START: f32 = 0.19;
const SPREAD_AT_END: f32 = 0.35;
/// The most that missing a key can cost.
const MISSED: f32 = 16.0;
/// A path that passes a key further away than this was not meant for it.
const REACH: f32 = 1.6;
/// The same where the path ends, because many fingers stop early or slip on.
const REACH_AT_END: f32 = 2.8;
/// The cost of a whole key's length at a distance of one key from the line between two letters.
const OFF_LINE: f32 = 1.4;
/// The cost of a whole key's length in the opposite direction.
const WRONG_WAY: f32 = 6.0;
/// The cost of the average distance between the whole path and the ideal one, squared.
const OFF_SHAPE: f32 = 3.4;
/// Leaving out something that has no key, like an apostrophe.
const NO_KEY: f32 = 0.5;

/// A path that costs less than this for the closest word was drawn with care.
const CAREFUL: f32 = 5.0;
/// The most that a careful path can count, compared to others.
const MOST_TRUST: f32 = 1.5;

/// How many partial words to keep at each point.
const BEAM: usize = 1200;
/// Partial words that cost this much more than the best one are given up.
const WORST: f32 = 16.0;
/// How many words to compare with the whole path, and how many points of it.
const MOST_WORDS: usize = 60;
const SHAPE_POINTS: usize = 40;

/// The letter keys in the units used here.
struct Keys(Vec<(char, Place)>);

impl Keys {
    fn new(keyboard: &Keyboard) -> Self {
        let place =
            |&(letter, x, y): &(char, f32, f32)| (letter, (x / keyboard.key_width, y / keyboard.key_height * ROW));
        Keys(keyboard.keys.iter().map(place).collect())
    }

    /// The place of `letter`, or of the plain one if the keyboard has none with its mark.
    fn find(&self, letter: char) -> Option<Place> {
        let find = |letter| self.0.iter().find(|key| key.0 == letter).map(|key| key.1);
        find(letter).or_else(|| find(plain(letter)))
    }
}

/// A partial word whose last letter the path has not reached yet.
#[derive(Clone, Copy)]
struct State {
    /// The lowest cost any word can have that starts this way.
    total: f32,
    /// The cost of the path so far.
    path: f32,
    node: u32,
    from: Place,
    to: Place,
}

/// All partial words at one point of the path.
struct Search<'a, 'k> {
    words: &'a Words,
    keys: &'k Keys,
    states: Vec<State>,
    /// Where to find each node in `states`, plus one. Only right if the state there has that node.
    slots: Vec<u32>,
    /// The words that end here.
    ended: Vec<Match<'a>>,
}

impl Search<'_, '_> {
    /// Goes on from `node`, whose letter is at `here`, which the path has just reached.
    fn reach(&mut self, node: usize, here: Place, path: f32, is_end: bool) {
        if is_end && let Some(entry) = self.words.word(node) {
            self.ended.push(Match { entry, taps: path });
        }
        let words = self.words;
        for (child, letter) in words.children(node) {
            match self.keys.find(letter) {
                // the same key twice looks like once
                Some(to) if to == here => self.reach(child, here, path, is_end),
                Some(to) if !is_end => self.head_for(child, here, to, path),
                None if letter == '\'' => self.reach(child, here, path + NO_KEY, is_end),
                _ => {}
            }
        }
    }

    fn head_for(&mut self, node: usize, from: Place, to: Place, path: f32) {
        let state = State { total: path + self.words.best(node), path, node: node as u32, from, to };
        let slot = self.slots[node] as usize;
        match slot.checked_sub(1).and_then(|slot| self.states.get_mut(slot)).filter(|old| old.node == state.node) {
            Some(old) if old.path <= path => {}
            Some(old) => *old = state,
            None => {
                self.states.push(state);
                self.slots[node] = self.states.len() as u32;
            }
        }
    }

    fn prune(&mut self) {
        let best = self.states.iter().map(|state| state.total).fold(f32::INFINITY, f32::min);
        self.states.retain(|state| state.total <= best + WORST);
        if self.states.len() > BEAM {
            self.states.select_nth_unstable_by(BEAM, |a, b| a.total.total_cmp(&b.total).then(a.node.cmp(&b.node)));
            self.states.truncate(BEAM);
        }
        for (index, state) in self.states.iter().enumerate() {
            self.slots[state.node as usize] = index as u32 + 1;
        }
    }
}

/// The latest glides with their keyboards and what they can mean: the number of each word and what the path costs.
pub(crate) type RecentGlides = Recent<(Vec<Point>, Keyboard), Vec<(u32, f32)>, 8>;

/// Returns words for `path`, in no useful order.
pub(crate) fn decode<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Match<'a>> {
    let found = words.recent_glides.answer((path.to_vec(), keyboard.clone()), |(path, keyboard)| {
        search(words, keyboard, path).into_iter().map(|found| (found.entry.number, found.taps)).collect()
    });
    found.into_iter().map(|(number, taps)| Match { entry: words.entry(number as usize), taps }).collect()
}

/// How much a path counts, by what it costs for the closest word. Who draws "loser" exactly does not mean "lower",
/// although that is far more common, but in a hasty path the difference says little.
pub(crate) fn trust(closest: f32) -> f32 {
    (CAREFUL / closest.max(f32::MIN_POSITIVE)).sqrt().clamp(1.0, MOST_TRUST)
}

fn search<'a>(words: &'a Words, keyboard: &Keyboard, path: &[Point]) -> Vec<Match<'a>> {
    let keys = Keys::new(keyboard);
    let places = path.iter().map(|point| (point.x / keyboard.key_width, point.y / keyboard.key_height * ROW));
    let places: Vec<Place> = places.filter(|place| place.0.is_finite() && place.1.is_finite()).collect();
    let steps = (length(&places) / STEP).ceil() as usize;
    if words.is_empty() || steps == 0 || steps > MOST_STEPS {
        return Vec::new();
    }
    let points = resample(&places, steps + 1);
    let step = length(&places) / steps as f32;

    let mut search =
        Search { words, keys: &keys, states: Vec::new(), slots: vec![0; words.node_count()], ended: Vec::new() };
    for (node, letter) in words.children(ROOT) {
        let Some(place) = keys.find(letter) else { continue };
        let distance = distance(points[0], place);
        if distance <= REACH {
            search.reach(node, place, miss(distance, SPREAD_AT_START), false);
        }
    }
    search.prune();
    for index in 1..points.len() {
        let is_end = index + 1 == points.len();
        let (before, point) = (points[index - 1], points[index]);
        let direction = (point.0 - before.0, point.1 - before.1);
        let (spread, reach) = if is_end { (SPREAD_AT_END, REACH_AT_END) } else { (SPREAD, REACH) };
        for slot in 0..search.states.len() {
            let state = &mut search.states[slot];
            state.path += step * travel(point, direction, state.from, state.to);
            let State { path, node, .. } = *state;
            state.total = path + words.best(node as usize);
        }
        search.prune();
        // new states come behind the ones of this point, and must not be advanced twice
        for slot in 0..search.states.len() {
            let State { path, node, to, .. } = search.states[slot];
            let distance = distance(point, to);
            if distance <= reach {
                search.reach(node as usize, to, path + miss(distance, spread), is_end);
            }
        }
    }

    let mut found = search.ended;
    found.sort_by(|a, b| a.entry.key.cmp(b.entry.key).then(a.taps.total_cmp(&b.taps)));
    found.dedup_by(|a, b| a.entry.key == b.entry.key);
    found.sort_by(|a, b| (a.taps + a.entry.cost).total_cmp(&(b.taps + b.entry.cost)));
    found.truncate(MOST_WORDS);
    let shape = resample(&places, SHAPE_POINTS);
    for word in &mut found {
        word.taps += OFF_SHAPE * off_shape(&shape, &keys, &word.entry);
    }
    found
}

/// The cost of passing a key at this distance from its center.
fn miss(distance: f32, spread: f32) -> f32 {
    let cost = square(distance / spread) / 2.0;
    cost / (1.0 + cost / MISSED)
}

/// The cost per key's length of being at `point` and moving in `direction` on the way between two keys.
fn travel(point: Place, direction: Place, from: Place, to: Place) -> f32 {
    let line = (to.0 - from.0, to.1 - from.1);
    let offset = (point.0 - from.0, point.1 - from.1);
    let line_length = line.0.hypot(line.1);
    let along = ((offset.0 * line.0 + offset.1 * line.1) / square(line_length)).clamp(0.0, 1.0);
    let off = square(offset.0 - along * line.0) + square(offset.1 - along * line.1);
    let moved = direction.0.hypot(direction.1).max(1e-6);
    let cosine = (direction.0 * line.0 + direction.1 * line.1) / (line_length * moved);
    OFF_LINE * off + WRONG_WAY * (1.0 - cosine) / 2.0
}

/// The average squared distance between the path and the straight lines between the letters of a word, comparing
/// points that are equally far along both.
fn off_shape(shape: &[Place], keys: &Keys, entry: &Entry) -> f32 {
    let ideal: Vec<Place> = entry.key.chars().filter_map(|letter| keys.find(letter)).collect();
    let ideal = resample(&ideal, shape.len());
    shape.iter().zip(&ideal).map(|(&a, &b)| square(distance(a, b))).sum::<f32>() / shape.len() as f32
}

fn square(value: f32) -> f32 {
    value * value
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
        }
        assert!(decode(&words, &Keyboard::default(), &[point(0.0), point(9.0)]).is_empty());
    }
}
