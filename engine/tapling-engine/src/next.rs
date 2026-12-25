// SPDX-License-Identifier: GPL-3.0-only
//! Offers the next word before anything is typed for it.
//!
//! The network and the counted words of each language say what anyone may write next, and the text before the cursor
//! says how likely each language is. What this person tends to write is mixed in after that, see [`Habits`].

use std::collections::HashMap;

use crate::correct::{Judge, offer_glided};
use crate::habits::Habits;
use crate::languages::Languages;
use crate::{Capitals, Engine};

/// How many of the likeliest words of each language to look at more closely.
const POOL: usize = 200;
/// How much the network and the counted words each count. Tuned on people's blogs and messages.
const SCORED: f32 = 0.5;
const COUNTED: f32 = 0.6;

impl Engine {
    /// Returns up to `limit` words that may come after the text `before`, best first.
    pub fn next(&self, before: &str, habits: &Habits, capitals: Capitals, limit: usize) -> Vec<String> {
        Languages::new(&[self]).next(before, habits, capitals, limit)
    }
}

impl Languages<'_> {
    /// Works like [`Engine::next`], with words of all languages.
    pub fn next(&self, before_text: &str, habits: &Habits, capitals: Capitals, limit: usize) -> Vec<String> {
        let place = habits.before(before_text);
        let own: Vec<&str> = habits.followers(place).collect();
        // how likely each word is, and the language that it is most likely in
        let mut found: HashMap<&str, (f32, usize, f32)> = HashMap::new();
        for (index, (judge, lean)) in self.judges.iter().zip(self.leans(before_text)).enumerate() {
            for (key, likely) in judge.next_words(before_text, &own) {
                let likely = likely * (-lean).exp();
                let word = found.entry(key).or_insert((0.0, index, likely));
                word.0 += likely;
                if likely > word.2 {
                    (word.1, word.2) = (index, likely);
                }
            }
        }
        habits.adapt(place, found.iter_mut().map(|(key, word)| (*key, &mut word.0)));
        let mut found: Vec<(&str, f32, usize)> = found.into_iter().map(|(key, word)| (key, word.0, word.1)).collect();
        found.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(b.0)));
        let written = found.into_iter().filter(|word| word.1 > 0.0).filter_map(|(key, _, index)| {
            let judge = &self.judges[index];
            Some(judge.write(&judge.before(before_text), judge.find(key)?))
        });
        offer_glided(written, capitals, limit)
    }
}

impl<'a> Judge<'a> {
    /// The likeliest words after `before_text` and those of `own` that may be offered, and how likely each one is. That
    /// is zero for words that the network does not know.
    fn next_words<'b>(&self, before_text: &str, own: &[&'b str]) -> Vec<(&'b str, f32)>
    where
        'a: 'b,
    {
        let mut words: Vec<(&str, Option<f32>)> = Vec::new();
        if let Some(net) = self.net {
            let logs = net.likelihoods(&net.place(before_text, "", false));
            let mut order: Vec<usize> = (1..logs.len()).collect();
            if order.len() > POOL {
                order.select_nth_unstable_by(POOL, |&a, &b| logs[b].total_cmp(&logs[a]));
                order.truncate(POOL);
            }
            words = order.into_iter().map(|word| (net.key(word), Some(logs[word]))).collect();
            for &key in own {
                if words.iter().all(|word| word.0 != key) {
                    words.push((key, net.find(key).map(|word| logs[word])));
                }
            }
        } else {
            words.extend(own.iter().map(|&key| (key, None)));
        }
        let before = self.before(before_text);
        // both see the same text, so together they would be too sure of themselves
        let (mut all, mut mixed) = (0.0, 0.0);
        let mut found: Vec<(&str, f32)> = Vec::new();
        for (key, log) in words {
            let Some(entry) = self.find(key).filter(|entry| !entry.hidden) else { continue };
            let likely = log.map_or(0.0, |log| (SCORED * log - COUNTED * self.cost(&before, entry)).exp());
            all += log.map_or(0.0, f32::exp);
            mixed += likely;
            found.push((key, likely));
        }
        if mixed > 0.0 {
            found.iter_mut().for_each(|word| word.1 *= all / mixed);
        }
        found
    }
}
