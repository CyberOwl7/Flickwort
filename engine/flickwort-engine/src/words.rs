// SPDX-License-Identifier: GPL-3.0-only
//! The word list, stored as a trie over lowercase letters.
//!
//! All costs in the engine are negative natural logarithms of probabilities, so that they can be added up.
//!
//! Lists are used right from the bytes of a file, because they are large. `pack-words` makes the file from the lines
//! that [`Words::parse`] reads. It starts with [`MAGIC`] and the numbers of nodes, words, bytes of all keys, letters,
//! bytes of unusual words, and bytes of rules. After that come:
//!
//! - the nodes of the trie, level by level, in blocks of [`BLOCK`]. Children are next to each other, sorted by letter
//! - the words in the order of their nodes, in blocks as well, and then their keys in a row
//! - the letters, and what they cost after each other, see [`Spelling`]
//! - the words that are not just written like their key or with a capital, one per line: the number of the word, how it
//!   is written, and the other way to write it
//! - the lines with rules, as they were

use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::ops::Range;

use crate::data::Data;
use crate::decode::RecentTaps;
use crate::glide::{RecentGlides, RecentPairs};
use crate::net::Reader;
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

/// How common the parts of a word like "changelog" must be, which no list has, and how long.
const RAREST_JOINED: f32 = 2.3;
const SHORTEST_JOINED: usize = 3;

pub(crate) const ROOT: usize = 0;

const MAGIC: &[u8; 8] = b"FlkWrd01";
const LENGTHS: usize = 6;
/// Steps per natural logarithm in the stored costs.
const STEPS: f32 = 2048.0;
/// Stands for no cost, where there is no other way to write a word.
const NONE: u16 = u16::MAX;

/// How many nodes or words are stored together. Each block starts with sums up to there, and has the rest in bytes.
const BLOCK: usize = 32;

/// Where the parts of a block of nodes are: the number of the first child of the first node, the number of the first
/// word, a bit for each node that is the end of a word, and for each node how many children it has, the number of its
/// letter, and the lowest cost of ending there or anywhere below.
const NODE_WORDS: usize = 4;
const NODE_ENDS: usize = 8;
const NODE_CHILDREN: usize = 12;
const NODE_LETTERS: usize = NODE_CHILDREN + BLOCK;
const NODE_COSTS: usize = NODE_LETTERS + BLOCK;
const NODE_BLOCK: usize = NODE_COSTS + 2 * BLOCK;

/// The same for a block of words: where the key of the first one starts, and for each word the length of its key, the
/// cost, the cost of the other way to write it, and flags.
const WORD_LENGTHS: usize = 4;
const WORD_COSTS: usize = WORD_LENGTHS + BLOCK;
const WORD_OTHER_COSTS: usize = WORD_COSTS + 2 * BLOCK;
const WORD_FLAGS: usize = WORD_OTHER_COSTS + 2 * BLOCK;
const WORD_BLOCK: usize = WORD_FLAGS + BLOCK;

/// Never offer this word.
const HIDDEN: u8 = 1;
/// Only offer this word if the user allows rude ones.
const RUDE: u8 = 4;
/// Never offer this word either, but nothing speaks against it. It is only known from texts, so it may be a name.
const UNSURE: u8 = 8;
/// The word is usually written with a capital, and the other way without.
const CAPITAL: u8 = 2;

/// All that fits into a byte of a block.
const MOST: usize = u8::MAX as usize;

/// A node of the trie while it is being built.
struct Node {
    letter: char,
    children: Range<usize>,
    /// The word that ends here.
    word: Option<usize>,
    best: f32,
}

impl Node {
    fn new(letter: char) -> Self {
        Node { letter, children: 0..0, word: None, best: f32::INFINITY }
    }
}

/// A word to make a list of.
pub(crate) struct Word<'a> {
    /// The word as it is written.
    pub text: &'a str,
    pub cost: f32,
    pub offered: Offered,
}

/// Whether a word may be offered. The others are not changed either when they are typed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) enum Offered {
    #[default]
    Always,
    /// Only if the user allows rude words.
    IfRudeIsAllowed,
    /// Not by itself. It can be a name, or a word like "backend" that is made of others.
    IfJoined,
    Never,
}

/// A word from the list.
#[derive(Clone, Copy)]
pub(crate) struct Entry<'a> {
    /// The word as it is looked up: in lowercase.
    pub key: &'a str,
    /// Where it is in the list, see [`Words::entry`].
    pub number: u32,
    /// The cost of the word, however it is written.
    pub cost: f32,
    /// Whether not to offer it now, for whatever reason.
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

