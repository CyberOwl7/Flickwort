// SPDX-License-Identifier: GPL-3.0-only
//! Counts how soon the right word is offered while it is typed, and how many taps that saves.
//!
//! `FLICKWORT_PEOPLE_EN` and `FLICKWORT_PEOPLE_DE` can name files with what several people wrote, as for `next.rs`.
//!
//! ```text
//! FLICKWORT_PEOPLE_EN=people.txt cargo test --release --test offers -- --nocapture
//! ```

mod keyboard;
mod random;
mod typist;

use std::time::{Duration, Instant};

use flickwort_engine::{Capitals, Engine, Habits, Languages, text};
use keyboard::{AFRIKAANS, ENGLISH, GERMAN, Language, RUSSIAN, SPANISH};
use random::Random;
use typist::{NORMAL, type_word};

const OFFERED: usize = 3;
/// Up to how many letters to look at the offers.
const LETTERS: usize = 6;

#[derive(Default)]
struct Score {
    /// By how many letters were typed: how many words are longer than that, and how many of those were offered.
    longer: [usize; LETTERS],
    offered: [usize; LETTERS],
    /// The taps for all words with their spaces, and how many of them picking the word as soon as it is there saves.
    taps: usize,
    saved: usize,
    asked: u32,
    time: Duration,
}

impl Score {
    fn saved_share(&self) -> f32 {
        100.0 * self.saved as f32 / self.taps.max(1) as f32
    }

    fn add(&mut self, other: &Score) {
        for letters in 0..LETTERS {
            self.longer[letters] += other.longer[letters];
            self.offered[letters] += other.offered[letters];
        }
        self.taps += other.taps;
        self.saved += other.saved;
        self.asked += other.asked;
        self.time += other.time;
    }

    fn show(&self, name: &str) {
        let share = |letters: usize| 100.0 * self.offered[letters] as f32 / self.longer[letters].max(1) as f32;
        let shares: Vec<String> = (0..LETTERS).map(|letters| format!("{:4.1}", share(letters))).collect();
        println!(
            "{name:34} {:6} words, offered after 0, 1, 2... letters: {}%, {:.2}% of taps saved, {:.0} µs each",
            self.longer[0],
            shares.join(" "),
            self.saved_share(),
            (self.time / self.asked.max(1)).as_secs_f64() * 1e6,
        );
    }
}

/// Types `line` on the keys of `keys` and looks at the offers before each letter.
fn write(engines: &[&Engine], keys: &Language, habits: &Habits, line: &str, random: &mut Random, score: &mut Score) {
    let languages = Languages::new(engines).with_habits(habits);
    let mut before = String::new();
    for written in line.split_whitespace() {
        let word = written.trim_matches(|c: char| !c.is_alphanumeric());
        let key = text::key(word);
        if !key.is_empty() && key.chars().all(|c| c.is_alphabetic() || c == '\'') {
            let touches = type_word(keys, random, &NORMAL, word, (0.0, 0.0), false);
            let is_offered = |words: Vec<String>| words.iter().any(|word| text::key(word) == key);
            let length = touches.len();
            let mut found = None;
            for letters in 0..length.min(LETTERS) {
                let start = Instant::now();
                let words = if letters == 0 {
                    languages.next(&before, Capitals::None, OFFERED)
                } else {
                    languages.suggest(&touches[..letters], &before, OFFERED).words
                };
                if letters > 0 {
                    score.time += start.elapsed();
                    score.asked += 1;
                }
                score.longer[letters] += 1;
                if is_offered(words) {
                    score.offered[letters] += 1;
                    found.get_or_insert(letters);
                }
            }
            score.taps += length + 1;
            score.saved += found.map_or(0, |letters| length - letters);
        }
        before.push_str(written);
        before.push(' ');
    }
}

