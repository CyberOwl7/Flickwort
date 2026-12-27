// SPDX-License-Identifier: GPL-3.0-only
//! Glides whole messages and counts how often the right word is the first choice, and how often it is offered.
//!
//! Some paths are simulated: they miss the keys, cut corners and wobble. Others were made by people. To see the numbers
//! and every mistake:
//!
//! ```text
//! FLICKWORT_SHOW=1 cargo test --release --test gliding -- --nocapture
//! ```

mod keyboard;
mod random;

use std::time::{Duration, Instant};

use flickwort_engine::{Capitals, Finished, Input, Languages, Point, text};
use keyboard::{ENGLISH, GERMAN, HEIGHT, Language, RECORDED_GERMAN, RECORDED_QWERTY, RECORDED_QWERTZ};
use random::Random;

/// How someone glides. All lengths are in key widths or heights.
struct Glider {
    name: &'static str,
    /// How far from the center they pass the keys.
    scatter: f32,
    /// How far off they aim, different for each message.
    aim: f32,
    /// How much of the way before and after a corner is cut.
    cut: f32,
    /// How far the lines between the keys bend.
    wobble: f32,
}

const CAREFUL: Glider = Glider { name: "careful", scatter: 0.16, aim: 0.06, cut: 0.3, wobble: 0.05 };
const NORMAL: Glider = Glider { name: "normal", scatter: 0.23, aim: 0.10, cut: 0.6, wobble: 0.10 };
const HASTY: Glider = Glider { name: "hasty", scatter: 0.32, aim: 0.14, cut: 0.9, wobble: 0.15 };

/// Draws `word`, or returns `None` if it can't be glided: single letters and keys are tapped.
fn draw(language: &Language, random: &mut Random, glider: &Glider, word: &str, aim: (f32, f32)) -> Option<Vec<Point>> {
    const PER_KEY: f32 = 12.0;
    let width = language.keyboard().key_width;
    let mut centers: Vec<(f32, f32)> = Vec::new();
    for letter in word.chars().filter(|&letter| letter != '\'') {
        let center = language.center(letter);
        if center.0 < 0.0 {
            return None; // not on this keyboard
        }
        if centers.last() != Some(&center) {
            centers.push(center);
        }
    }
    if centers.len() < 2 {
        return None;
    }
    let mut miss = |center: (f32, f32)| {
        let x = center.0 / width + aim.0 + glider.scatter * random.normal();
        (x, center.1 / HEIGHT + aim.1 + glider.scatter * random.normal())
    };
    let corners: Vec<(f32, f32)> = centers.into_iter().map(&mut miss).collect();
    let mut line = vec![corners[0]];
    for pair in corners.windows(2) {
        let (dx, dy) = (pair[1].0 - pair[0].0, pair[1].1 - pair[0].1);
        let count = (dx.hypot(dy) * PER_KEY).ceil().max(1.0);
        let bend = glider.wobble * random.normal();
        for index in 1..=count as usize {
            let share = index as f32 / count;
            let bent = bend * (std::f32::consts::PI * share).sin();
            line.push((pair[0].0 + dx * share - dy.signum() * bent, pair[0].1 + dy * share + dx.signum() * bent));
        }
    }
    let reach = (glider.cut * PER_KEY) as usize;
    let smooth = |index: usize| {
        let reach = reach.min(index).min(line.len() - 1 - index); // the ends stay where they are
        let near = &line[index - reach..=index + reach];
        let sum = near.iter().fold((0.0, 0.0), |sum, point| (sum.0 + point.0, sum.1 + point.1));
        (sum.0 / near.len() as f32, sum.1 / near.len() as f32)
    };
    let point = |(index, (x, y)): (usize, (f32, f32))| Point { x: x * width, y: y * HEIGHT, time_ms: index as i64 * 8 };
    Some((0..line.len()).map(smooth).enumerate().map(point).collect())
}

