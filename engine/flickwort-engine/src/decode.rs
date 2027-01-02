// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words that explain a series of taps best.
//!
//! The search walks down the word list one tap at a time and keeps the best partial words. Besides hitting a key
//! next to the right one, people leave letters out, type some twice, swap them, or don't know the spelling. Each of
//! these has a cost: the negative logarithm of about how often it happens.

use std::collections::BinaryHeap;

use crate::recent::Recent;
use crate::words::{COST_PER_MISSING_LETTER, Entry, ROOT, Words};
use crate::{Keyboard, Touch, text};

/// How far taps land from the center of the key they were meant for, as a share of the key's size. With this, about
/// 1 in 25 taps hits another key, as measured for Gboard in https://arxiv.org/abs/2410.02264.
const SPREAD_X: f32 = 0.25;
const SPREAD_Y: f32 = 0.24;
/// Letters further away from the tap than this, in key sizes, were not meant for it.
const REACH: f32 = 1.6;
/// Typing any other letter, by mistake or because of not knowing better.
const WRONG_LETTER: f32 = 9.5;
/// Mixing up letters that often sound the same.
const SIMILAR_LETTER: f32 = 8.5;
/// The same for letters that always sound the same in the language, like "b" and "v" in Spanish.
const ALIKE_LETTER: f32 = 6.0;
/// Typing the plain letter for one with a mark, like "a" for "ä".
const PLAIN_LETTER: f32 = 1.0;
/// The same on a keyboard that has the letter with the mark.
const FORGOTTEN_MARK: f32 = 3.0;
/// Picking the wrong mark for a letter, like "è" for "é".
const OTHER_MARK: f32 = 5.0;
/// Typing a letter with a mark for the plain one, or by accident. Those that have no key take a while to type.
const PICKED_MARK: f32 = 20.0;
/// Typing "ss" for "ß" or the other way around, as in Switzerland or before 1996.
const SHARP_S: f32 = 1.0;
const MISSING_LETTER: f32 = 5.0;
/// Leaving out a letter that nobody hears, like "h" in Spanish.
const SILENT_LETTER: f32 = 3.0;
/// Typing only one of two equal letters.
const MISSING_DOUBLE: f32 = 4.5;
/// Leaving out an apostrophe, as in "dont".
const MISSING_APOSTROPHE: f32 = 0.5;
const EXTRA_LETTER: f32 = 10.0;
/// Hitting a key next to the previous or the next one as well.
const EXTRA_NEIGHBOR: f32 = 7.5;
/// Typing a letter twice.
const EXTRA_DOUBLE: f32 = 5.0;
const SWAPPED_LETTERS: f32 = 6.0;
/// Mistakes are rarer in the first letter.
const FIRST_LETTER: f32 = 1.0;
/// Leaving out the space between two words.
const MISSING_SPACE: f32 = 8.0;
/// The lowest cost of hitting a letter instead of the space bar.
const LETTER_FOR_SPACE: f32 = 4.0;
/// Typing a digit on purpose in the middle of letters.
const DIGIT: f32 = 6.0;

/// How many partial words to keep after each tap.
const BEAM: usize = 250;
/// Partial words that cost this much more than the best one are given up.
const WORST: f32 = 18.0;
/// The same for what [`cost_of_start`] finds.
const WORST_START: f32 = 8.0;
/// How many whole words and how many longer ones to return.
const MOST_WHOLE: usize = 60;
const MOST_LONGER: usize = 24;
/// The same for two words without a space, and how many first words to try for each place where the second can start.
const MOST_SPLITS: usize = 16;
/// Looking for words without a space takes long, so it is only done if one word costs this much more than what was typed.
const NO_WORD: f32 = 3.5;
const SPLIT_BEAM: usize = 80;
const MOST_FIRST: usize = 3;

/// A word that explains the taps or the glide.
#[derive(Clone, Copy)]
pub(crate) struct Match<'a> {
    pub entry: Entry<'a>,
    /// What the taps cost if this word was meant.
    pub taps: f32,
}

/// The latest series of taps and what they can mean: the number of each word and what its taps cost, first the whole ones
/// and then the longer ones. There is room for the last words with all taps in between.
pub(crate) type RecentTaps = Recent<Vec<Tap>, [Vec<(u32, f32)>; 2], 32>;

