// SPDX-License-Identifier: GPL-3.0-only
//! Glides several words in one stroke and counts how many are found, although nothing says where a word ends.
//!
//! The strokes are recorded glides of single words, joined by `tools/strokes.py` to sentences written for these tests.
//! Those are easier than the ones that people were shown. To see the numbers and every mistake, and to try more of them:
//!
//! ```text
//! FLICKWORT_SHOW=1 FLICKWORT_STROKES=strokes.txt cargo test --release --test strokes -- --nocapture
//! ```
//!
//! `FLICKWORT_GERMAN_STROKES` does the same for German.

mod keyboard;

use std::time::Instant;

use flickwort_engine::{Capitals, Engine, Languages, Point, Sentence, text};
use keyboard::{ENGLISH, Language, RECORDED_GERMAN};

/// How often the app reads a stroke again while the finger draws it.
const READ_AGAIN_MS: i64 = 500;

fn read_stroke(line: &str) -> (&str, &str, Vec<Point>) {
    let fields: Vec<&str> = line.split('\t').collect();
    let &[words, before, path] = &fields[..] else { panic!("not a stroke: {line}") };
    let point = |point: &str| {
        let numbers: Vec<f32> = point.split(',').map(|number| number.parse().unwrap()).collect();
        Point { x: numbers[0], y: numbers[1], time_ms: numbers[2] as i64 }
    };
    (words, before, path.split(' ').map(point).collect())
}

fn strokes(text: &str) -> impl Iterator<Item = (&str, &str, Vec<Point>)> {
    text.lines().filter(|line| !line.starts_with('#')).map(read_stroke)
}

/// The words without capitals and apostrophes, which the recorded texts often lack.
fn keys<'a>(words: impl IntoIterator<Item = &'a str>) -> Vec<String> {
    words.into_iter().map(|word| text::key(word).replace('\'', "")).collect()
}

fn texts(sentence: &Sentence) -> Vec<&str> {
    sentence.words.iter().map(|word| word.text.as_str()).collect()
}

/// How many words have to be changed, added or removed to get from one text to the other.
fn mistakes(found: &[String], meant: &[String]) -> usize {
    let mut row: Vec<usize> = (0..=meant.len()).collect();
    for (index, found) in found.iter().enumerate() {
        let mut diagonal = std::mem::replace(&mut row[0], index + 1);
        for (place, meant) in meant.iter().enumerate() {
            let changed = diagonal + usize::from(found != meant);
            diagonal = row[place + 1];
            row[place + 1] = changed.min(row[place] + 1).min(diagonal + 1);
        }
    }
    row[meant.len()]
}

/// Reads the stroke as the app does: again and again while it gets longer, without the words that were settled before.
fn read_live(languages: &Languages, path: &[Point], before: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut text = before.to_owned();
    let (mut start, mut end) = (0, 0);
    loop {
        let next_ms = path[end].time_ms + READ_AGAIN_MS;
        end += path[end..].iter().take_while(|point| point.time_ms <= next_ms).count().max(2) - 1;
        end = end.min(path.len() - 1);
        let sentence = languages.glide_sentence(&path[start..=end], Capitals::None, &text);
        let is_done = end == path.len() - 1;
        let count = if is_done { sentence.words.len() } else { sentence.settled };
        for word in &sentence.words[..count] {
            text = text + &word.text + " ";
            words.push(word.text.clone());
        }
        if is_done {
            return words;
        }
        start += sentence.words.get(count).filter(|_| count > 0).map_or(0, |word| word.first);
    }
}

