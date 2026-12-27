// SPDX-License-Identifier: GPL-3.0-only
//! Finds the words of a sentence that was glided in one stroke, without any sign for the spaces.
//!
//! The search goes along the path like the one for a single word in [`crate::glide`]. But wherever a word can end, the
//! next one can begin, so each partial word also knows the words before it and what they cost in this order. The likeliest
//! sentences are compared once more by the network that sees more of each of them, see [`crate::net`].

use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};

use crate::context::Before;
use crate::correct::{Judge, upper};
use crate::glide::{LETTER, children, ends, ways};
use crate::glide_net::Meant;
use crate::languages::Languages;
use crate::words::{Entry, ROOT, Words};
use crate::{Capitals, Point, text};

/// How many partial sentences to keep at each point.
const BEAM: usize = 500;
/// Partial sentences that cost this much more than the best one are given up.
const WORST: f32 = 14.0;
/// The same when that left no words at all, because the stroke is mostly names or other words that no list has.
const WORST_AGAIN: f32 = 42.0;
/// How much it counts how common a word is after the two before it, compared to the path.
const SENTENCE: f32 = 1.2;
/// What it costs to begin another word.
const SPACE: f32 = 1.0;
/// What it costs to go on in another language.
const SWITCH: f32 = 4.0;
/// How many sentences to compare with the network.
const MOST_SENTENCES: usize = 20;
/// How much the counted words and the network count then, compared to the path.
const COUNTED: f32 = 0.7;
const SCORED: f32 = 0.8;
/// How likely it must be that the words at the start stay as they are.
const SETTLED: f32 = 0.99;
/// So many words at the end can always change when the stroke goes on.
const OPEN_WORDS: usize = 2;

/// The number of the history without any words.
const NO_WORDS: u32 = 0;

/// What a stroke can mean.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Sentence {
    pub words: Vec<StrokeWord>,
    /// So many of the words are certain, however the stroke goes on.
    pub settled: usize,
}

/// One of the words of a stroke, with the first and the last point of the path that belong to it.
#[derive(Clone, Debug, PartialEq)]
pub struct StrokeWord {
    pub text: String,
    pub first: usize,
    pub last: usize,
}

impl Languages<'_> {
    /// Returns the words that a stroke along `path` means, where the engine has to find out by itself where each one
    /// ends. `before` is the text before them. To go on with a long stroke, only the part after the settled words has to
    /// be read again.
    pub fn glide_sentence(&self, path: &[Point], capitals: Capitals, before: &str) -> Sentence {
        let Some(meant) = Meant::of_stroke(self.judges[0].keyboard, path) else { return Sentence::default() };
        let found = [WORST, WORST_AGAIN].into_iter().find_map(|worst| {
            let mut search = Search::new(self, &meant, before, worst);
            for chances in meant.chances() {
                search.step(chances);
            }
            search.best(before).map(|best| (search, best))
        });
        let Some((search, best)) = found else { return Sentence::default() };
        let texts = search.histories.write(best);
        let spans = search.spans(best);
        let words = texts.into_iter().zip(spans).enumerate().map(|(index, (text, (first, last)))| {
            let text = match capitals {
                Capitals::First if index == 0 => text::starting_upper(&text),
                Capitals::All => upper(&text),
                _ => text,
            };
            StrokeWord { text, first: meant.origin(first), last: meant.origin(last) }
        });
        Sentence { words: words.collect(), settled: search.settled(best) }
    }
}

/// A word list, with the language that it belongs to.
struct List<'a> {
    judge: Judge<'a>,
    language: usize,
    words: &'a Words,
}

/// The words up to a point of the path.
#[derive(Clone, Copy)]
struct History {
    /// The one without the last word.
    parent: u32,
    /// Which list the last word is from, and its number there.
    list: usize,
    word: u32,
    /// What the last words say about the next one.
    before: Before,
    /// What all the words cost in this order.
    cost: f32,
    count: usize,
}

/// All that were found so far, by their number.
struct Histories<'a> {
    lists: Vec<List<'a>>,
    all: Vec<History>,
    /// What comes out if a word of one of the lists is added to one of them, by its node. `None` if it is not offered.
    next: HashMap<(u32, u32, u32), Option<u32>, BuildHasherDefault<Mixer>>,
}