/// Glides all messages and returns the shares of words that were the first choice and one of the three on offer.
fn replay(language: &Language, glider: &Glider) -> (f32, f32) {
    let engine = language.engine();
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let mut random = Random(11);
    let (mut glides, mut first, mut offered) = (0, 0, 0);
    let mut times = Vec::new();
    for message in language.messages.lines().filter(|line| !line.is_empty() && !line.starts_with('#')) {
        let aim = (glider.aim * random.normal(), glider.aim * random.normal());
        let mut written = String::new();
        for word in message.split_whitespace() {
            let letters = word.trim_matches(|c: char| !c.is_alphanumeric());
            if let Some(path) = draw(language, &mut random, glider, letters, aim) {
                let start = Instant::now();
                let words = engine.glide(&path, Capitals::None, &written, 3);
                times.push(start.elapsed());
                // where a sentence starts, the capital comes from the shift key
                let is_right =
                    |found: &String| found == letters || written.is_empty() && text::key(found) == text::key(letters);
                glides += 1;
                first += usize::from(words.first().is_some_and(is_right));
                offered += usize::from(words.iter().any(is_right));
                if shows && !words.first().is_some_and(is_right) {
                    println!("  {written}[{letters}] {words:?}");
                }
            }
            written += word;
            written.push(' ');
        }
    }
    times.sort();
    let share = |count: usize| count as f32 / glides as f32;
    println!(
        "{:8} {:8} {glides} glides, {:.1}% right, {:.1}% offered; {:.1?} median, {:.1?} for the slowest 5%",
        language.name,
        glider.name,
        100.0 * share(first),
        100.0 * share(offered),
        times[times.len() / 2],
        times[times.len() * 95 / 100],
    );
    assert!(times[times.len() * 95 / 100] < Duration::from_millis(40), "too slow");
    (share(first), share(offered))
}

fn finds_most_words(language: &Language) {
    for (glider, least) in [(CAREFUL, 0.95), (NORMAL, 0.9), (HASTY, 0.75)] {
        let (first, _) = replay(language, &glider);
        assert!(first >= least, "only {first} right when {}", glider.name);
    }
}

#[test]
fn finds_most_english_words() {
    finds_most_words(&ENGLISH);
}

#[test]
fn finds_most_german_words() {
    finds_most_words(&GERMAN);
}

/// The word, the text before it, and the path in keys.
fn read_swipe(line: &str) -> (&str, &str, Vec<Point>) {
    let fields: Vec<&str> = line.split('\t').collect();
    let &[word, before, path] = &fields[..] else { panic!("not a swipe: {line}") };
    let point = |point: &str| {
        let numbers: Vec<f32> = point.split(',').map(|number| number.parse().unwrap()).collect();
        Point { x: numbers[0], y: numbers[1], time_ms: numbers[2] as i64 }
    };
    (word, before, path.split(' ').map(point).collect())
}

/// Glides that people made, as written by `tools/swipes.py`. Returns the share that is right, of words in the list.
///
/// With `other`, that language is on as well, and it is the one to expect at first.
fn replay_real(language: &Language, other: Option<&Language>, name: &str, swipes: &str) -> f32 {
    let engine = language.engine_in_keys(language);
    let other = other.map(|other| other.engine_in_keys(language));
    let engines: Vec<_> = other.iter().chain([&engine]).collect();
    let languages = Languages::new(&engines);
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let (mut glides, mut known, mut first, mut offered) = (0, 0, 0, 0);
    let mut times = Vec::new();
    for (word, before, path) in swipes.lines().filter(|line| !line.starts_with('#')).map(read_swipe) {
        glides += 1;
        if !engine.knows(word) {
            continue;
        }
        known += 1;
        let start = Instant::now();
        let words = languages.glide(&path, Capitals::None, before, 3);
        times.push(start.elapsed());
        let is_right = |found: &String| text::key(found) == text::key(word);
        first += usize::from(words.first().is_some_and(is_right));
        offered += usize::from(words.iter().any(is_right));
        if shows && !words.first().is_some_and(is_right) {
            println!("  {before}[{word}] {words:?}");
        }
    }
    times.sort();
    let share = |count: usize| count as f32 / known as f32;
    println!(
        "{name}: {glides} real glides, {known} of known words, of these {:.1}% right, {:.1}% offered; {:.1?} for the slowest 5%",
        100.0 * share(first),
        100.0 * share(offered),
        times[times.len() * 95 / 100],
    );
    share(first)
}