pub struct Words {
    data: Data,
    node_count: usize,
    word_count: usize,
    /// Where each part starts in `data`. The nodes come first.
    nodes: usize,
    words: usize,
    keys: usize,
    /// The words that are not just written like their key or with a capital, like "iPhone", by their number. The second
    /// one is the other way to write them.
    unusual: HashMap<usize, (String, Option<String>)>,
    /// The words that a word is written for by mistake, by its key, and whether that is a common slip.
    confused: HashMap<String, Vec<(String, bool)>>,
    /// The endings that people mix up, like "s" and none in "he go".
    endings: Vec<String>,
    /// The words that are written on purpose, like "yea".
    kept: HashSet<String>,
    /// The words that are nearly always others without their apostrophe, like "hes".
    bare: HashSet<String>,
    /// What can be between two words that make a longer one. Empty for languages that write them apart.
    joints: Vec<String>,
    /// The words that are never a part of a new one, like "the".
    apart: HashSet<String>,
    /// Whether nouns have a capital, as in German, among the languages that write several words as one.
    has_capital_nouns: bool,
    /// Whether the networks for grammar, marks and commas have learned the language.
    has_grammar: bool,
    /// Whether words are wrong without their marks, as in German, and not only written with care.
    needs_marks: bool,
    /// Whether most forms of a word end in other letters, as in "книга" and "книгу", and not only in more of them.
    changes_endings: bool,
    /// Whether people often leave out the marks of letters, as in "esta manana".
    skips_marks: bool,
    /// The words with only one letter that can be next to a missing space, like "a".
    one_letter: String,
    /// Letters that nobody hears, and pairs of those that sound the same, one after the other.
    silent: String,
    alike: Vec<char>,
    /// The words that the user does not want to see, by their index, in order.
    hidden_by_user: Vec<usize>,
    /// The same as they are looked up, with the ones that are not listed.
    hidden_keys: HashSet<String>,
    /// Whether to treat rude words like all others.
    allows_rude: bool,
    pub(crate) spelling: Spelling,
    /// What the latest taps and glides can mean.
    pub(crate) recent_taps: RecentTaps,
    pub(crate) recent_glides: RecentGlides,
    pub(crate) recent_pairs: RecentPairs,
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
    /// and "hidden", "unsure" if they are only known from texts, or "rude" if the user can allow them. The other lines
    /// start with a character and a tab. Those with "=" have words that are written for each other, or with ">" the
    /// ones on the right that the one on the left is often written for. "~" has the endings that make other forms of a
    /// word, "!" words that are written on purpose, "/" words that are never a part of new ones, like "the", and "+" the
    /// letters that can join two words into a longer one. "@" has what is special about the language: "small-nouns" if it
    /// joins words but writes nouns without a capital, "no-grammar" if no network for whole sentences knows it,
    /// "other-endings" if most forms of a word end in other letters instead of more, "skips-marks" if people often leave
    /// out the marks of letters, "needs-marks" if letters such as "ä" are never written without theirs, unless the keyboard
    /// lacks them, and "one-letter:" with the words that have only one letter, if those are not the English
    /// ones. "silent:" has letters that nobody hears, and "alike:" pairs of letters that sound the same, one after the other.
    /// Everything else is skipped.
    pub fn parse(text: &str) -> Self {
        let entries = text.lines().filter_map(|line| {
            let mut fields = line.split('\t');
            let (word, zipf) = (fields.next()?, fields.next()?.trim().parse::<f32>().ok()?);
            if word.is_empty() || !zipf.is_finite() {
                return None;
            }
            let offered = match fields.next().map(str::trim) {
                Some("hidden") => Offered::Never,
                Some("unsure") => Offered::IfJoined,
                Some("rude") => Offered::IfRudeIsAllowed,
                _ => Offered::Always,
            };
            Some(Word { text: word, cost: cost_of(zipf), offered })
        });
        Self::packed(pack(entries.collect(), text))
    }

    pub(crate) fn new(words: Vec<Word<'_>>) -> Self {
        Self::packed(pack(words, ""))
    }

    fn packed(bytes: Vec<u8>) -> Self {
        Self::read(bytes).expect("it was just packed")
    }

