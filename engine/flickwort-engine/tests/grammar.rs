// SPDX-License-Identifier: GPL-3.0-only
//! Checks whole texts and sentences that are being typed, with both languages turned on.
//!
//! `FLICKWORT_GRAMMAR` can name files, separated by ":", with a wrong sentence, a tab and the right one in each line. For
//! each fix it is counted whether it makes the text more like the right one or less. Where both are the same, every fix is
//! a false alarm. With `FLICKWORT_PRINT=1`, the wrong ones are printed.
//!
//! `FLICKWORT_MISSPELLED` does the same for sentences with one word that does not exist, and counts how often the right
//! one is offered first, or at all.
//!
//! ```text
//! FLICKWORT_GRAMMAR=pairs.tsv cargo test --release --test grammar -- --nocapture
//! ```

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Fix, FixKind, Grammar, Languages, mend, prefer, proofread};
use keyboard::{DUTCH, ENGLISH, GERMAN};

static ENGLISH_ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());
static GERMAN_ENGINE: LazyLock<Engine> = LazyLock::new(|| GERMAN.engine());
static DUTCH_ENGINE: LazyLock<Engine> = LazyLock::new(|| DUTCH.engine());
static GRAMMAR: LazyLock<Grammar> = LazyLock::new(|| {
    let data = include_bytes!("../../../app/src/main/assets/grammar.bin");
    Grammar::read(data.to_vec()).expect("grammar.bin fits this version")
});

fn engines() -> [&'static Engine; 2] {
    [&ENGLISH_ENGINE, &GERMAN_ENGINE]
}

fn fixes(text: &str) -> Vec<Fix> {
    proofread(&engines(), &GRAMMAR, text)
}

fn with<'a>(text: &str, fixes: impl DoubleEndedIterator<Item = &'a Fix>) -> String {
    let mut text = text.to_owned();
    fixes.rev().for_each(|fix| text.replace_range(fix.range.clone(), &fix.text));
    text
}

/// `text` with all fixes that are certain.
fn fixed(text: &str) -> String {
    with(text, fixes(text).iter().filter(|fix| fix.is_certain))
}

/// Types `text` word by word, and changes what is certainly wrong after each of them.
fn typed(text: &str) -> String {
    let mut typed = String::new();
    for word in text.split_inclusive(' ') {
        typed.push_str(word);
        typed = with(&typed, mend(&engines(), &GRAMMAR, &typed, false).iter());
    }
    typed
}

#[test]
fn right_sentences_stay_as_they_are() {
    for text in [
        "I think we should go to the cinema tomorrow.",
        "Do you know where she put the keys?",
        "He said he would call me, but he never did.",
        "Ich glaube, dass wir morgen ins Kino gehen sollten.",
        "Weißt du, wo sie die Schlüssel hingelegt hat?",
        "Er hat gesagt, er ruft mich an, aber das hat er nie getan.",
        "Ok",
        "😀 www.example.com",
        "",
    ] {
        assert_eq!(fixed(text), text);
        assert_eq!(typed(text), text);
    }
}

#[test]
fn typical_english_mistakes_are_fixed() {
    for (wrong, right) in [
        ("I look forward to meet you.", "I look forward to meeting you."),
        ("Me and him goes to the park every day.", "He and I go to the park every day."),
        ("Thank you for invite me.", "Thank you for inviting me."),
        ("I decided going home early.", "I decided to go home early."),
        ("The window was broke by the kids.", "The window was broken by the kids."),
        ("I have been here since three days.", "I have been here for three days."),
        ("We arrived to the airport late.", "We arrived at the airport late."),
        ("She is more tall than me.", "She is taller than me."),
        ("That's the worse day of my life.", "That's the worst day of my life."),
        ("He doesn't have no friends.", "He doesn't have any friends."),
        ("Why you didn't call me?", "Why didn't you call me?"),
        ("She sings beautiful.", "She sings beautifully."),
        ("How much people are coming?", "How many people are coming?"),
        ("If you need help let me know.", "If you need help, let me know."),
        ("I'm tired I want to sleep.", "I'm tired. I want to sleep."),
        ("I need more informations.", "I need more information."),
    ] {
        assert_eq!(fixed(wrong), right);
        assert_eq!(fixed(right), right);
    }
    for text in ["Good, see you at home.", "What happened to yours?", "We'd been driving for hours.", "Sending it now."]
    {
        assert_eq!(fixed(text), text);
        assert_eq!(typed(text), text);
    }
}

