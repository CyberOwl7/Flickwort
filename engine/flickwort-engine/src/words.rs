// SPDX-License-Identifier: GPL-3.0-only
//! The word list, stored as a trie over lowercase letters.
//!
//! All costs in the engine are negative natural logarithms of probabilities, so that they can be added up.

use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::ops::Range;

use crate::spelling::Spelling;
use crate::text;

/// What every letter costs that the user has not typed yet, so that short completions come first.
pub(crate) const COST_PER_MISSING_LETTER: f32 = 0.25;

/// The shortest word that can be a part of a longer one, and how common it must be. Shorter ones are only parts if they
/// are nouns, because "wichtich" is not made of "Wicht" and "ich".
const SHORTEST_PART: usize = 4;
const SHORTEST_NOUN: usize = 3;
const RAREST_PART: f32 = 2.5;

/// The shortest part of a word that can have different endings.
const SHORTEST_STEM: usize = 2;

pub(crate) const ROOT: usize = 0;

#[derive(Default)]
struct Node {
    /// Index of the first child. Children are next to each other, sorted by letter.
    first_child: u32,
    /// The letter, and below it the number of children in [`CHILD_BITS`].
    letter_and_children: u32,
    /// Index into [`Words::entries`], plus one. Zero if no word ends here.
    word: u32,
    /// The lowest cost of ending at this node or anywhere below it.
    best: f32,
}

/// All that is left of 32 bits next to a letter.
const CHILD_BITS: u32 = 11;

impl Node {
    fn new(letter: char) -> Self {
        Node { letter_and_children: u32::from(letter) << CHILD_BITS, best: f32::INFINITY, ..Node::default() }
    }

    fn letter(&self) -> char {
        char::from_u32(self.letter_and_children >> CHILD_BITS).unwrap_or_default()
    }

    fn children(&self) -> Range<usize> {
        let count = self.letter_and_children & ((1 << CHILD_BITS) - 1);
        self.first_child as usize..(self.first_child + count) as usize
    }
}

/// A word to make a list of.
pub(crate) struct Word<'a> {
    /// The word as it is written.
    pub text: &'a str,
    pub cost: f32,
    /// Never offer this word, but don't change it either.
    pub hidden: bool,
}

/// A word from the list.
#[derive(Clone, Copy)]
pub(crate) struct Entry<'a> {
    /// The word as it is looked up: in lowercase.
    pub key: &'a str,
    /// The cost of the word, however it is written.
    pub cost: f32,
    pub hidden: bool,
    text: Written<'a>,
    other: Option<(Written<'a>, f32)>,
}

/// How a word is written, compared to its key.
#[derive(Clone, Copy)]
enum Written<'a> {
    Same,
    Capital,
    As(&'a str),
}

impl Written<'_> {
    fn text(self, key: &str) -> String {
        match self {
            Written::Same => key.to_owned(),
            Written::Capital => text::capitalized(key),
            Written::As(text) => text.to_owned(),
        }
    }
}

impl Entry<'_> {
    /// The word as it is usually written.
    pub fn text(&self) -> String {
        self.text.text(self.key)
    }

    /// The other way to write the word and what that costs, if the sentence decides, like "Essen" and "essen" in German.
    pub fn other(&self) -> Option<(String, f32)> {
        self.other.map(|(written, cost)| (written.text(self.key), cost))
    }
}

/// An [`Entry`] in the least space, because there are hundreds of thousands. Everything else follows from the key.
struct Stored {
    /// Where the key ends in [`Words::keys`]. It starts where the one before ends.
    end: u32,
    cost: f32,
    /// The cost of the other way to write the word. Infinite if there is none.
    other_cost: f32,
    hidden: bool,
    /// Whether the word is usually written with a capital, and the other way without.
    capital: bool,
}