    /// Reads the file that [`Words::bytes`] is for. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let mut reader = Reader::new(&data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let mut lengths = [0; LENGTHS];
        for length in &mut lengths {
            *length = reader.number()?;
        }
        let [node_count, word_count, key_bytes, letters, unusual_bytes, rule_bytes] = lengths;
        let nodes = reader.at();
        reader.bytes(node_count.div_ceil(BLOCK).checked_mul(NODE_BLOCK)?)?;
        let words = reader.at();
        reader.bytes(word_count.div_ceil(BLOCK).checked_mul(WORD_BLOCK)?)?;
        let keys = reader.at();
        reader.bytes(key_bytes)?;
        let spelling = Spelling::read(&mut reader, letters)?;
        let unusual = str::from_utf8(reader.bytes(unusual_bytes)?).ok()?;
        let unusual = unusual.lines().filter_map(|line| {
            let mut fields = line.split('\t');
            let (word, text) = (fields.next()?.parse().ok()?, fields.next()?.to_owned());
            Some((word, (text, fields.next().map(str::to_owned))))
        });
        let unusual = unusual.collect();
        let rules = str::from_utf8(reader.bytes(rule_bytes)?).ok()?.to_owned();
        if !reader.is_at_end() || node_count == 0 {
            return None;
        }
        let (confused, endings) = (HashMap::new(), Vec::new());
        let (kept, bare, joints, apart) = (HashSet::new(), HashSet::new(), Vec::new(), HashSet::new());
        let mut words = Words {
            data,
            node_count,
            word_count,
            nodes,
            words,
            keys,
            unusual,
            confused,
            endings,
            kept,
            bare,
            joints,
            apart,
            has_capital_nouns: true,
            has_grammar: true,
            needs_marks: false,
            changes_endings: false,
            skips_marks: false,
            one_letter: "ai".to_owned(),
            silent: String::new(),
            alike: Vec::new(),
            hidden_by_user: Vec::new(),
            hidden_keys: HashSet::new(),
            allows_rude: false,
            spelling,
            recent_taps: RecentTaps::default(),
            recent_glides: RecentGlides::default(),
            recent_pairs: RecentPairs::default(),
        };
        words.add_rules(&rules);
        Some(words)
    }

    fn add_rules(&mut self, text: &str) {
        let words_of =
            |kind| text.lines().filter_map(move |line| line.strip_prefix(kind)).flat_map(str::split_whitespace);
        for group in text.lines().filter_map(|line| line.strip_prefix("=\t")) {
            let (written, meant, is_common) = match group.split_once('>') {
                Some((written, meant)) => (written, meant, true),
                None => (group, group, false),
            };
            for word in written.split_whitespace().map(text::key) {
                let others = meant.split_whitespace().map(text::key).filter(|other| *other != word);
                let others: Vec<_> = others.map(|other| (other, is_common)).collect();
                self.confused.entry(word).or_default().extend(others);
            }
        }
        self.endings = words_of("~\t").map(str::to_owned).collect();
        self.kept = words_of("!\t").map(text::key).collect();
        self.bare = words_of("'\t").map(text::key).collect();
        self.apart = words_of("/\t").map(text::key).collect();
        let traits: HashSet<&str> = words_of("@\t").collect();
        self.has_capital_nouns = !traits.contains("small-nouns");
        self.has_grammar = !traits.contains("no-grammar");
        self.needs_marks = traits.contains("needs-marks");
        self.changes_endings = traits.contains("other-endings");
        self.skips_marks = traits.contains("skips-marks");
        let letters_of = |name| traits.iter().find_map(|line| line.strip_prefix(name));
        if let Some(letters) = letters_of("one-letter:") {
            self.one_letter = letters.to_owned();
        }
        if let Some(letters) = letters_of("silent:") {
            self.silent = letters.to_owned();
        }
        if let Some(letters) = letters_of("alike:") {
            self.alike = letters.chars().collect();
        }
        if let Some(joints) = text.lines().find_map(|line| line.strip_prefix("+\t")) {
            self.joints = std::iter::once("").chain(joints.split_whitespace()).map(str::to_owned).collect();
        }
    }

    /// The file to store, for [`Words::read`].
    pub fn bytes(&self) -> &[u8] {
        &self.data
    }

    pub fn len(&self) -> usize {
        self.word_count
    }

    pub fn is_empty(&self) -> bool {
        self.word_count == 0
    }

    /// How many nodes there are. They are numbered from [`ROOT`].
    pub(crate) fn node_count(&self) -> usize {
        self.node_count
    }

    /// The block that `node` is in, and its place there.
    fn node(&self, node: usize) -> (&[u8; NODE_BLOCK], usize) {
        (block(&self.data, self.nodes, node), node % BLOCK)
    }

    /// Hides the words with these keys as well, and no longer those of the last call.
    pub(crate) fn hide(&mut self, keys: &[String]) {
        let mut hidden: Vec<usize> = keys.iter().filter_map(|key| Some(self.find(key)?.number as usize)).collect();
        hidden.sort_unstable();
        self.hidden_by_user = hidden;
        self.hidden_keys = keys.iter().cloned().collect();
    }

    /// Whether to offer rude words like all others.
    pub(crate) fn allow_rude(&mut self, allowed: bool) {
        self.allows_rude = allowed;
    }

    /// Whether the word `key` may be offered, no matter what the user chose.
    pub(crate) fn offered(&self, key: &str) -> Offered {
        let Some(entry) = self.find(key) else { return Offered::Always };
        let (block, place) = self.word_block(entry.number as usize);
        match block[WORD_FLAGS + place] {
            flags if flags & HIDDEN != 0 => Offered::Never,
            flags if flags & UNSURE != 0 => Offered::IfJoined,
            flags if flags & RUDE != 0 => Offered::IfRudeIsAllowed,
            _ => Offered::Always,
        }
    }

    /// The block that the word with this number is in, and its place there.
    fn word_block(&self, index: usize) -> (&[u8; WORD_BLOCK], usize) {
        (block(&self.data, self.words, index), index % BLOCK)
    }

    /// The word with this number.
    pub(crate) fn entry(&self, index: usize) -> Entry<'_> {
        let (block, place) = self.word_block(index);
        let lengths = &block[WORD_LENGTHS..][..BLOCK];
        let start = self.keys + number(block, 0) + sum(lengths, place);
        let key = self.data.get(start..start + usize::from(lengths[place]));
        let key = key.and_then(|key| str::from_utf8(key).ok()).unwrap_or_default();
        let flags = block[WORD_FLAGS + place];
        let (text, other) = match self.unusual.get(&index) {
            Some((text, other)) => (Written::As(text), other.as_deref().map_or(Written::Same, Written::As)),
            None if flags & CAPITAL != 0 => (Written::Capital, Written::Same),
            None => (Written::Same, Written::Capital),
        };
        let other_cost = short(block, WORD_OTHER_COSTS + 2 * place);
        Entry {
            key,
            number: index as u32,
            cost: cost_from(short(block, WORD_COSTS + 2 * place)),
            hidden: flags & (HIDDEN | UNSURE) != 0
                || flags & RUDE != 0 && !self.allows_rude
                || self.hidden_by_user.binary_search(&index).is_ok(),
            text,
            other: (other_cost != NONE).then(|| (other, cost_from(other_cost))),
        }
    }

    pub(crate) fn children(&self, node: usize) -> impl Iterator<Item = (usize, char)> + '_ {
        let (block, place) = self.node(node);
        let counts = &block[NODE_CHILDREN..][..BLOCK];
        let first = number(block, 0) + sum(counts, place);
        (first..first + usize::from(counts[place])).map(|child| (child, self.letter(child)))
    }

    pub(crate) fn child(&self, node: usize, letter: char) -> Option<usize> {
        self.children(node).find(|child| child.1 == letter).map(|child| child.0)
    }

    pub(crate) fn letter(&self, node: usize) -> char {
        let (block, place) = self.node(node);
        self.spelling.letter(block[NODE_LETTERS + place].into())
    }

    /// The lowest cost of a word that starts with the letters up to `node`.
    pub(crate) fn best(&self, node: usize) -> f32 {
        let (block, place) = self.node(node);
        cost_from(short(block, NODE_COSTS + 2 * place))
    }

    /// Whether a word ends at `node`.
    pub(crate) fn is_word(&self, node: usize) -> bool {
        let (block, place) = self.node(node);
        number(block, NODE_ENDS) >> place & 1 == 1
    }

    /// The word that ends at `node`.
    pub(crate) fn word(&self, node: usize) -> Option<Entry<'_>> {
        let (block, place) = self.node(node);
        let ends = number(block, NODE_ENDS) as u32;
        let before = (ends & ((1 << place) - 1)).count_ones() as usize;
        (ends >> place & 1 == 1).then(|| self.entry(number(block, NODE_WORDS) + before))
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

    /// Whether `key` is nearly always a word that lacks its apostrophe.
    pub(crate) fn is_bare(&self, key: &str) -> bool {
        self.bare.contains(key)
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

    /// Whether `key` is a listed word with an ending, like "books".
    pub(crate) fn has_ending(&self, key: &str) -> bool {
        let stems = self.endings.iter().filter_map(|ending| key.strip_suffix(ending.as_str()));
        stems.filter(|stem| stem.len() >= SHORTEST_JOINED).any(|stem| {
            let is_common = |entry: Entry| !entry.hidden && entry.cost <= cost_of(RAREST_JOINED);
            // "making" comes from "make"
            self.find(stem).is_some_and(is_common) || self.find(&format!("{stem}e")).is_some_and(is_common)
        })
    }

    /// Whether the language writes several words as one, like German.
    pub(crate) fn joins_words(&self) -> bool {
        !self.joints.is_empty()
    }

    /// Whether the language writes nouns with a capital, so that one does not make a word a name.
    pub(crate) fn has_capital_nouns(&self) -> bool {
        self.joins_words() && self.has_capital_nouns
    }

    /// Whether most forms of a word end in other letters, and not only in more of them.
    pub(crate) fn changes_endings(&self) -> bool {
        self.changes_endings
    }

    /// Whether people often leave out the marks of letters.
    pub(crate) fn skips_marks(&self) -> bool {
        self.skips_marks
    }

    /// Whether the networks for grammar, marks and commas have learned the language.
    pub(crate) fn has_grammar(&self) -> bool {
        self.has_grammar
    }

    /// Whether a word that was typed without its marks is wrong, even if there is another one that has none.
    pub(crate) fn needs_marks(&self) -> bool {
        self.needs_marks
    }

    /// Whether `key` is a word with only one letter.
    pub(crate) fn is_one_letter_word(&self, key: &str) -> bool {
        let mut letters = key.chars();
        letters.next().is_some_and(|letter| self.one_letter.contains(letter)) && letters.next().is_none()
    }

    /// Whether nobody hears `letter`.
    pub(crate) fn is_silent(&self, letter: char) -> bool {
        self.silent.contains(letter)
    }

    /// Whether the two letters sound the same.
    pub(crate) fn are_alike(&self, one: char, other: char) -> bool {
        self.alike.as_chunks::<2>().0.iter().any(|pair| *pair == [one, other] || *pair == [other, one])
    }

    /// Whether to offer `key`, which is made of two words. That can be a word that is listed but not offered otherwise.
    pub(crate) fn may_be_joined(&self, key: &str) -> bool {
        !self.hidden_keys.contains(key) && matches!(self.offered(key), Offered::Always | Offered::IfJoined)
    }

    /// Whether `entry` can be a part of a new word, like "change" and "log" in "changelog".
    pub(crate) fn can_be_joined(&self, entry: &Entry) -> bool {
        entry.cost <= cost_of(RAREST_JOINED)
            && !entry.hidden
            && entry.key.chars().count() >= SHORTEST_JOINED
            && !entry.key.contains('\'')
            // names are not, but German nouns are
            && (self.has_capital_nouns() || matches!(entry.text, Written::Same))
            && !self.apart.contains(entry.key)
    }

    /// Whether `key` is made of two or more listed words, like "Arbeitszimmer" in German.
    pub(crate) fn is_compound(&self, key: &str) -> bool {
        self.is_compound_from(key, &mut HashSet::new())
    }

    /// The same for what is left of a longer word. `failed` has the lengths of the rests that are known to be none, because
    /// a long word can be taken apart in millions of ways that all end in the same few rests.
    fn is_compound_from(&self, key: &str, failed: &mut HashSet<usize>) -> bool {
        if failed.contains(&key.len()) {
            return false;
        }
        let is_part = |part: &str| {
            let length = part.chars().count();
            length >= SHORTEST_NOUN
                && self.find(part).is_some_and(|entry| {
                    let is_noun = || entry.text().starts_with(char::is_uppercase);
                    !entry.hidden && entry.cost <= cost_of(RAREST_PART) && (length >= SHORTEST_PART || is_noun())
                })
        };
        let is_compound = self.joints.iter().any(|joint| {
            key.char_indices().skip(SHORTEST_NOUN).any(|(middle, _)| {
                let (first, rest) = key.split_at(middle);
                let Some(rest) = rest.strip_prefix(joint.as_str()) else { return false };
                is_part(first) && (is_part(rest) || self.is_compound_from(rest, failed))
            })
        });
        if !is_compound {
            failed.insert(key.len());
        }
        is_compound
    }

    pub(crate) fn find(&self, key: &str) -> Option<Entry<'_>> {
        let node = key.chars().try_fold(ROOT, |node, letter| self.child(node, letter))?;
        self.word(node)
    }
}