#[test]
fn forms_that_follow_the_rule_become_the_right_ones() {
    assert_eq!(fixed("She buyed a car."), "She bought a car.");
    assert_eq!(fixed("Er ist nach Hause gegeht."), "Er ist nach Hause gegangen.");
}

#[test]
fn finds_what_a_look_at_the_sentence_shows() {
    for (wrong, right) in [
        ("Phones lurking either way.", "Phone's lurking either way."),
        ("Two phone's were stolen.", "Two phones were stolen."),
        ("Can you add an feature?", "Can you add a feature?"),
        ("Ich weiß das er kommt.", "Ich weiß, dass er kommt."),
        ("I could of done it better then him.", "I could have done it better than him."),
    ] {
        assert_eq!(fixed(wrong), right);
    }
    assert!(fixes("Add an feature and our button to check the grammar.").iter().any(|fix| fix.text == "and/or"));
    for (wrong, right) in [
        ("Phones lurking either way. ", "Phone's lurking either way. "),
        ("phones lurking either way. ", "phone's lurking either way. "),
        ("its okay for me ", "it's okay for me "),
    ] {
        assert_eq!(typed(wrong), right);
    }
    for right in
        ["Phones are expensive.", "Kids playing outside.", "I love dogs and cats.", "Our house and our garden are big."]
    {
        assert_eq!(fixed(right), right);
        assert_eq!(typed(right), right);
    }
}

#[test]
fn fixes_are_in_order_and_in_the_text() {
    let text = "😀 yesterday i go to the the store .  Ich weis das er kommt ,oder nicht “ so ”  (they is) \n\n and our";
    let mut end = 0;
    for fix in fixes(text) {
        assert!(end <= fix.range.start && fix.range.start <= fix.range.end, "{fix:?}");
        assert_ne!(text[fix.range.clone()], fix.text);
        end = fix.range.end;
    }
    assert!(end <= text.len());
}

/// The words and marks of `text`.
fn tokens(text: &str) -> Vec<&str> {
    let mut tokens = Vec::new();
    for part in text.split_whitespace() {
        let mut start = 0;
        for (at, character) in part.char_indices() {
            if !character.is_alphanumeric() && !matches!(character, '\'' | '’') {
                tokens.extend([&part[start..at], &part[at..at + character.len_utf8()]]);
                start = at + character.len_utf8();
            }
        }
        tokens.push(&part[start..]);
    }
    tokens.retain(|token| !token.is_empty());
    tokens
}

/// How many words and marks have to change to make `a` out of `b`.
fn distance(a: &str, b: &str) -> usize {
    let (a, b) = (tokens(a), tokens(b));
    let mut row: Vec<usize> = (0..=b.len()).collect();
    for (index, x) in a.iter().enumerate() {
        let mut diagonal = row[0];
        row[0] = index + 1;
        for (at, y) in b.iter().enumerate() {
            let changed = diagonal + usize::from(x != y);
            diagonal = row[at + 1];
            row[at + 1] = changed.min(diagonal + 1).min(row[at] + 1);
        }
    }
    row[b.len()]
}

/// What the misspelled `word` in `text` may be, the likeliest first.
fn choices(text: &str, word: &str) -> Vec<String> {
    let fix = fixes(text).into_iter().find(|fix| &text[fix.range.clone()] == word);
    fix.map(|fix| std::iter::once(fix.text).chain(fix.others).collect()).unwrap_or_default()
}

