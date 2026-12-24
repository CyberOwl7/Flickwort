// SPDX-License-Identifier: GPL-3.0-only
//! Types German on its own layout with the word list that ships in the app.

use std::sync::LazyLock;
use std::time::Instant;

use tapling_engine::{Engine, Keyboard, Touch, Words};

const WIDTH: f32 = 100.0;
const HEIGHT: f32 = 150.0;
const ROWS: [(&str, f32); 3] = [("qwertzuiopü", 0.5), ("asdfghjklöä", 0.5), ("yxcvbnmß", 2.0)];

fn keys() -> impl Iterator<Item = (char, f32, f32)> {
    ROWS.iter().enumerate().flat_map(|(row, (letters, indent))| {
        let y = (row as f32 + 0.5) * HEIGHT;
        letters.chars().enumerate().map(move |(column, letter)| (letter, (column as f32 + indent) * WIDTH, y))
    })
}

static ENGINE: LazyLock<Engine> = LazyLock::new(|| {
    let mut engine = Engine::new(Words::parse(include_str!("../../../app/src/main/assets/words_de.txt")), None);
    engine.set_keyboard(Keyboard { keys: keys().collect(), key_width: WIDTH, key_height: HEIGHT });
    engine
});

fn taps(text: &str) -> Vec<Touch> {
    let tap = |(index, typed): (usize, char)| {
        let (_, x, y) = keys().find(|key| typed.to_lowercase().eq([key.0])).unwrap();
        Touch { x, y, time_ms: index as i64 * 150, typed }
    };
    text.chars().enumerate().map(tap).collect()
}

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&taps(text), "", 3).words
}

/// What becomes of `word` in the middle of a sentence.
fn correct(word: &str) -> String {
    ENGINE.suggest(&taps(word), "das ", 3).correction.unwrap_or(word.to_owned())
}

#[test]
fn leaves_right_words_alone() {
    let words =
        ["der", "und", "nicht", "schön", "schon", "über", "groß", "heute", "süß", "zu", "können", "konnten", "Haus"];
    for word in words {
        assert_eq!(correct(word), word);
    }
}

#[test]
fn nouns_get_their_capital() {
    assert_eq!(suggest("haus")[0], "Haus");
    assert_eq!(suggest("frage")[0], "Frage");
    assert_eq!(suggest("straße")[0], "Straße");
    assert_eq!(correct("strasse"), "Straße");
    // both ways to write it are right
    assert_eq!(correct("GROSS"), "GROSS");
    assert!(suggest("GROSS").contains(&"GROẞ".to_owned()));
}

#[test]
fn corrects_what_is_certain() {
    let words =
        [("nivht", "nicht"), ("fur", "für"), ("uber", "über"), ("konnen", "können"), ("vieleicht", "vielleicht")];
    for (typed, right) in words {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn completes_words_and_finds_them_through_nearby_keys() {
    assert_eq!(suggest("deutschla")[0], "Deutschland");
    assert_eq!(suggest("nivht")[0], "nicht");
    assert_eq!(suggest("schöm")[0], "schön");
}

#[test]
fn is_fast_enough_for_every_key_press() {
    let engine = &*ENGINE;
    for text in ["s", "ge", "geschwindigkeitsbeschränkunh", "verstabden"] {
        let touches = taps(text);
        let start = Instant::now();
        for _ in 0..20 {
            engine.suggest(&touches, "", 3);
        }
        let average = start.elapsed() / 20;
        println!("{text}: {average:?}");
        // the target on a phone, which is slower than a computer, but other tests run at the same time here
        assert!(average.as_millis() < 50, "{text} took {average:?}");
    }
}
