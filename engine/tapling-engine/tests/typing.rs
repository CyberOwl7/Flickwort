// SPDX-License-Identifier: GPL-3.0-only
//! Types on a standard layout with the word list that ships in the app.

use std::sync::LazyLock;
use std::time::Instant;

use tapling_engine::{Engine, Keyboard, Touch, Words};

const WIDTH: f32 = 100.0;
const HEIGHT: f32 = 150.0;

static ENGINE: LazyLock<Engine> = LazyLock::new(|| {
    let words = include_str!("../../../app/src/main/assets/words_en.txt");
    let mut engine = Engine::new(Words::parse(words));
    let mut keys = Vec::new();
    for (row, (letters, indent)) in [("qwertyuiop", 0.5), ("asdfghjkl", 1.0), ("zxcvbnm", 2.0)].iter().enumerate() {
        for (column, letter) in letters.chars().enumerate() {
            keys.push((letter, (column as f32 + indent) * WIDTH, (row as f32 + 0.5) * HEIGHT));
        }
    }
    engine.set_keyboard(Keyboard { keys, key_width: WIDTH, key_height: HEIGHT });
    engine
});

fn center(letter: char) -> (f32, f32) {
    let rows = [("qwertyuiop", 0.5), ("asdfghjkl", 1.0), ("zxcvbnm", 2.0)];
    for (row, (letters, indent)) in rows.iter().enumerate() {
        if let Some(column) = letters.find(letter) {
            return ((column as f32 + indent) * WIDTH, (row as f32 + 0.5) * HEIGHT);
        }
    }
    (-1000.0, -1000.0)
}

fn taps(text: &str) -> Vec<Touch> {
    let tap = |(index, typed): (usize, char)| {
        let (x, y) = center(typed.to_ascii_lowercase());
        Touch { x, y, time_ms: index as i64 * 150, typed }
    };
    text.chars().enumerate().map(tap).collect()
}

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&taps(text), "", 3).into_iter().map(|candidate| candidate.word).collect()
}

#[test]
fn a_common_word_is_its_own_best_candidate() {
    for word in ["the", "and", "hello", "keyboard", "tomorrow", "weekend", "good", "you", "of", "a"] {
        assert_eq!(suggest(word)[0], word);
    }
}

#[test]
fn completes_words() {
    assert_eq!(suggest("tomorr")[0], "tomorrow");
    assert!(suggest("keyb").contains(&"keyboard".to_owned()));
}

#[test]
fn finds_words_through_nearby_keys() {
    assert_eq!(suggest("hwllo")[0], "hello");
    assert_eq!(suggest("tomoreow")[0], "tomorrow");
    assert_eq!(suggest("jusr")[0], "just");
}

#[test]
fn a_tap_near_the_edge_makes_the_neighbor_likelier() {
    // Both taps typed an "r", but the second one landed right beside the "t".
    let cost_of_just = |x_of_last_tap: f32| {
        let mut touches = taps("jusr");
        touches[3].x = x_of_last_tap;
        ENGINE.suggest(&touches, "", 3).into_iter().find(|candidate| candidate.word == "just").unwrap().cost
    };
    let center_of_r = center('r').0;
    assert!(cost_of_just(center_of_r + 0.45 * WIDTH) < cost_of_just(center_of_r));
}

#[test]
fn writes_capitals_and_apostrophes() {
    assert_eq!(suggest("i")[0], "I");
    assert_eq!(suggest("dont")[0], "don't");
    assert_eq!(suggest("don't")[0], "don't");
    assert_eq!(suggest("monday")[0], "Monday");
}

#[test]
fn has_nothing_to_say_about_unknown_text() {
    assert!(suggest("").is_empty());
    assert!(suggest("a1b2").is_empty());
    assert!(suggest("qqqqqqq").is_empty());
}

#[test]
fn survives_strange_input() {
    let nan = Touch { x: f32::NAN, y: f32::INFINITY, time_ms: 0, typed: 'e' };
    ENGINE.suggest(&[nan; 5], "", 3);
    ENGINE.suggest(&taps(&"e".repeat(300)), "", 3);
    ENGINE.suggest(&taps("emoji 🙂 and ß"), "🙂", 3);
}

#[test]
fn is_fast_enough_for_every_key_press() {
    let engine = &*ENGINE;
    let texts = ["t", "s", "co", "tomoreow", "internationalizatiom", "wuestion"];
    for text in texts {
        let touches = taps(text);
        let start = Instant::now();
        for _ in 0..20 {
            engine.suggest(&touches, "", 3);
        }
        let average = start.elapsed() / 20;
        println!("{text}: {average:?}");
        // generous, because tests also run unoptimized: the target on a phone is 50 ms
        assert!(average.as_millis() < 50, "{text} took {average:?}");
    }
}
