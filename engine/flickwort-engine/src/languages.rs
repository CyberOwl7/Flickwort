// SPDX-License-Identifier: GPL-3.0-only
//! Typing in several languages at once, without telling the keyboard which one is next.
//!
//! The text before the cursor says how likely each language is: every word fits one of them better, and people rarely
//! switch from one word to the next. That is one more thing to weigh, next to the taps and the sentence. So a word of
//! the other language only has to be a little clearer, and all meanings in all languages compete with each other.

use crate::context::Before;
use crate::correct::{GLIDE_SENTENCE, Glided, Judge, Known, Meaning, offer_glided};
use crate::text::{self, Token};
use crate::words::Offered;
use crate::{Capitals, Engine, Finished, Habits, Input, Point};

/// How often the next word is in another language.
pub(crate) const SWITCH: f32 = 0.02;
/// The same for a new sentence.
const SWITCH_BETWEEN_SENTENCES: f32 = 0.15;
/// How likely the first language is where there is no text yet.
const FIRST: f32 = 0.6;
/// How much less likely a language is for each one that the user prefers to it, as a cost: where there is no text yet, and
/// for each next word.
const RANK_AT_START: f32 = 2.0;
const RANK_OF_A_WORD: f32 = 1.0;
/// How much more a text has to say for a language for each one that the user prefers to it, and the other way around.
const RANK_OF_A_TEXT: f32 = 3.0;
/// How much a single word can say about the language of a whole text, as a cost.
const MOST_OF_A_WORD: f32 = 4.0;
/// How much more a text has to cost in every other language to be certainly in one.
const CERTAIN: f32 = 9.0;

/// The engines of the languages that someone types in. All of them need to know the keyboard that is on the screen.
#[derive(Clone)]
pub struct Languages<'a> {
    pub(crate) judges: Vec<Judge<'a>>,
    /// What the person who types tends to write.
    pub(crate) habits: Option<&'a Habits>,
}

/// How a text reads in each of the languages.
struct Reading {
    /// How likely each language is for the next word, as a cost.
    leans: Vec<f32>,
    /// The likeliest language of each word.
    words: Vec<usize>,
}