#[test]
fn finds_words_that_people_glided() {
    let english = replay_real(&ENGLISH, None, "English", include_str!("data/swipes_en.txt"));
    let german = replay_real(&RECORDED_GERMAN, None, "German", include_str!("data/swipes_de.txt"));
    assert!(english >= 0.95, "only {english} right in English");
    assert!(german >= 0.9, "only {german} right in German");
}

/// The same with both languages on, while the other one comes first.
#[test]
fn finds_them_without_knowing_the_language() {
    let swipes = include_str!("data/swipes_en.txt");
    let english = replay_real(&ENGLISH, Some(&GERMAN), "English, both on", swipes);
    let german = replay_real(&RECORDED_GERMAN, Some(&ENGLISH), "German, both on", include_str!("data/swipes_de.txt"));
    assert!(english >= 0.95, "only {english} right in English");
    assert!(german >= 0.89, "only {german} right in German");
}

#[test]
fn finds_words_that_no_list_has() {
    let swipes = include_str!("data/swipes_joined.txt");
    let (right, offered) = replay_joined(&ENGLISH, None, "English", swipes);
    let (right_with_both, _) = replay_joined(&ENGLISH, Some(&GERMAN), "English, both on", swipes);
    assert!(right >= 0.65 && offered >= 0.75, "only {right} right and {offered} offered");
    assert!(right_with_both >= 0.65, "only {right_with_both} right with both on");
}