pub struct Words {
    nodes: Vec<Node>,
    /// The words, sorted by key.
    entries: Vec<Stored>,
    /// All keys in a row.
    keys: String,
    /// The words that are not just written like their key or with a capital, like "iPhone", by their index. The second
    /// one is the other way to write them.
    unusual: HashMap<usize, (String, Option<String>)>,
    /// The words that a word is written for by mistake, by its key, and whether that is a common slip.
    confused: HashMap<String, Vec<(String, bool)>>,
    /// The endings that people mix up, like "s" and none in "he go".
    endings: Vec<String>,
    /// The words that are written on purpose, like "yea".
    kept: HashSet<String>,
    /// What can be between two words that make a longer one. Empty for languages that write them apart.
    joints: Vec<String>,
    /// The words that the user does not want to see, by their index, in order.
    hidden_by_user: Vec<usize>,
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
    /// the ones on the right that the one on the left is often written for. A line that starts with "~" and a tab has the
    /// endings that make other forms of a word, and one with "!" has words that are written on purpose. The
    /// one with "+" has the letters that can join two words into a longer one. Everything else is skipped.
    pub fn parse(text: &str) -> Self {
        let entries = text.lines().filter_map(|line| {
            let mut fields = line.split('\t');
            let (word, zipf) = (fields.next()?, fields.next()?.trim().parse::<f32>().ok()?);
            if word.is_empty() || !zipf.is_finite() {
                return None;
            }
            let hidden = fields.next().is_some_and(|field| field.trim() == "hidden");
            Some(Word { text: word, cost: cost_of(zipf), hidden })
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
        let endings = text.lines().filter_map(|line| line.strip_prefix("~\t")).flat_map(str::split_whitespace);
        words.endings = endings.map(str::to_owned).collect();
        let kept = text.lines().filter_map(|line| line.strip_prefix("!\t")).flat_map(str::split_whitespace);
        words.kept = kept.map(text::key).collect();
        if let Some(joints) = text.lines().find_map(|line| line.strip_prefix("+\t")) {
            words.joints = std::iter::once("").chain(joints.split_whitespace()).map(str::to_owned).collect();
        }
        words
    }

    pub(crate) fn new(words: Vec<Word<'_>>) -> Self {
        let key = |text| match text::key(text) {
            key if key == text => Cow::Borrowed(text), // most are, and there are many
            key => Cow::Owned(key),
        };
        let mut words: Vec<(Cow<str>, Word)> = words.into_iter().map(|word| (key(word.text), word)).collect();
        words.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.cost.total_cmp(&b.1.cost)));
        let mut keys = String::with_capacity(words.iter().map(|word| word.0.len()).sum());
        let mut entries: Vec<Stored> = Vec::with_capacity(words.len());
        let mut unusual = HashMap::new();
        for same in words.chunk_by(|a, b| a.0 == b.0) {
            let (key, word) = &same[0];
            let other = same[1..].iter().map(|other| &other.1).find(|other| other.text != word.text);
            let is_capital = |text: &str| text != key && text::is_capitalized(text, key);
            let is_usual = |text: &str| text == key || is_capital(text);
            if !is_usual(word.text) || other.is_some_and(|other| !is_usual(other.text)) {
                unusual.insert(entries.len(), (word.text.to_owned(), other.map(|other| other.text.to_owned())));
            }
            keys.push_str(key);
            entries.push(Stored {
                end: keys.len() as u32,
                cost: other.map_or(word.cost, |other| -((-word.cost).exp() + (-other.cost).exp()).ln()),
                other_cost: other.map_or(f32::INFINITY, |other| other.cost),
                hidden: word.hidden,
                capital: is_capital(word.text),
            });
        }
        drop(words);

        let mut letters: Vec<char> = Vec::with_capacity(keys.len());
        let mut start = 0;
        let ranges: Vec<Range<u32>> = entries
            .iter()
            .map(|entry| {
                let first = letters.len() as u32;
                letters.extend(keys[start..entry.end as usize].chars());
                start = entry.end as usize;
                first..letters.len() as u32
            })
            .collect();
        let letters_of = |word: usize| &letters[ranges[word].start as usize..ranges[word].end as usize];

        // Build breadth first, so that the children of a node end up next to each other.
        let new_letters = |word: usize| {
            let before = word.checked_sub(1).map_or(&[][..], letters_of);
            letters_of(word).len() - letters_of(word).iter().zip(before).take_while(|(a, b)| a == b).count()
        };
        let mut nodes = Vec::with_capacity(1 + (0..entries.len()).map(new_letters).sum::<usize>());
        nodes.push(Node::new('\0'));
        let mut level: Vec<Range<usize>> = std::iter::once(0..entries.len()).collect();
        let mut next = 0;
        for depth in 0.. {
            let mut below = Vec::new();
            for mut range in level {
                let node = next;
                next += 1;
                if range.start < range.end && letters_of(range.start).len() == depth {
                    nodes[node].word = range.start as u32 + 1;
                    range.start += 1;
                }
                nodes[node].first_child = nodes.len() as u32;
                while range.start < range.end {
                    let letter = letters_of(range.start)[depth];
                    let same = |&word: &usize| letters_of(word)[depth] == letter;
                    let end = range.clone().find(|word| !same(word)).unwrap_or(range.end);
                    if nodes.len() - nodes[node].first_child as usize == (1 << CHILD_BITS) - 1 {
                        break; // no alphabet is that large
                    }
                    below.push(range.start..end);
                    nodes.push(Node::new(letter));
                    nodes[node].letter_and_children += 1;
                    range.start = end;
                }
            }
            if below.is_empty() {
                break;
            }
            level = below;
        }
        // Children always come after their parent, so going backwards sees them first.
        for index in (0..nodes.len()).rev() {
            let own = nodes[index].word.checked_sub(1).map_or(f32::INFINITY, |word| entries[word as usize].cost);
            let below = nodes[index].children().map(|child| nodes[child].best + COST_PER_MISSING_LETTER);
            nodes[index].best = below.fold(own, f32::min);
        }
        let spelling = Spelling::of(|| (0..entries.len()).map(letters_of));
        entries.shrink_to_fit();
        Words {
            nodes,
            entries,
            keys,
            unusual,
            confused: HashMap::new(),
            endings: Vec::new(),
            kept: HashSet::new(),
            joints: Vec::new(),
            hidden_by_user: Vec::new(),
            spelling,
        }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// How many nodes there are. They are numbered from [`ROOT`].
    pub(crate) fn node_count(&self) -> usize {
        self.nodes.len()
    }

    /// Hides the words with these keys as well, and no longer those of the last call.
    pub(crate) fn hide(&mut self, keys: &[String]) {
        let index_of = |key: &String| {
            let node = key.chars().try_fold(ROOT, |node, letter| self.child(node, letter))?;
            (self.nodes[node].word as usize).checked_sub(1)
        };
        let mut hidden: Vec<usize> = keys.iter().filter_map(index_of).collect();
        hidden.sort_unstable();
        self.hidden_by_user = hidden;
    }

    fn entry(&self, index: usize) -> Entry<'_> {
        let Stored { end, cost, other_cost, hidden, capital } = self.entries[index];
        let hidden = hidden || self.hidden_by_user.binary_search(&index).is_ok();
        let start = index.checked_sub(1).map_or(0, |before| self.entries[before].end);
        let key = &self.keys[start as usize..end as usize];
        let (text, other) = match self.unusual.get(&index) {
            Some((text, other)) => (Written::As(text), other.as_deref().map_or(Written::Same, Written::As)),
            None if capital => (Written::Capital, Written::Same),
            None => (Written::Same, Written::Capital),
        };
        Entry { key, cost, hidden, text, other: other_cost.is_finite().then_some((other, other_cost)) }
    }