/// Mixes a few small numbers. Much faster than what protects from attackers.
#[derive(Default)]
struct Mixer(u64);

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

impl<'a> Histories<'a> {
    fn get(&self, history: u32) -> &History {
        &self.all[history as usize]
    }

    /// The one after `history` and the word that ends at `node` of a list, unless that is not offered.
    fn after(&mut self, history: u32, list: u32, node: usize) -> Option<u32> {
        let key = (history, list, node as u32);
        if let Some(known) = self.next.get(&key) {
            return *known;
        }
        let entry = self.lists[list as usize].words.word(node).filter(|entry| !entry.hidden);
        let next = entry.map(|entry| {
            let old = self.get(history);
            let List { judge, language, .. } = &self.lists[list as usize];
            let before = self.before(history, *language);
            let stays = history == NO_WORDS || self.lists[old.list].language == *language;
            let cost = SENTENCE * judge.cost(&before, entry) + SPACE;
            History {
                parent: history,
                list: list as usize,
                word: entry.number,
                before: judge.context.map(|context| context.after(&before, entry.key)).unwrap_or_default(),
                cost: old.cost + cost + if stays { 0.0 } else { SWITCH },
                count: old.count + 1,
            }
        });
        let number = next.map(|_| self.all.len() as u32);
        self.all.extend(next);
        self.next.insert(key, number);
        number
    }

    /// What the words of a history say about the next one in `language`.
    fn before(&self, history: u32, language: usize) -> Before {
        let history = self.get(history);
        // the words of another language say nothing
        if self.lists[history.list].language == language { history.before } else { Before::default() }
    }

    /// The numbers of the histories with one word, two words, and so on, up to `history` itself.
    fn steps(&self, history: u32) -> Vec<u32> {
        let mut steps: Vec<u32> = std::iter::successors(Some(history), |&step| Some(self.get(step).parent))
            .take_while(|&step| step != NO_WORDS)
            .collect();
        steps.reverse();
        steps
    }

    /// The last word of a history that has one.
    fn word(&self, history: u32) -> (&List<'a>, Entry<'_>) {
        let History { list, word, .. } = *self.get(history);
        let list = &self.lists[list];
        (list, list.words.entry(word as usize))
    }

    /// How to write each word.
    fn write(&self, history: u32) -> Vec<String> {
        let write = |step: u32| {
            let (list, entry) = self.word(step);
            list.judge.write(&self.before(self.get(step).parent, list.language), entry).0
        };
        self.steps(history).into_iter().map(write).collect()
    }
}

/// A partial word whose last letter the path has reached, after some whole words.
#[derive(Clone, Copy)]
struct State {
    history: u32,
    list: u32,
    node: u32,
    /// The place of the last letter, as [`Meant`] counts them.
    place: usize,
    /// What the letters cost by themselves.
    extra: f32,
    /// The least that this word and all before it cost, whatever the path is.
    words: f32,
    /// How likely the path up to here is if this letter is meant at this point, and if it was meant before.
    now: f32,
    before: f32,
}

impl State {
    fn chance(&self) -> f32 {
        self.now + self.before
    }

    fn cost(&self) -> f32 {
        self.extra + cost_of(self.chance())
    }

    fn total(&self) -> f32 {
        self.cost() + self.words
    }

    /// The same at the next point.
    fn after(self, chances: &[f32]) -> Self {
        State { now: self.now * chances[self.place + 1], before: self.chance() * chances[0], ..self }
    }

    fn key(&self) -> (u32, u32, u32) {
        (self.history, self.list, self.node)
    }
}

fn cost_of(chance: f32) -> f32 {
    -chance.max(f32::MIN_POSITIVE).ln()
}

/// A way to begin a word.
#[derive(Clone, Copy)]
struct Beginning {
    list: u32,
    node: usize,
    place: usize,
    extra: f32,
    word: f32,
}

/// Where a sentence can go on with another word.
struct Ending {
    history: u32,
    extra: f32,
    chance: f32,
    /// Where the finger is, unless there is no word yet.
    here: Option<usize>,
}

