// SPDX-License-Identifier: GPL-3.0-only
//! Finds spaces that were not meant to be where they are: one inside a word, as in "ti me", and one that came a letter
//! too early or too late, as in "th ecat" and "thec at".
//!
//! The two words are read again with everything their taps can mean, once as they are and once for each of these slips.
//! They only change if one of those readings is far likelier than all others together.

use crate::Touch;
use crate::context::Before;
use crate::correct::{Judge, SURE, Typed};
use crate::decode::{self, Tap};
use crate::languages::{Languages, SWITCH};

/// How sure it must be that the space was a slip, if both words can be right. If one is no word, [`SURE`] is enough.
const SURE_OF_SLIP: f32 = 0.95;
/// Hitting the space bar one letter too early or too late.
const SHIFTED_SPACE: f32 = 6.5;
/// How many meanings of each word to look at.
const MOST_MEANINGS: usize = 12;

/// A way to read all the taps.
struct Reading {
    text: String,
    cost: f32,
}

/// A meaning of one of the words: how it is looked up and written, and its cost without the words around it.
struct Part {
    key: String,
    text: String,
    taps: f32,
    alone: f32,
}

impl Languages<'_> {
    /// Works like [`Engine::rejoin`](crate::Engine::rejoin), with words of all languages.
    pub fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before_text: &str) -> Option<String> {
        let keyboard = self.judges.first()?.keyboard;
        let typed = [Typed::new(first, keyboard), Typed::new(second, keyboard)];
        if first.is_empty() || second.is_empty() || typed.iter().any(|typed| typed.is_code) {
            return None;
        }
        // A capital in the middle is where the second word starts, as in "heuteA bend" and "heut eAbend". Other words with
        // one are written like that on purpose.
        let is_plain = |touches: &[Touch]| !Typed::new(touches, keyboard).is_mixed;
        let is_early = typed[1].is_mixed && is_plain(&second[1..]);
        let is_late = typed[0].is_mixed && is_plain(&first[..first.len() - 1]);
        if typed[0].is_mixed && !is_late || typed[1].is_mixed && !is_early || is_early && is_late {
            return None;
        }
        // nearly all pairs of words are fine, and this is fast
        if self.judges.iter().any(|judge| judge.expects(&typed)) {
            return None;
        }
        let leans = self.leans(before_text);
        let befores: Vec<Before> = self.judges.iter().map(|judge| judge.before(before_text)).collect();
        let space = |judge: &Judge| Tap::space(judge.keyboard, space);

        let mut apart = Sum::default();
        let mut firsts: Vec<f32> = Vec::new();
        let mut seconds: Vec<f32> = Vec::new();
        let mut slips: Vec<Reading> = Vec::new();
        for ((judge, before), lean) in self.judges.iter().zip(&befores).zip(&leans) {
            let space = space(judge);
            let own = space.cost;
            let [left, right] = [judge.parts(first, true), judge.parts(second, true)];
            for reading in judge.pairs(before, &left, &right) {
                apart.add(reading.cost + own + lean);
            }
            // the words can also be in different languages
            firsts.push(sum_of(left.iter().map(|part| part.taps + judge.cost_of(before, part))) + lean);
            seconds.push(sum_of(right.iter().map(|part| part.taps + part.alone)) + own - SWITCH.ln());

            let shift = |left: &[Touch], right: &[Touch]| {
                let [left, right] = [judge.parts(left, false), judge.parts(right, false)];
                judge.pairs(before, &left, &right)
            };
            let mut found = Vec::new();
            if second.len() > 1 && !is_late {
                found.extend(shift(&[first, &second[..1]].concat(), &second[1..]));
            }
            if first.len() > 1 && !is_early {
                let (rest, last) = first.split_at(first.len() - 1);
                found.extend(shift(rest, &[last, second].concat()));
            }
            found.iter_mut().for_each(|reading| reading.cost += SHIFTED_SPACE);
            // a capital in the middle says that a word starts there
            if !typed[1].starts_upper && !is_early && !is_late {
                found.extend(judge.whole(first, space, second, before));
            }
            slips.extend(found.into_iter().map(|reading| Reading { cost: reading.cost + lean, ..reading }));
        }
        for (one, first) in firsts.iter().enumerate() {
            for (other, second) in seconds.iter().enumerate() {
                if one != other {
                    apart.add(first + second);
                }
            }
        }
        // the same text can be right in several languages
        let mut merged: Vec<(String, Sum)> = Vec::new();
        for Reading { text, cost } in slips {
            match merged.iter_mut().find(|other| other.0 == text) {
                Some(other) => other.1.add(cost),
                None => merged.push((text, Sum(-cost, 1.0))),
            }
        }
        let costs: Vec<f32> = merged.iter().map(|(_, sum)| sum.cost()).collect();
        let (best, cost) = costs.iter().enumerate().min_by(|a, b| a.1.total_cmp(b.1))?;
        let all = costs.iter().copied().chain([apart.cost()]).map(|other| (cost - other).exp()).sum::<f32>();
        let are_words = typed.iter().all(|typed| self.judges.iter().any(|judge| judge.is_listed(&typed.key)));
        let needed = if are_words { SURE_OF_SLIP } else { SURE };
        (1.0 / all >= needed).then(|| merged.swap_remove(best).0)
    }
}

