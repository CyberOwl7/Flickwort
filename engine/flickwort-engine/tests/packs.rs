// SPDX-License-Identifier: GPL-3.0-only
//! Types and glides the words of the packs that people can turn on. To see the numbers and every mistake:
//!
//! ```text
//! FLICKWORT_SHOW=1 cargo test --release --test packs -- --nocapture
//! ```
//!
//! That normal messages stay as they are with all packs on is a part of `replay`.

mod keyboard;
mod random;
mod typist;

use flickwort_engine::{Capitals, Engine, Languages, Point, text};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, GERMAN, Language, PACKS, RUSSIAN, SPANISH};
use random::Random;
use typist::{NORMAL, type_word};

/// The words of a pack that are not rude.
fn words(pack: &str) -> Vec<&str> {
    pack.lines().filter(|line| !line.ends_with("\trude")).filter_map(|line| line.split('\t').next()).collect()
}

/// What `engine` makes of `word`, typed without a mistake.
fn typed(language: &Language, engine: &Engine, before: &str, word: &str) -> String {
    engine.suggest(&language.taps(word), before, 3).correction.unwrap_or(word.to_owned())
}

/// A line straight from key to key.
fn glide(language: &Language, word: &str) -> Vec<Point> {
    let centers: Vec<(f32, f32)> = word.chars().map(|letter| language.center(letter)).collect();
    let mut points = vec![centers[0]];
    for pair in centers.windows(2) {
        let steps = 1 + ((pair[1].0 - pair[0].0).hypot(pair[1].1 - pair[0].1) / 10.0) as usize;
        points.extend((1..=steps).map(|step| {
            let share = step as f32 / steps as f32;
            (pair[0].0 + (pair[1].0 - pair[0].0) * share, pair[0].1 + (pair[1].1 - pair[0].1) * share)
        }));
    }
    let point = |(index, (x, y)): (usize, (f32, f32))| Point { x, y, time_ms: index as i64 * 8 };
    points.into_iter().enumerate().map(point).collect()
}

#[test]
fn keeps_and_finds_english_words() {
    replay(&ENGLISH);
}

#[test]
fn keeps_and_finds_german_words() {
    replay(&GERMAN);
}

#[test]
fn keeps_and_finds_dutch_words() {
    replay(&DUTCH);
}

#[test]
fn keeps_and_finds_spanish_words() {
    replay(&SPANISH);
}

#[test]
fn keeps_and_finds_russian_words() {
    replay(&RUSSIAN);
}

#[test]
fn keeps_and_finds_afrikaans_words() {
    replay(&AFRIKAANS);
}

fn replay(language: &Language) {
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let plain = language.engine();
    for name in PACKS {
        let pack = language.pack(name);
        let engine = language.engine_with(&[name]);
        // all of them take a while
        let words: Vec<&str> = words(&pack).into_iter().step_by(if shows { 1 } else { 4 }).collect();
        let mut random = Random(5);
        let share = |count: usize, of: usize| 100.0 * count as f32 / of.max(1) as f32;
        let is_same = |a: &str, b: &str| text::key(a) == text::key(b);
        let (mut kept, mut kept_before, mut typos, mut fixed, mut offered, mut offered_before) = (0, 0, 0, 0, 0, 0);
        let (mut glided, mut first, mut glide_offered) = (0, 0, 0);
        for word in &words {
            // nobody types the capitals of emotes and names
            let small = text::key(word);
            let result = typed(language, &engine, "5 ", &small);
            kept += usize::from(is_same(&result, word));
            kept_before += usize::from(is_same(&typed(language, &plain, "5 ", &small), word));
            if shows && !is_same(&result, word) {
                println!("  changed: {word} -> {result}");
            }
            for _ in 0..3 {
                let touches = type_word(language, &mut random, &NORMAL, &small, (0.0, 0.0), false);
                let typo: String = touches.iter().map(|touch| touch.typed).collect();
                if typo != small && small.chars().count() >= 4 {
                    let found = engine.suggest(&touches, "5 ", 3);
                    let found_before = plain.suggest(&touches, "5 ", 3);
                    typos += 1;
                    offered_before += usize::from(found_before.words.iter().any(|found| is_same(found, word)));
                    fixed += usize::from(found.correction.as_ref().is_some_and(|found| is_same(found, word)));
                    offered += usize::from(found.words.iter().any(|found| is_same(found, word)));
                }
            }
            if small.chars().count() >= 4 && small.chars().all(|letter| language.center(letter).0 >= 0.0) {
                let found = engine.glide(&glide(language, &small), Capitals::None, "5 ", 3);
                glided += 1;
                first += usize::from(found.first().is_some_and(|found| is_same(found, word)));
                glide_offered += usize::from(found.iter().any(|found| is_same(found, word)));
            }
        }
        println!(
            "{:8} {name:8} {} words, {:.1}% kept ({:.1}% without the pack); {typos} typos, {:.1}% fixed, {:.1}% offered ({:.1}% without); \
                 {glided} glides, {:.1}% right, {:.1}% offered",
            language.name,
            words.len(),
            share(kept, words.len()),
            share(kept_before, words.len()),
            share(fixed, typos),
            share(offered, typos),
            share(offered_before, typos),
            share(first, glided),
            share(glide_offered, glided),
        );
        assert!(share(kept, words.len()) >= 99.0, "words of {name} are changed");
        assert!(share(offered, typos) >= 75.0, "typos in words of {name} are not understood");
        assert!(share(glide_offered, glided) >= 85.0, "words of {name} can't be glided");
    }
}

