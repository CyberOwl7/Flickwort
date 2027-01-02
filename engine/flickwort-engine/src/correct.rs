// SPDX-License-Identifier: GPL-3.0-only
//! Decides which word was meant, and whether that is certain enough to change what was typed.

use std::borrow::Cow;
use std::collections::HashSet;

use crate::check::RecentRuns;
use crate::context::{Before, Context};
use crate::decode::{self, Tap};
use crate::joined::{self, Pair};
use crate::net::{Mix, Net};
use crate::outlook::Levels;
use crate::spell::Spelled;
use crate::text::Token;
use crate::words::{Entry, Words};
use crate::{Capitals, Keyboard, Point, Touch, glide, text};

/// How sure the engine must be to change a string that is not a word.
pub(crate) const SURE: f32 = 0.9;
/// How sure it must be to change one word into another before the next one is there. After that it is judged again.
const SURE_OF_OTHER_WORD: f32 = 0.975;
/// The same for words that people write on purpose, like "yea".
pub(crate) const SURE_OF_KEPT: f32 = 0.995;
/// How sure it must be to add marks that have no keys, where people often leave them out, like "está" for "esta".
pub(crate) const SURE_OF_LEFT_OUT: f32 = 0.95;
/// How sure it must be to give a word a capital that is also written without one, like "essen" in German.
pub(crate) const SURE_OF_CAPITAL: f32 = 0.9;
/// How likely the other way to write a word must be, to offer it.
pub(crate) const WORTH_OFFERING: f32 = 0.05;
/// The cost of writing a word for another one that it can be confused with.
const CONFUSED: f32 = 4.0;
/// The same for the slips that people make most, like "your" for "you're".
const COMMON_SLIP: f32 = 1.5;
/// The same for another form of the word, like "go" for "goes".
const OTHER_FORM: f32 = 6.0;
/// How sure it must be to add marks that the keyboard has no keys for, like "schön" for "schon". Whoever types on such a
/// keyboard leaves them out all the time, so the plain word is hardly any likelier to be meant.
pub(crate) const SURE_OF_MARKS: f32 = 0.55;
/// How likely what was typed must be to change only its capitals, or to take back a correction.
pub(crate) const SURE_OF_TYPED: f32 = 0.6;
/// What it costs in addition to mean a word like "hes" itself. Texts are full of them, but as the same mistake.
const BARE: f32 = 3.5;
/// The cost of typing a word that is not in the list, on top of its letters: names, slang, other languages.
const UNLISTED: f32 = 6.0;
/// Extra evidence it takes to change a word with capitals that the sentence does not explain. It may be a name.
pub(crate) const CAPITALS: f32 = 8.0;
/// The longest text in capitals that is taken for an abbreviation, like "JSON". It never becomes another word.
const LONGEST_ABBREVIATION: usize = 4;
/// How much the sentence and how common a word is count for glides, compared to the path. Tuned with real glides.
pub(crate) const GLIDE_SENTENCE: f32 = 1.0;
/// Gliding two words that are known to follow each other in one go, like "high school".
const APART: f32 = 8.0;
/// How much it counts for a word like "changelog" how often the second part follows the first with a space.
const FOLLOWS: f32 = 0.5;
/// What it costs in addition if a word that is made of others is only known from texts, not from a dictionary.
const ONLY_IN_TEXTS: f32 = 1.0;
/// What it costs to glide a word that no list has, on top of its letters.
const SPELLED: f32 = 10.0;
/// The shortest text that can be two words without a space.
const SHORTEST_SPLIT: usize = 4;

/// What a missing space costs in addition if the context has never seen the two words together.
const NEW_PAIR: f32 = 3.0;

/// Shorter words than this only count around a missing space if the context has seen the two together.
const SHORTEST_NEW: usize = 3;

