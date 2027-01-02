// SPDX-License-Identifier: GPL-3.0-only
//! Counts how often the next word is among the ones that are offered, and how much learning from someone helps.
//!
//! `FLICKWORT_PEOPLE_EN` and `FLICKWORT_PEOPLE_DE` can name files with what several people wrote, one sentence per line and
//! a line with "#" before each person. They are not here, because what people wrote belongs to them.
//!
//! ```text
//! FLICKWORT_PEOPLE_EN=people.txt cargo test --release --test next -- --nocapture
//! ```

mod keyboard;

use std::time::{Duration, Instant};

use flickwort_engine::{Capitals, Engine, Habits, Languages, text};
use keyboard::{AFRIKAANS, ENGLISH, GERMAN, Language, RUSSIAN, SPANISH};

const OFFERED: usize = 3;

#[derive(Default)]
struct Score {
    words: usize,
    first: usize,
    offered: usize,
    time: Duration,
}

impl Score {
    fn share(&self) -> f32 {
        100.0 * self.offered as f32 / self.words.max(1) as f32
    }

    fn add(&mut self, other: &Score) {
        self.words += other.words;
        self.first += other.first;
        self.offered += other.offered;
        self.time += other.time;
    }

    fn show(&self, name: &str) {
        println!(
            "{name:45} {:6} words, {:.1}% first, {:.1}% offered, {:.0} µs each",
            self.words,
            100.0 * self.first as f32 / self.words.max(1) as f32,
            self.share(),
            self.time.as_secs_f64() * 1e6 / self.words.max(1) as f64,
        );
    }
}

/// Looks up every word of `line` before it is there.
fn guess(languages: &Languages, line: &str, score: &mut Score) {
    let mut before = String::new();
    for word in line.split_whitespace() {
        let key = text::key(word.trim_matches(|c: char| !c.is_alphanumeric()));
        if !key.is_empty() {
            let start = Instant::now();
            let words = languages.next(&before, Capitals::None, OFFERED);
            score.time += start.elapsed();
            score.words += 1;
            score.first += usize::from(words.first().is_some_and(|first| text::key(first) == key));
            score.offered += usize::from(words.iter().any(|word| text::key(word) == key));
        }
        before.push_str(word);
        before.push(' ');
    }
}

/// Lets `habits` learn what was typed in `line`.
fn study(habits: &mut Habits, engine: &Engine, line: &str) {
    let words: Vec<&str> = line.split_whitespace().collect();
    habits.study(line, &words, |key| engine.knows(key));
}

/// The last words of each person, guessed without and with what they wrote before.
fn people(language: &Language, file: &str) -> Option<(Score, Score)> {
    let file = std::fs::read_to_string(std::env::var(file).ok()?).expect("the file is readable");
    let engine = language.engine();
    let people: Vec<Vec<&str>> =
        file.split("#\n").map(|person| person.lines().collect()).filter(|lines: &Vec<&str>| lines.len() > 1).collect();
    let scores: Vec<(Score, Score)> = std::thread::scope(|scope| {
        let part = people.len().div_ceil(4);
        let workers: Vec<_> = people
            .chunks(part)
            .map(|people| {
                let engine = &engine;
                scope.spawn(move || people.iter().map(|lines| person(engine, lines)).collect::<Vec<_>>())
            })
            .collect();
        workers.into_iter().flat_map(|worker| worker.join().unwrap()).collect()
    });
    let mut all = (Score::default(), Score::default());
    for (index, (without, with)) in scores.iter().enumerate() {
        println!("  person {index}: {:.1}% -> {:.1}%", without.share(), with.share());
        all.0.add(without);
        all.1.add(with);
    }
    all.0.show(&format!("{}, nothing learned", language.name));
    all.1.show(&format!("{}, learned from the person", language.name));
    Some(all)
}

fn person(engine: &Engine, lines: &[&str]) -> (Score, Score) {
    let mut habits = Habits::default();
    let mut scores = (Score::default(), Score::default());
    let tested = lines.len() * 3 / 4;
    for (index, line) in lines.iter().enumerate() {
        // every other sentence is enough to look at
        if index >= tested && index % 2 == 0 {
            guess(&Languages::new(&[engine]), line, &mut scores.0);
            guess(&Languages::new(&[engine]).with_habits(&habits), line, &mut scores.1);
        }
        study(&mut habits, engine, line);
    }
    scores
}

#[test]
fn learns_what_people_write() {
    for (language, file) in [(&ENGLISH, "FLICKWORT_PEOPLE_EN"), (&GERMAN, "FLICKWORT_PEOPLE_DE")] {
        let Some((without, with)) = people(language, file) else { continue };
        assert!(with.share() > without.share(), "learning does not help in {}", language.name);
    }
}

#[test]
fn offers_the_next_word_of_messages() {
    let (english, german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    for (language, engine) in [(&ENGLISH, &english), (&GERMAN, &german)] {
        for engines in [&[engine][..], &[&english, &german]] {
            let mut score = Score::default();
            language.messages.lines().for_each(|line| guess(&Languages::new(engines), line, &mut score));
            score.show(&format!("{} messages, {} on", language.name, engines.len()));
            assert!(score.share() > 25.0, "{:.1}%", score.share());
        }
    }
}

#[test]
fn offers_the_next_word_of_messages_in_other_languages() {
    // a Russian word has so many forms that the right one is harder to guess
    for (language, least) in [(&SPANISH, 25.0), (&RUSSIAN, 20.0), (&AFRIKAANS, 25.0)] {
        let engine = language.engine();
        let mut score = Score::default();
        language.messages.lines().for_each(|line| guess(&Languages::new(&[&engine]), line, &mut score));
        score.show(&format!("{} messages", language.name));
        assert!(score.share() > least, "{:.1}%", score.share());
    }
}

/// What was found out for one list of words must not be used for the next one.
#[test]
fn forgets_what_it_knew_when_the_words_change() {
    let changes: [fn(&mut Engine); 3] = [
        |engine| engine.set_learned(["skibidi"]),
        |engine| engine.set_hidden(["the", "a", "my", "your", "this", "it", "and", "i", "you"]),
        |engine| engine.allow_rude(true),
    ];
    let ask = |english: &Engine, german: &Engine| {
        let languages = Languages::new(&[english, german]);
        ["", "we can go to ", "ich gehe in "].map(|before| languages.next(before, Capitals::None, 60))
    };
    let german = GERMAN.engine_on(&ENGLISH);
    let mut used = ENGLISH.engine();
    for count in 1..=changes.len() {
        ask(&used, &german);
        changes[count - 1](&mut used);
        let mut fresh = ENGLISH.engine();
        changes[..count].iter().for_each(|change| change(&mut fresh));
        assert_eq!(ask(&used, &german), ask(&fresh, &german));
    }
}