/// The block of `LENGTH` bytes that has the item `index`, where the first block is at `start`.
fn block<const LENGTH: usize>(data: &[u8], start: usize, index: usize) -> &[u8; LENGTH] {
    data[start + index / BLOCK * LENGTH..].first_chunk().expect("the file is whole")
}

fn number(block: &[u8], at: usize) -> usize {
    u32::from_le_bytes([block[at], block[at + 1], block[at + 2], block[at + 3]]) as usize
}

fn short(block: &[u8], at: usize) -> u16 {
    u16::from_le_bytes([block[at], block[at + 1]])
}

/// Adds up the first `length` of the `counts` of a block.
fn sum(counts: &[u8], length: usize) -> usize {
    // eight at once, because this is needed for every step in the trie
    const EVERY_OTHER: u64 = 0x00ff_00ff_00ff_00ff;
    let add = |eight: u64| {
        let pairs = (eight & EVERY_OTHER) + (eight >> 8 & EVERY_OTHER);
        (pairs.wrapping_mul(0x0001_0001_0001_0001) >> 48) as usize
    };
    let (eights, _) = counts.as_chunks::<8>();
    let whole: usize = eights[..length / 8].iter().map(|&eight| add(u64::from_le_bytes(eight))).sum();
    let last = u64::from_le_bytes(eights[length / 8]) & ((1 << (length % 8 * 8)) - 1);
    whole + add(last)
}