/// Everything the engine knows, for judging one word.
#[derive(Clone, Copy)]
pub(crate) struct Judge<'a> {
    pub words: &'a Words,
    /// The user's own words and the ones of their packs.
    pub learned: &'a Words,
    /// The ones in `learned` that are ordinary words, so that they can still be typed by mistake.
    pub common: &'a HashSet<String>,
    pub context: Option<&'a Context>,
    pub net: Option<&'a Net>,
    /// See [`Outlook`](crate::outlook::Outlook).
    pub levels: &'a Levels,
    pub keyboard: &'a Keyboard,
    /// How many languages the user would rather write in.
    pub rank: u8,
    /// Whether the words are typed right now, so that they have plain letters where the keyboard lacks others. Text that
    /// is already there can come from anywhere.
    pub expects_plain: bool,
    /// What [`check`](crate::check) has found out about the latest texts.
    pub recent: &'a RecentRuns,
}

/// What a glide can mean.
pub(crate) enum Glided<'a> {
    Word(Entry<'a>),
    /// Two words that are written as one, like "changelog".
    Joined(Pair<'a>),
    /// The same two with a space.
    Apart(Pair<'a>),
    /// A word that no list has.
    Spelled(String),
}

/// A possible meaning of the taps.
pub(crate) struct Meaning {
    pub text: String,
    pub key: String,
    /// What it costs after the words before it.
    pub cost: f32,
    /// The part of the cost that the sentence has nothing to do with.
    pub taps: f32,
    /// What the word costs without a sentence, or `None` if `taps` is all there is.
    pub alone: Option<f32>,
    pub entry: Option<Known>,
}

pub(crate) struct Known {
    pub hidden: bool,
    /// How likely it is that the word is written this way in this sentence, and not the other way.
    pub sure: f32,
    pub other: Option<String>,
    /// Whether a capital makes it a name. In German all nouns have one.
    pub tells_names: bool,
}

impl Known {
    /// There is only one way to write it.
    fn certain() -> Self {
        Known { hidden: false, sure: 1.0, other: None, tells_names: false }
    }
}

/// How the user typed the word.
pub(crate) struct Typed {
    pub text: String,
    pub key: String,
    /// All letters are capitals, and there are several.
    pub is_upper: bool,
    pub starts_upper: bool,
    /// Has something other than letters and apostrophes, such as digits.
    pub is_code: bool,
    /// Has capitals after small letters, as in "iPhone".
    pub is_mixed: bool,
}

impl Typed {
    pub fn new(touches: &[Touch], keyboard: &Keyboard) -> Self {
        let typed = Self::of(touches.iter().map(|touch| touch.typed).collect());
        Typed { is_code: typed.is_code && !has_slipped_digits(touches, keyboard), ..typed }
    }

    pub fn of(text: String) -> Self {
        let letters = || text.chars().filter(|c| c.is_alphabetic());
        let is_upper = letters().count() > 1 && letters().all(char::is_uppercase);
        Typed {
            key: text::key(&text),
            is_upper,
            starts_upper: letters().next().is_some_and(char::is_uppercase),
            is_code: text.chars().any(|c| !c.is_alphabetic() && !text::is_apostrophe(c)),
            is_mixed: !is_upper && !holds_shift(&text) && letters().skip(1).any(char::is_uppercase),
            text,
        }
    }

    /// Whether it may be a name after `before`: a capital where the sentence starts says nothing, because the keyboard puts
    /// it there.
    pub fn may_be_name(&self, before: &str) -> bool {
        self.is_upper || self.starts_upper && !starts_sentence(before)
    }

    /// Whether this may be an abbreviation, if nothing around it is in capitals, and the word `key` is not just the same
    /// with an apostrophe.
    pub fn may_abbreviate(&self, key: &str) -> bool {
        self.is_upper
            && self.key.chars().count() <= LONGEST_ABBREVIATION
            && !key.chars().filter(|&c| !text::is_apostrophe(c)).eq(self.key.chars())
    }

    /// Writes `word` with the capitals that were typed, and the dots of "ё".
    pub fn match_case(&self, word: &str) -> String {
        let word = &text::with_dots_of(word, &self.text);
        if self.is_upper {
            upper(word)
        } else if self.starts_upper {
            text::starting_upper(word)
        } else {
            word.to_owned()
        }
    }
}

/// Whether the second letter is only a capital because shift was held for too long, as in "HEllo". "TVs" has to be so.
fn holds_shift(text: &str) -> bool {
    let is_plural = text.chars().count() == 3 && text.ends_with('s');
    let mut letters = text.chars();
    let starts = letters.next().is_some_and(char::is_uppercase) && letters.next().is_some_and(char::is_uppercase);
    let rest = letters.as_str();
    starts && !is_plural && !rest.is_empty() && rest.chars().all(char::is_lowercase)
}

/// Whether all that makes `touches` more than a word are digits above the letters that may have been hit by mistake.
fn has_slipped_digits(touches: &[Touch], keyboard: &Keyboard) -> bool {
    let is_letter = |touch: &&Touch| touch.typed.is_alphabetic() || text::is_apostrophe(touch.typed);
    let is_slip = |touch: &Touch| {
        // the ones that were typed another way have no place among the keys, or that of a letter
        let key = keyboard.keys.iter().find(|key| key.0 == touch.typed && key.0.is_ascii_digit());
        key.is_some_and(|key| {
            let (dx, dy) = ((touch.x - key.1) / keyboard.key_width, (touch.y - key.2) / keyboard.key_height);
            dx.abs() <= 0.6 && dy.abs() <= 0.6
        })
    };
    let letters = touches.iter().filter(is_letter).count();
    let digits = touches.len() - letters;
    // two in a row are a number
    if touches.windows(2).any(|pair| !is_letter(&&pair[0]) && !is_letter(&&pair[1])) {
        return false;
    }
    letters >= 2 && digits <= 1 + letters / 5 && touches.iter().filter(|touch| !is_letter(touch)).all(is_slip)
}

impl Judge<'_> {
    /// Whether the typed word is `meaning` without marks that whoever typed it had no keys for.
    pub fn lacks_marks(&self, typed: &Typed, meaning: &Meaning) -> bool {
        self.expects_plain
            && self.words.needs_marks()
            && self.is_listed(&meaning.key)
            && decode::lacks_marks(self.keyboard, &typed.key, &meaning.key)
    }

    /// Whether `typed` is `key` without its marks, in a language where people often write like that.
    pub fn leaves_out_marks(&self, typed: &str, key: &str) -> bool {
        self.words.skips_marks() && self.is_listed(key) && decode::lacks_marks(self.keyboard, typed, key)
    }

    /// The cost of `entry` as the next word.
    pub fn cost(&self, before: &Before, entry: Entry) -> f32 {
        self.context.map_or(entry.cost, |context| context.cost(before, entry.key, entry.cost))
    }

    /// The cost of a word that is not in the list.
    pub fn cost_of_unlisted(&self, key: &str) -> f32 {
        UNLISTED + self.words.spelling.cost(key)
    }

    /// How to write `entry` in this sentence.
    pub fn write(&self, before: &Before, entry: Entry) -> (String, Known) {
        let text = entry.text();
        let (hidden, tells_names) = (entry.hidden, !self.words.has_capital_nouns());
        let Some((other, cost)) = entry.other() else {
            return (text, Known { hidden, sure: 1.0, other: None, tells_names });
        };
        // the context knows the word in lowercase, which stands for both ways, and with its capitals
        let share = match self.context {
            // whether someone writes "ё" has nothing to do with the sentence
            _ if text::key(&other) == text::key(&text) && other.contains(['ё', 'Ё']) => (entry.cost - cost).exp(),
            Some(context) if other != entry.key => {
                (self.cost(before, entry) - context.cost(before, &other, cost)).exp().min(1.0)
            }
            Some(context) => {
                let alone = -((-entry.cost).exp() - (-cost).exp()).ln();
                1.0 - (self.cost(before, entry) - context.cost(before, &text, alone)).exp().min(1.0)
            }
            None => (entry.cost - cost).exp(),
        };
        let (text, other, sure) = if share > 0.5 { (other, text, share) } else { (text, other, 1.0 - share) };
        (text, Known { hidden, sure, other: Some(other), tells_names })
    }

    pub fn find(&self, key: &str) -> Option<Entry<'_>> {
        self.learned.find(key).or_else(|| self.words.find(key))
    }

    /// Whether the user has shown that they write `key` on purpose: they taught it, or turned on a pack that has it.
    pub fn is_wanted(&self, key: &str) -> bool {
        self.learned.find(key).is_some() && !self.common.contains(key)
    }

    /// Whether the last word of `text` is in capitals that it does not need, so that the ones next to it are too.
    pub fn ends_shouted(&self, text: &str) -> bool {
        let words = text::tokens(text).filter_map(|token| match token {
            Token::Word(word) => Some(word),
            _ => None,
        });
        // "I" says nothing
        words.filter(|word| word.chars().nth(1).is_some()).last().is_some_and(|word| {
            let is_other = |entry: Entry| !entry.hidden && entry.text() != word;
            Typed::of(word.to_owned()).is_upper && self.find(&text::key(word)).is_some_and(is_other)
        })
    }

    /// The listed form of a word, or of what a listed word belongs to, as in "Anna's".
    pub fn is_listed(&self, key: &str) -> bool {
        self.find(key).is_some() || key.strip_suffix("'s").is_some_and(|owner| self.find(owner).is_some())
    }

    /// Whether it is listed and may be offered.
    pub fn offers(&self, key: &str) -> bool {
        let offers = |key: &str| self.find(key).is_some_and(|entry| !entry.hidden);
        offers(key) || key.strip_suffix("'s").is_some_and(offers)
    }

    pub fn before(&self, text: &str) -> Before {
        self.context.map(|context| context.before(text)).unwrap_or_default()
    }

    /// What is known after the word `key`, which came after `before`.
    pub fn after(&self, before: &Before, key: &str) -> Before {
        self.context.map(|context| context.after(before, key)).unwrap_or_default()
    }

    /// What the path costs for the word that is closest to it.
    pub fn closest(&self, path: &[Point]) -> f32 {
        let found = [self.learned, self.words].into_iter().flat_map(|words| glide::decode(words, self.keyboard, path));
        found.filter(|word| !word.entry.hidden).map(|word| word.taps).fold(f32::INFINITY, f32::min)
    }

    /// The words that a glide can mean and what each costs, in no useful order. `closest` is
    /// what the path costs for the closest word of all languages, and `before` is what `before_text` says.
    pub fn glided_words(
        &self,
        path: &[Point],
        closest: f32,
        before: &Before,
        before_text: &str,
    ) -> Vec<(f32, Glided<'_>)> {
        let mut found: Vec<(f32, Glided)> = Vec::new();
        let mut keys: Vec<(Cow<str>, f32)> = Vec::new();
        for words in [self.learned, self.words] {
            for word in glide::decode(words, self.keyboard, path) {
                // learned words come first
                if !word.entry.hidden && !keys.iter().any(|other| other.0 == word.entry.key) {
                    found.push((word.taps, Glided::Word(word.entry)));
                    keys.push((word.entry.key.into(), self.cost(before, word.entry)));
                }
            }
        }
        // most paths are close to one word, which is far more likely then
        let (pairs, spelled) = if glide::may_be_unlisted(closest) {
            let pairs = glide::decode_pairs(self.words, self.keyboard, path);
            (pairs, glide::spell(self.words, self.keyboard, path))
        } else {
            (Vec::new(), Vec::new())
        };
        for pair in pairs {
            let key = pair.key();
            if !self.words.may_be_joined(&key) || keys.iter().any(|other| other.0 == key) {
                continue;
            }
            let [first, second] = pair.words;
            let between = self.after(before, first.key);
            let follows = self.cost(&between, second) - second.cost;
            if !pair.has_joint && self.context.is_some_and(|context| context.knows_pair(&between, second.key)) {
                let cost = APART + self.cost(before, first) + second.cost + follows;
                found.push((pair.taps, Glided::Apart(pair)));
                keys.push((format!("{} {}", first.key, second.key).into(), cost));
            }
            let listed = self.words.find(&key).map_or(f32::INFINITY, |entry| entry.cost + ONLY_IN_TEXTS);
            found.push((pair.taps, Glided::Joined(pair)));
            keys.push((key.into(), (pair.cost + FOLLOWS * follows).min(listed)));
        }
        for Spelled { key, taps, letters } in spelled {
            // a word that is listed but not found should not be offered either
            if self.find(&key).is_none() && !keys.iter().any(|other| other.0 == key) {
                found.push((taps, Glided::Spelled(key.clone())));
                keys.push((key.into(), SPELLED + letters));
            }
        }
        let mut sentence: Vec<f32> = keys.iter().map(|key| key.1).collect();
        if let Some(net) = self.net {
            let place = net.place(before_text, "", false);
            let costs: Vec<(&str, f32, f32)> = keys.iter().map(|(key, cost)| (&**key, *cost, 0.0)).collect();
            sentence = net.mix(&place, &costs, Mix::GLIDE);
        }
        for ((cost, _), sentence) in found.iter_mut().zip(sentence) {
            *cost += GLIDE_SENTENCE * sentence;
        }
        found
    }

    /// How to write what was glided in this sentence.
    pub fn write_glided(&self, before: &Before, word: Glided) -> (String, Known) {
        let text = match word {
            Glided::Word(entry) => return self.write(before, entry),
            Glided::Joined(pair) => pair.text(),
            // most of them are names
            Glided::Spelled(key) => text::capitalized(&key),
            Glided::Apart(Pair { words: [first, second], .. }) => {
                let between = self.after(before, first.key);
                format!("{} {}", self.write(before, first).0, self.write(&between, second).0)
            }
        };
        (text, Known::certain())
    }

    /// Lets the network say how well the meanings of the word after `before_text` fit there. Nothing follows them yet.
    pub fn weigh_sentence(&self, before_text: &str, whole: &mut [Meaning], longer: &mut [Meaning]) {
        let Some(net) = self.net else { return };
        let place = net.place(before_text, "", false);
        for meanings in [whole, longer] {
            let costs: Vec<(&str, f32, f32)> =
                meanings.iter().map(|meaning| (meaning.key.as_str(), meaning.cost, meaning.taps)).collect();
            let costs = net.mix(&place, &costs, Mix::TYPING);
            meanings.iter_mut().zip(costs).for_each(|(meaning, cost)| meaning.cost = cost);
        }
    }

    /// Everything the taps can mean: whole words, including what was literally typed, and unfinished ones.
    pub fn meanings(&self, typed: &Typed, taps: &[Tap], before: &Before) -> (Vec<Meaning>, Vec<Meaning>) {
        let mut whole: Vec<Meaning> = Vec::new();
        let mut longer: Vec<Meaning> = Vec::new();
        for words in [self.learned, self.words] {
            let matches = decode::decode(words, taps);
            for (from, to) in [(matches.whole, &mut whole), (matches.longer, &mut longer)] {
                for found in from {
                    if to.iter().any(|other| other.key == found.entry.key) {
                        continue; // learned words come first
                    }
                    let (text, known) = self.write(before, found.entry);
                    to.push(Meaning {
                        text,
                        key: found.entry.key.to_owned(),
                        cost: found.taps + self.cost(before, found.entry),
                        taps: found.taps,
                        alone: Some(found.entry.cost),
                        entry: Some(known),
                    });
                }
            }
        }
        let literal: f32 = taps.iter().map(|tap| tap.cost).sum();
        if !whole.iter().any(|meaning| meaning.key == typed.key) {
            let owner = typed.key.strip_suffix("'s").and_then(|owner| self.find(owner));
            let (text, cost, entry) = match owner {
                Some(owner) => {
                    let (text, known) = self.write(before, owner);
                    (format!("{text}'s"), self.cost(before, owner) + 3.0, Some(known))
                }
                None => {
                    let joined = joined::cost_of(self.words, &typed.key);
                    let cost = self.cost_of_unlisted(&typed.key).min(joined.unwrap_or(f32::INFINITY));
                    (typed.text.clone(), cost, None)
                }
            };
            let cost = literal + cost;
            whole.push(Meaning { text, key: typed.key.clone(), cost, taps: cost, alone: None, entry });
        }
        if self.words.is_bare(&typed.key) && self.learned.find(&typed.key).is_none() {
            for meaning in whole.iter_mut().filter(|meaning| meaning.key == typed.key) {
                meaning.cost += BARE;
                meaning.taps += BARE;
            }
        }
        if self.context.is_some() {
            let slip = |is_common| if is_common { COMMON_SLIP } else { CONFUSED };
            let confused = self.words.confused(&typed.key).map(|(entry, is_common)| (entry, slip(is_common)));
            let is_word = self.is_listed(&typed.key);
            let forms = if is_word { self.words.forms(&typed.key) } else { Vec::new() };
            for (entry, slip) in confused.chain(forms.into_iter().map(|entry| (entry, OTHER_FORM))) {
                let taps = literal + slip;
                let cost = taps + self.cost(before, entry);
                match whole.iter_mut().find(|meaning| meaning.key == entry.key) {
                    Some(meaning) if meaning.taps <= taps => {}
                    Some(meaning) => (meaning.cost, meaning.taps) = (cost, taps),
                    None => {
                        let (text, known) = self.write(before, entry);
                        let alone = Some(entry.cost);
                        whole.push(Meaning { text, key: entry.key.to_owned(), cost, taps, alone, entry: Some(known) });
                    }
                }
            }
        }
        if taps.len() >= SHORTEST_SPLIT {
            let capital = typed.text.chars().skip(1).position(char::is_uppercase).map(|index| index + 1);
            // an unfinished word costs a little for each letter that is missing
            let one_word = whole.iter().chain(&longer).filter(|meaning| meaning.alone.is_some());
            let is_exact = !typed.is_mixed && !decode::may_be_split(taps, one_word.map(|meaning| meaning.taps));
            let is_compound = self.words.is_compound(&typed.key);
            for split in decode::split(self.words, taps, is_exact) {
                let [first, second] = split.words;
                let between = self.before(first.key);
                let is_known = self.context.is_none_or(|context| context.knows_pair(&between, second.key));
                if !is_known {
                    // two words that never follow each other are more likely one word that isn't listed
                    let is_short = |entry: &Entry| {
                        entry.key.chars().count() < SHORTEST_NEW && !self.words.is_one_letter_word(entry.key)
                    };
                    let is_one_word = split.is_missing && self.words.joins_words() && !typed.is_mixed;
                    if is_compound || is_one_word || [first, second].iter().any(is_short) {
                        continue;
                    }
                }
                let new = if is_known { 0.0 } else { NEW_PAIR };
                let mut second_text = self.write(&between, second).0;
                // a capital in the middle can only be where the second word starts
                if typed.is_mixed {
                    if capital != Some(split.start) {
                        continue;
                    }
                    second_text = text::capitalized(&second_text);
                }
                let text = format!("{} {second_text}", self.write(before, first).0);
                let cost = split.taps + self.cost(before, first) + self.cost(&between, second) + new;
                whole.push(Meaning {
                    key: format!("{} {}", first.key, second.key),
                    text,
                    cost,
                    taps: cost,
                    alone: None,
                    entry: Some(Known::certain()),
                });
            }
        }
        (whole, longer)
    }
}

