// SPDX-License-Identifier: GPL-3.0-only
//! The word list, stored as a trie over lowercase letters.
//!
//! All costs in the engine are negative natural logarithms of probabilities, so that they can be added up.

use std::collections::HashMap;

use crate::spelling::Spelling;
use crate::text;

/// What every letter costs that the user has not typed yet, so that short completions come first.
pub(crate) const COST_PER_MISSING_LETTER: f32 = 0.25;

pub(crate) const ROOT: usize = 0;

#[derive(Default)]
struct Node {
    /// Index of the first child. Children are next to each other, sorted by letter.
    first_child: u32,
    children: u16,
    letter: char,
    /// Index into [`Words::entries`], plus one. Zero if no word ends here.
    word: u32,
    /// The lowest cost of ending at this node or anywhere below it.
    best: f32,
}

/// A word from the list.
#[derive(Clone, Debug)]
pub(crate) struct Entry {
    /// The word as it is looked up: in lowercase.
    pub key: String,
    /// The word as it is usually written.
    pub text: String,
    /// The cost of the word, however it is written.
    pub cost: f32,
    /// Never offer this word, but don't change it either.
    pub hidden: bool,
    /// The other way to write the word and what that costs, if the sentence decides, like "Essen" and "essen" in German.
    pub other: Option<(String, f32)>,
}

pub struct Words {
    nodes: Vec<Node>,
    entries: Vec<Entry>,
    /// The words that a word is written for by mistake, by its key, and whether that is a common slip.
    confused: HashMap<String, Vec<(String, bool)>>,
    pub(crate) spelling: Spelling,
}

impl Default for Words {
    /// A list without words.
    fn default() -> Self {
        Self::new(Vec::new())
    }
}

/// The cost of a word with this Zipf frequency, the base-10 logarithm of its uses per billion words.
pub(crate) fn cost_of(zipf: f32) -> f32 {
    (9.0 - zipf.clamp(0.0, 8.0)) * std::f32::consts::LN_10
}

impl Words {
    /// Reads lines of a word, a tab, and its Zipf frequency. Words to leave alone but never offer have another tab
    /// and "hidden". Lines that start with "=" and a tab have words that are written for each other, or with ">"
    /// the ones on the right that the one on the left is often written for. Everything else is skipped.
    pub fn parse(text: &str) -> Self {
        let entries = text.lines().filter_map(|line| {
            let mut fields = line.split('\t');
            let (word, zipf) = (fields.next()?, fields.next()?.trim().parse::<f32>().ok()?);
            if word.is_empty() || !zipf.is_finite() {
                return None;
            }
            let hidden = fields.next().is_some_and(|field| field.trim() == "hidden");
            Some(Entry { key: text::key(word), text: word.to_owned(), cost: cost_of(zipf), hidden, other: None })
        });
        let mut words = Self::new(entries.collect());
        for group in text.lines().filter_map(|line| line.strip_prefix("=\t")) {
            let (written, meant, is_common) = match group.split_once('>') {
                Some((written, meant)) => (written, meant, true),
                None => (group, group, false),
            };
            for word in written.split_whitespace().map(text::key) {
                let others = meant.split_whitespace().map(text::key).filter(|other| *other != word);
                let others: Vec<_> = others.map(|other| (other, is_common)).collect();
                words.confused.entry(word).or_default().extend(others);
            }
        }
        words
    }

