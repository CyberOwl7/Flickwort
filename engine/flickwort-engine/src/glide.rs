// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that a finger may have drawn by gliding from letter to letter.
//!
//! A small network says for each point of the path how likely it is that each key is meant there, see
//! [`crate::glide_net`]. The search goes along the path and walks down the word list at the same time. For each partial
//! word it adds up how likely all ways are to pass its letters in their order. Partial words are always compared at the
//! same point of the path, so the unlikely ones can be given up early. What is left is compared once more with the whole
//! path, as an ideal line through all the letters.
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

/// The lowest total at the next point, before anything new is reached.
pub(crate) fn best_after(trails: impl Iterator<Item = Trail>, chances: &[f32]) -> f32 {
    trails.map(|trail| trail.after(chances).total()).fold(f32::INFINITY, f32::min)
}

/// Keeps up to `beam` of the states, the ones with the lowest totals, and none that costs `worst` more than the best.
/// `id` decides between equal ones.
pub(crate) fn keep_best<S: Copy, I: Ord>(
    states: &mut Vec<S>,
    worst: f32,
    beam: usize,
    total: impl Fn(&S) -> f32,
    id: impl Fn(&S) -> I,
) {
    let mut totals: Vec<(f32, S)> = states.iter().map(|state| (total(state), *state)).collect();
    let best = totals.iter().map(|state| state.0).fold(f32::INFINITY, f32::min);
    totals.retain(|state| state.0 <= best + worst);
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
pub(crate) fn ways(meant: &Meant, letter: char) -> impl Iterator<Item = (Option<usize>, f32)> {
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
        keep_best(&mut self.states, WORST, BEAM, |state| state.trail.total(), |state| state.node);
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
    for (index, chances) in meant.chances().iter().enumerate() {
        reached.clear();
        // most ways lead to something that is too unlikely to look at any closer
        let limit = best_after(search.states.iter().map(|state| state.trail), chances) + WORST;
        let mut go_on = |node: usize, here: Option<usize>, extra: f32, chance: f32| {
            children(words, meant, node, here, extra, &mut |child, place, extra| {
                let now = chance * chances[place + 1];
                let trail = Trail { place, extra, least: words.best(child), now, before: 0.0 };
                if trail.total() <= limit {
                    reached.push(State { node: child as u32, trail });
                }
            });
        };
        if nothing > 0.0 {
            go_on(ROOT, None, 0.0, nothing);
        }
        for State { node, trail } in &mut search.states {
            go_on(*node as usize, Some(trail.place), trail.extra, trail.chance());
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
                ends(words, meant, *node as usize, trail.place, trail.cost() + scale, &mut |node, cost| {
                    early.push(End { index, node: node as u32, here: trail.place, cost });
                });
            }
        }
    }

    let mut found = Vec::new();
    for State { node, trail } in &search.states {
        ends(words, meant, *node as usize, trail.place, trail.cost() + scale, &mut |node, taps| {
            found.extend(words.word(node).map(|entry| Match { entry, taps }));
        });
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
