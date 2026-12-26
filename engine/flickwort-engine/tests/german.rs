// SPDX-License-Identifier: GPL-3.0-only
//! Types German on its own layout with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Touch, Verdict, check};
use keyboard::GERMAN;

static ENGINE: LazyLock<Engine> = LazyLock::new(|| GERMAN.engine());

fn taps(text: &str) -> Vec<Touch> {
    GERMAN.taps(text)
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
fn leaves_rare_words_and_compounds_alone() {
    for word in ["quälst", "schliefest", "weiterverarbeiten", "chemielehrbuch", "auseinandergehen"] {
        assert_eq!(correct(word).to_lowercase(), word);
    }
    assert_eq!(correct("garnicht"), "gar nicht");
}

#[test]
fn takes_long_words_apart_in_no_time() {
    // there are more ways to do that than anyone could try
    let word = format!("{}qx", "eisenbahnhof".repeat(20));
    let start = std::time::Instant::now();
    let checked = check(&[&*ENGINE], &word, 3);
    assert_eq!(checked[0].verdict, Verdict::Misspelled);
    assert!(start.elapsed().as_secs() < 10);
}

#[test]
fn completes_words_and_finds_them_through_nearby_keys() {
    assert_eq!(suggest("deutschla")[0], "Deutschland");
    assert_eq!(suggest("nivht")[0], "nicht");
    assert_eq!(suggest("schöm")[0], "schön");
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    keyboard::write(&GERMAN, &*ENGINE, text)
}

/// The same, when a full stop ends the sentence.
fn write_sentence(text: &str) -> String {
    keyboard::write_sentence(&GERMAN, &*ENGINE, text)
}

#[test]
fn the_sentence_decides_about_capitals() {
    for text in [
        "wir essen heute das Essen",
        "ich liebe dich",
        "es war die große Liebe",
        "ich muss dir schreiben",
        "wir leben hier",
        "geh weg",
        "auf dem Weg",
        "könnten Sie mir helfen",
        "ich glaube sie kommt",
        "ich bin zuhause",
        "ich habe eine Frage",
        "ich ging mit dem Hund durch den Wald",
    ] {
        assert_eq!(write(&text.to_lowercase()), text);
    }
}

#[test]
fn the_sentence_decides_between_words() {
    let slips = [
        ("ich hoffe das er kommt", "ich hoffe dass er kommt"),
        ("ich glaube das es regnet", "ich glaube dass es regnet"),
        ("ihr seit so lieb", "ihr seid so lieb"),
        ("ich warte seid einer Stunde", "ich warte seit einer Stunde"),
        ("wen du willst", "wenn du willst"),
        ("er ist tod", "er ist tot"),
        ("ich hoffe daß er kommt", "ich hoffe dass er kommt"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
        assert_eq!(write(right), right);
    }
}

#[test]
fn later_words_change_earlier_ones() {
    let slips = [
        ("ich habe eine gut Idee", "ich habe eine gute Idee"),
        ("er hat einen gute Job gemacht", "er hat einen guten Job gemacht"),
        ("ich fahre mit den Auto", "ich fahre mit dem Auto"),
        ("wir sehen und morgen", "wir sehen uns morgen"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
        assert_eq!(write(right), right);
    }
}

#[test]
fn the_end_of_a_sentence_settles_its_last_word() {
    let slips = [
        ("Ich gehe jetzt nach Hase", "Ich gehe jetzt nach Hause"),
        ("Ich muss noch einkaufen gegen", "Ich muss noch einkaufen gehen"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), typed, "more could follow");
        assert_eq!(write_sentence(typed), right);
        assert_eq!(write_sentence(right), right);
    }
    for text in ["Wo bist du gerade", "Ich bin gleich wieder da", "Wir treffen uns um acht vor dem Kino"] {
        assert_eq!(write_sentence(text), text);
    }
}

#[test]
fn types_what_the_smoke_test_expects() {
    assert_eq!(write("wir essen das essen ich hoffe das er kommt"), "wir essen das Essen ich hoffe dass er kommt");
}