#[test]
fn writes_emotes_the_way_they_work() {
    for language in [&ENGLISH, &GERMAN, &DUTCH, &SPANISH, &AFRIKAANS] {
        let engine = language.engine_with(&["twitch"]);
        for (small, emote) in [
            ("kekw", "KEKW"),
            ("monkas", "monkaS"),
            ("pogchamp", "PogChamp"),
            ("omegalul", "OMEGALUL"),
            ("catjam", "catJAM"),
            ("peepohappy", "peepoHappy"),
        ] {
            assert_eq!(typed(language, &engine, "that was funny ", small), emote);
            // the keyboard starts a sentence with a capital by itself
            assert_eq!(typed(language, &engine, "", &text::capitalized(small)), emote.to_owned());
        }
        // a letter of the Greek alphabet as well
        assert!(engine.suggest(&language.taps("kappa"), "", 3).words.contains(&"Kappa".to_owned()));
    }
}

#[test]
fn leaves_ordinary_words_as_they_are() {
    let engine = ENGLISH.engine_with(&PACKS);
    // all of these are emotes or games too
    for (before, word) in [
        ("be ", "aware"),
        ("do not ", "stare"),
        ("I am ", "listening"),
        ("that is ", "true"),
        ("it is ", "hot"),
        ("go to the ", "next"),
        ("a glass of ", "wine"),
        ("they ", "clap"),
    ] {
        assert_eq!(typed(&ENGLISH, &engine, before, word), word);
    }
    // and can still be typed by mistake
    assert_eq!(typed(&ENGLISH, &engine, "", "Teh"), "The");
}

#[test]
fn needs_the_pack_of_the_language() {
    let (english, german) = (ENGLISH.engine_on(&ENGLISH), GERMAN.engine_on(&ENGLISH));
    let mut with_pack = GERMAN.engine_on(&ENGLISH);
    with_pack.set_packs(&GERMAN.pack("twitch"));
    let offers = |engines: &[&Engine]| {
        let found = Languages::new(engines).suggest(&ENGLISH.taps("sadg"), "das war ", 3);
        found.words.contains(&"Sadge".to_owned())
    };
    assert!(!offers(&[&english, &german]));
    assert!(offers(&[&english, &with_pack]));
}

#[test]
fn follows_what_the_user_wants() {
    let mut engine = ENGLISH.engine_with(&["twitch", "internet"]);
    let offers = |engine: &Engine, start: &str, word: &str| {
        engine.suggest(&ENGLISH.taps(start), "", 3).words.iter().any(|found| found == word)
    };
    assert!(offers(&engine, "lmfa", "lmfao"));
    engine.allow_rude(false);
    assert!(!offers(&engine, "lmfa", "lmfao"));
    assert_eq!(typed(&ENGLISH, &engine, "", "lmfao"), "lmfao");

    engine.set_hidden(["KEKW"]);
    assert!(!offers(&engine, "kek", "KEKW"));
    engine.set_learned(["mypal"]);
    assert!(!offers(&engine, "kek", "KEKW"), "learning a word shows hidden ones again");
    engine.set_hidden([]);
    assert!(offers(&engine, "kek", "KEKW"));

    // their own way to write it counts more
    engine.set_learned(["kekw"]);
    assert_eq!(typed(&ENGLISH, &engine, "", "kekw"), "kekw");

    engine.set_learned([]);
    engine.set_packs("");
    assert!(!offers(&engine, "kek", "KEKW"));
}