impl<'a> Languages<'a> {
    /// The first of `engines` is the one to expect where there is no text yet. There must be at least one.
    pub fn new(engines: &[&'a Engine]) -> Self {
        assert!(!engines.is_empty(), "nobody types in no language");
        Languages { judges: engines.iter().map(|engine| engine.judge()).collect(), habits: None }
    }

    /// Offers more of what this person tends to write. That changes nothing about what is corrected.
    pub fn with_habits(self, habits: &'a Habits) -> Self {
        Languages { habits: Some(habits), ..self }
    }

    /// Works like [`Engine::glide`], with words of all languages.
    pub fn glide(&self, path: &[Point], capitals: Capitals, before_text: &str, limit: usize) -> Vec<String> {
        let leans = self.leans(before_text);
        let befores: Vec<Before> = self.judges.iter().map(|judge| judge.before(before_text)).collect();
        // the same for all languages, or their words could not be compared
        let closest = self.judges.iter().map(|judge| judge.closest(path)).fold(f32::INFINITY, f32::min);
        // what one language has to spell can be a word of another one
        let is_new = |word: &Glided| match word {
            Glided::Spelled(key) => self.judges.iter().all(|judge| judge.find(key).is_none()),
            _ => true,
        };
        let mut found = Vec::new();
        for (index, judge) in self.judges.iter().enumerate() {
            let words = judge.glided_words(path, closest, &befores[index], before_text).into_iter();
            let words = words.filter(|(_, word)| is_new(word));
            found.extend(words.map(|(cost, word)| (cost + GLIDE_SENTENCE * leans[index], index, word)));
        }
        found.sort_by(|a, b| a.0.total_cmp(&b.0));
        let written = found.into_iter().map(|(_, index, word)| self.judges[index].write_glided(&befores[index], word));
        offer_glided(written, capitals, limit)
    }

    /// Works like [`Engine::revise`]. Only words in the language of the last one can change, and the others stay.
    pub fn revise(&self, words: &[Finished], before_text: &str, ends: bool) -> Vec<Option<String>> {
        if let [judge] = &self.judges[..] {
            return judge.revise(words, before_text, ends);
        }
        let text = words.iter().fold(before_text.to_owned(), |text, word| text + word.shown + " ");
        let reading = self.read(&text);
        let language = likeliest(&reading.leans);
        let judge = &self.judges[language];
        // Each word is one token, or something that is not a word and that the engine leaves alone.
        let read = |index: usize| {
            let behind = words[index + 1..].iter().flat_map(|word| text::tokens(word.shown)).count();
            reading.words.len().checked_sub(behind + 1).map(|index| reading.words[index])
        };
        let stays = |index: usize| {
            let key = text::key(words[index].shown);
            // "Sarah" is only known from texts in German, but it is a name in English
            let is_foreign = self.judges.iter().any(|other| {
                !judge.is_listed(&key) && other.is_listed(&key) || !judge.offers(&key) && other.offers(&key)
            });
            // "im" is German, but in the middle of English words it is "I'm". At the start it takes more of them, because
            // of "im home office ist ...", and nouns have capitals in German.
            let is_ours = |index: usize| read(index) == Some(language);
            let behind = words.len() - index - 1;
            let is_bare = judge.words.is_bare(&key)
                && behind > 0
                && (index + 1..words.len()).all(is_ours)
                && if index > 0 {
                    is_ours(index - 1)
                } else {
                    before_text.is_empty()
                        && behind + usize::from(ends) > 2
                        && !words[1].shown.starts_with(char::is_uppercase)
                };
            !is_bare && (is_foreign || read(index).is_some_and(|other| other != language))
        };
        let words: Vec<Finished> = words
            .iter()
            .enumerate()
            .map(|(index, word)| if stays(index) { Finished { input: Input::Decided, ..*word } } else { *word })
            .collect();
        judge.revise(&words, before_text, ends)
    }

    /// Whether `word` is in one of the languages, or one of the user's own. Words that are only known from texts don't
    /// count, or they could never be learned.
    pub fn knows(&self, word: &str) -> bool {
        let key = text::key(word);
        let is_sure = |judge: &Judge, key: &str| {
            judge.learned.find(key).is_some()
                || judge.words.find(key).is_some() && judge.words.offered(key) != Offered::IfJoined
        };
        let owner = key.strip_suffix("'s");
        self.judges.iter().any(|judge| is_sure(judge, &key) || owner.is_some_and(|owner| is_sure(judge, owner)))
    }

    /// Which language `text` is certainly in, or `None` if it is too short or too mixed to say. A few words of another
    /// language change nothing, because each word only counts up to a limit.
    pub fn settled(&self, text: &str) -> Option<usize> {
        let costs = self.costs_of_text(text);
        let best = likeliest(&costs);
        let is_certain = costs.iter().enumerate().all(|(index, cost)| index == best || cost - costs[best] >= CERTAIN);
        is_certain.then_some(best)
    }

    /// Which language `text` is most likely in, however little there is of it.
    pub fn guessed(&self, text: &str) -> usize {
        likeliest(&self.costs_of_text(text))
    }

    /// What it costs to take all of `text` for each language.
    fn costs_of_text(&self, text: &str) -> Vec<f32> {
        let mut befores = self.starts();
        let mut costs = self.handicaps(RANK_OF_A_TEXT);
        for token in text::tokens(text) {
            let key = match token {
                Token::Word(word) => Some(text::key(word)),
                Token::Other => None,
                Token::Break => {
                    befores = self.starts();
                    continue;
                }
            };
            if let Some(key) = &key {
                let (word, least) = self.costs_of_word(&befores, key);
                costs.iter_mut().zip(word).for_each(|(sum, cost)| *sum += (cost - least).min(MOST_OF_A_WORD));
            }
            for (judge, before) in self.judges.iter().zip(&mut befores) {
                *before = key.as_ref().map(|key| judge.after(before, key)).unwrap_or_default();
            }
        }
        costs
    }

    /// What each language knows where a sentence starts, as the engines see it.
    fn starts(&self) -> Vec<Before> {
        self.judges.iter().map(|judge| judge.before("")).collect()
    }

    /// What the word `key` costs in each language after `befores`, and the least of that.
    fn costs_of_word(&self, befores: &[Before], key: &str) -> (Vec<f32>, f32) {
        let costs: Vec<f32> =
            self.judges.iter().zip(befores).map(|(judge, before)| cost_of(judge, before, key)).collect();
        let least = costs.iter().copied().fold(f32::INFINITY, f32::min);
        (costs, least)
    }

    /// How likely each language is for the word after `text`, as a cost.
    pub(crate) fn leans(&self, text: &str) -> Vec<f32> {
        if self.judges.len() == 1 {
            return vec![0.0];
        }
        let leans = self.read(text).leans;
        leans.iter().zip(self.handicaps(RANK_OF_A_WORD)).map(|(lean, handicap)| lean + handicap).collect()
    }

    /// What each language costs because the user prefers others, if each of those costs `each`.
    fn handicaps(&self, each: f32) -> Vec<f32> {
        let best = self.judges.iter().map(|judge| judge.rank).min().unwrap_or(0);
        self.judges.iter().map(|judge| each * f32::from(judge.rank - best)).collect()
    }

    /// How likely each language is where there is no text yet.
    fn first_shares(&self) -> Vec<f32> {
        let count = self.judges.len();
        let handicaps = self.handicaps(RANK_AT_START);
        if handicaps.iter().all(|handicap| *handicap == 0.0) {
            let rest = (1.0 - FIRST) / (count - 1).max(1) as f32;
            return (0..count).map(|index| if index == 0 { FIRST } else { rest }).collect();
        }
        let sum: f32 = handicaps.iter().map(|handicap| (-handicap).exp()).sum();
        handicaps.iter().map(|handicap| (-handicap).exp() / sum).collect()
    }

    /// Goes through `text` and weighs after each word which language it is in.
    fn read(&self, text: &str) -> Reading {
        let count = self.judges.len();
        let mut shares = self.first_shares();
        let mut befores = self.starts();
        // the cheapest way to read everything up to here that ends in each language, and where each step came from
        let mut ways: Vec<f32> = shares.iter().map(|share| -share.ln()).collect();
        let mut steps: Vec<Vec<usize>> = Vec::new();
        let mut switch = 0.0;
        for token in text::tokens(text) {
            let key = match token {
                Token::Word(word) => Some(text::key(word)),
                Token::Other => None,
                Token::Break => {
                    befores = self.starts();
                    switch = SWITCH_BETWEEN_SENTENCES;
                    continue;
                }
            };
            shares = switched(&shares, switch);
            let step = |to: usize| {
                let cost = |from: usize| {
                    let share = if from == to { 1.0 - switch } else { switch / (count - 1).max(1) as f32 };
                    ways[from] - share.max(f32::MIN_POSITIVE).ln()
                };
                (0..count).map(|from| (cost(from), from)).min_by(|a, b| a.0.total_cmp(&b.0)).unwrap_or((0.0, to))
            };
            let mut next: Vec<(f32, usize)> = (0..count).map(step).collect();
            if let Some(key) = &key {
                let (costs, least) = self.costs_of_word(&befores, key);
                for ((share, way), cost) in shares.iter_mut().zip(&mut next).zip(&costs) {
                    *share *= (least - cost).exp();
                    way.0 += cost;
                }
                let sum: f32 = shares.iter().sum();
                shares.iter_mut().for_each(|share| *share /= sum);
            }
            for (judge, before) in self.judges.iter().zip(&mut befores) {
                *before = key.as_ref().map(|key| judge.after(before, key)).unwrap_or_default();
            }
            steps.push(next.iter().map(|way| way.1).collect());
            ways = next.into_iter().map(|way| way.0).collect();
            switch = SWITCH;
        }
        let mut words = vec![0; steps.len()];
        let mut language = likeliest(&ways);
        for (word, step) in words.iter_mut().zip(&steps).rev() {
            *word = language;
            language = step[language];
        }
        let leans = switched(&shares, switch).iter().map(|share| -share.max(f32::MIN_POSITIVE).ln()).collect();
        Reading { leans, words }
    }
}

/// The one that costs least.
fn likeliest(costs: &[f32]) -> usize {
    (0..costs.len()).min_by(|&a, &b| costs[a].total_cmp(&costs[b])).unwrap_or(0)
}

/// How likely each language is for the next word, if it is another one this often.
fn switched(shares: &[f32], switch: f32) -> Vec<f32> {
    let others = (shares.len() - 1).max(1) as f32;
    let sum: f32 = shares.iter().sum();
    shares.iter().map(|share| share * (1.0 - switch) + (sum - share) * switch / others).collect()
}

/// The cost of a word that is there, in one language.
fn cost_of(judge: &Judge, before: &Before, key: &str) -> f32 {
    let entry = judge.find(key).or_else(|| key.strip_suffix("'s").and_then(|owner| judge.find(owner)));
    entry.map_or_else(|| judge.cost_of_unlisted(key), |entry| judge.cost(before, entry))
}

/// Makes one meaning of those that are the same word in several languages.
pub(crate) fn merge(meanings: Vec<Meaning>) -> Vec<Meaning> {
    let mut merged: Vec<Meaning> = Vec::new();
    for meaning in meanings {
        match merged.iter_mut().find(|best| best.key == meaning.key) {
            Some(best) => {
                let less = if best.cost <= meaning.cost { meaning } else { std::mem::replace(best, meaning) };
                add(best, less);
            }
            None => merged.push(meaning),
        }
    }
    merged
}

/// Adds `less`, the same word in another language, to `best`, which is likelier.
fn add(best: &mut Meaning, less: Meaning) {
    let share = 1.0 / (1.0 + (best.cost - less.cost).exp());
    best.cost += share.ln();
    match (&mut best.entry, less.entry) {
        // a word that is only known from texts is listed in lowercase, whether it is a name or not
        (Some(known), Some(other)) if known.hidden && !other.hidden && other.tells_names => {
            best.text = less.text;
            *known = other;
        }
        (Some(known), Some(other)) if other.hidden && !known.hidden && known.tells_names => {}
        (Some(known), Some(other)) => {
            // how likely the other language writes it the same way
            let same = if less.text == best.text {
                other.sure
            } else if other.other.as_ref() == Some(&best.text) {
                1.0 - other.sure
            } else {
                0.0
            };
            known.sure = share * known.sure + (1.0 - share) * same;
            known.hidden &= other.hidden;
            if known.other.is_none() && less.text != best.text {
                known.other = Some(less.text);
            }
        }
        (None, Some(other)) => {
            best.text = less.text;
            best.entry = Some(Known { sure: (1.0 - share) * other.sure, ..other });
        }
        _ => {}
    }
}
