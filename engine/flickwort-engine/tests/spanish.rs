// SPDX-License-Identifier: GPL-3.0-only
//! Types Spanish with the words and the context that ship in the app.

mod keyboard;

use std::collections::HashMap;
use std::sync::LazyLock;

use flickwort_engine::{Capitals, Engine, Languages, Verdict, check};
use keyboard::{DUTCH, ENGLISH, GERMAN, SPANISH};

static ENGINE: LazyLock<Engine> = LazyLock::new(|| SPANISH.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&SPANISH.taps(text), "", 3).words
}

/// What becomes of `word` in the middle of a sentence.
fn correct(word: &str) -> String {
    ENGINE.suggest(&SPANISH.taps(word), "es ", 3).correction.unwrap_or(word.to_owned())
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    keyboard::write(&SPANISH, &*ENGINE, text)
}

#[test]
fn leaves_right_words_alone() {
    let words = [
        "y",
        "o",
        "a",
        "que",
        "año",
        "niño",
        "ano",
        "hola",
        "gracias",
        "vale",
        "güey",
        "tenés",
        "xq",
        "finde",
        "dámelo",
        "llámame",
        "ordenador",
        "computadora",
        "celular",
    ];
    for word in words {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn corrects_what_is_certain() {
    let words = [
        ("tambien", "también"),
        ("dificil", "difícil"),
        ("cumpleanos", "cumpleaños"),
        ("manana", "mañana"),
        ("espana", "España"),
        ("ermano", "hermano"),
        ("graciad", "gracias"),
    ];
    for (typed, right) in words {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn offers_words_from_the_first_letters_on() {
    assert!(suggest("grac").contains(&"gracias".to_owned()));
    assert!(suggest("maña").contains(&"mañana".to_owned()));
    let next = Languages::new(&[&*ENGINE]).next("buenas ", Capitals::None, 3);
    assert!(next.contains(&"noches".to_owned()), "{next:?}");
}

#[test]
fn the_sentence_decides_between_words() {
    let slips = [
        ("creo que esta en casa", "creo que está en casa"),
        ("no se nada de eso", "no sé nada de eso"),
        ("el dijo que no", "él dijo que no"),
        ("ella vendra manana", "ella vendrá mañana"),
        ("te hecho de menos", "te echo de menos"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
    }
    for right in ["esta casa es bonita", "si vienes te invito", "el coche es nuevo", "se lo dije", "sé que viene"] {
        assert_eq!(write(right), right);
    }
}

#[test]
fn a_sentence_can_start_with_other_marks() {
    // neither is a mistake, and the capital behind them is that of the sentence
    for text in ["¿Vienes mañana?", "¡Qué bien!", "Hola, ¿vienes mañana?"] {
        assert!(check(&[&*ENGINE], text, 3).iter().all(|word| word.verdict == Verdict::Right), "{text}");
    }
}

#[test]
fn finds_the_language_among_all_with_these_letters() {
    let languages = [&ENGLISH, &GERMAN, &DUTCH, &SPANISH];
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
fn accents_that_are_left_out_come_back() {
    let plain = |word: &str| -> String {
        let marked = "áéíóúü".chars().zip("aeiouu".chars());
        let marked: HashMap<char, char> = marked.collect();
        word.chars().map(|letter| *marked.get(&letter).unwrap_or(&letter)).collect()
    };
    let (mut marked, mut fixed, mut others, mut broken) = (0, 0, 0, 0);
    for message in SPANISH.messages.lines() {
        let result = write(&plain(message));
        for (word, shown) in message.split(' ').zip(result.split(' ')) {
            if plain(word) == word {
                others += 1;
                broken += usize::from(plain(shown) != shown);
            } else {
                marked += 1;
                fixed += usize::from(word == shown);
                if word != shown {
                    println!("  missed {word}: {result}");
                }
            }
        }
    }
    println!("{fixed} of {marked} words get their accents, {broken} of {others} others got some");
    assert!(fixed * 100 >= marked * 90);
    assert!(broken * 500 <= others);
}
