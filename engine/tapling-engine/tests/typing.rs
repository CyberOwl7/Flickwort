// SPDX-License-Identifier: GPL-3.0-only
//! Types English on a standard layout with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use keyboard::{ENGLISH, WIDTH};
use tapling_engine::{Engine, Touch};

fn taps(text: &str) -> Vec<Touch> {
    ENGLISH.taps(text)
}

static ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&taps(text), "", 3).words
}

/// What becomes of the last word of `text`.
fn correct(text: &str) -> String {
    let start = text.rfind(' ').map_or(0, |space| space + 1);
    let (before, word) = text.split_at(start);
    ENGINE.suggest(&taps(word), before, 3).correction.unwrap_or(word.to_owned())
}

/// What becomes of the last word but one of `text`, once the last one is there.
fn reconsider(text: &str) -> String {
    let (start, after) = text.rsplit_once(' ').unwrap();
    let (before, word) = start.split_at(start.rfind(' ').map_or(0, |space| space + 1));
    ENGINE.reconsider(&taps(word), before, after).unwrap_or(word.to_owned())
}

#[test]
fn leaves_right_words_alone() {
    for word in ["the", "hello", "keyboard", "tomorrow", "you", "of", "a", "were", "well", "don't", "I'm"] {
        assert_eq!(ENGINE.suggest(&taps(word), "and ", 3).correction, None, "{word}");
    }
    for text in
        ["I like tea", "Is that a tow", "He was form", "Wear a hat", "We ate at the bar", "to sue", "on the sue"]
    {
        assert_eq!(correct(text), text.rsplit(' ').next().unwrap(), "{text}");
    }
}

#[test]
fn corrects_what_is_certain() {
    let texts = [
        ("I saw teh", "the"),
        ("Just say hwllo", "hello"),
        ("See you tomoreow", "tomorrow"),
        ("I will definately", "definitely"),
        ("It was becuase", "because"),
        ("I dont", "don't"),
        ("and i", "I"),
        ("on monday", "Monday"),
        ("Teh", "The"),
        ("we live inthe", "in the"),
    ];
    for (text, right) in texts {
        assert_eq!(correct(text), right, "{text}");
    }
}

#[test]
fn leaves_names_codes_and_unusual_capitals_alone() {
    for text in
        ["this is Ngozi", "with Eilidh", "my iPhnoe", "the b2b", "a1b2", "use SQLite", "so x", "qqqqqqq", "brb", "lol"]
    {
        assert_eq!(correct(text), text.rsplit(' ').next().unwrap(), "{text}");
    }
}

#[test]
fn the_sentence_decides_between_words() {
    // the same taps, right between two keys
    let mut touches = taps("fot");
    touches[2].x = (ENGLISH.center('t').0 + ENGLISH.center('r').0) / 2.0 + 0.02 * WIDTH;
    assert_eq!(ENGINE.suggest(&touches, "This is ", 3).words[0], "for");
    assert_eq!(ENGINE.suggest(&taps("got"), "I ", 3).correction, None);
}

#[test]
fn the_next_word_settles_the_one_before() {
    assert_eq!(reconsider("I will see you their soon"), "there");
    // not certain enough, it could go on with "your going away party"
    assert_eq!(reconsider("I hope your going"), "your");
    assert_eq!(reconsider("He is taller then me"), "than");
    assert_eq!(reconsider("I like your house"), "your");
    assert_eq!(correct("The cat and its"), "its");
    assert_eq!(reconsider("The cat and its owner"), "its");
    assert_eq!(reconsider("They sold their house"), "their");
    assert_eq!(reconsider("It is over there now"), "there");
}

#[test]
fn types_what_the_smoke_test_expects() {
    assert_eq!(correct("I see teh"), "the");
    assert_eq!(correct("I see teh teh see you their"), "there");
    assert_eq!(correct("I see teh teh see you there went too"), "too");
    assert_eq!(reconsider("I see teh teh see you there went too the"), "to");
}

#[test]
fn completes_words() {
    assert_eq!(suggest("tomorr")[0], "tomorrow");
    assert!(suggest("keyb").contains(&"keyboard".to_owned()));
}

#[test]
fn does_not_offer_what_is_already_typed() {
    for word in ["the", "hello", "Monday"] {
        assert!(!suggest(word).contains(&word.to_owned()));
    }
}

#[test]
fn a_tap_near_the_edge_makes_the_neighbor_likelier() {
    // Both taps typed an "r", but the second one landed right beside the "t".
    let mut touches = taps("wair");
    touches[3].x = ENGLISH.center('r').0 + 0.45 * WIDTH;
    assert_eq!(ENGINE.suggest(&touches, "Please ", 3).correction.as_deref(), Some("wait"));
}

#[test]
fn follows_the_capitals_that_were_typed() {
    assert_eq!(suggest("Hwllo")[0], "Hello");
    assert_eq!(suggest("HWLLO")[0], "HELLO");
    assert_eq!(suggest("Im")[0], "I'm");
    assert_eq!(suggest("monday")[0], "Monday");
}

#[test]
fn never_changes_a_learned_word() {
    let mut engine = ENGLISH.engine();
    let corrects = |engine: &Engine, word: &str| engine.suggest(&taps(word), "I saw ", 3).correction;
    assert_eq!(corrects(&engine, "teh").as_deref(), Some("the"));
    assert!(!engine.knows("teh"));
    engine.set_learned(["teh", "Eilidh", "i"]);
    assert!(engine.knows("teh"));
    assert_eq!(corrects(&engine, "teh"), None);
    assert_eq!(corrects(&engine, "Teh"), None);
    assert_eq!(corrects(&engine, "i"), None);
    assert_eq!(engine.suggest(&taps("eilid"), "I saw ", 3).words[0], "Eilidh");
    assert_eq!(corrects(&engine, "eilidh").as_deref(), Some("Eilidh"));
    engine.set_learned([]);
    assert_eq!(corrects(&engine, "teh").as_deref(), Some("the"));
}

#[test]
fn has_nothing_to_say_about_unknown_text() {
    assert!(suggest("").is_empty());
    assert!(suggest("a1b2").is_empty());
}

#[test]
fn survives_strange_input() {
    let nan = Touch { x: f32::NAN, y: f32::INFINITY, time_ms: 0, typed: 'e' };
    ENGINE.suggest(&[nan; 5], "", 3);
    ENGINE.suggest(&taps(&"e".repeat(300)), "", 3);
    ENGINE.suggest(&taps("emoji 🙂 and ß"), "🙂", 3);
    ENGINE.suggest(&taps("'''"), "' '", 0);
    ENGINE.reconsider(&[nan; 3], "'", "'");
    ENGINE.reconsider(&[], "", "");
    ENGINE.knows("");
}