/// The first words to offer for a glide, from all it can mean, best first.
pub(crate) fn offer_glided(
    found: impl IntoIterator<Item = (String, Known)>,
    capitals: Capitals,
    limit: usize,
) -> Vec<String> {
    let mut words: Vec<String> = Vec::new();
    for (text, known) in found {
        if words.len() >= limit {
            break;
        }
        let other = known.other.filter(|_| known.sure < 1.0 - WORTH_OFFERING);
        for text in std::iter::once(text).chain(other) {
            let text = match capitals {
                Capitals::None => text,
                Capitals::First => text::starting_upper(&text),
                Capitals::All => upper(&text),
            };
            if words.len() < limit && !words.contains(&text) {
                words.push(text);
            }
        }
    }
    words
}

/// What to change the typed word into, if that is certain enough. `judges` are the languages that it may be in.
pub(crate) fn correction(judges: &[Judge], typed: &Typed, whole: &[Meaning], before: &str) -> Option<String> {
    if typed.is_code {
        return None;
    }
    if typed.key.chars().count() == 1 {
        // people do write single letters, and the only words they often get wrong are "I" and "'n"
        let is_pronoun = |meaning: &Meaning| meaning.key == typed.key && meaning.text == "I";
        if typed.text == "i" && whole.iter().any(is_pronoun) {
            return Some("I".to_owned());
        }
        let is_article = |meaning: &&Meaning| meaning.key == typed.key && meaning.text.starts_with('\'');
        let article = whole.iter().find(is_article)?;
        return (share(whole, article.cost, |meaning| meaning.cost) >= SURE_OF_TYPED).then(|| article.text.clone());
    }
    let is_typed = |meaning: &Meaning| meaning.key == typed.key;
    let may_be_name = typed.may_be_name(before);
    let lacks_marks = |meaning: &Meaning| judges.iter().any(|judge| judge.lacks_marks(typed, meaning));
    let penalty =
        |meaning: &Meaning| if may_be_name { cost_of_changing_name(meaning, lacks_marks(meaning)) } else { 0.0 };
    let cost = |meaning: &Meaning| if is_typed(meaning) { meaning.cost } else { meaning.cost + penalty(meaning) };
    let best = whole.iter().min_by(|a, b| cost(a).total_cmp(&cost(b)))?;
    let known = best.entry.as_ref()?;
    if known.hidden || may_be_name && best.key.contains(' ') || typed.is_mixed && !best.key.contains(' ') {
        return None;
    }
    let text = typed.match_case(&best.text);
    if text == typed.text {
        return None;
    }
    if is_typed(best) {
        // only the capitals change, and those are the same however sure the rest is
        return (known.sure >= SURE_OF_CAPITAL && share(whole, cost(best), cost) >= SURE_OF_TYPED).then_some(text);
    }
    if judges.iter().any(|judge| judge.is_wanted(&typed.key)) {
        return None; // the user wants it that way
    }
    if typed.may_abbreviate(&best.key) && !judges.iter().any(|judge| judge.ends_shouted(before)) {
        return None;
    }
    // a word far shorter or longer does not explain the letters, however well it fits the sentence: "qqqqqqq" is no "I"
    let (length, other_length) = (typed.key.chars().count(), best.key.chars().count());
    if length.abs_diff(other_length) > (length / 2).max(2) {
        return None;
    }
    // among digits, only a letter just below is likely: "k8s" is not "kids"
    if typed.text.contains(|c: char| c.is_ascii_digit()) {
        let letters = best.key.chars().filter(|&c| !text::is_apostrophe(c)).count();
        if letters != typed.text.chars().filter(|&c| !text::is_apostrophe(c)).count() {
            return None;
        }
    }
    let needed = if lacks_marks(best) {
        SURE_OF_MARKS
    } else if judges.iter().any(|judge| judge.leaves_out_marks(&typed.key, &best.key)) {
        SURE_OF_LEFT_OUT
    } else if judges.iter().any(|judge| judge.words.is_kept(&typed.key)) {
        SURE_OF_KEPT
    } else if judges.iter().any(|judge| judge.is_listed(&typed.key) && !judge.words.is_bare(&typed.key)) {
        SURE_OF_OTHER_WORD
    } else {
        SURE
    };
    (share(whole, cost(best), cost) >= needed).then_some(text)
}