struct Search<'a> {
    meant: &'a Meant,
    /// Partial sentences that cost this much more than the best one are given up.
    worst: f32,
    histories: Histories<'a>,
    beginnings: Vec<Beginning>,
    states: Vec<State>,
    /// Where each partial word is in `states`.
    slots: HashMap<(u32, u32, u32), usize, BuildHasherDefault<Mixer>>,
    reached: Vec<State>,
    endings: Vec<Ending>,
    /// How likely it is that no letter was meant so far.
    nothing: f32,
}

impl<'a> Search<'a> {
    fn new(languages: &Languages<'a>, meant: &'a Meant, before: &str, worst: f32) -> Self {
        let leans = languages.leans(before);
        let mut lists = Vec::new();
        for (language, judge) in languages.judges.iter().enumerate() {
            let own = [judge.learned, judge.words].into_iter().filter(|words| !words.is_empty());
            lists.extend(own.map(|words| List { judge: *judge, language, words }));
        }
        let mut beginnings = Vec::new();
        for (list, words) in lists.iter().map(|list| list.words).enumerate() {
            children(words, meant, ROOT, None, 0.0, &mut |node, place, extra| {
                beginnings.push(Beginning { list: list as u32, node, place, extra, word: words.best(node) });
            });
        }
        // the language that the text before is in, which the first word can still leave
        let likeliest = (0..leans.len()).min_by(|&a, &b| leans[a].total_cmp(&leans[b])).unwrap_or(0);
        let list = lists.iter().position(|list| list.language == likeliest).unwrap_or(0);
        let before = languages.judges[likeliest].before(before);
        let start = History { parent: NO_WORDS, list, word: 0, before, cost: 0.0, count: 0 };
        Search {
            meant,
            worst,
            histories: Histories { lists, all: vec![start], next: HashMap::default() },
            beginnings,
            states: Vec::new(),
            slots: HashMap::default(),
            reached: Vec::new(),
            endings: Vec::new(),
            nothing: 1.0,
        }
    }

    /// Goes on to the next point of the path.
    fn step(&mut self, chances: &[f32]) {
        let Search { meant, histories, states, reached, endings, .. } = self;
        reached.clear();
        endings.clear();
        // most ways lead to something that is too unlikely to look at any closer
        let limit = states.iter().map(|state| state.after(chances).total()).fold(f32::INFINITY, f32::min) + self.worst;
        endings.push(Ending { history: NO_WORDS, extra: 0.0, chance: self.nothing, here: None });
        for state in states.iter() {
            let words = histories.lists[state.list as usize].words;
            let (node, chance) = (state.node as usize, state.chance());
            let sentence = state.words - words.best(node);
            children(words, meant, node, Some(state.place), state.extra, &mut |node, place, extra| {
                let (words, now) = (sentence + words.best(node), chance * chances[place + 1]);
                let new = State { node: node as u32, place, extra, words, now, before: 0.0, ..*state };
                if new.total() <= limit {
                    reached.push(new);
                }
            });
            ends(words, meant, node, state.place, state.extra, &mut |node, extra| {
                if let Some(history) = histories.after(state.history, state.list, node) {
                    endings.push(Ending { history, extra, chance, here: Some(state.place) });
                }
            });
        }
        for ending in endings.iter() {
            let sentence = histories.get(ending.history).cost;
            let least = ending.extra + sentence + cost_of(ending.chance) - LETTER;
            if least > limit || ending.chance <= 0.0 {
                continue;
            }
            for &Beginning { list, node, place, extra, word } in &self.beginnings {
                let mut reach = |node: usize, place: usize, extra: f32, word: f32| {
                    let state = State {
                        history: ending.history,
                        list,
                        node: node as u32,
                        place,
                        extra: ending.extra + extra,
                        words: sentence + word,
                        now: ending.chance * chances[place + 1],
                        before: 0.0,
                    };
                    if state.total() <= limit {
                        reached.push(state);
                    }
                };
                reach(node, place, extra, word);
                if Some(place) == ending.here {
                    // the word begins with the last letter of the one before, and the finger has stayed there
                    let words = histories.lists[list as usize].words;
                    children(words, meant, node, ending.here, extra + LETTER, &mut |node, place, extra| {
                        reach(node, place, extra, words.best(node));
                    });
                }
            }
        }
        for state in states.iter_mut() {
            *state = state.after(chances);
        }
        self.nothing *= chances[0];
        self.merge();
        self.prune();
    }