#[test]
fn choices_fit_the_sentence() {
    for text in ["I ikes brutal stuff.", "Looked interesting as a game. I ikes brutal stuff."] {
        let choices = choices(text, "ikes");
        assert_eq!(choices[0], "like");
        assert!(!choices.iter().any(|word| word == "likes" || word == "yikes"), "{choices:?}");
    }
    assert_eq!(choices("She ikes brutal stuff.", "ikes"), ["likes"]);
    assert_eq!(fixed("If I press send in the kehbaord, it works"), "If I press send in the keyboard, it works");
}

#[test]
fn finds_slips_in_words_with_a_capital() {
    assert_eq!(fixed("HEllo there, I am home."), "Hello there, I am home.");
    assert_eq!(fixed("HTe weather is beautiful today."), "The weather is beautiful today.");
    assert_eq!(choices("Wie läuft es im Büdo?", "Büdo")[0], "Büro");
    for text in ["I own two TVs and an iPhone.", "I met Siobhan at the party.", "Wir fahren morgen nach Zandvoort."] {
        assert_eq!(fixes(text), [], "{text}");
    }
}

#[test]
fn offers_the_form_that_fits_while_typing() {
    for (before, right) in [("I ", "like"), ("Looked interesting as a game. I ", "like"), ("She ", "likes")] {
        let mut words = Languages::new(&engines()).suggest(&ENGLISH.taps("ikes"), before, 3).words;
        prefer(&engines(), &GRAMMAR, before, &mut words);
        assert_eq!(words[0], right, "{before}");
    }
}

const KINDS: [FixKind; 4] = [FixKind::Spelling, FixKind::Grammar, FixKind::Order, FixKind::Marks];

/// How many fixes make the text better, neither better nor worse, and worse, for each kind. At last the same for whole
/// sentences that were typed.
#[derive(Default)]
struct Counts {
    fixes: [[usize; 3]; KINDS.len() + 1],
    /// How many words and marks are wrong before and after all fixes.
    wrong: [usize; 2],
}

fn count(pairs: &[(&str, &str)], prints: bool) -> Counts {
    let mut counts = Counts::default();
    for (wrong, right) in pairs {
        let old = distance(wrong, right);
        // 0 for less, 1 for the same and 2 for more
        let judge = |new: &str| (distance(new, right).cmp(&old) as i8 + 1) as usize;
        for fix in fixes(wrong).iter().filter(|fix| fix.is_certain) {
            let verdict = judge(&with(wrong, std::iter::once(fix)));
            counts.fixes[KINDS.iter().position(|kind| *kind == fix.kind).unwrap()][verdict] += 1;
            if prints && verdict == 2 {
                println!("  {:?} {:?} -> {:?}: {wrong}", fix.kind, &wrong[fix.range.clone()], fix.text);
            }
        }
        let new = typed(wrong);
        if new != *wrong {
            counts.fixes[KINDS.len()][judge(&new)] += 1;
            if prints && judge(&new) == 2 {
                println!("  typed: {wrong} -> {new}");
            }
        }
        counts.wrong[0] += old;
        counts.wrong[1] += distance(&fixed(wrong), right);
    }
    counts
}

#[test]
fn measures_pairs() {
    let Ok(paths) = std::env::var("FLICKWORT_GRAMMAR") else { return };
    let prints = std::env::var("FLICKWORT_PRINT").is_ok();
    for path in paths.split(':') {
        let file = std::fs::read_to_string(path).expect("the file is readable");
        let pairs: Vec<(&str, &str)> = file.lines().filter_map(|line| line.split_once('\t')).collect();
        let parts: Vec<Counts> = std::thread::scope(|scope| {
            let parts = pairs.chunks(pairs.len().div_ceil(4).max(1));
            let parts: Vec<_> = parts.map(|part| scope.spawn(move || count(part, prints))).collect();
            parts.into_iter().map(|part| part.join().unwrap()).collect()
        });
        let [before, after] = [0, 1].map(|at| parts.iter().map(|part| part.wrong[at]).sum::<usize>());
        println!("{path}: {} texts, {before} words and marks were wrong, {after} after all fixes", pairs.len());
        for (index, name) in ["spelling", "grammar", "order", "marks", "typed texts"].iter().enumerate() {
            let [better, neither, worse] =
                [0, 1, 2].map(|verdict| parts.iter().map(|part| part.fixes[index][verdict]).sum::<usize>());
            println!("  {name}: {better} better, {neither} neither, {worse} worse");
        }
    }
}

