// SPDX-License-Identifier: GPL-3.0-only
//! Judges finished words again once there are words behind them, like "god" in "a god job".
//!
//! Every word can still mean other things. This goes through the likely ways to read all of them together, and adds up
//! how likely each meaning is. A word only changes if it is wrong in nearly all of the ways that matter.

use crate::context::{Before, Context};
use crate::correct::{
    GLIDE_SENTENCE, Judge, Meaning, SURE, SURE_OF_CAPITAL, SURE_OF_KEPT, SURE_OF_LEFT_OUT, SURE_OF_MARKS,
    SURE_OF_TYPED, Typed, cost_of_changing_name,
};
use crate::decode::Tap;
use crate::net::{Mix, Net, Place};
use crate::{Point, Touch, glide, text};

/// How sure it must be to change a word into another one.
const SURE_IN_HINDSIGHT: f32 = 0.95;
/// The same for "a" and other single letters. They are changed for the grammar only.
const SURE_OF_LETTER: f32 = 0.98;
/// The same for another form of the word, in languages where nearly every word has many of them. A few words of a sentence
/// say little about which one belongs there.
const SURE_OF_FORM: f32 = 0.995;
/// How likely the best other meaning must be among the others, to take a word that may be a name for a slip.
const CLEAR_SLIP: f32 = 0.9;
/// How many meanings of each word to look at, and how many ways to read the words.
const MOST_MEANINGS: usize = 12;
const MOST_WAYS: usize = 200;

/// How a word came to be.
#[derive(Clone, Copy, Debug)]
pub enum Input<'a> {
    Taps(&'a [Touch]),
    Glide(&'a [Point]),
    /// The user has decided about it, so that it never changes. It still says something about the words around it.
    Decided,
}

/// A finished word, and how it is written in the text now.
#[derive(Clone, Copy, Debug)]
pub struct Finished<'a> {
    pub input: Input<'a>,
    pub shown: &'a str,
}

/// A way to read the words up to one of them.
struct Way {
    /// Which way it goes on from.
    from: usize,
    meaning: usize,
    before: Before,
    share: f32,
}

/// What a finished word can mean.
struct Candidates {
    typed: Typed,
    is_glide: bool,
    /// Whether a word next to it is in capitals without a need, so that it is no abbreviation.
    is_shouted: bool,
    meanings: Vec<Meaning>,
    /// What the capital has added to the cost of each of them.
    penalties: Vec<f32>,
}

/// What each of some finished words can mean, and how likely that is.
pub(crate) struct Weighed {
    /// The whole text, and where what is before each word ends.
    text: String,
    ends: Vec<usize>,
    candidates: Vec<Candidates>,
    shares: Vec<Vec<f32>>,
}

impl Weighed {
    /// What the word at `index` may be instead of what was typed, the likeliest first, and how likely each is.
    pub fn others(&self, index: usize) -> Vec<(String, f32)> {
        let Candidates { typed, meanings, .. } = &self.candidates[index];
        let can_be =
            |meaning: &Meaning| meaning.key != typed.key && meaning.entry.as_ref().is_some_and(|known| !known.hidden);
        let mut others: Vec<(String, f32)> = meanings
            .iter()
            .zip(&self.shares[index])
            .filter(|(meaning, _)| can_be(meaning))
            .map(|(meaning, &share)| (typed.match_case(&meaning.text), share))
            .collect();
        others.sort_by(|a, b| b.1.total_cmp(&a.1));
        others
    }

