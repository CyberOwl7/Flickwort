// SPDX-License-Identifier: GPL-3.0-only
//! Checks the spelling of whole texts, with both languages turned on.

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Checked, Engine, Verdict, check, text};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, GERMAN, Language, RUSSIAN, SPANISH};

static ENGLISH_ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());
static GERMAN_ENGINE: LazyLock<Engine> = LazyLock::new(|| GERMAN.engine());

fn check_all(text: &str) -> Vec<Checked> {
    check(&[&ENGLISH_ENGINE, &GERMAN_ENGINE], text, 5)
}

/// The marked words of `text`, with the first suggestion for each.
fn marks(text: &str) -> Vec<(&str, Verdict, String)> {
    let marked = check_all(text).into_iter().filter(|word| word.verdict != Verdict::Right);
    marked
        .map(|word| (&text[word.range], word.verdict, word.suggestions.first().cloned().unwrap_or_default()))
        .collect()
}

fn mark<'a>(word: &'a str, verdict: Verdict, right: &str) -> (&'a str, Verdict, String) {
    (word, verdict, right.to_owned())
}

#[test]
fn marks_misspelled_and_wrong_words() {
    assert_eq!(
        marks("I beleive he did a god job. But i dont know."),
        [
            mark("beleive", Verdict::Misspelled, "believe"),
            mark("god", Verdict::WrongWord, "good"),
            mark("i", Verdict::Misspelled, "I"),
            mark("dont", Verdict::Misspelled, "don't"),
        ]
    );
    assert_eq!(
        marks("Der computer ist vieleicht kaputt. Ich glaube das er kommt."),
        [
            mark("computer", Verdict::Misspelled, "Computer"),
            mark("vieleicht", Verdict::Misspelled, "vielleicht"),
            mark("das", Verdict::WrongWord, "dass"),
        ]
    );
}

#[test]
fn every_word_has_its_place_in_the_text() {
    let text = "😀 Hi, it’s 5pm: see www.example.com, Zoë!";
    let words: Vec<&str> = check_all(text).into_iter().map(|word| &text[word.range]).collect();
    assert_eq!(words, ["Hi", "it’s", "see", "Zoë"]);
    assert!(check_all("").is_empty());
    assert!(check_all("12:30 …").is_empty());
}

#[test]
fn reads_each_sentence_in_its_language() {
    for text in [
        "This is English. Und das hier ist Deutsch. Super!",
        "Ich finde das Meeting awesome",
        "The word Schadenfreude is on my list",
        "Danke",
        "Please call Kaelyn or Siobhan at the NATO office",
        "It’s Anna’s, isn’t it?",
        "Wir brauchen eine neue Arbeitszimmertür",
    ] {
        assert_eq!(marks(text), [], "{text}");
    }
    // without German, its words are unknown
    assert!(check(&[&ENGLISH_ENGINE], "und das ist nicht gut", 5).iter().any(|word| word.verdict != Verdict::Right));
}

#[test]
fn finds_missing_apostrophes() {
    assert_eq!(marks("Im tired"), [("Im", Verdict::Misspelled, "I'm".to_owned())]);
    assert_eq!(marks("Cant wait"), [("Cant", Verdict::WrongWord, "Can't".to_owned())]);
    assert_eq!(marks("Im Garten"), []);
    assert_eq!(marks("Its legs were long and well made"), []);
}

#[test]
fn suggests_only_finished_words() {
    let text = "a new keybord";
    let words = check_all(text);
    let last = words.last().unwrap();
    assert_eq!(last.suggestions[0], "keyboard");
    assert!(last.is_certain);
    assert!(last.suggestions.iter().all(|word| word.len() <= "keyboards".len()), "{:?}", last.suggestions);
    assert_eq!(marks("he dosn’t")[0].2, "doesn’t"); // with the apostrophe of the text
}

#[test]
fn never_marks_learned_words() {
    let mut engine = ENGLISH.engine();
    let is_marked = |engine: &Engine| check(&[engine], "that is so skibidi", 5)[3].verdict != Verdict::Right;
    assert!(is_marked(&engine));
    engine.set_learned(["skibidi"]);
    assert!(!is_marked(&engine));
}

/// A single word says little about its language, so here the user's current one comes first, as in the app.
fn finds_misspellings(language: &Language, engines: [&Engine; 2]) {
    let pairs = language.misspellings.lines().filter(|line| !line.starts_with('#'));
    let (mut all, mut marked, mut offered) = (0, 0, 0);
    for (wrong, right) in pairs.filter_map(|line| line.split_once(' ')) {
        let text = format!("5 {wrong}");
        let word = &check(&engines, &text, 5)[0];
        all += 1;
        marked += usize::from(word.verdict != Verdict::Right);
        offered += usize::from(word.suggestions.iter().any(|word| word == right));
    }
    println!("{}: {marked} of {all} misspellings marked, {offered} with the right suggestion", language.name);
    assert!(marked * 100 >= all * 90);
    assert!(offered * 100 >= marked * 90);
}

#[test]
fn finds_english_misspellings() {
    finds_misspellings(&ENGLISH, [&ENGLISH_ENGINE, &GERMAN_ENGINE]);
}

#[test]
fn finds_german_misspellings() {
    finds_misspellings(&GERMAN, [&GERMAN_ENGINE, &ENGLISH_ENGINE]);
}

#[test]
fn finds_dutch_misspellings() {
    finds_misspellings(&DUTCH, [&DUTCH.engine(), &ENGLISH_ENGINE]);
}

#[test]
fn finds_spanish_misspellings() {
    finds_misspellings(&SPANISH, [&SPANISH.engine(), &ENGLISH_ENGINE]);
}

#[test]
fn finds_russian_misspellings() {
    finds_misspellings(&RUSSIAN, [&RUSSIAN.engine(), &ENGLISH_ENGINE]);
}

#[test]
fn finds_afrikaans_misspellings() {
    finds_misspellings(&AFRIKAANS, [&AFRIKAANS.engine(), &ENGLISH_ENGINE]);
}

#[test]
fn leaves_right_messages_alone() {
    for messages in [ENGLISH.messages, GERMAN.messages] {
        let marked: Vec<_> =
            messages.lines().flat_map(marks).filter(|mark| text::key(&mark.2) != text::key(mark.0)).collect();
        assert!(marked.len() <= 2, "{marked:?}");
    }
}