    pub(crate) fn new(mut entries: Vec<Entry>) -> Self {
        entries.sort_by(|a, b| a.key.cmp(&b.key).then(a.cost.total_cmp(&b.cost)));
        entries.dedup_by(|later, first| {
            let is_same = later.key == first.key;
            if is_same && later.text != first.text && first.other.is_none() {
                let both = (-first.cost).exp() + (-later.cost).exp();
                first.cost = -both.ln();
                first.other = Some((std::mem::take(&mut later.text), later.cost));
            }
            is_same
        });
        let letters: Vec<Vec<char>> = entries.iter().map(|entry| entry.key.chars().collect()).collect();

        // Build breadth first, so that the children of a node end up next to each other.
        let mut nodes = vec![Node { best: f32::INFINITY, ..Node::default() }];
        let mut pending = vec![(ROOT, 0..entries.len(), 0)];
        let mut next = 0;
        while next < pending.len() {
            let (node, mut range, depth) = pending[next].clone();
            next += 1;
            if range.start < range.end && letters[range.start].len() == depth {
                nodes[node].word = range.start as u32 + 1;
                range.start += 1;
            }
            nodes[node].first_child = nodes.len() as u32;
            while range.start < range.end {
                let letter = letters[range.start][depth];
                let end = range.start + letters[range.clone()].partition_point(|word| word[depth] <= letter);
                pending.push((nodes.len(), range.start..end, depth + 1));
                nodes.push(Node { letter, best: f32::INFINITY, ..Node::default() });
                nodes[node].children += 1;
                range.start = end;
            }
        }
        // Children always come after their parent, so going backwards sees them first.
        for index in (0..nodes.len()).rev() {
            let own = nodes[index].word.checked_sub(1).map_or(f32::INFINITY, |word| entries[word as usize].cost);
            let below = Self::child_range(&nodes[index])
                .map(|child| nodes[child].best + COST_PER_MISSING_LETTER)
                .fold(f32::INFINITY, f32::min);
            nodes[index].best = own.min(below);
        }
        let spelling = Spelling::of(&letters);
        Words { nodes, entries, confused: HashMap::new(), spelling }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    fn child_range(node: &Node) -> std::ops::Range<usize> {
        node.first_child as usize..node.first_child as usize + node.children as usize
    }

    pub(crate) fn children(&self, node: usize) -> impl Iterator<Item = (usize, char)> + '_ {
        Self::child_range(&self.nodes[node]).map(|child| (child, self.nodes[child].letter))
    }

    pub(crate) fn child(&self, node: usize, letter: char) -> Option<usize> {
        self.children(node).find(|child| child.1 == letter).map(|child| child.0)
    }

    pub(crate) fn letter(&self, node: usize) -> char {
        self.nodes[node].letter
    }

    /// The lowest cost of a word that starts with the letters up to `node`.
    pub(crate) fn best(&self, node: usize) -> f32 {
        self.nodes[node].best
    }

    /// The word that ends at `node`.
    pub(crate) fn word(&self, node: usize) -> Option<&Entry> {
        let index = self.nodes[node].word.checked_sub(1)?;
        Some(&self.entries[index as usize])
    }

    /// The words that people write `key` for by mistake, and whether that is a common slip.
    pub(crate) fn confused(&self, key: &str) -> impl Iterator<Item = (&Entry, bool)> {
        let others = self.confused.get(key).into_iter().flatten();
        others.filter_map(|(other, is_common)| Some((self.find(other)?, *is_common)))
    }

    pub(crate) fn find(&self, key: &str) -> Option<&Entry> {
        let node = key.chars().try_fold(ROOT, |node, letter| self.child(node, letter))?;
        self.word(node)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_words_and_best_costs() {
        let words = Words::parse("the\t7.5\nthen\t6\nMonday\t5\nbroken line\n\t10\nx\tlevel\n");
        assert_eq!(words.len(), 3);
        assert_eq!(words.find("monday").unwrap().text, "Monday");
        assert!(words.find("th").is_none());
        let th = words.child(words.child(ROOT, 't').unwrap(), 'h').unwrap();
        assert!((words.best(th) - (cost_of(7.5) + COST_PER_MISSING_LETTER)).abs() < 1e-6);
        assert!(words.child(ROOT, 'x').is_none());
    }

    #[test]
    fn keeps_the_more_common_spelling() {
        let words = Words::parse("Polish\t3\npolish\t4.5\nrare\t1\nbad\t5\thidden\n");
        let polish = words.find("polish").unwrap();
        assert_eq!(polish.text, "polish");
        assert_eq!(polish.other, Some(("Polish".to_owned(), cost_of(3.0))));
        assert!(polish.cost < cost_of(4.5));
        assert!(words.find("rare").unwrap().other.is_none());
        assert!(words.find("bad").unwrap().hidden);
    }

    #[test]
    fn knows_which_words_are_confused() {
        let words = Words::parse("your\t6\nyou're\t6\n=\tyour you're missing\n=\tyour > you're\n");
        assert_eq!(words.len(), 2);
        let others = |key| words.confused(key).map(|(entry, slip)| (entry.text.as_str(), slip)).collect::<Vec<_>>();
        assert_eq!(others("you're"), [("your", false)]);
        assert_eq!(others("your"), [("you're", false), ("you're", true)]);
        assert_eq!(words.confused("missing").count(), 2);
        assert_eq!(words.confused("you").count(), 0);
    }

    #[test]
    fn empty_list_has_no_words() {
        assert!(Words::parse("").is_empty());
    }
}
