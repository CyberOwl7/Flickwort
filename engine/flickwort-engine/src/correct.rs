// SPDX-License-Identifier: GPL-3.0-only
//! Decides which word was meant, and whether that is certain enough to change what was typed.

use crate::context::{Before, Context};
use crate::decode::{self, Tap};
use crate::net::{Mix, Net};
use crate::words::{Entry, Words};
use crate::{Capitals, Keyboard, Point, Suggestions, Touch, glide, text};

/// How sure the engine must be to change a string that is not a word.
pub(crate) const SURE: f32 = 0.9;
/// How sure it must be to change one word into another before the next one is there. After that it is judged again.
const SURE_OF_OTHER_WORD: f32 = 0.975;
/// The same for words that people write on purpose, like "yea".
pub(crate) const SURE_OF_KEPT: f32 = 0.995;
/// How sure it must be to give a word a capital that is also written without one, like "essen" in German.
pub(crate) const SURE_OF_CAPITAL: f32 = 0.9;
/// How likely the other way to write a word must be, to offer it.
const WORTH_OFFERING: f32 = 0.05;
/// The cost of writing a word for another one that it can be confused with.
const CONFUSED: f32 = 4.0;
/// The same for the slips that people make most, like "your" for "you're".
const COMMON_SLIP: f32 = 1.5;
/// The same for another form of the word, like "go" for "goes".
const OTHER_FORM: f32 = 6.0;
/// How likely what was typed must be to change only its capitals, or to take back a correction.
pub(crate) const SURE_OF_TYPED: f32 = 0.6;
/// The cost of typing a word that is not in the list, on top of its letters: names, slang, other languages.
const UNLISTED: f32 = 6.0;
/// Extra evidence it takes to change a word with capitals that the sentence does not explain. It may be a name.
pub(crate) const CAPITALS: f32 = 8.0;
/// What an unfinished word costs, on top of the letters it lacks, compared to words that fit as they are.
const UNFINISHED: f32 = 1.5;
/// How much earlier to offer what was typed with a mark, like "café" for "cafe". It is hardly another word.
const ONLY_A_MARK: f32 = 3.0;
/// How much the sentence and how common a word is count for glides, compared to the path. Tuned with real glides.
pub(crate) const GLIDE_SENTENCE: f32 = 1.7;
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
    pub learned: &'a Words,
    pub context: Option<&'a Context>,
    pub net: Option<&'a Net>,
    pub keyboard: &'a Keyboard,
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
            is_mixed: !is_upper && letters().skip(1).any(char::is_uppercase),
            text,
        }
    }

    /// Writes `word` with the capitals that were typed.
    pub fn match_case(&self, word: &str) -> String {
        if self.is_upper {
            upper(word)
        } else if self.starts_upper {
            text::capitalized(word)
        } else {
            word.to_owned()
        }
    }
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
        let Some((other, cost)) = entry.other() else {
            return (text, Known { hidden: entry.hidden, sure: 1.0, other: None });
        };
        // the context knows the word in lowercase, which stands for both ways, and with its capitals
        let share = match self.context {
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
        (text, Known { hidden: entry.hidden, sure, other: Some(other) })
    }

    pub fn find(&self, key: &str) -> Option<Entry<'_>> {
        self.learned.find(key).or_else(|| self.words.find(key))
    }

    /// The listed form of a word, or of what a listed word belongs to, as in "Anna's".
    pub fn is_listed(&self, key: &str) -> bool {
        self.find(key).is_some() || key.strip_suffix("'s").is_some_and(|owner| self.find(owner).is_some())
    }

    pub fn before(&self, text: &str) -> Before {
        self.context.map(|context| context.before(text)).unwrap_or_default()
    }

    /// What the taps may mean. A word that is not finished can also be the start of a longer one.
    pub fn suggest(&self, touches: &[Touch], before_text: &str, limit: usize, is_finished: bool) -> Suggestions {
        let typed = Typed::new(touches, self.keyboard);
        if touches.is_empty() || typed.is_code {
            return Suggestions::default();
        }
        let taps: Vec<Tap> = touches.iter().map(|touch| Tap::new(self.keyboard, touch)).collect();
        let before = self.before(before_text);
        let (mut whole, longer) = self.meanings(&typed, &taps, &before);
        let mut longer = if is_finished { Vec::new() } else { longer };
        self.weigh_sentence(before_text, &mut whole, &mut longer);

        choose(&[*self], &typed, &whole, &longer, before_text, limit)
    }

    /// The words that a glide can mean, best first. There is no literal text to keep, so the best one always wins.
    pub fn glide(&self, path: &[Point], capitals: Capitals, before_text: &str, limit: usize) -> Vec<String> {
        let before = self.before(before_text);
        let mut found = self.glided_words(path, &before, before_text);
        found.sort_by(|a, b| a.0.total_cmp(&b.0));
        let written = found.into_iter().map(|(_, entry)| self.write(&before, entry));
        offer_glided(written, capitals, limit)
    }

    /// The words that a glide can mean and what each costs, in no useful order. `before` is what `before_text` says.
    pub fn glided_words(&self, path: &[Point], before: &Before, before_text: &str) -> Vec<(f32, Entry<'_>)> {
        let mut found: Vec<(f32, Entry)> = Vec::new();
        let mut sentence: Vec<f32> = Vec::new();
        for words in [self.learned, self.words] {
            for word in glide::decode(words, self.keyboard, path) {
                // learned words come first
                if !word.entry.hidden && !found.iter().any(|other| other.1.key == word.entry.key) {
                    found.push((word.taps, word.entry));
                    sentence.push(self.cost(before, word.entry));
                }
            }
        }
        if let Some(net) = self.net {
            let place = net.place(before_text, "", false);
            let costs: Vec<(&str, f32, f32)> =
                found.iter().zip(&sentence).map(|((_, entry), &cost)| (entry.key, cost, 0.0)).collect();
            sentence = net.mix(&place, &costs, Mix::GLIDE);
        }
        for ((cost, _), sentence) in found.iter_mut().zip(sentence) {
            *cost += GLIDE_SENTENCE * sentence;
        }
        found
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
                None => (typed.text.clone(), self.cost_of_unlisted(&typed.key), None),
            };
            let cost = literal + cost;
            whole.push(Meaning { text, key: typed.key.clone(), cost, taps: cost, alone: None, entry });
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
                    let is_short =
                        |entry: &Entry| entry.key.chars().count() < SHORTEST_NEW && !matches!(entry.key, "a" | "i");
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
                    entry: Some(Known { hidden: false, sure: 1.0, other: None }),
                });
            }
        }
        (whole, longer)
    }
}