fn cost_from(stored: u16) -> f32 {
    f32::from(stored) / STEPS
}

fn stored(cost: f32) -> [u8; 2] {
    ((cost * STEPS).round().clamp(0.0, f32::from(NONE - 1)) as u16).to_le_bytes()
}

/// A word, and the other way to write it.
struct Pair<'a> {
    key: Cow<'a, str>,
    text: &'a str,
    other: Option<&'a str>,
    cost: f32,
    other_cost: Option<f32>,
    offered: Offered,
}

/// Makes a file from `words`, and from the lines of `text` that have rules.
fn pack(words: Vec<Word<'_>>, text: &str) -> Vec<u8> {
    let pairs = pair(words);
    let letters: Vec<Vec<char>> = pairs.iter().map(|pair| pair.key.chars().collect()).collect();
    let nodes = trie(&letters, |word| pairs[word].cost);
    let spelling = Spelling::of(|| letters.iter().map(Vec::as_slice));
    // in the order of their nodes, a node only needs to know that it has a word, and not which one
    let ends: Vec<&Pair> = nodes.iter().filter_map(|node| node.word).map(|word| &pairs[word]).collect();

    let rules: Vec<&str> = text
        .lines()
        .filter(|line| ["=\t", "~\t", "!\t", "'\t", "/\t", "+\t", "@\t"].iter().any(|kind| line.starts_with(kind)))
        .collect();
    let rules = rules.join("\n");
    let mut unusual = String::new();
    for (index, pair) in ends.iter().enumerate() {
        let is_usual = |text: &str| text == pair.key || text::is_capitalized(text, &pair.key);
        if !is_usual(pair.text) || pair.other.is_some_and(|other| !is_usual(other)) {
            let other = pair.other.map(|other| format!("\t{other}")).unwrap_or_default();
            unusual += &format!("{index}\t{}{other}\n", pair.text);
        }
    }

    let mut bytes = MAGIC.to_vec();
    let key_bytes = ends.iter().map(|pair| pair.key.len()).sum();
    for length in [nodes.len(), ends.len(), key_bytes, spelling.letters().len(), unusual.len(), rules.len()] {
        bytes.extend((length as u32).to_le_bytes());
    }
    let (mut children, mut words) = (1, 0);
    for nodes in nodes.chunks(BLOCK) {
        let mut block = [0; NODE_BLOCK];
        block[..NODE_WORDS].copy_from_slice(&(children as u32).to_le_bytes());
        block[NODE_WORDS..NODE_ENDS].copy_from_slice(&(words as u32).to_le_bytes());
        let mut ends = 0u32;
        for (place, node) in nodes.iter().enumerate() {
            children += node.children.len();
            if node.word.is_some() {
                words += 1;
                ends |= 1 << place;
            }
            block[NODE_CHILDREN + place] = node.children.len() as u8;
            block[NODE_LETTERS + place] = spelling.number(node.letter).unwrap_or_default() as u8;
            block[NODE_COSTS + 2 * place..][..2].copy_from_slice(&stored(node.best));
        }
        block[NODE_ENDS..NODE_CHILDREN].copy_from_slice(&ends.to_le_bytes());
        bytes.extend(block);
    }
    let mut start = 0;
    for pairs in ends.chunks(BLOCK) {
        let mut block = [0; WORD_BLOCK];
        block[..WORD_LENGTHS].copy_from_slice(&(start as u32).to_le_bytes());
        for (place, pair) in pairs.iter().enumerate() {
            start += pair.key.len();
            let is_capital = pair.text != pair.key && text::is_capitalized(pair.text, &pair.key);
            let other_cost = pair.other_cost.map_or(NONE.to_le_bytes(), stored);
            block[WORD_LENGTHS + place] = pair.key.len() as u8;
            block[WORD_COSTS + 2 * place..][..2].copy_from_slice(&stored(pair.cost));
            block[WORD_OTHER_COSTS + 2 * place..][..2].copy_from_slice(&other_cost);
            let offered = match pair.offered {
                Offered::Always => 0,
                Offered::IfRudeIsAllowed => RUDE,
                Offered::IfJoined => UNSURE,
                Offered::Never => HIDDEN,
            };
            block[WORD_FLAGS + place] = offered | (u8::from(is_capital) * CAPITAL);
        }
        bytes.extend(block);
    }
    ends.iter().for_each(|pair| bytes.extend(pair.key.as_bytes()));
    spelling.store(&mut bytes);
    bytes.extend(unusual.as_bytes());
    bytes.extend(rules.as_bytes());
    bytes.shrink_to_fit();
    bytes
}

