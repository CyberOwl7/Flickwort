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
    let mut engine = Engine::new(Words::parse(include_str!("../../../app/src/main/assets/words_de.txt")));
    engine.set_keyboard(Keyboard { keys: keys().collect(), key_width: WIDTH, key_height: HEIGHT });
    engine
});

fn taps(text: &str) -> Vec<Touch> {
    let tap = |(index, typed): (usize, char)| {
        let (_, x, y) = keys().find(|key| key.0 == typed).unwrap();
        Touch { x, y, time_ms: index as i64 * 150, typed }
    };
    text.chars().enumerate().map(tap).collect()
}

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&taps(text), "", 3).into_iter().map(|candidate| candidate.word).collect()
}

#[test]
fn a_common_word_is_its_own_best_candidate() {
    for word in ["der", "und", "nicht", "schön", "über", "groß", "heute", "süß", "zu", "können"] {
        assert_eq!(suggest(word)[0], word);
    }
}

#[test]
fn nouns_get_their_capital() {
    assert_eq!(suggest("haus")[0], "Haus");
    assert_eq!(suggest("frage")[0], "Frage");
    assert_eq!(suggest("straße")[0], "Straße");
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
        // generous, because tests also run unoptimized: the target on a phone is 50 ms
        assert!(average.as_millis() < 50, "{text} took {average:?}");
    }
}