/// Some of these are listed because they are common, and the others are only made of listed words.
#[test]
fn finds_words_made_of_two() {
    let (english, german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    let joined = ["speedboost", "streamchat", "soupspoon", "watermonkey", "gardenlamp"];
    assert!(joined.iter().all(|word| !english.knows(word)));
    let listed = ["changelog", "watchstreak", "backend", "homelab", "speedrun"];
    for word in listed.into_iter().chain(joined) {
        for languages in [vec![&english], vec![&english, &german]] {
            let right = times_right(&ENGLISH, &Languages::new(&languages), "look at the ", word);
            println!("{word}: {right} of 40 with {} on", languages.len());
            assert!(right >= 26, "only {right} of 40 for {word} with {} on", languages.len());
        }
    }
    let german = GERMAN.engine();
    // the German list has far more words that can get in the way: "Kaderroboter" looks almost the same
    for (word, least) in [("Kaffeeroboter", 10), ("Synchronisationsfehler", 30), ("Pinguinfutter", 30)] {
        assert!(!german.knows(word));
        let (right, offered) = times_found(&GERMAN, &Languages::new(&[&german]), "das ist ein ", word);
        println!("{word}: {right} of 40, {offered} offered");
        assert!(right >= least && offered >= 35, "only {right} of 40 for {word}, {offered} offered");
    }
}

/// Words that belong apart are offered with their space as well, and slurs never.
#[test]
fn offers_two_words_with_and_without_a_space() {
    let mut engine = ENGLISH.engine();
    let precise = Glider { name: "precise", scatter: 0.0, aim: 0.0, cut: 0.2, wobble: 0.0 };
    let glide = |engine: &flickwort_engine::Engine, word: &str| {
        let path = draw(&ENGLISH, &mut Random(5), &precise, word, (0.0, 0.0)).unwrap();
        engine.glide(&path, Capitals::First, "", 3)
    };
    for (joined, apart) in [("Highschool", "High school"), ("Icecream", "Ice cream")] {
        let found = glide(&engine, &joined.to_lowercase());
        assert!(found.iter().any(|word| word == joined) && found.iter().any(|word| word == apart), "{found:?}");
    }
    assert!(!glide(&engine, "towelhead").iter().any(|word| text::key(word).replace(' ', "") == "towelhead"));
    assert_eq!(glide(&engine, "streamchat")[0], "Streamchat");
    engine.set_hidden(["streamchat"]);
    assert!(!glide(&engine, "streamchat").contains(&"Streamchat".to_owned()));
}

/// How many of 40 glides that miss the keys a little are this word, and how often it is one of the three on offer.
fn times_found(language: &Language, languages: &Languages, before: &str, word: &str) -> (usize, usize) {
    let precise = Glider { name: "precise", scatter: 0.12, aim: 0.0, cut: 0.4, wobble: 0.03 };
    let mut random = Random(5);
    let (mut right, mut offered) = (0, 0);
    for _ in 0..40 {
        let path = draw(language, &mut random, &precise, word, (0.0, 0.0)).unwrap();
        let found = languages.glide(&path, Capitals::None, before, 3);
        right += usize::from(found.first().is_some_and(|found| found == word));
        offered += usize::from(found.iter().any(|found| found == word));
    }
    (right, offered)
}

fn times_right(language: &Language, languages: &Languages, before: &str, word: &str) -> usize {
    times_found(language, languages, before, word).0
}

/// Many people are used to keyboards without "ß", where they glide over "s".
#[test]
fn finds_sharp_s_on_both_keys() {
    let german = GERMAN.engine();
    let precise = Glider { name: "precise", scatter: 0.0, aim: 0.0, cut: 0.2, wobble: 0.0 };
    for (before, word, drawn) in
        [("ich ", "weiß", "weis"), ("die ", "Straße", "strase"), ("mit freundlichen ", "Grüßen", "grüsen")]
    {
        for drawn in [word, drawn] {
            let path = draw(&GERMAN, &mut Random(5), &precise, drawn, (0.0, 0.0)).unwrap();
            assert_eq!(german.glide(&path, Capitals::None, before, 3)[0], word, "gliding over {drawn}");
        }
    }
}

/// Far more common words are close to these, such as "lower", "apple" and "duck".
#[test]
fn finds_rare_and_rude_words_that_are_drawn_with_care() {
    let (mut english, mut german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    let both =
        [("", "loser"), ("you are such a ", "loser"), ("you are an ", "asshole"), ("what the ", "fuck"), ("", "fuck")];
    let english_words = [("", "asshole"), ("you ", "cunt"), ("holy ", "shit"), ("son of a ", "bitch")];
    let german_words = [("du ", "Arschloch"), ("du ", "Hurensohn"), ("so eine ", "Schlampe")];
    for (before, word) in both.into_iter().chain(english_words) {
        let right = times_right(&ENGLISH, &Languages::new(&[&english]), before, word);
        println!("{before}{word}: {right} of 40");
        assert!(right >= 30, "only {right} of 40 for {before}{word}");
    }
    for (before, word) in both.into_iter().chain(german_words) {
        let right = times_right(&ENGLISH, &Languages::new(&[&english, &german]), before, word);
        println!("{before}{word}: {right} of 40 with both on");
        assert!(right >= 30, "only {right} of 40 for {before}{word} with both on");
    }
    english.allow_rude(false);
    german.allow_rude(false);
    for (before, word) in [("what the ", "fuck"), ("you are an ", "asshole"), ("du ", "Arschloch")] {
        assert_eq!(times_right(&ENGLISH, &Languages::new(&[&english, &german]), before, word), 0, "{word}");
    }
}

/// The next words must not bring back the common word.
#[test]
fn keeps_rare_words_when_the_sentence_goes_on() {
    let engine = ENGLISH.engine();
    let precise = Glider { name: "precise", scatter: 0.12, aim: 0.0, cut: 0.4, wobble: 0.03 };
    let mut random = Random(5);
    for (before, word, after) in
        [("what a ", "loser", "he"), ("he is an ", "asshole", "and"), ("who the ", "fuck", "is")]
    {
        for _ in 0..20 {
            let path = draw(&ENGLISH, &mut random, &precise, word, (0.0, 0.0)).unwrap();
            let words = [
                Finished { input: Input::Glide(&path), shown: word },
                Finished { input: Input::Decided, shown: after },
            ];
            assert_eq!(engine.revise(&words, before, false)[0], None, "{before}{word} {after}");
        }
    }
}

/// Glides of words that are made of two and that no list has. Returns the shares that are right and that are offered.
fn replay_joined(language: &Language, other: Option<&Language>, name: &str, swipes: &str) -> (f32, f32) {
    let engines: Vec<_> = other.into_iter().chain([language]).map(|one| one.engine_in_keys(language)).collect();
    let engines: Vec<_> = engines.iter().collect();
    let languages = Languages::new(&engines);
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let (mut glides, mut first, mut offered) = (0, 0, 0);
    for (word, before, path) in swipes.lines().filter(|line| !line.starts_with('#')).map(read_swipe) {
        let words = languages.glide(&path, Capitals::None, before, 3);
        let is_right = |found: &String| text::key(found) == text::key(word);
        glides += 1;
        first += usize::from(words.first().is_some_and(is_right));
        offered += usize::from(words.iter().any(is_right));
        if shows && !words.first().is_some_and(is_right) {
            println!("  {before}[{word}] {words:?}");
        }
    }
    let share = |count: usize| count as f32 / glides as f32;
    let (first, offered) = (share(first), share(offered));
    println!("{name}: {glides} glides of joined words, {:.1}% right, {:.1}% offered", 100.0 * first, 100.0 * offered);
    (first, offered)
}

/// Tries other recordings: `FLICKWORT_SWIPES=file.txt`, `FLICKWORT_GERMAN_SWIPES=file.txt`, the same with `QWERTZ` or
/// `QWERTY` for German on those keys, or `FLICKWORT_JOINED_SWIPES=file.txt` for words that no list has.
#[test]
fn finds_words_in_other_recordings() {
    for (variable, language) in [
        ("FLICKWORT_SWIPES", &ENGLISH),
        ("FLICKWORT_GERMAN_SWIPES", &RECORDED_GERMAN),
        ("FLICKWORT_QWERTZ_SWIPES", &RECORDED_QWERTZ),
        ("FLICKWORT_QWERTY_SWIPES", &RECORDED_QWERTY),
    ] {
        for file in std::env::var(variable).iter().flat_map(|files| files.split(':')) {
            replay_real(language, None, file, &std::fs::read_to_string(file).expect("the file is readable"));
        }
    }
    for file in std::env::var("FLICKWORT_JOINED_SWIPES").iter().flat_map(|files| files.split(':')) {
        replay_joined(&ENGLISH, None, file, &std::fs::read_to_string(file).expect("the file is readable"));
    }
}

/// The same recordings as parts of a longer glide: the finger comes from the space bar, goes there after the word, or
/// both, without stopping at the first and last letter.
#[test]
fn finds_words_between_spaces() {
    for (language, name, swipes, least) in [
        (&ENGLISH, "English", include_str!("data/swipes_en.txt"), 0.88),
        (&RECORDED_GERMAN, "German", include_str!("data/swipes_de.txt"), 0.83),
    ] {
        replay_between_spaces(language, name, swipes, least);
    }
    for (variable, language) in [("FLICKWORT_SWIPES", &ENGLISH), ("FLICKWORT_GERMAN_SWIPES", &RECORDED_GERMAN)] {
        for file in std::env::var(variable).iter().flat_map(|files| files.split(':')) {
            replay_between_spaces(language, file, &std::fs::read_to_string(file).expect("the file is readable"), 0.0);
        }
    }
}

fn replay_between_spaces(language: &Language, name: &str, swipes: &str, least: f32) {
    let engine = language.engine_in_keys(language);
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    for (from_space, to_space) in [(false, true), (true, true), (true, false)] {
        let mut random = Random(3);
        let (mut known, mut first, mut offered) = (0, 0, 0);
        let swipes = swipes.lines().filter(|line| !line.starts_with('#')).map(read_swipe);
        for (word, before, path) in swipes.filter(|swipe| engine.knows(swipe.0)) {
            known += 1;
            let path = between_spaces(&mut random, &path, from_space, to_space);
            let words = engine.glide(&path, Capitals::None, before, 3);
            let is_right = |found: &String| text::key(found) == text::key(word);
            first += usize::from(words.first().is_some_and(is_right));
            offered += usize::from(words.iter().any(is_right));
            if shows && !words.first().is_some_and(is_right) {
                println!("  {before}[{word}] {words:?}");
            }
        }
        let share = |count: usize| count as f32 / known as f32;
        let (right, offered) = (share(first), share(offered));
        println!(
            "{name}, from space: {from_space}, to space: {to_space}: {:.1}% right, {:.1}% offered",
            100.0 * right,
            100.0 * offered,
        );
        assert!(right >= least, "only {right} right in {name}");
    }
}

/// Lets a recorded path, in keys, come from the space bar and go there. As in the app, it is cut off where the finger
/// turns.
fn between_spaces(random: &mut Random, path: &[Point], from_space: bool, to_space: bool) -> Vec<Point> {
    const STEP_MS: i64 = 8;
    let length: f32 = path.windows(2).map(|pair| (pair[1].x - pair[0].x).hypot(pair[1].y - pair[0].y)).sum();
    let (start, end) = (path[0].time_ms, path[path.len() - 1].time_ms);
    let per_step = (length / (end - start).max(1) as f32 * STEP_MS as f32).max(0.05);
    // from a letter to the space bar, at the usual speed of this finger
    let mut way = |from: &Point| -> Vec<(f32, f32)> {
        let x = (from.x + 0.5 * random.normal()).clamp(2.5, 7.5);
        let y = (3.55 + 0.15 * random.normal()).max(3.25);
        let steps = ((x - from.x).hypot(y - from.y) / per_step).ceil().max(1.0);
        let at = |step: usize| step as f32 / steps;
        (1..=steps as usize).map(|step| (from.x + (x - from.x) * at(step), from.y + (y - from.y) * at(step))).collect()
    };
    // the recorded part at equal steps of time
    let mut line: Vec<(f32, f32)> = Vec::new();
    if from_space {
        line.extend(way(&path[0]).into_iter().rev());
    }
    let mut next = 0;
    for time in (start..=end).step_by(STEP_MS as usize) {
        while path[next].time_ms < time {
            next += 1;
        }
        line.push((path[next].x, path[next].y));
    }
    if to_space {
        line.extend(way(&path[path.len() - 1]));
    }
    // nobody turns on the spot
    let smooth = |index: usize| {
        let reach = 4.min(index).min(line.len() - 1 - index);
        let near = &line[index - reach..=index + reach];
        let sum = near.iter().fold((0.0, 0.0), |sum, point| (sum.0 + point.0, sum.1 + point.1));
        (sum.0 / near.len() as f32, sum.1 / near.len() as f32)
    };
    let line: Vec<(f32, f32)> = (0..line.len()).map(smooth).collect();
    let point = |(index, (x, y)): (usize, (f32, f32))| Point { x, y, time_ms: index as i64 * STEP_MS };
    line.into_iter().enumerate().map(point).collect()
}

/// Words of one letter can't be glided alone, but they can on the way from one space to the next.
#[test]
fn finds_short_words_between_spaces() {
    let engines = [ENGLISH.engine_in_keys(&ENGLISH), GERMAN.engine_in_keys(&ENGLISH)];
    let at = |letter: char| {
        let center = ENGLISH.center(letter);
        (center.0 / keyboard::WIDTH, center.1 / HEIGHT)
    };
    for (before, word) in [("this is ", "a"), ("and then ", "I"), ("that is ", "it"), ("he is ", "in"), ("two ", "of")]
    {
        let letters: Vec<(f32, f32)> = word.to_lowercase().chars().map(at).collect();
        let corners: Vec<(f32, f32)> = [(4.5, 3.5)].into_iter().chain(letters).chain([(5.5, 3.5)]).collect();
        let part = |(index, pair): (usize, &[(f32, f32)])| {
            let ((ax, ay), (bx, by)) = (pair[0], pair[1]);
            let point = move |step: i64| {
                let share = step as f32 / 20.0;
                let (x, y) = (ax + (bx - ax) * share, ay + (by - ay) * share);
                Point { x, y, time_ms: (index as i64 * 20 + step) * 8 }
            };
            (0..20).map(point).collect::<Vec<_>>()
        };
        let path: Vec<Point> = corners.windows(2).enumerate().flat_map(part).collect();
        for languages in [vec![&engines[0]], vec![&engines[0], &engines[1]]] {
            let found = Languages::new(&languages).glide(&path, Capitals::None, before, 3);
            assert_eq!(found.first().map(String::as_str), Some(word), "{before}{found:?}");
        }
    }
}
