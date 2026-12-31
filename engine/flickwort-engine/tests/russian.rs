// SPDX-License-Identifier: GPL-3.0-only
//! Types Russian with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Capitals, Engine, Languages, Verdict, check};
use keyboard::{ENGLISH, RUSSIAN};

static ENGINE: LazyLock<Engine> = LazyLock::new(|| RUSSIAN.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&RUSSIAN.taps(text), "", 3).words
}

/// What becomes of `word` in the middle of a sentence.
fn correct(word: &str) -> String {
    ENGINE.suggest(&RUSSIAN.taps(word), "это ", 3).correction.unwrap_or(word.to_owned())
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    keyboard::write(&RUSSIAN, &*ENGINE, text)
}

#[test]
fn leaves_right_words_alone() {
    let words = [
        "и",
        "в",
        "я",
        "не",
        "что",
        "привет",
        "пожалуйста",
        "щас",
        "чо",
        "норм",
        "объявление",
        "подъезд",
        "день",
        "книгами",
        "программистка",
        "хуже",
        "мб",
    ];
    for word in words {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn corrects_what_is_certain() {
    let words = [
        ("превет", "привет"),
        ("пожалуста", "пожалуйста"),
        ("спосибо", "спасибо"),
        ("севодня", "сегодня"),
        ("здраствуйте", "здравствуйте"),
        ("москва", "Москва"),
        ("обьявление", "объявление"),
        ("подьезд", "подъезд"),
    ];
    for (typed, right) in words {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn the_dots_of_yo_are_up_to_the_writer() {
    for word in ["ещё", "еще", "всё", "все", "её", "ее", "ребёнок", "ребенок", "Пётр", "Петр"]
    {
        assert_eq!(correct(word), word);
        assert!(check(&[&*ENGINE], word, 3).iter().all(|word| word.verdict == Verdict::Right), "{word}");
    }
}

#[test]
fn offers_words_from_the_first_letters_on() {
    assert!(suggest("прив").contains(&"привет".to_owned()));
    assert!(suggest("спас").contains(&"спасибо".to_owned()));
    let next = Languages::new(&[&*ENGINE]).next("доброе ", Capitals::None, 3);
    assert!(next.contains(&"утро".to_owned()), "{next:?}");
}

#[test]
fn the_sentence_decides_between_words() {
    let slips = [("мне нравиться эта песня", "мне нравится эта песня"), ("он хочет учится", "он хочет учиться")];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
    }
    for right in ["мне нравится эта песня", "ему может понравиться", "я хочу учиться", "она учится в школе"]
    {
        assert_eq!(write(right), right);
    }
}

#[test]
fn leaves_words_in_latin_letters_alone() {
    // people write names and links in the middle of a Russian text
    for text in ["скачай Telegram", "у меня новый iphone", "это на githb"] {
        assert!(check(&[&*ENGINE], text, 3).iter().all(|word| word.verdict == Verdict::Right), "{text}");
    }
    let english = ENGLISH.engine();
    assert!(check(&[&english], "she said привет and left", 3).iter().all(|word| word.verdict == Verdict::Right));
    // but its own words are checked
    assert_eq!(check(&[&*ENGINE], "скачай Telegram пожалуста", 3)[2].suggestions[0], "пожалуйста");
}
