// SPDX-License-Identifier: GPL-3.0-only
//! Checks whole texts and sentences that are being typed, with both languages turned on.
//!
//! `FLICKWORT_GRAMMAR` can name files, separated by ":", with a wrong sentence, a tab and the right one in each line. For
//! each fix it is counted whether it makes the text more like the right one or less. Where both are the same, every fix is
//! a false alarm. With `FLICKWORT_PRINT=1`, the wrong ones are printed.
//!
//! ```text
//! FLICKWORT_GRAMMAR=pairs.tsv cargo test --release --test grammar -- --nocapture
//! ```

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Fix, FixKind, Grammar, mend, proofread};
use keyboard::{ENGLISH, GERMAN};

static ENGLISH_ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());
static GERMAN_ENGINE: LazyLock<Engine> = LazyLock::new(|| GERMAN.engine());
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