/// The words for a series of taps, in no useful order.
#[derive(Default)]
pub(crate) struct Matches<'a> {
    /// Words that all the taps were meant for.
    pub whole: Vec<Match<'a>>,
    /// Words that need more letters.
    pub longer: Vec<Match<'a>>,
}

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
    /// The tap that the word starts with.
    start: usize,
}

impl State {
    /// Where a word starts, after what costs `total`.
    fn root(start: usize, total: f32) -> Self {
        State { total, taps: total, node: ROOT, complete: false, start }
    }
}

impl Ord for State {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        // the node makes the order of equally good words stable
        other.total.total_cmp(&self.total).then(other.node.cmp(&self.node)).then(self.complete.cmp(&other.complete))
    }
}

impl PartialOrd for State {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

impl PartialEq for State {
    fn eq(&self, other: &Self) -> bool {
        self.cmp(other).is_eq()
    }
}

impl Eq for State {}

/// What a tap can mean.
#[derive(Clone, PartialEq)]
pub(crate) struct Tap {
    /// The letter the keyboard typed, in lowercase.
    pub typed: char,
    /// The cost of having meant the letter that was typed.
    pub cost: f32,
    /// The costs of the letters around it.
    near: Vec<(char, f32)>,
    /// The cost of having meant the space bar, for the lowest row of letters.
    space: Option<f32>,
    /// The letters with a mark that have their own keys.
    marked: Vec<char>,
    /// Whether the letter has no key, so that it was picked from those behind another one.
    is_picked: bool,
}

impl Tap {
    pub fn new(keyboard: &Keyboard, touch: &Touch) -> Self {
        let typed = text::without_dots(touch.typed.to_lowercase().next().unwrap_or(touch.typed));
        let marked = keyboard.keys.iter().map(|key| key.0).filter(|&letter| plain(letter) != letter).collect();
        let mut tap = Tap { typed, cost: 0.0, near: Vec::new(), space: None, marked, is_picked: false };
        let Some(&(_, own_x, own_y)) = keyboard.keys.iter().find(|key| key.0 == typed) else {
            tap.is_picked = typed.is_alphabetic() && !keyboard.keys.is_empty();
            return tap;
        };
        let distance = |x: f32, y: f32| ((touch.x - x) / keyboard.key_width, (touch.y - y) / keyboard.key_height);
        let cost = |(dx, dy): (f32, f32)| ((dx / SPREAD_X).powi(2) + (dy / SPREAD_Y).powi(2)) / 2.0;
        let (dx, dy) = distance(own_x, own_y);
        let is_near = dx.hypot(dy) <= REACH; // false for taps that are not a number
        if typed.is_ascii_digit() {
            tap.cost = DIGIT;
        }
        if !is_near {
            // from another page or a long press: the position says nothing about the letters around it
            return tap;
        }
        tap.cost += cost((dx, dy));
        for &(letter, x, y) in &keyboard.keys {
            let (dx, dy) = distance(x, y);
            if letter != typed && letter.is_alphabetic() && dx.hypot(dy) <= REACH {
                tap.near.push((letter, cost((dx, dy))));
            }
        }
        let lowest = keyboard.lowest();
        if own_y == lowest {
            let below = (lowest + keyboard.key_height - touch.y) / keyboard.key_height;
            tap.space = Some(cost((0.0, below)).max(LETTER_FOR_SPACE));
        }
        tap
    }

    /// A tap on the space bar, below the letters.
    pub fn space(keyboard: &Keyboard, touch: &Touch) -> Self {
        let lowest = keyboard.lowest();
        let cost = |dx: f32, dy: f32| ((dx / SPREAD_X).powi(2) + (dy / SPREAD_Y).powi(2)) / 2.0;
        let down = |y: f32| (touch.y - y) / keyboard.key_height;
        let mut near = Vec::new();
        for &(letter, x, y) in keyboard.keys.iter().filter(|key| key.2 == lowest) {
            let (dx, dy) = ((touch.x - x) / keyboard.key_width, down(y));
            if dx.hypot(dy) <= REACH {
                near.push((letter, cost(dx, dy)));
            }
        }
        let own = down(lowest + keyboard.key_height);
        let own = if own.is_finite() { cost(0.0, own) } else { 0.0 };
        Tap { typed: ' ', cost: own, near, space: None, marked: Vec::new(), is_picked: false }
    }

