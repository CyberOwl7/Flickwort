// SPDX-License-Identifier: GPL-3.0-only
//! Types Dutch with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Grammar, Languages, Reader, Verdict, check, language_of, mend, proofread};
use keyboard::{DUTCH, ENGLISH, GERMAN};

static ENGINE: LazyLock<Engine> = LazyLock::new(|| DUTCH.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&DUTCH.taps(text), "", 3).words
}

/// What becomes of `word` in the middle of a sentence.
fn correct(word: &str) -> String {
    ENGINE.suggest(&DUTCH.taps(word), "dat is ", 3).correction.unwrap_or(word.to_owned())
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    keyboard::write(&DUTCH, &*ENGINE, text)
}

#[test]
fn leaves_right_words_alone() {
    let words = [
        "de",
        "een",
        "één",
        "niet",
        "u",
        "zo'n",
        "foto's",
        "ideeën",
        "gezellig",
        "misschien",
        "elke",
        "huis",
        "vergaderzaal",
        "mij",
        "hou",
        "doei",
        "oké",
    ];
    for word in words {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn leaves_the_ends_of_short_forms_alone() {
    // what is before the apostrophe is not a part of the word
    for word in ["t", "s", "n", "k"] {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn corrects_what_is_certain() {
    let words = [
        ("nirt", "niet"),
        ("mischien", "misschien"),
        ("fotos", "foto's"),
        ("ideeen", "ideeën"),
        ("belgie", "België"),
        ("nederland", "Nederland"),
        ("onmiddelijk", "onmiddellijk"),
    ];
    for (typed, right) in words {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn leaves_compounds_alone() {
    for word in ["verjaardagstaart", "keukentafelgesprek", "fietsenwinkel", "treinvertraging"] {
        assert_eq!(correct(word), word);
        assert!(check(&[&*ENGINE], word, 3).iter().all(|word| word.verdict == Verdict::Right), "{word}");
    }
}

#[test]
fn ij_is_one_letter() {
    assert_eq!(suggest("ijsla")[0], "IJsland");
    assert_eq!(correct("ijsland"), "IJsland");
    assert_eq!(suggest("Ijsj")[0], "IJsje");
}

#[test]
fn the_sentence_decides_between_words() {
    let slips = [("hij word morgen dertig", "hij wordt morgen dertig"), ("dat is niet gebeurt", "dat is niet gebeurd")];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
    }
    for right in
        ["ik word morgen dertig", "hij wordt morgen dertig", "wat gebeurt er", "is dat jouw fiets", "ik zie jou"]
    {
        assert_eq!(write(right), right);
    }
}

#[test]
fn finds_the_language_among_three() {
    let engines = [ENGLISH.engine(), GERMAN.engine_on(&ENGLISH), DUTCH.engine()];
    let all = Languages::new(&[&engines[0], &engines[1], &engines[2]]);
    for (index, language) in [&ENGLISH, &GERMAN, &DUTCH].into_iter().enumerate() {
        let settled: Vec<Option<usize>> = language.messages.lines().map(|line| all.settled(line)).collect();
        let right = settled.iter().filter(|found| **found == Some(index)).count();
        let wrong = settled.iter().flatten().filter(|found| **found != index).count();
        println!("{}: {right} of {} messages settled, {wrong} on another language", language.name, settled.len());
        assert!(right * 10 >= settled.len() * 7 && wrong * 50 <= settled.len(), "{}", language.name);
    }
}

#[test]
fn the_grammar_of_other_languages_changes_nothing() {
    let grammar = Grammar::read(include_bytes!("../../../app/src/main/assets/grammar.bin").to_vec()).unwrap();
    let (english, german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    let reader = |engine| Reader { engine, grammar: Some(&grammar) };
    for readers in [vec![reader(&*ENGINE)], [&*ENGINE, &english, &german].map(reader).to_vec()] {
        let mut changed = Vec::new();
        for message in DUTCH.messages.lines() {
            changed.extend(mend(&readers, message, true).into_iter().map(|fix| (message, fix)));
            // what is left are words that look misspelled
            changed.extend(proofread(&readers, message).into_iter().map(|fix| (message, fix)));
        }
        assert!(changed.len() <= 2, "{changed:?}");
    }
    for language in [&ENGLISH, &GERMAN, &DUTCH] {
        let engines = [&english, &german, &*ENGINE];
        let messages: Vec<&str> = language.messages.lines().filter(|line| line.split(' ').count() > 3).collect();
        let known = messages.iter().filter(|line| language_of(&engines, line).is_some()).count();
        println!("{}: grammar for {known} of {} messages", language.name, messages.len());
        let right = if language.name == "Dutch" { messages.len() - known } else { known };
        assert!(right * 100 >= messages.len() * 97, "{}", language.name);
    }
    let fixes = proofread(&[reader(&ENGINE)], "ik kom mischien morgen");
    assert_eq!(fixes.iter().map(|fix| fix.text.as_str()).collect::<Vec<_>>(), ["misschien"]);
}