impl Judge<'_> {
    /// Whether both words are listed and known to follow each other.
    fn expects(&self, typed: &[Typed; 2]) -> bool {
        let [first, second] = typed;
        let Some(context) = self.context else { return true };
        self.is_listed(&first.key)
            && self.is_listed(&second.key)
            && context.knows_pair(&self.before(&first.key), &second.key)
    }

    fn cost_of(&self, before: &Before, part: &Part) -> f32 {
        self.context.map_or(part.alone, |context| context.cost(before, &part.key, part.alone))
    }

    /// What the taps of one word can mean. What was typed only takes part if it is a word, or if `keeps_typed`.
    fn parts(&self, touches: &[Touch], keeps_typed: bool) -> Vec<Part> {
        let typed = Typed::new(touches, self.keyboard);
        let taps: Vec<Tap> = touches.iter().map(|touch| Tap::new(self.keyboard, touch)).collect();
        let nothing = Before::default();
        let mut parts: Vec<Part> = Vec::new();
        for words in [self.learned, self.words] {
            for found in decode::decode(words, &taps).whole {
                if (keeps_typed || !found.entry.hidden) && parts.iter().all(|other| other.key != found.entry.key) {
                    parts.push(Part {
                        key: found.entry.key.to_owned(),
                        text: typed.match_case(&self.write(&nothing, found.entry).0),
                        taps: found.taps,
                        alone: found.entry.cost,
                    });
                }
            }
        }
        if keeps_typed && parts.iter().all(|part| part.key != typed.key) {
            let taps = taps.iter().map(|tap| tap.cost).sum();
            let alone = self.cost_of_unlisted(&typed.key);
            parts.push(Part { key: typed.key, text: typed.text, taps, alone });
        }
        parts.sort_by(|a, b| (a.taps + a.alone).total_cmp(&(b.taps + b.alone)));
        parts.truncate(MOST_MEANINGS);
        parts
    }

    /// All ways to put one of `right` after one of `left`.
    fn pairs(&self, before: &Before, left: &[Part], right: &[Part]) -> Vec<Reading> {
        let mut pairs = Vec::new();
        for first in left {
            let cost = first.taps + self.cost_of(before, first);
            let between = self.context.map(|context| context.after(before, &first.key)).unwrap_or_default();
            for second in right {
                let cost = cost + second.taps + self.cost_of(&between, second);
                pairs.push(Reading { text: format!("{} {}", first.text, second.text), cost });
            }
        }
        pairs
    }

    /// All words that the taps can mean if the space was none.
    fn whole(&self, first: &[Touch], space: Tap, second: &[Touch], before: &Before) -> Vec<Reading> {
        let typed = Typed::of(first.iter().chain(second).map(|touch| touch.typed).collect());
        let mut taps: Vec<Tap> = first.iter().map(|touch| Tap::new(self.keyboard, touch)).collect();
        taps.push(space);
        taps.extend(second.iter().map(|touch| Tap::new(self.keyboard, touch)));
        let mut found: Vec<Reading> = Vec::new();
        for words in [self.learned, self.words] {
            for word in decode::decode(words, &taps).whole {
                if !word.entry.hidden {
                    let text = typed.match_case(&self.write(before, word.entry).0);
                    let cost = word.taps + self.cost(before, word.entry);
                    if found.iter().all(|other| other.text != text) {
                        found.push(Reading { text, cost });
                    }
                }
            }
        }
        found
    }
}

/// Adds up how likely things are, from their costs. The first number is the logarithm of the largest.
#[derive(Clone, Copy)]
struct Sum(f32, f32);

impl Default for Sum {
    fn default() -> Self {
        Sum(f32::NEG_INFINITY, 0.0)
    }
}

impl Sum {
    fn add(&mut self, cost: f32) {
        if -cost > self.0 {
            *self = Sum(-cost, 1.0 + self.1 * (self.0 + cost).exp());
        } else {
            self.1 += (-cost - self.0).exp();
        }
    }

    fn cost(&self) -> f32 {
        -self.0 - self.1.ln()
    }
}

fn sum_of(costs: impl Iterator<Item = f32>) -> f32 {
    let mut sum = Sum::default();
    costs.for_each(|cost| sum.add(cost));
    sum.cost()
}