    /// The cost of having meant `letter`.
    fn cost_of(&self, letter: char) -> f32 {
        if letter == self.typed {
            return self.cost;
        }
        if self.is_picked {
            return self.cost_of_picked(letter);
        }
        let near = self.near.iter().find(|near| near.0 == letter).map_or(WRONG_LETTER, |near| near.1);
        let other = if plain(letter) == self.typed {
            if self.marked.contains(&letter) { FORGOTTEN_MARK } else { PLAIN_LETTER }
        } else if are_similar(letter, self.typed) {
            SIMILAR_LETTER
        } else {
            WRONG_LETTER
        };
        near.min(other)
    }

    /// The same if the user went out of their way to type this letter: the mark can be wrong, but some mark was meant.
    fn cost_of_picked(&self, letter: char) -> f32 {
        let (plain_letter, plain_typed) = (plain(letter), plain(self.typed));
        if plain_letter == plain_typed && letter != plain_letter && !self.marked.contains(&letter) {
            OTHER_MARK
        } else if are_similar(plain_letter, plain_typed) {
            SIMILAR_LETTER // not knowing better, as in "besprächung"
        } else {
            PICKED_MARK
        }
    }

    fn is_near(&self, letter: char) -> bool {
        self.near.iter().any(|near| near.0 == letter && near.1 < WRONG_LETTER)
    }
}

/// Whether the two letters often sound the same.
fn are_similar(one: char, other: char) -> bool {
    matches!(
        (one.min(other), one.max(other)),
        ('a', 'e' | 'o' | 'u')
            | ('c', 'k' | 's')
            | ('d', 't')
            | ('e', 'i' | 'u' | 'y')
            | ('f', 'v')
            | ('i', 'y')
            | ('m', 'n')
            | ('o', 'u')
            | ('s', 'z')
    )
}

/// The letter without its mark, or what is typed for it on a keyboard that lacks it.
pub(crate) fn plain(letter: char) -> char {
    match letter {
        'ä' | 'à' | 'á' | 'â' | 'å' | 'ã' | 'ā' | 'ă' | 'ą' | 'æ' => 'a',
        'ç' | 'ć' | 'č' => 'c',
        'đ' | 'ď' | 'ð' => 'd',
        'é' | 'è' | 'ê' | 'ë' | 'ē' | 'ė' | 'ę' | 'ě' => 'e',
        'ğ' => 'g',
        'í' | 'ì' | 'î' | 'ï' | 'ī' | 'ı' => 'i',
        'ł' => 'l',
        'ñ' | 'ń' | 'ň' => 'n',
        'ö' | 'ó' | 'ò' | 'ô' | 'õ' | 'ø' | 'ō' | 'ő' | 'œ' => 'o',
        'ř' => 'r',
        'ß' | 'ś' | 'š' | 'ş' | 'ș' => 's',
        'ţ' | 'ț' | 'ť' | 'þ' => 't',
        'ü' | 'ú' | 'ù' | 'û' | 'ū' | 'ů' | 'ű' => 'u',
        'ý' | 'ÿ' => 'y',
        'ž' | 'ź' | 'ż' => 'z',
        'ъ' => 'ь',
        _ => letter,
    }
}

/// Whether `typed` is `key` without some of its marks, because `keyboard` has no keys for them, like "fur" for "für". For
/// "ß" that can be "s" or "ss".
pub(crate) fn lacks_marks(keyboard: &Keyboard, typed: &str, key: &str) -> bool {
    let is_lost = |letter: char| plain(letter) != letter && keyboard.keys.iter().all(|key| key.0 != letter);
    let mut rest = typed.chars().peekable();
    let mut lost = false;
    for letter in key.chars() {
        let Some(typed) = rest.next() else { return false };
        if typed == letter {
            continue;
        }
        if typed != plain(letter) || !is_lost(letter) {
            return false;
        }
        lost = true;
        if letter == 'ß' {
            rest.next_if_eq(&'s');
        }
    }
    lost && rest.next().is_none()
}

/// What the taps cost if they are the first letters of `key` and more are missing. That is `None` if they are something
/// else. It only allows for keys that were missed and apostrophes that were left out, but is much faster than a search.
pub(crate) fn cost_of_start(taps: &[Tap], key: &str) -> Option<f32> {
    let mut letters = key.chars();
    let mut cost = 0.0;
    for (index, tap) in taps.iter().enumerate() {
        let mut letter = letters.next()?;
        if letter == '\'' && tap.typed != '\'' {
            cost += MISSING_APOSTROPHE;
            letter = letters.next()?;
        }
        cost += tap.cost_of(letter);
        if index == 0 && letter != tap.typed {
            cost += FIRST_LETTER;
        }
        if cost > WORST_START {
            return None;
        }
    }
    let missing = letters.count();
    (missing > 0).then_some(cost + missing as f32 * COST_PER_MISSING_LETTER)
}

pub(crate) fn decode<'a>(words: &'a Words, taps: &[Tap]) -> Matches<'a> {
    if taps.is_empty() || words.is_empty() {
        return Matches::default();
    }
    let store = |found: Vec<Match>| found.into_iter().map(|found| (found.entry.number, found.taps)).collect();
    let [whole, longer] = words.recent_taps.answer(taps.to_vec(), |taps| {
        let states = search(words, taps, vec![State::root(0, 0.0)], BEAM).pop().unwrap_or_default();
        [store(whole(words, &states)), store(longer(words, states))]
    });
    let load = |found: Vec<(u32, f32)>| {
        found.into_iter().map(|(number, taps)| Match { entry: words.entry(number as usize), taps }).collect()
    };
    Matches { whole: load(whole), longer: load(longer) }
}

