// SPDX-License-Identifier: GPL-3.0-only
//! Feeds the engine with texts, taps and strokes that nobody would expect. It may say anything about them, but it must
//! always answer, and soon: a crash here takes the keyboard away from someone who is writing.
//!
//! `FLICKWORT_ROUNDS` says how often to try, and `FLICKWORT_SEED` begins somewhere else.

mod keyboard;
mod random;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::time::{Duration, Instant};

use flickwort_engine::{
    Capitals, Commas, Engine, Finished, Grammar, Habits, Input, Languages, Marks, Point, Reader, Touch, check,
    language_of, mend, prefer, proofread,
};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, GERMAN, HEIGHT, Language, PACKS, RUSSIAN, SPANISH, WIDTH};
use random::Random;

/// Far more than any answer takes on a busy computer, and far less than what hangs.
const LONGEST: Duration = Duration::from_secs(2);

/// What apps, copied texts and people put between words.
const ODD: [&str; 40] = [
    " ",
    "  ",
    "\n",
    "\r\n",
    "\t",
    "\u{a0}",
    "\u{200b}",
    "\u{200d}",
    "\u{feff}",
    "\u{fffd}",
    "\0",
    "'",
    "''",
    "’",
    "\"",
    "„",
    "“",
    "«",
    "¿",
    "¡",
    ".",
    "...",
    "…",
    "?!",
    ",",
    ",,",
    ":",
    "/",
    "//",
    "-",
    "--",
    "–",
    "(",
    ")))",
    "👨‍👩‍👧",
    "🏳️‍🌈",
    "1️⃣",
    "e\u{301}",
    "@",
    "#",
];
const WORDS: [&str; 24] = [
    "ß",
    "ẞ",
    "İ",
    "ı",
    "ŉ",
    "ﬁ",
    "Ǆ",
    "'n",
    "'t",
    "I",
    "a",
    "1",
    "12:30",
    "3,50",
    "http://a.b/c?d=e",
    "x@y.z",
    "日本語",
    "שלום",
    "مرحبا",
    "नमस्ते",
    "Donaudampfschifffahrtsgesellschaftskapitän",
    "ааа",
    "ЁЁ",
    "don't",
];

fn pick<'a, T: ?Sized>(random: &mut Random, all: &[&'a T]) -> &'a T {
    all[(random.next() * all.len() as f32) as usize % all.len()]
}

/// A text of words that exist and things that don't.
fn text(random: &mut Random, languages: &[&Language], longest: usize) -> String {
    let lines: Vec<Vec<&str>> = languages.iter().map(|language| language.messages.lines().collect()).collect();
    let mut text = String::new();
    for _ in 0..(random.next() * longest as f32) as usize {
        let of = pick(random, &lines.iter().map(Vec::as_slice).collect::<Vec<_>>());
        let line = pick(random, of);
        match (random.next() * 10.0) as usize {
            0..4 => text += pick(random, &line.split(' ').collect::<Vec<_>>()),
            4..6 => text += line,
            6 => text += pick(random, &WORDS),
            7 => text += &pick(random, &WORDS).repeat(1 + (random.next() * 30.0) as usize),
            8 => text += &pick(random, &ODD).repeat(1 + (random.next() * 30.0) as usize),
            _ => text.extend((0..4).filter_map(|_| char::from_u32((random.next() * 0x11_0000 as f32) as u32))),
        }
        text += if random.chance(0.8) { " " } else { pick(random, &ODD) };
    }
    text
}

fn place(random: &mut Random, size: f32) -> f32 {
    match (random.next() * 40.0) as usize {
        0 => f32::NAN,
        1 => -1e6,
        2 => 1e6,
        _ => random.next() * size,
    }
}

fn taps(random: &mut Random, language: &Language, text: &str) -> Vec<Touch> {
    let mut taps = language.taps(text);
    for tap in &mut taps {
        if random.chance(0.2) {
            (tap.x, tap.y) = (place(random, 10.0 * WIDTH), place(random, 3.0 * HEIGHT));
        }
        if random.chance(0.1) {
            tap.time_ms = 0;
        }
    }
    taps
}