/// Sorts the words by key, and puts the ones together that only differ in their capitals.
fn pair(words: Vec<Word<'_>>) -> Vec<Pair<'_>> {
    let key = |text| match text::key(text) {
        key if key == text => Cow::Borrowed(text), // most are, and there are many
        key => Cow::Owned(key),
    };
    let mut words: Vec<(Cow<str>, Word)> = words.into_iter().map(|word| (key(word.text), word)).collect();
    words.retain(|word| word.0.len() <= MOST);
    words.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.cost.total_cmp(&b.1.cost)));
    // each letter has a number that fits into a byte, and zero is for none
    let mut letters: HashSet<char> = HashSet::new();
    words.retain(|word| {
        let new: HashSet<char> = word.0.chars().filter(|letter| !letters.contains(letter)).collect();
        let fits = letters.len() + new.len() <= MOST;
        if fits {
            letters.extend(new);
        }
        fits
    });
    let same = words.chunk_by(|a, b| a.0 == b.0);
    same.map(|same| {
        let (key, word) = &same[0];
        let other = same[1..].iter().map(|other| &other.1).find(|other| other.text != word.text);
        Pair {
            key: key.clone(),
            text: word.text,
            other: other.map(|other| other.text),
            cost: other.map_or(word.cost, |other| -((-word.cost).exp() + (-other.cost).exp()).ln()),
            other_cost: other.map(|other| other.cost),
            offered: word.offered,
        }
    })
    .collect()
}