/// The last words of each person, after learning from what they wrote before.
fn people(name: &str, engines: &[&Engine], keys: &Language, file: &str) -> Option<Score> {
    let every: usize = std::env::var("EVERY").ok().and_then(|every| every.parse().ok()).unwrap_or(8);
    let file = std::fs::read_to_string(std::env::var(file).ok()?).expect("the file is readable");
    let people: Vec<Vec<&str>> =
        file.split("#\n").map(|person| person.lines().collect()).filter(|lines: &Vec<&str>| lines.len() > 1).collect();
    let person = |(index, lines): (usize, &Vec<&str>)| {
        let (mut habits, mut score) = (Habits::default(), Score::default());
        let mut random = Random(index as u64);
        let languages = Languages::new(engines);
        let tested = lines.len() * 3 / 4;
        for (index, line) in lines.iter().enumerate() {
            if index >= tested && index % every == 0 {
                write(engines, keys, &habits, line, &mut random, &mut score);
            }
            let words: Vec<&str> = line.split_whitespace().collect();
            habits.study(line, &words, |key| languages.knows(key));
        }
        score
    };
    let mut all = Score::default();
    std::thread::scope(|scope| {
        let person = &person;
        let people = &people;
        let workers: Vec<_> = (0..4)
            .map(|worker| {
                scope.spawn(move || {
                    let mut all = Score::default();
                    people.iter().enumerate().skip(worker).step_by(4).for_each(|one| all.add(&person(one)));
                    all
                })
            })
            .collect();
        workers.into_iter().for_each(|worker| all.add(&worker.join().unwrap()));
    });
    all.show(name);
    Some(all)
}

#[test]
fn offers_what_people_write() {
    let (english, german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    people("English", &[&english], &ENGLISH, "FLICKWORT_PEOPLE_EN");
    people("English, both on", &[&english, &german], &ENGLISH, "FLICKWORT_PEOPLE_EN");
    let (english, german) = (ENGLISH.engine_on(&GERMAN), GERMAN.engine());
    people("German", &[&german], &GERMAN, "FLICKWORT_PEOPLE_DE");
    people("German, both on", &[&german, &english], &GERMAN, "FLICKWORT_PEOPLE_DE");
}

#[test]
fn offers_the_words_of_messages() {
    let nothing = Habits::default();
    for language in [&ENGLISH, &GERMAN, &SPANISH, &RUSSIAN, &AFRIKAANS] {
        let engine = language.engine();
        let (mut score, mut random) = (Score::default(), Random(1));
        language.messages.lines().for_each(|line| write(&[&engine], language, &nothing, line, &mut random, &mut score));
        score.show(&format!("{} messages", language.name));
        let after_one = 100.0 * score.offered[1] as f32 / score.longer[1] as f32;
        let (least, least_saved) = match language.name {
            // its words have so many forms that one letter says less about them
            "Russian" => (50.0, 53.0),
            // its words are short, so there is less to save
            "Afrikaans" => (60.0, 53.5),
            _ => (60.0, 55.0),
        };
        assert!(after_one > least, "{after_one:.1}%");
        assert!(score.saved_share() > least_saved, "{:.1}%", score.saved_share());
    }
}

#[test]
fn the_sentence_matters_from_the_first_letter() {
    let (english, german) = (ENGLISH.engine(), GERMAN.engine_on(&ENGLISH));
    let both = Languages::new(&[&english, &german]);
    for (before, letters, word) in [
        ("Happy ", "b", "birthday"),
        ("Merry ", "c", "Christmas"),
        ("Thank you very ", "m", "much"),
        ("Herzlichen ", "g", "Glückwunsch"),
        ("Guten ", "m", "Morgen"),
    ] {
        let words = both.suggest(&ENGLISH.taps(letters), before, OFFERED).words;
        assert!(words.iter().any(|offered| offered == word), "{before}{letters}: {words:?}");
    }
}

#[test]
fn offers_what_someone_tends_to_write_but_corrects_the_same() {
    let engine = ENGLISH.engine();
    let mut habits = Habits::default();
    let text = "we feed purple penguins";
    for _ in 0..3 {
        habits.study(text, &text.split(' ').collect::<Vec<_>>(), |key| engine.knows(key));
    }
    let anyone = Languages::new(&[&engine]);
    let person = Languages::new(&[&engine]).with_habits(&habits);
    let offers = |languages: &Languages| languages.suggest(&ENGLISH.taps("p"), "we feed purple ", OFFERED).words;
    assert!(!offers(&anyone).contains(&"penguins".to_owned()));
    assert_eq!(offers(&person)[0], "penguins");
    for typed in ["pengiuns", "pemguins", "people", "prnguins", "purpel", "teh"] {
        let correction =
            |languages: &Languages| languages.suggest(&ENGLISH.taps(typed), "we feed ", OFFERED).correction;
        assert_eq!(correction(&anyone), correction(&person), "{typed}");
    }
}