    /// Adds the new ways to get to partial words to those that were known before.
    fn merge(&mut self) {
        self.slots.clear();
        self.slots.extend(self.states.iter().enumerate().map(|(index, state)| (state.key(), index)));
        for &new in &self.reached {
            match self.slots.get(&new.key()).map(|&slot| &mut self.states[slot]) {
                Some(old) if old.place == new.place => old.now += new.now,
                // the same letter on another key: only the likelier one goes on
                Some(old) if old.cost() <= new.cost() => {}
                Some(old) => *old = new,
                None => {
                    self.slots.insert(new.key(), self.states.len());
                    self.states.push(new);
                }
            }
        }
    }

    /// Gives up the unlikely ones, and divides the chances by the greatest, or they would become too small.
    fn prune(&mut self) {
        let (states, worst) = (&mut self.states, self.worst);
        let most = states.iter().map(State::chance).fold(self.nothing, f32::max).max(f32::MIN_POSITIVE);
        self.nothing /= most;
        for state in states.iter_mut() {
            state.now /= most;
            state.before /= most;
        }
        let best = states.iter().map(State::total).fold(f32::INFINITY, f32::min);
        states.retain(|state| state.total() <= best + worst);
        if states.len() > BEAM {
            states.select_nth_unstable_by(BEAM, |a, b| a.total().total_cmp(&b.total()).then(a.key().cmp(&b.key())));
            states.truncate(BEAM);
        }
    }

    /// The likeliest sentence for the whole path, by the number of its history.
    fn best(&mut self, before: &str) -> Option<u32> {
        let mut found: Vec<(f32, u32)> = Vec::new();
        for state in &self.states {
            let words = self.histories.lists[state.list as usize].words;
            ends(words, self.meant, state.node as usize, state.place, state.cost(), &mut |node, cost| {
                let history = self.histories.after(state.history, state.list, node);
                found.extend(history.map(|history| (cost, history)));
            });
        }
        if found.is_empty() {
            // the finger was lifted too early, or slipped at the end: better a guess than to lose the whole sentence
            for state in &self.states {
                let node = likeliest_word(self.histories.lists[state.list as usize].words, state.node as usize);
                // a word that is not offered is left out
                let history = self.histories.after(state.history, state.list, node).unwrap_or(state.history);
                if history != NO_WORDS {
                    found.push((state.cost(), history));
                }
            }
        }
        let total = |found: &(f32, u32)| found.0 + self.histories.get(found.1).cost;
        found.sort_by(|a, b| total(a).total_cmp(&total(b)).then(a.1.cmp(&b.1)));
        found.truncate(MOST_SENTENCES);
        // sentences that begin with the same words need not be read twice
        let mut read: HashMap<u32, f32> = HashMap::new();
        let mut cost = |&(path, history): &(f32, u32)| {
            let sentence = self.histories.get(history).cost;
            path + COUNTED * sentence + SCORED * self.score(history, before, &mut read)
        };
        let costs = found.iter().map(|found| (cost(found), found.1));
        costs.min_by(|a, b| a.0.total_cmp(&b.0)).map(|best| best.1)
    }

    /// What the network thinks of a sentence, as a cost. `read` has those that are known already.
    fn score(&self, history: u32, before: &str, read: &mut HashMap<u32, f32>) -> f32 {
        let mut text = before.to_owned();
        let mut cost = 0.0;
        for step in self.histories.steps(history) {
            let (list, entry) = self.histories.word(step);
            cost += *read.entry(step).or_insert_with(|| {
                let Some(net) = list.judge.net else { return 0.0 };
                net.find(entry.key).map_or(entry.cost, |word| -net.expect(&text).logs[word])
            });
            text += entry.key;
            text.push(' ');
        }
        cost
    }