/// What is offered for the misspelled word of each pair: whether the first choice is certain, the place of the right one,
/// and how many there are.
fn offers(engines: &[&Engine], pairs: &[(&str, &str)], prints: bool) -> Vec<(bool, Option<usize>, usize)> {
    let offer = |&(wrong, right): &(&str, &str)| {
        let at = wrong.bytes().zip(right.bytes()).take_while(|(a, b)| a == b).count();
        let all = proofread(engines, &GRAMMAR, wrong);
        let word = wrong[..wrong.floor_char_boundary(at)].rfind(' ').map_or(0, |space| space + 1);
        let fix =
            all.iter().find(|fix| word <= fix.range.start && fix.range.start <= at && fix.range.end > at.min(word));
        let Some(fix) = fix else {
            if prints {
                println!("  {wrong}: nothing, {}", &right[word..]);
            }
            return (false, None, 0);
        };
        let choices: Vec<&String> = std::iter::once(&fix.text).chain(&fix.others).collect();
        let is_right = |choice: &&String| {
            let new = format!("{}{choice}{}", &wrong[..fix.range.start], &wrong[fix.range.end..]);
            // other fixes next to the word can come with it
            let words = |text: &str| text.to_lowercase().replace(|c: char| !c.is_alphanumeric() && c != ' ', "");
            words(&new) == words(right)
        };
        let place = choices.iter().position(is_right);
        if prints && place != Some(0) {
            println!("  {wrong}: {choices:?}{}", if fix.is_certain { " certain" } else { "" });
        }
        (fix.is_certain, place, choices.len())
    };
    pairs.iter().map(offer).collect()
}

#[test]
fn measures_misspelled_words() {
    let Ok(paths) = std::env::var("FLICKWORT_MISSPELLED") else { return };
    let prints = std::env::var("FLICKWORT_PRINT").is_ok();
    for path in paths.split(':') {
        let file = std::fs::read_to_string(path).expect("the file is readable");
        let pairs: Vec<(&str, &str)> = file.lines().filter_map(|line| line.split_once('\t')).collect();
        let engines: [&Engine; 2] =
            if path.contains("_nl") { [&DUTCH_ENGINE, &ENGLISH_ENGINE] } else { [&ENGLISH_ENGINE, &GERMAN_ENGINE] };
        let offers: Vec<_> = std::thread::scope(|scope| {
            let parts = pairs.chunks(pairs.len().div_ceil(4).max(1));
            let parts: Vec<_> = parts.map(|part| scope.spawn(move || offers(&engines, part, prints))).collect();
            parts.into_iter().flat_map(|part| part.join().unwrap()).collect()
        });
        let count =
            |is_it: fn(&(bool, Option<usize>, usize)) -> bool| offers.iter().filter(|offer| is_it(offer)).count();
        println!(
            "{path}: {} texts, right and certain {}, right and first {}, right and another {}, wrong and certain {}, \
             wrong {}, nothing {}, {:.2} choices each",
            offers.len(),
            count(|offer| offer.0 && offer.1 == Some(0)),
            count(|offer| !offer.0 && offer.1 == Some(0)),
            count(|offer| offer.1.is_some_and(|place| place > 0)),
            count(|offer| offer.0 && offer.1.is_none()),
            count(|offer| !offer.0 && offer.1.is_none() && offer.2 > 0),
            count(|offer| offer.2 == 0),
            offers.iter().map(|offer| offer.2).sum::<usize>() as f32 / offers.len() as f32,
        );
    }
}
