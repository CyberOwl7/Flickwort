// SPDX-License-Identifier: GPL-3.0-only
//! Types German on the English keys, as people do who keep one layout for all their languages: every "a" can stand for
//! "ä", and "s" and "ss" for "ß". To see the numbers and every mistake, and to try other text:
//!
//! ```text
//! FLICKWORT_SHOW=1 FLICKWORT_GERMAN_MESSAGES=messages.txt cargo test --release --test plain -- --nocapture
//! ```

mod keyboard;
mod random;
mod typist;

use flickwort_engine::{Capitals, Languages, Point, text};
use keyboard::{ENGLISH, Field, GERMAN, Speller, write};
use random::Random;
use typist::{NORMAL, Typist, type_word};

const TYPIST: Typist = Typist { misspells: 0.0, ..NORMAL };

/// What people type for `word` on keys without umlauts.
fn plain(word: &str, sharp_s: &str) -> String {
    let plain = |letter: char| match letter {
        'ä' => 'a',
        'ö' => 'o',
        'ü' => 'u',
        'Ä' => 'A',
        'Ö' => 'O',
        'Ü' => 'U',
        _ => letter,
    };
    word.replace('ß', sharp_s).chars().map(plain).collect()
}

#[derive(Default)]
struct Score {
    marked: usize,
    /// Words that got their marks as soon as they were finished, those that had them in the end, and those where they
    /// were at least offered.
    at_once: usize,
    in_the_end: usize,
    offered: usize,
    /// Words that need no marks but look like others that do, and those that were changed into them.
    unmarked: usize,
    broken: usize,
}

/// Types all messages. Capitals don't count.
fn replay(name: &str, speller: &impl Speller, typist: Option<&Typist>) -> Score {
    let path = std::env::var("FLICKWORT_GERMAN_MESSAGES").ok();
    let messages = path.map_or(GERMAN.messages.to_owned(), |path| std::fs::read_to_string(path).unwrap());
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let mut random = Random(5);
    let mut score = Score::default();
    for (number, message) in messages.lines().enumerate() {
        let mut field = Field::default();
        let words: Vec<&str> = message.split_whitespace().collect();
        let mut early = Vec::new();
        for (index, word) in words.iter().enumerate() {
            let typed = plain(word, ["s", "ss"][number % 2]);
            let touches = match typist {
                Some(typist) => type_word(&ENGLISH, &mut random, typist, &typed, (0.0, 0.0), index == 0),
                None => ENGLISH.taps(&typed),
            };
            let found = speller.suggest(&touches, &field.before(index));
            early.push((found.correction.unwrap_or(typed), found.words));
            field.finish(speller, touches);
        }
        for ((word, (at_once, offered)), shown) in words.iter().zip(&early).zip(&field.words) {
            let is_right = |text: &str| text::key(text) == text::key(word);
            if plain(word, "s") != *word {
                score.marked += 1;
                score.at_once += usize::from(is_right(at_once));
                score.in_the_end += usize::from(is_right(&shown.shown));
                score.offered += usize::from(is_right(at_once) || offered.iter().any(|word| is_right(word)));
            } else {
                score.unmarked += 1;
                let is_broken = !is_right(&shown.shown) && plain(&shown.shown, "s") != shown.shown;
                score.broken += usize::from(is_broken);
            }
            if shows && !is_right(&shown.shown) {
                println!("  {} [{} for {word}], offered {offered:?}", field.text(), shown.shown);
            }
        }
    }
    let share = |count: usize| 100.0 * count as f32 / score.marked as f32;
    println!(
        "{name:32} {} words with marks: {:.1}% right at once, {:.1}% in the end, {:.1}% offered; {} of {} others got marks",
        score.marked,
        share(score.at_once),
        share(score.in_the_end),
        share(score.offered),
        score.broken,
        score.unmarked,
    );
    score
}

#[test]
fn plain_letters_get_their_marks() {
    let (german, english) = (GERMAN.engine_on(&ENGLISH), ENGLISH.engine());
    let both = Languages::new(&[&german, &english]);
    let scores = [
        replay("German, no other mistakes", &german, None),
        replay("German, typos", &german, Some(&TYPIST)),
        replay("both languages", &both, None),
    ];
    for score in scores {
        assert!(score.in_the_end * 100 >= score.marked * 90, "too few marks are found");
        assert!(score.broken * 200 <= score.unmarked, "too many words get marks that they don't need");
    }
}

#[test]
fn the_sentence_decides_where_both_are_words() {
    let german = GERMAN.engine_on(&ENGLISH);
    for (typed, right) in [
        ("das ist fur dich", "das ist für dich"),
        ("ich wohne in der strase", "ich wohne in der Straße"),
        ("ich wohne in der Strasse", "ich wohne in der Straße"),
        ("die Tur ist zu", "die Tür ist zu"),
        ("ich habe es schon gesehen", "ich habe es schon gesehen"),
        ("das ist sehr schon", "das ist sehr schön"),
        ("das hatte ich gestern vergessen", "das hatte ich gestern vergessen"),
        ("wir mussen los", "wir müssen los"),
    ] {
        assert_eq!(write(&ENGLISH, &german, typed), right);
    }
}

/// Gliding over the plain letters finds the same words.
#[test]
fn glides_over_plain_letters() {
    let german = GERMAN.engine_on(&ENGLISH);
    let glide = |word: &str, before: &str| {
        let corners: Vec<(f32, f32)> = word.chars().map(|letter| ENGLISH.center(letter)).collect();
        let points = corners.windows(2).flat_map(|pair| {
            let (from, to) = (pair[0], pair[1]);
            (0..15)
                .map(move |step| step as f32 / 15.0)
                .map(move |share| (from.0 + (to.0 - from.0) * share, from.1 + (to.1 - from.1) * share))
        });
        let points = points.chain(corners.last().copied()).enumerate();
        let path: Vec<Point> = points.map(|(index, (x, y))| Point { x, y, time_ms: index as i64 * 8 }).collect();
        german.glide(&path, Capitals::None, before, 3)
    };
    assert_eq!(glide("fur", "das ist ")[0], "für");
    assert_eq!(glide("strase", "ich wohne in der ")[0], "Straße");
    assert_eq!(glide("schon", "das ist sehr ")[0], "schön");
    assert_eq!(glide("schon", "ich habe es ")[0], "schon");
    assert!(glide("schon", "ich habe es ").contains(&"schön".to_owned()));
}