/// What it costs to change a word with a capital that the sentence does not explain into `meaning`. `lacks_marks` is
/// whether only marks are missing. Then the capital fits a noun as well as a name.
pub(crate) fn cost_of_changing_name(meaning: &Meaning, lacks_marks: bool) -> f32 {
    if lacks_marks && meaning.text.starts_with(char::is_uppercase) { 0.0 } else { CAPITALS }
}

/// `word` in capitals only.
pub(crate) fn upper(word: &str) -> String {
    // the capital "ß" is newer than the rules that Rust follows
    word.replace('ß', "ẞ").to_uppercase()
}

/// How likely the meaning with the cost `best` is, compared to all of them.
fn share(whole: &[Meaning], best: f32, cost: impl Fn(&Meaning) -> f32) -> f32 {
    1.0 / whole.iter().map(|meaning| (best - cost(meaning)).exp()).sum::<f32>()
}

/// Whether the next word after `text` is the first one of a sentence.
pub(crate) fn starts_sentence(text: &str) -> bool {
    const OPENING: [char; 9] = [' ', '"', '“', '„', '«', '(', '\'', '¿', '¡'];
    let trimmed = text::without_article(text.trim_end_matches(' ')).trim_end_matches(OPENING);
    trimmed.is_empty() || trimmed.ends_with(['.', '!', '?', '\n', '…', ':'])
}