fn stroke(random: &mut Random) -> Vec<Point> {
    let count = [0, 1, 2, 3, 20, 60, 200][(random.next() * 7.0) as usize % 7];
    let (mut x, mut y) = (random.next() * 10.0 * WIDTH, random.next() * 3.0 * HEIGHT);
    (0..count)
        .map(|index| {
            if random.chance(0.02) {
                (x, y) = (place(random, 10.0 * WIDTH), place(random, 3.0 * HEIGHT));
            }
            x += random.normal() * WIDTH * 0.5;
            y += random.normal() * HEIGHT * 0.3;
            // the clock can stand still or jump
            let time_ms = if random.chance(0.05) { (random.next() * 1e6) as i64 } else { index * 12 };
            Point { x, y, time_ms }
        })
        .collect()
}

/// Runs `ask` and says what it was asked if that fails or takes too long.
fn answer<T>(what: &str, input: &str, ask: impl FnOnce() -> T) -> T {
    let start = Instant::now();
    let Ok(answer) = catch_unwind(AssertUnwindSafe(ask)) else { panic!("{what} fails for {input:?}") };
    let time = start.elapsed();
    if std::env::var("FLICKWORT_SHOW").is_ok() && time > Duration::from_millis(100) {
        println!("{what}: {} ms for {} characters: {:.200?}", time.as_millis(), input.chars().count(), input);
    }
    assert!(time < LONGEST, "{what} takes {time:?} for {input:?}");
    answer
}

/// Fixes have to be in order and between characters, or the app changes the wrong part of the text.
fn assert_places(text: &str, ranges: impl Iterator<Item = std::ops::Range<usize>>) {
    let mut last = 0;
    for range in ranges {
        assert!(range.start >= last && range.start <= range.end, "{range:?} is not in order in {text:?}");
        assert!(text.get(range.clone()).is_some(), "{range:?} is no part of {text:?}");
        last = range.end;
    }
}

fn try_anything(languages: &[&Language], grammars: &[Option<&Grammar>], marks: &Marks, commas: &Commas) {
    let number = |name: &str, other: u64| std::env::var(name).ok().and_then(|text| text.parse().ok()).unwrap_or(other);
    let mut random = Random(number("FLICKWORT_SEED", 1));
    let mut owned: Vec<Engine> = languages.iter().map(|language| language.engine_with(&PACKS)).collect();
    let own = text(&mut random, languages, 200);
    for engine in &mut owned {
        engine.set_learned(own.split(' '));
        engine.set_hidden(own.split(' ').step_by(7));
    }
    let engines: Vec<&Engine> = owned.iter().collect();
    let readers: Vec<Reader> =
        engines.iter().zip(grammars).map(|(&engine, &grammar)| Reader { engine, grammar }).collect();
    let mut habits = Habits::read(&own);
    for _ in 0..number("FLICKWORT_ROUNDS", 60) {
        let long = text(&mut random, languages, 12);
        let before: String = long.chars().take(200).collect(); // as much as the app passes on
        let limit = (random.next() * 5.0) as usize;
        let capitals = [Capitals::None, Capitals::First, Capitals::All][(random.next() * 3.0) as usize % 3];
        let ends = random.chance(0.5);

        // the app passes parts of this length
        let part: String = long.chars().take(300).collect();
        let fixes = answer("proofread", &part, || proofread(&readers, &part));
        assert_places(&part, fixes.into_iter().map(|fix| fix.range));
        let checked = answer("check", &long, || check(&engines, &long, limit));
        assert_places(&long, checked.into_iter().map(|word| word.range));
        let fixes = answer("mend", &before, || mend(&readers, &before, ends));
        assert_places(&before, fixes.into_iter().map(|fix| fix.range));
        answer("language_of", &before, || language_of(&engines, &before));
        answer("is_question", &before, || marks.is_question(&before));
        let places = answer("missing", &before, || commas.missing(&before));
        assert_places(&before, places.into_iter().map(|place| place..place));

        let all = Languages::new(&engines).with_habits(&habits);
        answer("settled", &before, || all.settled(&before));
        answer("guessed", &long, || all.guessed(&long));
        answer("next", &before, || all.next(&before, capitals, limit));
        // a word has no spaces, but it can be as long as someone wants
        let words: Vec<String> =
            text(&mut random, languages, 6).split_whitespace().map(|word| word.chars().take(60).collect()).collect();
        let inputs: Vec<(Vec<Touch>, Vec<Point>)> = words
            .iter()
            .map(|word| {
                if random.chance(0.7) {
                    (taps(&mut random, languages[0], word), vec![])
                } else {
                    (vec![], stroke(&mut random))
                }
            })
            .collect();
        for (word, (touches, _)) in words.iter().zip(&inputs) {
            let asked = format!("{word}, behind {before}");
            let mut found = answer("suggest", &asked, || all.suggest(touches, &before, limit)).words;
            answer("is_slip", &asked, || all.is_slip(word, &before));
            answer("knows", &asked, || all.knows(word));
            answer("prefer", &asked, || prefer(&readers, &before, &mut found));
        }
        for pair in inputs.windows(2) {
            let space = Touch { x: place(&mut random, 10.0 * WIDTH), y: 3.5 * HEIGHT, time_ms: 0, typed: ' ' };
            answer("rejoin", &words.join(" "), || all.rejoin(&pair[0].0, &space, &pair[1].0, &before));
        }
        let finished: Vec<Finished> = words
            .iter()
            .zip(&inputs)
            .take(4)
            .map(|(shown, (touches, path))| {
                let input = match (touches.is_empty(), path.is_empty()) {
                    (false, _) => Input::Taps(touches),
                    (true, false) => Input::Glide(path),
                    (true, true) => Input::Decided,
                };
                Finished { input, shown }
            })
            .collect();
        answer("revise", &words.join(" "), || all.revise(&finished, &before, ends));
        let path = stroke(&mut random);
        answer("glide", &format!("{path:?}"), || all.glide(&path, capitals, &before, limit));
        answer("glide_sentence", &format!("{path:?}"), || all.glide_sentence(&path, capitals, &before));

        let typed: Vec<&str> = long.split(' ').collect();
        answer("study", &long, || habits.study(&long, &typed, |word| engines[0].knows(word)));
        habits.forget(typed.iter().copied().step_by(5));
        let stored = answer("store", &long, || habits.store());
        assert_eq!(lines(&Habits::read(&stored).store()), lines(&stored), "habits change when they are stored");
    }
}

