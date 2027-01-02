// SPDX-License-Identifier: GPL-3.0-only
//! Checks the spelling of text that is already written, however it was typed.
//!
//! Every sentence is read in the language it fits best. A word is marked if no language has it, or if the sentence
//! shows that another one was meant, like "god" in "a god job". For that each word counts as typed with perfect taps.

use std::ops::Range;
use std::sync::Arc;

use crate::correct::{Judge, Typed, starts_sentence};
use crate::decode::Tap;
use crate::recent::Recent;
use crate::revise::{Finished, Input, Weighed};
use crate::text::{self, Token};
use crate::{Engine, Touch};

/// How much more likely another language must make a sentence than the first one.
const OTHER_LANGUAGE: f32 = 2.0;
/// How much the rest of the text counts for the language of a sentence. It decides about short ones like "Super!".
const REST_OF_TEXT: f32 = 0.2;
/// Texts with more words than this say what language they are in.
const FEW_WORDS: usize = 2;
/// How many words to each side show which language a word is in, if it is in a word list of both.
const WORDS_AROUND: usize = 4;

/// How likely a suggestion must be, compared to the best one.
const WORTH_A_LOOK: f32 = 0.01;
/// How likely an unknown word with a capital must be a slip and not a name.
const SURE_OF_SLIP: f32 = 0.99;
/// How much more a word like "cant" must cost than the same with an apostrophe to be a mistake.
const APOSTROPHE_MISSING: f32 = 5.0;
/// The words that people write together with "is" or "us" and no apostrophe.
const BEFORE_IS: [&str; 11] = ["it", "he", "she", "that", "there", "here", "what", "who", "where", "how", "let"];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Verdict {
    Right,
    /// Not a word, or not written like this.
    Misspelled,
    /// A word, but not the one that was meant here.
    WrongWord,
}

/// A word of a text that was checked.
#[derive(Clone, Debug, PartialEq)]
pub struct Checked {
    /// Where it is in the text, in bytes.
    pub range: Range<usize>,
    pub verdict: Verdict,
    /// What it could be instead, best first. Empty for right words.
    pub suggestions: Vec<String>,
    /// How likely each of them is.
    pub likelihoods: Vec<f32>,
    /// Whether the first suggestion is certain.
    pub is_certain: bool,
}

/// Words in a row, with nothing like a number between them.
pub(crate) type Run<'a> = Vec<(usize, &'a str)>;

/// The latest runs of words that were checked, by the text before them and the words: what they can mean, and what each
/// should be if that is certain. In a longer text, only the last run changes while the user types.
pub(crate) type RecentRuns = Recent<(String, Vec<String>), Arc<(Option<Weighed>, Vec<Option<String>>)>, 64>;

/// Checks all words of `text`, with up to `limit` suggestions for each. The first one of `engines` has the language
/// that is most likely. Words with digits and addresses are left out.
pub fn check(engines: &[&Engine], text: &str, limit: usize) -> Vec<Checked> {
    let judges: Vec<Judge> = engines.iter().map(|engine| Judge { expects_plain: false, ..engine.judge() }).collect();
    let sentences = sentences(text);
    let words: Vec<String> = sentences.iter().flatten().flatten().map(|(_, word)| text::key(word)).collect();
    // the letters of one or two words say little, but what they may be slips of says more
    let is_slip = words.len() <= FEW_WORDS && words.iter().all(|key| judges.iter().all(|judge| !judge.is_listed(key)));
    let cost_of = |judge: &Judge, runs: &[Run]| {
        if is_slip { judge.cost_of_slips(runs) } else { judge.cost_of_sentence(runs) }
    };
    let costs: Vec<Vec<f32>> =
        sentences.iter().map(|runs| judges.iter().map(|judge| cost_of(judge, runs)).collect()).collect();
    let everywhere: Vec<f32> =
        (0..judges.len()).map(|language| costs.iter().map(|costs| costs[language]).sum()).collect();
    let mut checked = Vec::new();
    for (runs, costs_here) in sentences.iter().zip(&costs) {
        let cost = |language: usize| {
            let other = if language == 0 { 0.0 } else { OTHER_LANGUAGE };
            costs_here[language] + REST_OF_TEXT * (everywhere[language] - costs_here[language]) + other
        };
        let Some(language) = (0..judges.len()).min_by(|&a, &b| cost(a).total_cmp(&cost(b))) else { break };
        for run in runs {
            check_run(&judges, language, text, run, limit, &mut checked);
        }
    }
    checked
}