/// Returns the share of the words that are wrong if the stroke is read at once, and if it is read live.
fn replay(engines: &[&Engine], name: &str, recorded: &str) -> (f32, f32) {
    let languages = Languages::new(engines);
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let (mut count, mut words, mut right, mut wrong, mut wrong_live) = (0, 0, 0, 0, 0);
    let mut times = Vec::new();
    for (meant, before, path) in strokes(recorded) {
        let start = Instant::now();
        let sentence = languages.glide_sentence(&path, Capitals::None, before);
        times.push(start.elapsed());
        let (found, meant) = (texts(&sentence), keys(meant.split(' ')));
        let own = mistakes(&keys(found.iter().copied()), &meant);
        if shows && own > 0 {
            println!("  {before}[{}] {}", meant.join(" "), found.join(" "));
        }
        let live = read_live(&languages, &path, before);
        wrong_live += mistakes(&keys(live.iter().map(String::as_str)), &meant);
        count += 1;
        words += meant.len();
        right += usize::from(own == 0);
        wrong += own;
    }
    times.sort();
    let share = |count: usize, all: usize| count as f32 / all as f32;
    println!(
        "{name}: {count} strokes, {words} words, {:.1}% wrong, {:.1}% if read live; {:.1}% of the strokes are right; {:.0?} median",
        100.0 * share(wrong, words),
        100.0 * share(wrong_live, words),
        100.0 * share(right, count),
        times[times.len() / 2],
    );
    (share(wrong, words), share(wrong_live, words))
}

fn check(language: &Language, name: &str, recorded: &str, variable: &str, most: f32) {
    let engine = language.engine_in_keys(language);
    let (wrong, wrong_live) = replay(&[&engine], name, recorded);
    assert!(wrong <= most && wrong_live <= most + 0.03, "{wrong} and {wrong_live} wrong in {name}");
    for file in std::env::var(variable).iter().flat_map(|files| files.split(':')) {
        replay(&[&engine], file, &std::fs::read_to_string(file).expect("the file is readable"));
    }
}

#[test]
fn finds_english_words() {
    check(&ENGLISH, "English", include_str!("data/strokes_en.txt"), "FLICKWORT_STROKES", 0.07);
}

#[test]
fn finds_german_words() {
    check(&RECORDED_GERMAN, "German", include_str!("data/strokes_de.txt"), "FLICKWORT_GERMAN_STROKES", 0.1);
}

#[test]
fn finds_words_in_both_languages() {
    let (german, english) =
        (RECORDED_GERMAN.engine_in_keys(&RECORDED_GERMAN), ENGLISH.engine_in_keys(&RECORDED_GERMAN));
    let (wrong, _) = replay(&[&english, &german], "German, both on", include_str!("data/strokes_de.txt"));
    assert!(wrong <= 0.11, "{wrong} wrong");
}

#[test]
fn says_which_part_of_the_path_each_word_is() {
    let engine = ENGLISH.engine_in_keys(&ENGLISH);
    let languages = Languages::new(&[&engine]);
    for (_, before, path) in strokes(include_str!("data/strokes_en.txt")).take(20) {
        let sentence = languages.glide_sentence(&path, Capitals::First, before);
        assert!(sentence.words[0].text.starts_with(char::is_uppercase));
        assert!(sentence.settled <= sentence.words.len());
        let ends: Vec<usize> = sentence.words.iter().flat_map(|word| [word.first, word.last]).collect();
        assert!(ends.is_sorted() && ends[ends.len() - 1] < path.len(), "{ends:?}");
    }
}

#[test]
fn always_finds_some_words() {
    // wherever the finger is lifted
    let engine = ENGLISH.engine_in_keys(&ENGLISH);
    let languages = Languages::new(&[&engine]);
    for (_, before, path) in strokes(include_str!("data/strokes_en.txt")).take(5) {
        for end in (20..path.len()).step_by(7) {
            assert!(!languages.glide_sentence(&path[..end], Capitals::None, before).words.is_empty(), "{end}");
        }
    }
}

#[test]
fn broken_strokes_have_no_words() {
    let engine = ENGLISH.engine_in_keys(&ENGLISH);
    let languages = Languages::new(&[&engine]);
    let point = |x: f32| Point { x, y: 0.5, time_ms: 0 };
    for path in [vec![], vec![point(1.0)], vec![point(f32::NAN), point(1.0)], vec![point(0.0), point(1e9)]] {
        assert_eq!(languages.glide_sentence(&path, Capitals::None, ""), Sentence::default());
    }
}