    /// How likely the word at `index` is a slip of the likeliest other one, if its capital says nothing.
    pub fn likelihood_of_slip(&self, index: usize) -> f32 {
        let Candidates { typed, meanings, penalties, .. } = &self.candidates[index];
        let typed = meanings.iter().position(|meaning| meaning.key == typed.key);
        let typed = typed.map_or(0.0, |typed| self.shares[index][typed]);
        let others = self.others(index);
        let Some((best, share)) = others.first().filter(|best| best.1 > 0.0) else { return 0.0 };
        let all: f32 = others.iter().map(|other| other.1).sum();
        // two words, or many that are as likely, are far from what was typed
        if best.contains(' ') || share / all < CLEAR_SLIP {
            return 0.0;
        }
        let likeliest = |penalty: &(f32, f32)| penalty.0 == *share;
        let shares = self.shares[index].iter().copied();
        let penalty = shares.zip(penalties.iter().copied()).find(likeliest).map_or(0.0, |(_, penalty)| penalty);
        let share = share * penalty.exp();
        share / (share + typed)
    }
}

impl Judge<'_> {
    /// Judges the words again. The last one is only judged if the sentence `ends` after it.
    pub fn revise(&self, words: &[Finished], before_text: &str, ends: bool) -> Vec<Option<String>> {
        let judged = if ends { words.len() } else { words.len().saturating_sub(1) };
        let weighed = self.weigh(words, before_text, ends, judged);
        weighed.map_or_else(|| vec![None; words.len()], |weighed| self.revise_weighed(words, &weighed, judged))
    }

    /// The same for the first `judged` words, with what [`Judge::weigh`] has found.
    pub fn revise_weighed(&self, words: &[Finished], weighed: &Weighed, judged: usize) -> Vec<Option<String>> {
        let Weighed { text, ends, candidates, shares } = weighed;
        let mut changes = vec![None; words.len()];
        for index in 0..judged {
            let change = self.judge_finished(&candidates[index], &shares[index], &text[..ends[index]]);
            changes[index] = change.filter(|text| text != words[index].shown);
        }
        changes
    }

    /// Finds how likely all meanings of the words are together. The network only reads the first `judged` words, because
    /// that takes time. `None` if nothing is known about sentences.
    pub fn weigh(&self, words: &[Finished], before_text: &str, ends: bool, judged: usize) -> Option<Weighed> {
        let context = self.context?;
        let mut text = before_text.to_owned();
        let mut ends_of_texts = Vec::with_capacity(words.len());
        for word in words {
            ends_of_texts.push(text.len());
            text += word.shown;
            text.push(' ');
        }
        let mut candidates: Vec<Candidates> =
            words.iter().zip(&ends_of_texts).map(|(word, &end)| self.candidates(word, &text[..end])).collect();
        for (word, behind) in candidates.iter_mut().zip(words.iter().skip(1)) {
            word.is_shouted |= word.typed.is_upper && self.ends_shouted(behind.shown);
        }
        let mut shares = shares(context, &candidates, context.before(before_text));
        if let Some(net) = self.net {
            for index in 0..judged {
                let (before, rest) = text.split_at(ends_of_texts[index]);
                let place = net.place(before, &rest[words[index].shown.len() + 1..], ends);
                reweigh(net, &place, &candidates[index].meanings, &mut shares[index]);
            }
        }
        Some(Weighed { text, ends: ends_of_texts, candidates, shares })
    }

    fn candidates(&self, word: &Finished, before_text: &str) -> Candidates {
        let shown = text::key(word.shown);
        let before = self.before(before_text);
        let typed = match word.input {
            Input::Taps(touches) => Typed::new(touches, self.keyboard),
            _ => Typed::of(word.shown.to_owned()),
        };
        let is_open = !(typed.key.is_empty() || typed.is_code || typed.is_mixed || self.is_wanted(&typed.key));
        let mut meanings = match word.input {
            Input::Taps(touches) if is_open => {
                let taps: Vec<Tap> = touches.iter().map(|touch| Tap::new(self.keyboard, touch)).collect();
                self.meanings(&typed, &taps, &before).0
            }
            Input::Glide(path) if is_open => self.glided(path, &before),
            _ => Vec::new(),
        };
        // a capital that the sentence does not explain may be there because it is a name
        let is_name = typed.may_be_name(before_text);
        let penalty = |meaning: &Meaning| {
            if is_name && meaning.key != typed.key {
                cost_of_changing_name(meaning, self.lacks_marks(&typed, meaning))
            } else {
                0.0
            }
        };
        for meaning in &mut meanings {
            let penalty = penalty(meaning);
            meaning.taps += penalty;
            meaning.cost += penalty;
        }
        if !meanings.iter().any(|meaning| meaning.key == shown) {
            let alone = self.find(&shown).map(|entry| entry.cost);
            meanings.push(Meaning {
                text: word.shown.to_owned(),
                key: shown.clone(),
                cost: 0.0,
                taps: 0.0,
                alone,
                entry: None,
            });
        }
        // The words before can be wrong, so a meaning also counts as likely if it is on its own. What was typed and
        // what is shown always take part.
        let is_given = |meaning: &Meaning| meaning.key == typed.key || meaning.key == shown;
        let likely = |meaning: &Meaning| meaning.cost.min(meaning.taps + meaning.alone.unwrap_or(0.0));
        meanings.sort_by(|a, b| is_given(b).cmp(&is_given(a)).then(likely(a).total_cmp(&likely(b))));
        meanings.truncate(MOST_MEANINGS);
        let penalties =
            meanings.iter().map(|meaning| if meaning.entry.is_some() { penalty(meaning) } else { 0.0 }).collect();
        let is_shouted = typed.is_upper && self.ends_shouted(before_text);
        Candidates { typed, is_glide: matches!(word.input, Input::Glide(_)), is_shouted, meanings, penalties }
    }

    /// Everything a glide can mean.
    fn glided(&self, path: &[Point], before: &Before) -> Vec<Meaning> {
        let mut meanings: Vec<Meaning> = Vec::new();
        for words in [self.learned, self.words] {
            for found in glide::decode(words, self.keyboard, path) {
                let entry = found.entry;
                if entry.hidden || meanings.iter().any(|other| other.key == entry.key) {
                    continue;
                }
                let taps = found.taps / GLIDE_SENTENCE;
                let (text, known) = self.write(before, entry);
                let cost = taps + self.cost(before, entry);
                let key = entry.key.to_owned();
                meanings.push(Meaning { text, key, cost, taps, alone: Some(entry.cost), entry: Some(known) });
            }
        }
        meanings
    }

    /// What a word should be, if that is certain, where `shares` is how likely each of its meanings is.
    fn judge_finished(&self, word: &Candidates, shares: &[f32], before_text: &str) -> Option<String> {
        let Candidates { typed, is_glide, is_shouted, meanings, .. } = word;
        let (best, &share) = shares.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1))?;
        let best = &meanings[best];
        // how it is written depends on the words before, which may have changed since
        let written = self.find(&best.key).map(|entry| self.write(&self.before(before_text), entry));
        if best.key == typed.key {
            best.entry.as_ref()?; // decided
            let (text, known) = written?;
            let is_certain = !known.hidden && known.sure >= SURE_OF_CAPITAL;
            return (share >= SURE_OF_TYPED)
                .then(|| if is_certain { typed.match_case(&text) } else { typed.text.clone() });
        }
        if best.entry.as_ref().is_none_or(|known| known.hidden) {
            return None;
        }
        let is_name = typed.may_be_name(before_text);
        if is_name && best.key.contains(' ') || !is_shouted && !is_glide && typed.may_abbreviate(&best.key) {
            return None;
        }
        let needed = if typed.key.chars().count() == 1 {
            // people do write single letters, and "a" is the only one that has other forms
            if self.words.confused(&typed.key).all(|(entry, _)| entry.key != best.key) {
                return None;
            }
            SURE_OF_LETTER
        } else if !is_glide && self.lacks_marks(typed, best) {
            SURE_OF_MARKS
        } else if !is_glide && self.leaves_out_marks(&typed.key, &best.key) {
            SURE_OF_LEFT_OUT
        } else if !is_glide && self.words.is_kept(&typed.key) {
            SURE_OF_KEPT
        } else if !is_glide && self.is_listed(&typed.key) {
            let is_form = self.words.changes_endings() && text::differ_in_ending(&typed.key, &best.key);
            if is_form { SURE_OF_FORM } else { SURE_IN_HINDSIGHT }
        } else {
            SURE
        };
        (share >= needed).then(|| typed.match_case(&written.map_or_else(|| best.text.clone(), |written| written.0)))
    }
}