/// Decides what to offer and what to change among everything that the taps can mean.
///
/// `judges` are the languages that it may be in.
pub(crate) fn choose(
    judges: &[Judge],
    typed: &Typed,
    whole: &[Meaning],
    longer: &[Meaning],
    before: &str,
    limit: usize,
) -> Suggestions {
    let correction = correction(judges, typed, whole, before);
    let only_marks = |meaning: &Meaning| {
        meaning.key != typed.key && meaning.key.chars().map(decode::plain).eq(typed.key.chars().map(decode::plain))
    };
    let order = |meaning: &Meaning| meaning.cost - if only_marks(meaning) { ONLY_A_MARK } else { 0.0 };
    let mut offered: Vec<(f32, &Meaning)> = whole.iter().map(|meaning| (order(meaning), meaning)).collect();
    offered.extend(longer.iter().map(|meaning| (meaning.cost + UNFINISHED, meaning)));
    offered.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut words: Vec<String> = correction.iter().cloned().collect();
    for (_, meaning) in offered {
        let Some(known) = meaning.entry.as_ref().filter(|known| !known.hidden) else { continue };
        let other = known.other.as_ref().filter(|_| meaning.key == typed.key && known.sure < 1.0 - WORTH_OFFERING);
        for text in std::iter::once(&meaning.text).chain(other) {
            let text = typed.match_case(text);
            if words.len() < limit && text != typed.text && !words.contains(&text) {
                words.push(text);
            }
        }
    }
    words.truncate(limit);
    Suggestions { words, correction }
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
                Capitals::First => text::capitalized(&text),
                Capitals::All => upper(&text),
            };
            if words.len() < limit && !words.contains(&text) {
                words.push(text);
            }
        }
    }
    words
}

/// What to change the typed word into, if that is certain enough.
fn correction(judges: &[Judge], typed: &Typed, whole: &[Meaning], before: &str) -> Option<String> {
    if typed.is_code {
        return None;
    }
    if typed.key.chars().count() == 1 {
        // people do write single letters, and the only word they often get wrong is "I"
        let is_pronoun = |meaning: &Meaning| meaning.key == typed.key && meaning.text == "I";
        return (typed.text == "i" && whole.iter().any(is_pronoun)).then(|| "I".to_owned());
    }
    let is_typed = |meaning: &Meaning| meaning.key == typed.key;
    // a capital says nothing where the sentence starts, because the keyboard puts it there
    let explains_capital = starts_sentence(before);
    let may_be_name = typed.is_upper || typed.starts_upper && !explains_capital;
    let penalty = if may_be_name { CAPITALS } else { 0.0 };
    let cost = |meaning: &Meaning| if is_typed(meaning) { meaning.cost } else { meaning.cost + penalty };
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
    if judges.iter().any(|judge| judge.learned.find(&typed.key).is_some()) {
        return None; // the user wants it that way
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
    let needed = if judges.iter().any(|judge| judge.words.is_kept(&typed.key)) {
        SURE_OF_KEPT
    } else if judges.iter().any(|judge| judge.is_listed(&typed.key)) {
        SURE_OF_OTHER_WORD
    } else {
        SURE
    };
    (share(whole, cost(best), cost) >= needed).then_some(text)
}

/// `word` in capitals only.
fn upper(word: &str) -> String {
    // the capital "ß" is newer than the rules that Rust follows
    word.replace('ß', "ẞ").to_uppercase()
}

/// How likely the meaning with the cost `best` is, compared to all of them.
fn share(whole: &[Meaning], best: f32, cost: impl Fn(&Meaning) -> f32) -> f32 {
    1.0 / whole.iter().map(|meaning| (best - cost(meaning)).exp()).sum::<f32>()
}

/// Whether the next word after `text` is the first one of a sentence.
pub(crate) fn starts_sentence(text: &str) -> bool {
    let trimmed = text.trim_end_matches([' ', '"', '“', '(', '\'']);
    trimmed.is_empty() || trimmed.ends_with(['.', '!', '?', '\n', '…', ':'])
}
