// SPDX-License-Identifier: GPL-3.0-only
//! Types Afrikaans with the words and the context that ship in the app.

mod keyboard;

use std::collections::HashMap;
use std::sync::LazyLock;

use flickwort_engine::{Capitals, Engine, Languages, Verdict, check};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, GERMAN};

static ENGINE: LazyLock<Engine> = LazyLock::new(|| AFRIKAANS.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&AFRIKAANS.taps(text), "", 3).words
}

/// What becomes of `word` in the middle of a sentence.
fn correct(word: &str) -> String {
    ENGINE.suggest(&AFRIKAANS.taps(word), "dit is ", 3).correction.unwrap_or(word.to_owned())
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    keyboard::write(&AFRIKAANS, &*ENGINE, text)
}

fn misspelled(text: &str) -> Vec<(&str, Vec<String>)> {
    let wrong = check(&[&*ENGINE], text, 3).into_iter().filter(|word| word.verdict != Verdict::Right);
    wrong.map(|word| (&text[word.range], word.suggestions)).collect()
}

#[test]
fn leaves_right_words_alone() {
    let words = [
        "die", "u", "nie", "baie", "lekker", "sê", "hê", "môre", "wêreld", "geëet", "foto's", "g'n", "ma", "oukei",
        "braai", "bakkie", "kombuis", "ys", "ry", "goeie", "hoë", "ou",
    ];
    for word in words {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn corrects_what_is_certain() {
    let words = [
        ("wereld", "wêreld"),
        ("fotos", "foto's"),
        ("belgie", "België"),
        ("suid-afrika", "suid-afrika"),
        ("afrikaans", "Afrikaans"),
        ("maandag", "Maandag"),
        ("aseblief", "asseblief"),
        ("onmiddelik", "onmiddellik"),
        ("lekkrr", "lekker"),
    ];
    for (typed, right) in words {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn the_article_gets_its_apostrophe() {
    assert_eq!(correct("n"), "'n");
    assert_eq!(write("dit is n mooi dag"), "dit is 'n mooi dag");
    assert_eq!(write("N man het gebel"), "'n man het gebel");
    // who has typed it does not need another one
    for before in ["dit is '", "dit is ’", "'"] {
        let found = ENGINE.suggest(&AFRIKAANS.taps("n"), before, 3);
        assert_eq!(found.correction, None, "{before}");
        assert!(found.words.iter().all(|word| !word.starts_with('\'')), "{before}: {found:?}");
    }
    // the letter stays one everywhere else
    assert_eq!(ENGLISH.engine().suggest(&ENGLISH.taps("n"), "this is ", 3).correction, None);
}

#[test]
fn the_article_is_checked() {
    assert_eq!(misspelled("Dit is 'n mooi dag. ’n Man het gebel, en ‘n vrou ook."), []);
    let wrong = misspelled("Dit is n mooi dag.");
    assert_eq!(
        wrong.iter().map(|(word, suggestions)| (*word, suggestions[0].as_str())).collect::<Vec<_>>(),
        [("n", "'n")]
    );
}

#[test]
fn offers_words_from_the_first_letters_on() {
    assert!(suggest("lekk").contains(&"lekker".to_owned()));
    assert!(suggest("mor").contains(&"môre".to_owned()));
    let next = Languages::new(&[&*ENGINE]).next("baie ", Capitals::None, 3);
    assert!(next.contains(&"dankie".to_owned()), "{next:?}");
    let next = Languages::new(&[&*ENGINE]).next("dit is ", Capitals::None, 3);
    assert!(next.contains(&"'n".to_owned()), "{next:?}");
}

#[test]
fn leaves_compounds_alone() {
    for word in ["verjaarsdagkoek", "kombuistafel", "braaivleisvuur", "treinkaartjie", "sonsondergang"] {
        assert_eq!(correct(word), word);
        assert_eq!(misspelled(word), [], "{word}");
    }
}

#[test]
fn the_sentence_decides_between_words() {
    let slips = [
        ("hy se dat hy kom", "hy sê dat hy kom"),
        ("my ma sê kar", "my ma se kar"),
        ("ek wil dit he", "ek wil dit hê"),
        ("die hond le op die bed", "die hond lê op die bed"),
        ("dankie voor jou hulp", "dankie vir jou hulp"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
    }
    for right in ["my ma se kar", "ek sê niks", "hy het dit gesê", "ek word moeg", "sy werk hard", "my hart klop"] {
        assert_eq!(write(right), right);
    }
}

#[test]
fn finds_the_language_among_all_with_these_letters() {
    let languages = [&ENGLISH, &GERMAN, &DUTCH, &AFRIKAANS];
    let engines = languages.map(|language| language.engine_on(&ENGLISH));
    let all = Languages::new(&engines.each_ref());
    for (index, language) in languages.into_iter().enumerate() {
        let settled: Vec<Option<usize>> = language.messages.lines().map(|line| all.settled(line)).collect();
        let right = settled.iter().filter(|found| **found == Some(index)).count();
        let wrong = settled.iter().flatten().filter(|found| **found != index).count();
        println!("{}: {right} of {} messages settled, {wrong} on another language", language.name, settled.len());
        assert!(right * 10 >= settled.len() * 7 && wrong * 50 <= settled.len(), "{}", language.name);
    }
}

#[test]
fn marks_that_are_left_out_come_back() {
    let plain = |word: &str| -> String {
        let marked: HashMap<char, char> = "êëéèôöîïûüá'".chars().zip("eeeeooiiuua ".chars()).collect();
        word.chars().map(|letter| *marked.get(&letter).unwrap_or(&letter)).filter(|letter| *letter != ' ').collect()
    };
    let (mut marked, mut fixed, mut others, mut broken) = (0, 0, 0, 0);
    for message in AFRIKAANS.messages.lines() {
        let typed: Vec<String> = message.split(' ').map(plain).collect();
        let result = write(&typed.join(" "));
        for (word, shown) in message.split(' ').zip(result.split(' ')) {
            if plain(word) == word {
                others += 1;
                broken += usize::from(plain(shown) != shown);
                if plain(shown) != shown {
                    println!("  broken {word}: {result}");
                }
            } else {
                marked += 1;
                fixed += usize::from(word == shown);
                if word != shown {
                    println!("  missed {word}: {result}");
                }
            }
        }
    }
    println!("{fixed} of {marked} words get their marks, {broken} of {others} others got some");
    assert!(fixed * 100 >= marked * 90);
    assert!(broken * 500 <= others);
}