/// Builds the trie for `words`, which are sorted, level by level. So the children of a node end up next to each other,
/// and those of the next node behind them.
fn trie(words: &[Vec<char>], cost: impl Fn(usize) -> f32) -> Vec<Node> {
    let mut nodes = vec![Node::new('\0')];
    let mut level: Vec<Range<usize>> = std::iter::once(0..words.len()).collect();
    let mut next = 0;
    for depth in 0.. {
        let mut below = Vec::new();
        for mut range in level {
            let node = next;
            next += 1;
            if range.start < range.end && words[range.start].len() == depth {
                nodes[node].word = Some(range.start);
                range.start += 1;
            }
            let first = nodes.len();
            for same in words[range.clone()].chunk_by(|a, b| a[depth] == b[depth]) {
                below.push(range.start..range.start + same.len());
                range.start += same.len();
                nodes.push(Node::new(same[0][depth]));
            }
            nodes[node].children = first..nodes.len();
        }
        if below.is_empty() {
            break;
        }
        level = below;
    }
    // Children always come after their parent, so going backwards sees them first.
    for index in (0..nodes.len()).rev() {
        let own = nodes[index].word.map_or(f32::INFINITY, &cost);
        let below = nodes[index].children.clone().map(|child| nodes[child].best + COST_PER_MISSING_LETTER);
        nodes[index].best = below.fold(own, f32::min);
    }
    nodes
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
        assert!((words.best(th) - (cost_of(7.5) + COST_PER_MISSING_LETTER)).abs() <= 0.5 / STEPS);
        assert!(words.child(ROOT, 'x').is_none());
    }

    #[test]
    fn keeps_the_more_common_spelling() {
        let words = Words::parse("Polish\t3\npolish\t4.5\nrare\t1\nbad\t5\thidden\n");
        let polish = words.find("polish").unwrap();
        assert_eq!(polish.text(), "polish");
        let (other, cost) = polish.other().unwrap();
        assert_eq!(other, "Polish");
        assert!((cost - cost_of(3.0)).abs() <= 0.5 / STEPS);
        assert!(polish.cost < cost_of(4.5));
        assert!(words.find("rare").unwrap().other().is_none());
        assert!(words.find("bad").unwrap().hidden);
    }

    #[test]
    fn hides_rude_words_until_they_are_allowed() {
        let mut words = Words::parse("bad\t5\trude\nworse\t5\thidden\ngood\t5\n");
        let hidden = |words: &Words| ["bad", "worse", "good"].map(|key| words.find(key).unwrap().hidden);
        assert_eq!(hidden(&words), [true, true, false]);
        words.allow_rude(true);
        assert_eq!(hidden(&words), [false, true, false]);
        words.hide(&["bad".to_owned()]);
        assert_eq!(hidden(&words), [true, true, false]);
        let offered = ["bad", "worse", "good", "new"].map(|key| words.offered(key));
        assert_eq!(offered, [Offered::IfRudeIsAllowed, Offered::Never, Offered::Always, Offered::Always]);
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
        let words = Words::parse("go\t6\ngoes\t5\ngoing\t6\nas\t6\na\t6\nyea\t4\n~\ts es ing\n!\tyea ur\n'\thes\n");
        assert_eq!(words.len(), 6);
        let forms = |key| words.forms(key).iter().map(Entry::text).collect::<Vec<_>>();
        assert_eq!(forms("go"), ["goes", "going"]);
        assert_eq!(forms("goes"), ["going", "go"]);
        assert!(forms("as").is_empty());
        assert!(words.is_kept("yea") && !words.is_kept("go"));
        assert!(words.is_bare("hes") && !words.is_bare("go"));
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
    fn reads_only_whole_files() {
        let words = Words::parse("the\t7.5\niPhone\t4\nessen\t5\nEssen\t5\nbad\t5\thidden\n=\tthe then\n~\ts\n");
        let bytes = words.bytes().to_vec();
        let again = Words::read(bytes.clone()).unwrap();
        assert_eq!(again.bytes(), bytes);
        assert_eq!(again.find("iphone").unwrap().text(), "iPhone");
        assert!(again.find("essen").unwrap().other().is_some());
        for end in 0..bytes.len() {
            assert!(Words::read(bytes[..end].to_vec()).is_none(), "cut off after {end} bytes");
        }
        assert!(Words::read([&bytes[..], b"\n"].concat()).is_none());
        let mut other = bytes;
        other[0] = b'X';
        assert!(Words::read(other).is_none());
    }

    #[test]
    fn knows_what_is_special_about_a_language() {
        let traits = |rules: &str| {
            let words = Words::parse(&format!("fiets\t5\n{rules}"));
            (words.joins_words(), words.has_capital_nouns(), words.has_grammar(), words.needs_marks())
        };
        assert_eq!(traits(""), (false, false, true, false));
        assert_eq!(traits("+\ts\n"), (true, true, true, false));
        assert_eq!(traits("+\ts\n@\tsmall-nouns no-grammar\n"), (true, false, false, false));
        assert_eq!(traits("+\ts\n@\tneeds-marks\n"), (true, true, true, true));
    }

    #[test]
    fn numbers_go_on_from_block_to_block() {
        let list: Vec<String> = (0..2000)
            .map(|word| format!("{}{}", char::from(b'a' + (word % 26) as u8), "xy".repeat(word / 26)))
            .collect();
        let words = Words::parse(&list.iter().map(|word| format!("{word}\t5\n")).collect::<String>());
        assert_eq!(words.len(), list.len());
        assert!(list.iter().all(|word| words.find(word).is_some_and(|entry| entry.key == word)));
        assert!((0..words.len()).all(|number| words.find(words.entry(number).key).unwrap().number as usize == number));
    }

    #[test]
    fn leaves_out_what_does_not_fit() {
        let letters: String = (0..400).map(|code| format!("{}\t5\n", char::from_u32(0x4e00 + code).unwrap())).collect();
        let words = Words::parse(&format!("{letters}{}\t5\na\t5\n", "b".repeat(300)));
        assert!(words.find("a").is_some() && words.find("一").is_some());
        assert!(words.find(&"b".repeat(300)).is_none());
        assert!(words.len() < 256);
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