/// Finds the partial words that explain the first taps, for each number of taps up to all of them.
///
/// `starts` are where the words can start. Of the words that start in different places, all are kept apart.
fn search(words: &Words, taps: &[Tap], starts: Vec<State>, beam: usize) -> Vec<Vec<State>> {
    // layers[i] holds the partial words that explain the first i taps
    let mut layers: Vec<Vec<State>> = vec![Vec::new(); taps.len() + 2];
    starts.into_iter().for_each(|state| layers[state.start].push(state));
    for index in 0..taps.len() {
        layers[index] = prune(std::mem::take(&mut layers[index]), words, index, beam);
        let (done, ahead) = layers.split_at_mut(index + 1);
        for state in &done[index] {
            advance(words, state, index, taps, ahead);
        }
    }
    layers.truncate(taps.len() + 1);
    layers[taps.len()] = prune(std::mem::take(&mut layers[taps.len()]), words, taps.len(), beam);
    layers
}

/// The words that end in one of `states`, the likeliest first.
fn whole<'a>(words: &'a Words, states: &[State]) -> Vec<Match<'a>> {
    let mut whole: Vec<Match> = states
        .iter()
        .filter_map(|state| words.word(state.node).map(|entry| Match { entry, taps: state.taps }))
        .collect();
    whole.sort_by(|a, b| (a.taps + a.entry.cost).total_cmp(&(b.taps + b.entry.cost)));
    whole.truncate(MOST_WHOLE);
    whole
}

/// Adds the letters that were left out here, then keeps the best states, each word start only once.
fn prune(mut states: Vec<State>, words: &Words, index: usize, beam: usize) -> Vec<State> {
    let keep_best = |states: &mut Vec<State>| {
        // before they are sorted, because most of them go
        let best = states.iter().map(|state| state.total).fold(f32::INFINITY, f32::min);
        states.retain(|state| state.total <= best + WORST);
        states.sort_unstable_by(|a, b| (a.start, a.node).cmp(&(b.start, b.node)).then(a.taps.total_cmp(&b.taps)));
        states.dedup_by_key(|state| (state.start, state.node));
        if states.len() > beam {
            states.select_nth_unstable_by(beam, |a, b| b.cmp(a));
            states.truncate(beam);
        }
    };
    keep_best(&mut states);
    let mut added = Vec::new();
    for state in &states {
        for (child, letter) in words.children(state.node) {
            let cost = if letter == '\'' {
                MISSING_APOSTROPHE
            } else if words.is_silent(letter) {
                SILENT_LETTER
            } else if state.node != ROOT && words.letter(state.node) == letter {
                MISSING_DOUBLE
            } else if index == state.start {
                MISSING_LETTER + FIRST_LETTER
            } else {
                MISSING_LETTER
            };
            let taps = state.taps + cost;
            added.push(State { total: taps + words.best(child), taps, node: child, ..*state });
        }
    }
    states.append(&mut added);
    keep_best(&mut states);
    states
}

