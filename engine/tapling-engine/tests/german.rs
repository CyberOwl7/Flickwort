// SPDX-License-Identifier: GPL-3.0-only
//! Types German on its own layout with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use keyboard::GERMAN;
use tapling_engine::{Engine, Touch};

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
fn leaves_rare_words_and_compounds_alone() {
    for word in ["quälst", "schliefest", "weiterverarbeiten", "chemielehrbuch", "auseinandergehen"] {
        assert_eq!(correct(word).to_lowercase(), word);
    }
    assert_eq!(correct("garnicht"), "gar nicht");
}

#[test]
fn completes_words_and_finds_them_through_nearby_keys() {
    assert_eq!(suggest("deutschla")[0], "Deutschland");
    assert_eq!(suggest("nivht")[0], "nicht");
    assert_eq!(suggest("schöm")[0], "schön");
}

/// Types a whole text the way the app does, and returns what comes out.
fn write(text: &str) -> String {
    let mut written = String::new();
    let mut previous: Option<(usize, &str)> = None;
    for word in text.split(' ') {
        let result = ENGINE.suggest(&taps(word), &written, 3).correction.unwrap_or(word.to_owned());
        if let Some((start, typed)) = previous
            && let Some(better) = ENGINE.reconsider(&taps(typed), &written[..start], &result)
        {
            written.truncate(start);
            written += &better;
            written += " ";
        }
        previous = Some((written.len(), word));
        written += &result;
        written += " ";
    }
    written.trim_end().to_owned()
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
fn types_what_the_smoke_test_expects() {
    assert_eq!(write("wir essen das essen ich hoffe das er kommt"), "wir essen das Essen ich hoffe dass er kommt");
}