pub(crate) fn sentences(text: &str) -> Vec<Vec<Run<'_>>> {
    let mut sentences = vec![vec![Vec::new()]];
    for (range, token) in text::spans(text) {
        let runs = sentences.last_mut().expect("there is always a sentence");
        match token {
            Token::Word(word) => runs.last_mut().expect("there is always a run").push((range.start, word)),
            Token::Other => runs.push(Vec::new()),
            Token::Break => sentences.push(vec![Vec::new()]),
        }
    }
    sentences
}

fn check_run(
    judges: &[Judge],
    language: usize,
    text: &str,
    words: &[(usize, &str)],
    limit: usize,
    checked: &mut Vec<Checked>,
) {
    let Some(&(start, _)) = words.first() else { return };
    let judge = &judges[language];
    let touches: Vec<Vec<Touch>> = words.iter().map(|(_, word)| judge.perfect_taps(word)).collect();
    let question = (text[..start].to_owned(), words.iter().map(|(_, word)| (*word).to_owned()).collect());
    let found = judge.recent.answer(question, |_| {
        let finished: Vec<Finished> = words
            .iter()
            .zip(&touches)
            .map(|(&(_, shown), touches)| Finished { input: Input::Taps(touches), shown })
            .collect();
        let weighed = judge.weigh(&finished, &text[..start], false, words.len());
        // the last word has nothing behind it that could say more
        let last = words.len() - 1;
        let mut corrections = match &weighed {
            Some(weighed) => judge.revise_weighed(&finished, weighed, last),
            None => vec![None; words.len()],
        };
        corrections[last] = judge.suggest_whole(&touches[last], &text[..words[last].0], 1).correction;
        Arc::new((weighed, corrections))
    });
    let (weighed, corrections) = &*found;
    let keys: Vec<String> = words.iter().map(|(_, word)| text::key(word)).collect();
    let is_only_in = |index: usize, is_here: bool| {
        judges
            .iter()
            .enumerate()
            .all(|(other, judge)| judge.is_listed(&keys[index]) == (is_here == (other == language)))
    };
    // where every noun has a capital, or the sentence starts, it does not make a name
    let is_slip = |index: usize| {
        let (start, word) = words[index];
        let typed = Typed::of(word.to_owned());
        let says_nothing = judge.words.has_capital_nouns() || starts_sentence(&text[..start]);
        typed.starts_upper
            && !(typed.is_upper || typed.is_mixed)
            && says_nothing
            && weighed.as_ref().is_some_and(|weighed| weighed.likelihood_of_slip(index) >= SURE_OF_SLIP)
    };
    for (index, &(start, word)) in words.iter().enumerate() {
        let key = &keys[index];
        let is_known = judge.is_word(key);
        let is_foreign = judges.iter().enumerate().any(|(other, judge)| other != language && judge.is_listed(key));
        let around = (index.saturating_sub(WORDS_AROUND)..(index + WORDS_AROUND + 1).min(words.len()))
            .filter(|&other| other != index);
        let count = |is_here| around.clone().filter(|&other| is_only_in(other, is_here)).count();
        let is_in_other_language = || is_foreign && (!is_known || count(false) > count(true));
        // a curly apostrophe is not a mistake, and the suggestions get one too
        let is_curly = word.contains('’');
        let as_in_text = |suggestion: String| if is_curly { suggestion.replace('\'', "’") } else { suggestion };
        let is_in_other_letters = judge.is_in_other_letters(word);
        // "Im" is a German word, but not in "Im tired"
        let with_apostrophe = || {
            let is_here = !is_foreign || count(true) >= count(false);
            judge.with_apostrophe(key).filter(|_| is_here).map(|entry| Typed::of(word.to_owned()).match_case(&entry))
        };
        let correction = corrections[index]
            .clone()
            .filter(|correction| text::key(correction) == *key || !is_in_other_language())
            .or_else(with_apostrophe)
            .map(|correction| text::written_after(&text[..start], correction))
            .map(as_in_text)
            .filter(|_| !is_in_other_letters && !word.starts_with(text::AS_ONE))
            .filter(|correction| correction != word);
        let before = &text[..start];
        let verdict = match &correction {
            // "haus" is always wrong, but "essen" and "Essen" both exist
            Some(correction) if text::key(correction) == *key => {
                let has_other = judge.find(key).is_some_and(|entry| entry.other().is_some());
                if has_other { Verdict::WrongWord } else { Verdict::Misspelled }
            }
            // hidden words include common mistakes, like "dont"
            Some(_) if judge.is_listed(key) && judge.find(key).is_none_or(|entry| !entry.hidden) => Verdict::WrongWord,
            Some(_) => Verdict::Misspelled,
            None if is_known || is_foreign || is_in_other_letters => Verdict::Right,
            None if is_likely_name(word) && !is_slip(index) => Verdict::Right,
            None => Verdict::Misspelled,
        };
        let is_certain = correction.is_some();
        let mut suggestions: Vec<(String, f32)> = correction.into_iter().map(|correction| (correction, 1.0)).collect();
        if verdict != Verdict::Right {
            let mut others = weighed.as_ref().map(|weighed| weighed.others(index)).unwrap_or_default();
            if others.is_empty() {
                let words = judge.suggest_whole(&touches[index], before, limit).words;
                others.extend(words.into_iter().map(|word| (word, 0.0)));
            }
            let least = others[..].first().map_or(0.0, |best| best.1 * WORTH_A_LOOK);
            for (other, share) in others.into_iter().map(|(other, share)| (as_in_text(other), share)) {
                let is_new = other != word && suggestions.iter().all(|suggestion| suggestion.0 != other);
                if suggestions.len() < limit && share >= least && is_new {
                    suggestions.push((other, share));
                }
            }
        }
        let (suggestions, likelihoods) = suggestions.into_iter().unzip();
        checked.push(Checked { range: start..start + word.len(), verdict, suggestions, likelihoods, is_certain });
    }
}