/// Adds every way to go on from `state` with the tap at `index`. The first of `layers` is for the tap after that.
fn advance(words: &Words, state: &State, index: usize, taps: &[Tap], layers: &mut [Vec<State>]) {
    let tap = &taps[index];
    let first = if index == state.start { FIRST_LETTER } else { 0.0 };
    for (child, letter) in words.children(state.node) {
        let sounds_alike = !tap.is_picked && words.are_alike(letter, tap.typed);
        let cost = tap.cost_of(letter).min(if sounds_alike { ALIKE_LETTER } else { f32::INFINITY });
        let cost = if letter == tap.typed { cost } else { cost + first };
        let taps_cost = state.taps + cost;
        layers[0].push(State { total: taps_cost + words.best(child), taps: taps_cost, node: child, ..*state });
        if let Some(next) = taps.get(index + 1)
            && letter == next.typed
            && letter != tap.typed
            && let Some(grandchild) = words.child(child, tap.typed)
        {
            let taps_cost = state.taps + SWAPPED_LETTERS + first;
            let total = taps_cost + words.best(grandchild);
            layers[1].push(State { total, taps: taps_cost, node: grandchild, ..*state });
        }
        let next_is_s = taps.get(index + 1).is_some_and(|next| next.typed == 's');
        let sharp_s = match (tap.typed, letter) {
            ('ß', 's') => words.child(child, 's').map(|double| (0, double)),
            ('s', 'ß') if next_is_s => Some((1, child)),
            _ => None,
        };
        if let Some((end, node)) = sharp_s {
            let taps_cost = state.taps + SHARP_S;
            layers[end].push(State { total: taps_cost + words.best(node), taps: taps_cost, node, ..*state });
        }
    }
    if tap.typed.is_ascii_digit() {
        return; // a letter was meant, or the digit was: "5pm" is not "pm"
    }
    let beside = |other: Option<&Tap>| other.is_some_and(|other| tap.is_near(other.typed));
    let previous = index.checked_sub(1).map(|index| &taps[index]);
    let cost = if tap.is_picked {
        PICKED_MARK
    } else if previous.is_some_and(|previous| previous.typed == tap.typed) {
        EXTRA_DOUBLE
    } else if beside(previous) || beside(taps.get(index + 1)) {
        EXTRA_NEIGHBOR + first
    } else {
        EXTRA_LETTER + first
    };
    layers[0].push(State { total: state.total + cost, taps: state.taps + cost, ..*state });
}

/// Follows the best partial words to longer ones, best first.
fn longer(words: &Words, states: Vec<State>) -> Vec<Match<'_>> {
    let mut queue = BinaryHeap::with_capacity(states.len() * 2);
    let mut found: Vec<Match> = Vec::with_capacity(MOST_LONGER);
    let follow = |state: &State, queue: &mut BinaryHeap<State>| {
        let taps = state.taps + COST_PER_MISSING_LETTER;
        for (child, _) in words.children(state.node) {
            queue.push(State { total: taps + words.best(child), taps, node: child, ..*state });
        }
    };
    for state in &states {
        follow(state, &mut queue);
    }
    while let Some(state) = queue.pop() {
        if state.complete {
            let entry = words.word(state.node).expect("only words are complete");
            if found.iter().all(|other| other.entry.key != entry.key) {
                found.push(Match { entry, taps: state.taps });
                if found.len() == MOST_LONGER {
                    break;
                }
            }
            continue;
        }
        if let Some(entry) = words.word(state.node) {
            queue.push(State { total: state.taps + entry.cost, complete: true, ..state });
        }
        follow(&state, &mut queue);
    }
    found
}

/// Two words that were typed without the space between them.
pub(crate) struct Split<'a> {
    pub words: [Entry<'a>; 2],
    pub taps: f32,
    /// How many taps come before the second word.
    pub start: usize,
    /// Whether nothing was tapped in place of the space.
    pub is_missing: bool,
}

