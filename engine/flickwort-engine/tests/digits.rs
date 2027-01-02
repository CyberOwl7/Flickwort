// SPDX-License-Identifier: GPL-3.0-only
//! Types with the row of digits above the letters. Taps that are a little too high hit a digit instead of a letter.

mod keyboard;
mod random;
mod typist;

use flickwort_engine::{Engine, Touch, text};
use keyboard::{AFRIKAANS, DIGITS, DUTCH, ENGLISH, GERMAN, HEIGHT, Language, RUSSIAN, SPANISH, WIDTH};
use random::Random;
use typist::{Typist, type_word};

fn engine(language: &Language) -> Engine {
    let mut engine = language.engine();
    engine.set_keyboard(language.keyboard_with_digits());
    engine
}

fn digit_at(x: f32) -> char {
    "1234567890".chars().nth((x / WIDTH).clamp(0.0, 9.0) as usize).unwrap()
}

/// Taps in the middle of each key of `text`, the digits among them.
fn taps(language: &Language, text: &str) -> Vec<Touch> {
    let mut touches = language.taps(text);
    for touch in touches.iter_mut().filter(|touch| touch.typed.is_ascii_digit()) {
        let column = (touch.typed as u8 - b'0' + 9) % 10;
        (touch.x, touch.y) = ((column as f32 + 0.5) * WIDTH, DIGITS);
    }
    touches
}

/// Moves the tap at `index` above the letters by a part of a key.
fn too_high(touches: &mut [Touch], index: usize, part: f32) {
    let touch = &mut touches[index];
    touch.y = -part * HEIGHT;
    touch.typed = digit_at(touch.x);
}

#[test]
fn digits_on_purpose_stay() {
    let engine = engine(&ENGLISH);
    let codes = [
        "b2b", "mp3", "mp4", "4th", "2nd", "1st", "3rd", "10th", "21st", "h2o", "gr8", "l8r", "m8", "a4", "4k", "50s",
        "90s", "5pm", "10am", "30min", "covid19", "ps5", "iso9001", "usb3", "2x", "3d", "h264", "w3c", "k8s", "co2",
        "100kg", "5km", "route66", "win11", "sha256", "utf8", "v2", "b4", "2morrow", "f1", "g7", "g20", "i18n", "p2p",
        "b12", "4wd", "24h", "2pac", "blink182", "u2", "5g", "4x4",
    ];
    for code in codes {
        assert_eq!(engine.suggest(&taps(&ENGLISH, code), "the ", 3).correction, None, "{code}");
    }
    let engine = self::engine(&GERMAN);
    for code in ["b2b", "mp3", "20er", "90er", "3x", "co2", "u8", "a7", "8h", "5kg", "10cm", "50km", "1a", "2te", "u18"]
    {
        assert_eq!(engine.suggest(&taps(&GERMAN, code), "die ", 3).correction, None, "{code}");
    }
}

#[test]
fn reads_a_digit_that_was_hit_too_high_as_a_letter() {
    let engine = engine(&ENGLISH);
    for (word, index) in [("the", 0), ("time", 0), ("trying", 0), ("trying", 2), ("because", 6), ("people", 0)] {
        let mut touches = taps(&ENGLISH, word);
        too_high(&mut touches, index, 0.1);
        let typed: String = touches.iter().map(|touch| touch.typed).collect();
        assert_eq!(engine.suggest(&touches, "and ", 3).correction.as_deref(), Some(word), "{typed}");
    }
}

/// Types with taps that scatter over the edge of the letters, and returns how many words had a digit in them, how many of
/// those came out right, and how many right words were changed.
fn scattered(language: &Language) -> (usize, usize, usize) {
    let engine = engine(language);
    let typist = Typist { scatter: 0.225, aim: 0.0, slip: 0.0, misspells: 0.0, lazy: 0.0 };
    let mut random = Random(5);
    let (mut hit, mut fixed, mut broken) = (0, 0, 0);
    for message in language.messages.lines() {
        let mut before = String::new();
        for word in message.split_whitespace() {
            let mut touches = type_word(language, &mut random, &typist, word, (0.0, 0.0), false);
            for (index, letter) in word.chars().enumerate() {
                let y = 0.5 + typist.scatter * random.normal();
                if language.center(letter).1 == HEIGHT / 2.0 && y < 0.0 {
                    too_high(&mut touches, index, -y);
                }
            }
            let typed: String = touches.iter().map(|touch| touch.typed).collect();
            let shown = || engine.suggest(&touches, &before, 3).correction.unwrap_or(typed.clone());
            if typed.contains(|c: char| c.is_ascii_digit()) {
                hit += 1;
                let shown = shown();
                if text::key(&shown) == text::key(word) {
                    fixed += 1;
                } else if std::env::var("FLICKWORT_SHOW").is_ok() {
                    println!("  {before}[{typed}] {word} => {shown}");
                }
            } else if typed == word && text::key(&shown()) != text::key(word) {
                broken += 1;
            }
            before += word;
            before.push(' ');
        }
    }
    (hit, fixed, broken)
}

/// The rest are mostly short, like "2e" for "we", which could be anything.
fn fixes_nearly_all(language: &Language) {
    let (hit, fixed, broken) = scattered(language);
    println!("{}: {fixed} of {hit} words with a digit hit by mistake are right, {broken} others broken", language.name);
    assert!(10 * fixed >= 8 * hit, "{}", language.name);
    assert_eq!(broken, 0, "{}", language.name);
}

#[test]
fn fixes_nearly_all_digits_in_english() {
    fixes_nearly_all(&ENGLISH);
}

#[test]
fn fixes_nearly_all_digits_in_german() {
    fixes_nearly_all(&GERMAN);
}

#[test]
fn fixes_nearly_all_digits_in_dutch() {
    fixes_nearly_all(&DUTCH);
}

#[test]
fn fixes_nearly_all_digits_in_spanish() {
    fixes_nearly_all(&SPANISH);
}

#[test]
fn fixes_nearly_all_digits_in_russian() {
    fixes_nearly_all(&RUSSIAN);
}

#[test]
fn fixes_nearly_all_digits_in_afrikaans() {
    fixes_nearly_all(&AFRIKAANS);
}