/// Whether an unknown word that nothing else is certain about may be a name, an abbreviation or a single letter.
fn is_likely_name(word: &str) -> bool {
    let typed = Typed::of(word.to_owned());
    typed.key.chars().count() == 1 || typed.starts_upper || typed.is_mixed
}

impl Judge<'_> {
    /// Taps that hit the middle of each key of `word`.
    pub fn perfect_taps(&self, word: &str) -> Vec<Touch> {
        let tap = |typed: char| {
            let key = self.keyboard.keys.iter().find(|key| typed.to_lowercase().eq([key.0]));
            // a letter that has no key says nothing about others
            let (x, y) = key.map_or((f32::NAN, f32::NAN), |key| (key.1, key.2));
            Touch { x, y, time_ms: 0, typed: if text::is_apostrophe(typed) { '\'' } else { typed } }
        };
        word.chars().map(tap).collect()
    }

    /// What it costs to write a sentence in this language. High if it is in another one.
    pub fn cost_of_sentence(&self, runs: &[Run]) -> f32 {
        let mut cost = 0.0;
        for run in runs {
            let mut before = self.before("");
            for (_, word) in run {
                let key = text::key(word);
                cost += match self.find(&key) {
                    Some(entry) => self.cost(&before, entry),
                    None => self.cost_of_unlisted(&key),
                };
                before = self.after(&before, &key);
            }
        }
        cost
    }

    /// The word that `key` is without its apostrophe, like "I'm" for "im", if it is hardly ever anything else.
    fn with_apostrophe(&self, key: &str) -> Option<String> {
        if self.is_wanted(key) || !key.is_ascii() {
            return None;
        }
        let own = self.find(key).filter(|entry| !entry.hidden).map_or(f32::INFINITY, |entry| entry.cost);
        let ends = (1..key.len()).rev().take(2).map(|at| format!("{}'{}", &key[..at], &key[at..]));
        // "tvs" are more than one
        let is_short = |key: &String| key.strip_suffix("'s").is_none_or(|start| BEFORE_IS.contains(&start));
        let entry = ends.filter(is_short).filter_map(|key| self.find(&key)).find(|entry| !entry.hidden)?;
        (own - entry.cost >= APOSTROPHE_MISSING).then(|| self.write(&self.before(""), entry).0)
    }

    /// What it costs to write these words in this language, if none of them is listed: as they are, or as a slip.
    fn cost_of_slips(&self, runs: &[Run]) -> f32 {
        let cost = |word: &str| {
            let taps: Vec<Tap> = self.perfect_taps(word).iter().map(|touch| Tap::new(self.keyboard, touch)).collect();
            let typed = Typed::of(word.to_owned());
            let meant = self.meanings(&typed, &taps, &self.before("")).0;
            let meant = meant.iter().filter(|meaning| meaning.entry.as_ref().is_some_and(|known| !known.hidden));
            meant.map(|meaning| meaning.cost).fold(self.cost_of_unlisted(&typed.key), f32::min)
        };
        runs.iter().flatten().map(|(_, word)| cost(word)).sum()
    }

    /// Whether `word` has letters that nobody needs for this language, like an English word in a Russian text. Nothing can be
    /// said about it.
    pub fn is_in_other_letters(&self, word: &str) -> bool {
        let is_cyrillic = self.keyboard.keys.iter().any(|key| text::is_cyrillic(key.0));
        !self.keyboard.keys.is_empty()
            && word.chars().any(|letter| letter.is_alphabetic() && text::is_cyrillic(letter) != is_cyrillic)
    }

    /// Whether `key` is listed or made of words that are.
    fn is_word(&self, key: &str) -> bool {
        self.is_listed(key) || self.words.is_compound(key)
    }
}