/// Lets the network have its say about how likely the meanings of one word are.
fn reweigh(net: &Net, place: &Place, meanings: &[Meaning], shares: &mut [f32]) {
    let costs: Vec<(&str, f32, f32)> = meanings
        .iter()
        .zip(&*shares)
        .map(|(meaning, share)| (meaning.key.as_str(), -share.max(f32::MIN_POSITIVE).ln(), meaning.taps))
        .collect();
    let costs = net.mix(place, &costs, Mix::FINISHED);
    let best = costs.iter().copied().fold(f32::INFINITY, f32::min);
    let total: f32 = costs.iter().map(|cost| (best - cost).exp()).sum();
    shares.iter_mut().zip(costs).for_each(|(share, cost)| *share = (best - cost).exp() / total);
}

/// How likely each meaning of each word is, given all the others.
fn shares(context: &Context, words: &[Candidates], start: Before) -> Vec<Vec<f32>> {
    // looking the words up takes longer than everything else, so each one is only looked up once
    let find = |meaning: &Meaning| {
        let parts: Vec<Option<u32>> = meaning.key.split(' ').map(|key| context.find(key)).collect();
        (context.find(&meaning.key), parts)
    };
    let mut layers = vec![vec![Way { from: 0, meaning: 0, before: start, share: 1.0 }]];
    for word in words {
        let numbers: Vec<(Option<u32>, Vec<Option<u32>>)> = word.meanings.iter().map(find).collect();
        let before = &layers[layers.len() - 1];
        let mut ways = Vec::with_capacity(before.len() * word.meanings.len());
        for (from, way) in before.iter().enumerate() {
            for (meaning, (Meaning { taps, alone, .. }, (number, parts))) in
                word.meanings.iter().zip(&numbers).enumerate()
            {
                let cost = taps + alone.map_or(0.0, |alone| context.cost_of_word(&way.before, *number, alone));
                let before = parts.iter().fold(way.before, |before, &part| context.after_word(&before, part));
                // as a cost until they are all there
                ways.push(Way { from, meaning, before, share: cost - way.share.ln() });
            }
        }
        // equal ones stay in the order in which they were found
        let order =
            |a: &Way, b: &Way| a.share.total_cmp(&b.share).then(a.from.cmp(&b.from)).then(a.meaning.cmp(&b.meaning));
        if ways.len() > MOST_WAYS {
            ways.select_nth_unstable_by(MOST_WAYS, order);
            ways.truncate(MOST_WAYS);
        }
        ways.sort_unstable_by(order);
        let best = ways[0].share;
        let total: f32 = ways.iter().map(|way| (best - way.share).exp()).sum();
        for way in &mut ways {
            // never zero, whose logarithm is not a cost
            way.share = ((best - way.share).exp() / total).max(f32::MIN_POSITIVE);
        }
        layers.push(ways);
    }
    // each way is followed back from its end
    let mut ends: Vec<f32> = layers[layers.len() - 1].iter().map(|way| way.share).collect();
    let mut shares: Vec<Vec<f32>> = words.iter().map(|word| vec![0.0; word.meanings.len()]).collect();
    for index in (0..words.len()).rev() {
        let mut starts = vec![0.0; layers[index].len()];
        for (way, share) in layers[index + 1].iter().zip(&ends) {
            shares[index][way.meaning] += share;
            starts[way.from] += share;
        }
        ends = starts;
    }
    shares
}