/// The lines in an order that only depends on what they say.
fn lines(stored: &str) -> Vec<&str> {
    let mut lines: Vec<&str> = stored.lines().collect();
    lines.sort_unstable();
    lines
}

fn grammar(data: &[u8]) -> Grammar {
    Grammar::read(data.to_vec()).expect("the file fits this version")
}

#[test]
fn survives_anything_in_english_and_german() {
    let grammar = grammar(include_bytes!("../../../app/src/main/assets/grammar.bin"));
    let marks = Marks::read(include_bytes!("../../../app/src/main/assets/marks.bin").to_vec()).unwrap();
    let commas = Commas::read(include_bytes!("../../../app/src/main/assets/commas.bin").to_vec()).unwrap();
    try_anything(&[&ENGLISH, &GERMAN], &[Some(&grammar), Some(&grammar)], &marks, &commas);
}

#[test]
fn survives_anything_in_dutch_and_afrikaans() {
    let grammar = grammar(include_bytes!("../../../app/src/main/assets/grammar_af.bin"));
    let marks = Marks::read(include_bytes!("../../../app/src/main/assets/marks_af.bin").to_vec()).unwrap();
    let commas = Commas::read(include_bytes!("../../../app/src/main/assets/commas_af.bin").to_vec()).unwrap();
    try_anything(&[&DUTCH, &AFRIKAANS], &[None, Some(&grammar)], &marks, &commas);
}

#[test]
fn survives_anything_in_spanish() {
    let grammar = grammar(include_bytes!("../../../app/src/main/assets/grammar_es.bin"));
    let marks = Marks::read(include_bytes!("../../../app/src/main/assets/marks_es.bin").to_vec()).unwrap();
    let commas = Commas::read(include_bytes!("../../../app/src/main/assets/commas_es.bin").to_vec()).unwrap();
    try_anything(&[&SPANISH], &[Some(&grammar)], &marks, &commas);
}

#[test]
fn survives_anything_in_russian() {
    let grammar = grammar(include_bytes!("../../../app/src/main/assets/grammar_ru.bin"));
    let marks = Marks::read(include_bytes!("../../../app/src/main/assets/marks_ru.bin").to_vec()).unwrap();
    let commas = Commas::read(include_bytes!("../../../app/src/main/assets/commas_ru.bin").to_vec()).unwrap();
    try_anything(&[&RUSSIAN], &[Some(&grammar)], &marks, &commas);
}
