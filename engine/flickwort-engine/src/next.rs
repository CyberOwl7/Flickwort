// SPDX-License-Identifier: GPL-3.0-only
//! Offers the next word before anything is typed for it.

use std::collections::HashSet;

use crate::correct::offer_glided;
use crate::languages::Languages;
use crate::outlook::Outlook;
use crate::{Capitals, text};

/// How many of the likeliest words of each language to look at more closely.
const POOL: usize = 200;

impl Languages<'_> {
    /// Returns up to `limit` words that may come after the text `before_text`, best first.
    pub fn next(&self, before_text: &str, capitals: Capitals, limit: usize) -> Vec<String> {
        let outlook = Outlook::new(self, before_text, &self.leans(before_text));
        let keys: HashSet<&str> = outlook.likeliest(POOL).flatten().map(|(key, _)| key).chain(outlook.own()).collect();
        let keys: Vec<&str> = keys.into_iter().collect();
        let mut found: Vec<(&str, f32)> = keys.iter().copied().zip(outlook.likely(&keys)).collect();
        found.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(b.0)));
        let written = found.into_iter().filter_map(|(key, _)| {
            let (text, known, _) = outlook.write(key)?;
            (!known.hidden).then(|| (text::written_after(before_text, text), known))
        });
        offer_glided(written, capitals, limit)
    }
}