/// Whether `entry` can be next to a missing space. Single letters are too often a part of something else.
fn can_split(words: &Words, entry: &Entry) -> bool {
    !entry.hidden && (entry.key.chars().nth(1).is_some() || words.is_one_letter_word(entry.key))
}

/// Whether none of `found` is close to what was typed, so that it is worth looking for two words with other mistakes.
pub(crate) fn may_be_split(taps: &[Tap], found: impl IntoIterator<Item = f32>) -> bool {
    let literal: f32 = taps.iter().map(|tap| tap.cost).sum();
    found.into_iter().all(|cost| cost > literal + NO_WORD)
}

/// Finds the pairs of words that the taps mean if a space is added or put in place of a letter above it.
///
/// Unless `is_exact`, the words can have other mistakes as well.
pub(crate) fn split<'a>(words: &'a Words, taps: &[Tap], is_exact: bool) -> Vec<Split<'a>> {
    if is_exact { split_exactly(words, taps) } else { split_loosely(words, taps) }
}

fn split_exactly<'a>(words: &'a Words, taps: &[Tap]) -> Vec<Split<'a>> {
    let find = |taps: &[Tap]| {
        let key: String = taps.iter().map(|tap| tap.typed).collect();
        words.find(&key).filter(|entry| can_split(words, entry))
    };
    let cost = |taps: &[Tap]| taps.iter().map(|tap| tap.cost).sum::<f32>();
    let mut splits = Vec::new();
    for middle in 1..taps.len() {
        let (left, right) = taps.split_at(middle);
        let Some(first) = find(left) else { continue };
        if let Some(second) = find(right) {
            splits.push(Split {
                words: [first, second],
                taps: cost(taps) + MISSING_SPACE,
                start: middle,
                is_missing: true,
            });
        }
        if let (Some(space), Some(second)) = (right[0].space, find(&right[1..])) {
            let taps = cost(left) + space + cost(&right[1..]);
            splits.push(Split { words: [first, second], taps, start: middle + 1, is_missing: false });
        }
    }
    splits
}

fn split_loosely<'a>(words: &'a Words, taps: &[Tap]) -> Vec<Split<'a>> {
    // what can be before each place where the second word can start, and what it costs with the space. True means that
    // the space is missing.
    let mut firsts: Vec<Vec<(Match, bool)>> = vec![Vec::new(); taps.len()];
    let lefts = search(words, taps, vec![State::root(0, 0.0)], SPLIT_BEAM);
    for (end, states) in lefts.iter().enumerate().take(taps.len()).skip(1) {
        let before = whole(words, states).into_iter().filter(|found| can_split(words, &found.entry));
        for found in before.take(MOST_FIRST) {
            firsts[end].push((Match { taps: found.taps + MISSING_SPACE, ..found }, true));
            if let Some(space) = taps[end].space
                && end + 1 < taps.len()
            {
                firsts[end + 1].push((Match { taps: found.taps + space, ..found }, false));
            }
        }
    }
    let total = |(found, _): &(Match, bool)| found.taps + found.entry.cost;
    let mut starts = Vec::new();
    for (start, firsts) in firsts.iter_mut().enumerate() {
        firsts.sort_by(|a, b| total(a).total_cmp(&total(b)));
        firsts.truncate(MOST_FIRST);
        starts.extend(firsts.first().map(|best| State::root(start, total(best))));
    }
    let layers = search(words, taps, starts, SPLIT_BEAM);
    let mut splits = Vec::new();
    for state in layers.last().into_iter().flatten() {
        let Some(second) = words.word(state.node).filter(|entry| can_split(words, entry)) else { continue };
        let firsts = &firsts[state.start];
        // the search has added what the best first word costs
        let taps = state.taps - firsts.first().map_or(0.0, total);
        splits.extend(firsts.iter().map(|&(first, is_missing)| Split {
            words: [first.entry, second],
            taps: first.taps + taps,
            start: state.start,
            is_missing,
        }));
    }
    let total = |split: &Split| split.taps + split.words[0].cost + split.words[1].cost;
    splits.sort_by(|a, b| total(a).total_cmp(&total(b)));
    splits.truncate(MOST_SPLITS);
    splits
}
