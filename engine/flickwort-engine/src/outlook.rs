// SPDX-License-Identifier: GPL-3.0-only
//! How likely each word is as the next one, for the person who types.
//!
//! The network and the counted words of each language say what anyone may write next, and the text before the cursor
//! says how likely each language is. What this person tends to write is mixed in after that, see
//! [`Habits`](crate::Habits).

use std::sync::Arc;

use crate::context::Before;
use crate::correct::{Judge, Known};
use crate::habits::{self, Habits};
use crate::languages::Languages;
use crate::net::Expected;
use crate::recent::Recent;
use crate::words::Entry;

/// How much the network and the counted words each count. Tuned on people's blogs and messages.
const SCORED: f32 = 0.5;
const COUNTED: f32 = 0.5;
/// How many of the likeliest words to compare with the network alone, to find out how likely the mix of both is.
const COMPARED: usize = 200;

/// What [`View::find_level`] found for the latest texts. It stays the same for all letters of a word.
pub(crate) type Levels = Recent<String, f32, 4>;

/// What the languages expect after a text.
pub(crate) struct Outlook<'a> {
    /// What this person tends to write, and what that knows about the text.
    habits: Option<(&'a Habits, habits::Before)>,
    views: Vec<View<'a>>,
}

/// What one language expects.
struct View<'a> {
    judge: Judge<'a>,
    before: Before,
    /// The cost of being in this language.
    lean: f32,
    expected: Option<Arc<Expected>>,
    /// What to add to the logarithm of the mix to make it as likely as the network says.
    level: f32,
}

impl<'a> View<'a> {
    fn new(judge: Judge<'a>, before_text: &str, lean: f32) -> Self {
        let before = judge.before(before_text);
        let expected = judge.net.map(|net| net.expect(before_text));
        let mut view = View { judge, before, lean, expected, level: 0.0 };
        view.level = judge.levels.answer(before_text.to_owned(), |_| view.find_level());
        view
    }

    /// Both the network and the counted words see the same text, so together they would be too sure of themselves.
    fn find_level(&self) -> f32 {
        let (mut all, mut mixed) = (0.0, 0.0);
        for (key, log) in self.likeliest(COMPARED) {
            let Some(entry) = self.judge.find(key).filter(|entry| !entry.hidden) else { continue };
            all += log.exp();
            mixed += self.mix(log, entry).exp();
        }
        if mixed > 0.0 { (all / mixed).ln() } else { 0.0 }
    }

    fn mix(&self, log: f32, entry: Entry) -> f32 {
        SCORED * log - COUNTED * self.judge.cost(&self.before, entry) + self.level
    }

    /// The likeliest words for the network, best first, and the logarithm of how likely each one is.
    fn likeliest(&self, count: usize) -> impl Iterator<Item = (&'a str, f32)> {
        let words = self.judge.net.zip(self.expected.as_deref()).into_iter();
        words.flat_map(move |(net, expected)| {
            expected.likeliest.iter().take(count).map(move |&word| (net.key(word), expected.logs[word]))
        })
    }

    /// How likely `entry` is, among the words of all languages.
    fn likely(&self, entry: Entry) -> f32 {
        let log = self.judge.net.zip(self.expected.as_ref()).and_then(|(net, expected)| {
            let word = net.find(entry.key)?;
            Some(expected.logs[word])
        });
        // words that the network does not know are only counted
        let log = log.map_or_else(|| -self.judge.cost(&self.before, entry), |log| self.mix(log, entry));
        (log - self.lean).exp()
    }
}

impl<'a> Outlook<'a> {
    /// `leans` is what [`Languages::leans`] says about the same text.
    pub fn new(languages: &Languages<'a>, before_text: &str, leans: &[f32]) -> Self {
        let views = languages.judges.iter().zip(leans).map(|(judge, lean)| View::new(*judge, before_text, *lean));
        let habits = languages.habits.map(|habits| (habits, habits.before(before_text)));
        Outlook { habits, views: views.collect() }
    }

    /// The likeliest words for each language, best first, and the logarithm of how likely each one is there.
    pub fn likeliest(&self, count: usize) -> impl Iterator<Item = impl Iterator<Item = (&'a str, f32)>> {
        self.views.iter().map(move |view| view.likeliest(count).map(|(key, log)| (key, log - view.lean)))
    }

    /// The words that this person has written before after the same words.
    pub fn own(&self) -> impl Iterator<Item = &'a str> {
        self.habits.into_iter().flat_map(|(habits, before)| habits.followers(before))
    }

    /// How likely each of `keys` is as the next word. Each one can only be there once.
    pub fn likely(&self, keys: &[&str]) -> Vec<f32> {
        let likely =
            |key: &&str| -> f32 { self.views.iter().filter_map(|view| Some(view.likely(view.judge.find(key)?))).sum() };
        let mut all: Vec<f32> = keys.iter().map(likely).collect();
        if let Some((habits, before)) = self.habits {
            habits.adapt(before, keys.iter().copied().zip(&mut all));
        }
        all
    }

    /// How to write a word here, in the language that it is likeliest in, and what it costs there without a sentence.
    /// Languages that may not offer it only count if no other one has it.
    pub fn write(&self, key: &str) -> Option<(String, Known, f32)> {
        let found = self.views.iter().filter_map(|view| {
            let entry = view.judge.find(key)?;
            Some((view.likely(entry), view, entry))
        });
        let (_, view, entry) = found.max_by(|a, b| b.2.hidden.cmp(&a.2.hidden).then(a.0.total_cmp(&b.0)))?;
        let (text, known) = view.judge.write(&view.before, entry);
        Some((text, known, entry.cost))
    }
}