    /// How many words of `best` nearly all likely partial sentences begin with, without the ones that can always change.
    fn settled(&self, best: u32) -> usize {
        let best = self.histories.steps(best);
        // how likely the partial sentences are that share this many words with it, and no more
        let mut shares = vec![0.0; best.len() + 1];
        let least = self.states.iter().map(State::total).fold(f32::INFINITY, f32::min);
        for state in &self.states {
            let mut history = state.history;
            while history != NO_WORDS && best.get(self.histories.get(history).count - 1) != Some(&history) {
                history = self.histories.get(history).parent;
            }
            shares[self.histories.get(history).count] += (least - state.total()).exp();
        }
        let doubt = (1.0 - SETTLED) * shares.iter().sum::<f32>();
        let mut others = 0.0;
        let certain = shares.iter().take_while(|&&share| {
            others += share;
            others <= doubt
        });
        certain.count().min(best.len().saturating_sub(OPEN_WORDS))
    }

    /// The points where the first and the last letter of each word were most likely meant.
    fn spans(&self, history: u32) -> Vec<(usize, usize)> {
        // the places to pass, each as the ones that a letter can have
        let mut letters: Vec<Vec<(usize, f32)>> = Vec::new();
        let mut words: Vec<(usize, usize)> = Vec::new();
        for step in self.histories.steps(history) {
            let mut first = None;
            for letter in self.histories.word(step).1.key.chars() {
                let places: Vec<_> =
                    ways(self.meant, letter).filter_map(|(place, cost)| Some((place?, cost))).collect();
                if places.is_empty() {
                    continue;
                }
                if letters.last().is_none_or(|last| last[0].0 != places[0].0) {
                    letters.push(places);
                }
                first.get_or_insert(letters.len() - 1);
            }
            let last = letters.len().saturating_sub(1);
            words.push((first.unwrap_or(last), last));
        }
        let points = align(self.meant.chances(), &letters);
        let point = |letter: usize| points.get(letter).copied().unwrap_or(0);
        words.into_iter().map(|(first, last)| (point(first), point(last))).collect()
    }
}

/// Where the most common word ends that starts with the letters up to `node`.
fn likeliest_word(words: &Words, mut node: usize) -> usize {
    while let Some((child, _)) = words.children(node).find(|&(child, _)| words.best(child) <= words.best(node)) {
        node = child;
    }
    node
}

/// The likeliest point for each of the `letters`, in their order.
fn align(chances: &[Vec<f32>], letters: &[Vec<(usize, f32)>]) -> Vec<usize> {
    // the least cost of having passed the letters up to each one, and whether the last one was passed at each point
    let mut costs = vec![f32::INFINITY; letters.len()];
    let mut nothing = 0.0;
    let mut passed: Vec<Vec<bool>> = Vec::with_capacity(chances.len());
    for chances in chances {
        let now = |letter: &[(usize, f32)]| {
            letter.iter().map(|&(place, cost)| cost + cost_of(chances[place + 1])).fold(f32::INFINITY, f32::min)
        };
        let mut row = vec![false; letters.len()];
        for index in (0..letters.len()).rev() {
            let own = now(&letters[index]);
            let before = if index == 0 { nothing } else { costs[index - 1] };
            let stays = costs[index] + own.min(cost_of(chances[0]));
            row[index] = before + own < stays;
            costs[index] = stays.min(before + own);
        }
        nothing += cost_of(chances[0]);
        passed.push(row);
    }
    let mut points = vec![0; letters.len()];
    let mut left = letters.len();
    for (point, row) in passed.iter().enumerate().rev() {
        if left > 0 && row[left - 1] {
            left -= 1;
            points[left] = point;
        }
    }
    points
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_point_of_each_letter() {
        let chances = |place: usize| {
            let mut chances = vec![0.1; 4];
            chances[place] = 0.7;
            chances
        };
        // zero is no letter
        let path: Vec<Vec<f32>> = [0, 1, 1, 0, 2, 0, 0, 3, 0].into_iter().map(chances).collect();
        let letters: Vec<Vec<(usize, f32)>> = vec![vec![(0, 0.0)], vec![(1, 0.0)], vec![(0, 0.0), (2, 1.0)]];
        assert_eq!(align(&path, &letters), [1, 4, 7]);
        assert_eq!(align(&path, &[]), []);
    }
}