    pub(crate) fn children(&self, node: usize) -> impl Iterator<Item = (usize, char)> + '_ {
        self.nodes[node].children().map(|child| (child, self.nodes[child].letter()))
    }

    pub(crate) fn child(&self, node: usize, letter: char) -> Option<usize> {
        self.children(node).find(|child| child.1 == letter).map(|child| child.0)
    }

    pub(crate) fn letter(&self, node: usize) -> char {
        self.nodes[node].letter()
    }

    /// The lowest cost of a word that starts with the letters up to `node`.
    pub(crate) fn best(&self, node: usize) -> f32 {
        self.nodes[node].best
    }

    /// The word that ends at `node`.
    pub(crate) fn word(&self, node: usize) -> Option<Entry<'_>> {
        let index = self.nodes[node].word.checked_sub(1)?;
        Some(self.entry(index as usize))
    }

    /// The words that people write `key` for by mistake, and whether that is a common slip.
    pub(crate) fn confused(&self, key: &str) -> impl Iterator<Item = (Entry<'_>, bool)> {
        let others = self.confused.get(key).into_iter().flatten();
        others.filter_map(|(other, is_common)| Some((self.find(other)?, *is_common)))
    }

    /// Whether people write `key` on purpose, although other words look like it.
    pub(crate) fn is_kept(&self, key: &str) -> bool {
        self.kept.contains(key)
    }

    /// Other forms of the word `key`: with another ending, without one, or with one if it has none.
    pub(crate) fn forms(&self, key: &str) -> Vec<Entry<'_>> {
        let endings = || self.endings.iter().map(String::as_str);
        let mut forms: Vec<Entry> = Vec::new();
        for old in endings().chain([""]) {
            let Some(stem) = key.strip_suffix(old).filter(|stem| stem.chars().count() >= SHORTEST_STEM) else {
                continue;
            };
            for new in endings().chain([""]).filter(|new| *new != old) {
                if let Some(entry) = self.find(&format!("{stem}{new}"))
                    && forms.iter().all(|form| form.key != entry.key)
                {
                    forms.push(entry);
                }
            }
        }
        forms
    }

    /// Whether `key` is made of two or more listed words, like "Arbeitszimmer" in German.
    pub(crate) fn is_compound(&self, key: &str) -> bool {
        let is_part = |part: &str| {
            let length = part.chars().count();
            length >= SHORTEST_NOUN
                && self.find(part).is_some_and(|entry| {
                    let is_noun = || entry.text().starts_with(char::is_uppercase);
                    !entry.hidden && entry.cost <= cost_of(RAREST_PART) && (length >= SHORTEST_PART || is_noun())
                })
        };
        self.joints.iter().any(|joint| {
            key.char_indices().skip(SHORTEST_NOUN).any(|(middle, _)| {
                let (first, rest) = key.split_at(middle);
                let Some(rest) = rest.strip_prefix(joint.as_str()) else { return false };
                is_part(first) && (is_part(rest) || self.is_compound(rest))
            })
        })
    }

    pub(crate) fn find(&self, key: &str) -> Option<Entry<'_>> {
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
        assert_eq!(words.find("monday").unwrap().text(), "Monday");
        assert!(words.find("th").is_none());
        let th = words.child(words.child(ROOT, 't').unwrap(), 'h').unwrap();
        assert!((words.best(th) - (cost_of(7.5) + COST_PER_MISSING_LETTER)).abs() < 1e-6);
        assert!(words.child(ROOT, 'x').is_none());
    }

    #[test]
    fn keeps_the_more_common_spelling() {
        let words = Words::parse("Polish\t3\npolish\t4.5\nrare\t1\nbad\t5\thidden\n");
        let polish = words.find("polish").unwrap();
        assert_eq!(polish.text(), "polish");
        assert_eq!(polish.other(), Some(("Polish".to_owned(), cost_of(3.0))));
        assert!(polish.cost < cost_of(4.5));
        assert!(words.find("rare").unwrap().other().is_none());
        assert!(words.find("bad").unwrap().hidden);
    }

    #[test]
    fn keeps_unusual_capitals() {
        let words = Words::parse("iPhone\t4\nUFO\t3\nUfo\t4\nus\t6\nUS\t5\nZoo\t4\n");
        let written = |key| words.find(key).map(|word| (word.text(), word.other().map(|other| other.0)));
        let both = |text: &str, other: &str| Some((text.to_owned(), Some(other.to_owned())));
        assert_eq!(written("iphone"), Some(("iPhone".to_owned(), None)));
        assert_eq!(written("ufo"), both("Ufo", "UFO"));
        assert_eq!(written("us"), both("us", "US"));
        assert_eq!(written("zoo"), Some(("Zoo".to_owned(), None)));
    }

    #[test]
    fn knows_which_words_are_confused() {
        let words = Words::parse("your\t6\nyou're\t6\n=\tyour you're missing\n=\tyour > you're\n");
        assert_eq!(words.len(), 2);
        let others = |key| words.confused(key).map(|(entry, slip)| (entry.text(), slip)).collect::<Vec<_>>();
        assert_eq!(others("you're"), [("your".to_owned(), false)]);
        assert_eq!(others("your"), [("you're".to_owned(), false), ("you're".to_owned(), true)]);
        assert_eq!(words.confused("missing").count(), 2);
        assert_eq!(words.confused("you").count(), 0);
    }

    #[test]
    fn knows_other_forms_and_what_to_keep() {
        let words = Words::parse("go\t6\ngoes\t5\ngoing\t6\nas\t6\na\t6\nyea\t4\n~\ts es ing\n!\tyea ur\n");
        assert_eq!(words.len(), 6);
        let forms = |key| words.forms(key).iter().map(Entry::text).collect::<Vec<_>>();
        assert_eq!(forms("go"), ["goes", "going"]);
        assert_eq!(forms("goes"), ["going", "go"]);
        assert!(forms("as").is_empty());
        assert!(words.is_kept("yea") && !words.is_kept("go"));
    }

    #[test]
    fn knows_words_made_of_others() {
        let list = "Zimmer\t5\nArbeit\t5\nTür\t5\nWicht\t4\nich\t7\nTrull\t1\n";
        let words = Words::parse(&format!("{list}+\ts es n\n"));
        assert_eq!(words.len(), 6);
        for word in ["arbeitszimmer", "zimmertür", "arbeitszimmertür"] {
            assert!(words.is_compound(word), "{word}");
        }
        for word in ["arbeit", "arbeitszimer", "wichtich", "zimmertrull", "arbeitxtür", ""] {
            assert!(!words.is_compound(word), "{word}");
        }
        assert!(!Words::parse(list).is_compound("zimmertür"));
    }

    #[test]
    fn hides_what_the_user_does_not_want() {
        let mut words = Words::parse("the\t7\nthen\t6\nbad\t5\thidden\n");
        let hidden = |words: &Words| ["the", "then", "bad"].map(|key| words.find(key).unwrap().hidden);
        words.hide(&["then".to_owned(), "missing".to_owned(), "th".to_owned()]);
        assert_eq!(hidden(&words), [false, true, true]);
        words.hide(&["the".to_owned()]);
        assert_eq!(hidden(&words), [true, false, true]);
    }

    #[test]
    fn empty_list_has_no_words() {
        assert!(Words::parse("").is_empty());
    }
}
