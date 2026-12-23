// SPDX-License-Identifier: GPL-3.0-only
//! Types whole messages with the mistakes people make, and counts how many of them are fixed and how much is broken.
//!
//! The taps are simulated: they scatter around the keys as measured in studies, and now and then a letter is left
//! out, typed twice or swapped. The misspellings are real ones. To see the numbers, and to try other text:
//!
//! ```text
//! cargo test --release --test replay -- --nocapture
//! TAPLING_MESSAGES=messages.txt TAPLING_MISSPELLINGS=pairs.txt cargo test --release --test replay -- --nocapture
//! ```

mod keyboard;

use std::collections::HashMap;
use std::time::{Duration, Instant};

use keyboard::{HEIGHT, WIDTH, center, english};
use tapling_engine::{Engine, Touch, text};

/// Random numbers that are the same on every run.
struct Random(u64);

impl Random {
    fn next(&mut self) -> f32 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut mixed = self.0;
        mixed = (mixed ^ (mixed >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        mixed = (mixed ^ (mixed >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        ((mixed ^ (mixed >> 31)) >> 40) as f32 / (1u64 << 24) as f32
    }

    fn chance(&mut self, probability: f32) -> bool {
        self.next() < probability
    }

    fn normal(&mut self) -> f32 {
        let radius = (-2.0 * (1.0 - self.next()).ln()).sqrt();
        radius * (std::f32::consts::TAU * self.next()).cos()
    }
}

/// How someone types.
#[derive(Clone, Copy)]
struct Typist {
    /// How far taps scatter around where they are aimed, in key sizes.
    scatter: f32,
    /// How far off the center they aim, different for each message.
    aim: f32,
    /// How often a letter is left out, typed twice, or swapped with the next one.
    slip: f32,
    /// How often a word with a known misspelling is typed that way.
    misspells: f32,
    /// How often capitals and apostrophes are left out.
    lazy: f32,
}

const CAREFUL: Typist = Typist { scatter: 0.18, aim: 0.05, slip: 0.002, misspells: 0.1, lazy: 0.3 };
const NORMAL: Typist = Typist { scatter: 0.225, aim: 0.08, slip: 0.004, misspells: 0.3, lazy: 0.6 };
const HASTY: Typist = Typist { scatter: 0.28, aim: 0.10, slip: 0.008, misspells: 0.3, lazy: 0.9 };

#[derive(Default)]
struct Score {
    words: usize,
    /// Words that came out wrong from the typist, and how many of those the engine put right.
    typos: usize,
    fixed: usize,
    /// Changes by the engine, those with a wrong result, and those that broke a word that was right.
    changes: usize,
    wrong: usize,
    broken: usize,
    /// Typos where the right word was at least offered.
    offered: usize,
}

impl Score {
    fn fixed_share(&self) -> f32 {
        self.fixed as f32 / self.typos.max(1) as f32
    }

    fn wrong_share(&self) -> f32 {
        self.wrong as f32 / self.changes.max(1) as f32
    }

    fn print(&self, name: &str) {
        println!(
            "{name:22} {:5} words, {:4} typos ({:4.1}%), {:4.1}% fixed, {:4.1}% offered; {:4} changes, {:4.1}% wrong, {} broke a right word",
            self.words,
            self.typos,
            100.0 * self.typos as f32 / self.words as f32,
            100.0 * self.fixed_share(),
            100.0 * self.offered as f32 / self.typos.max(1) as f32,
            self.changes,
            100.0 * self.wrong_share(),
            self.broken,
        );
    }
}

fn key_at(x: f32, y: f32) -> char {
    let rows = [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)];
    let (letters, indent) = rows[(y / HEIGHT).clamp(0.0, 2.0) as usize];
    let column = (x / WIDTH - indent).clamp(0.0, letters.len() as f32 - 1.0);
    letters.as_bytes()[column as usize] as char
}

/// Types `word` the way `typist` would, starting with a capital if the keyboard is in that state.
fn type_word(random: &mut Random, typist: &Typist, word: &str, aim: (f32, f32), is_shifted: bool) -> Vec<Touch> {
    let mut letters: Vec<char> = word.chars().collect();
    if random.chance(typist.lazy) {
        letters = letters.iter().flat_map(|c| c.to_lowercase()).filter(|&c| c != '\'').collect();
    }
    let mut index = 0;
    while index < letters.len() {
        if letters.len() > 2 && random.chance(typist.slip) {
            letters.remove(index);
        } else if random.chance(typist.slip) {
            letters.insert(index, letters[index]);
            index += 1;
        } else if index + 1 < letters.len() && random.chance(typist.slip) {
            letters.swap(index, index + 1);
            index += 1;
        }
        index += 1;
    }
    let mut touches = Vec::new();
    for (index, letter) in letters.into_iter().enumerate() {
        let (mut x, mut y) = center(letter);
        let mut typed = letter;
        if letter.is_ascii_alphabetic() {
            x += (aim.0 + typist.scatter * random.normal()) * WIDTH;
            y += (aim.1 + typist.scatter * random.normal()) * HEIGHT;
            y = y.clamp(0.0, 3.0 * HEIGHT - 1.0); // below is the space bar
            typed = key_at(x, y);
        }
        if letter.is_uppercase() || index == 0 && is_shifted {
            typed = typed.to_ascii_uppercase();
        }
        touches.push(Touch { x, y, time_ms: 0, typed });
    }
    touches
}

fn capitalized(word: &str) -> String {
    let mut letters = word.chars();
    letters.next().map_or(String::new(), |first| first.to_uppercase().chain(letters).collect())
}

fn replay(engine: &Engine, typist: &Typist, messages: &[&str], misspellings: &HashMap<&str, Vec<&str>>) -> Score {
    let mut random = Random(7);
    let mut score = Score::default();
    let shows = std::env::var("TAPLING_SHOW").is_ok();
    for message in messages {
        let aim = (typist.aim * random.normal(), typist.aim * random.normal());
        let mut written = String::new();
        // the word before: where it starts, its taps, and what it should be
        let mut previous: Option<(usize, Vec<Touch>, String)> = None;
        for (index, word) in message.split_whitespace().enumerate() {
            let meant = if index == 0 { capitalized(word) } else { word.to_owned() };
            let misspelled = misspellings.get(text::key(word).as_str()).filter(|_| random.chance(typist.misspells));
            let spelling = misspelled.map_or(word, |all| all[(random.next() * all.len() as f32) as usize]);
            let touches = type_word(&mut random, typist, spelling, aim, index == 0);
            let typed: String = touches.iter().map(|touch| touch.typed).collect();

            let suggestions = engine.suggest(&touches, &written, 3);
            let mut result = suggestions.correction.clone().unwrap_or(typed.clone());
            if let Some((start, touches, before_meant)) = &previous {
                let before = &written[..*start];
                let shown = written[*start..].trim_end().to_owned();
                if let Some(better) = engine.reconsider(touches, before, &result)
                    && better != shown
                {
                    count_change(&mut score, &shown, &better, before_meant, true, shows, before);
                    written = format!("{before}{better} ");
                }
            }
            score.words += 1;
            if typed != meant {
                score.typos += 1;
                score.offered += usize::from(suggestions.words.contains(&meant));
            }
            count_change(&mut score, &typed, &result, &meant, false, shows, &written);
            if shows && typed != meant && result == typed {
                println!("  missed: {written}[{typed}] for {meant}, offered {:?}", suggestions.words);
            }
            let start = written.len();
            result.push(' ');
            written.push_str(&result);
            previous = Some((start, touches, meant));
        }
    }
    score
}

/// Counts the change of a word from `old` to `new`. A `late` one may undo or repair an earlier change.
fn count_change(score: &mut Score, old: &str, new: &str, meant: &str, late: bool, shows: bool, before: &str) {
    if old == new {
        return;
    }
    score.changes += 1;
    if new == meant {
        score.fixed += 1;
    } else {
        score.wrong += 1;
        if old == meant {
            score.broken += 1;
            score.fixed -= usize::from(late && score.fixed > 0);
        }
        if shows {
            println!("  wrong{}: {before}[{old} -> {new}] for {meant}", if late { " late" } else { "" });
        }
    }
}

fn lines(variable: &str, default: &str) -> String {
    let path = std::env::var(variable).ok();
    path.map_or(default.to_owned(), |path| std::fs::read_to_string(path).expect("the file is readable"))
}

#[test]
fn fixes_most_typos_and_breaks_little() {
    let engine = english();
    let messages = lines("TAPLING_MESSAGES", include_str!("data/messages.txt"));
    let messages: Vec<&str> = messages.lines().collect();
    let list = lines("TAPLING_MISSPELLINGS", include_str!("data/misspellings.txt"));
    let mut misspellings: HashMap<&str, Vec<&str>> = HashMap::new();
    for (wrong, right) in list.lines().filter(|line| !line.starts_with('#')).filter_map(|line| line.split_once(' ')) {
        misspellings.entry(right).or_default().push(wrong);
    }
    for (name, typist) in [("careful", CAREFUL), ("normal", NORMAL), ("hasty", HASTY)] {
        let score = replay(&engine, &typist, &messages, &misspellings);
        score.print(name);
        assert!(score.fixed_share() >= 0.8, "{name}: too few typos are fixed");
        assert!(score.wrong_share() < 0.03, "{name}: too many changes are wrong");
        assert!(score.broken * 500 <= score.words, "{name}: too many right words are changed");
    }
}

#[test]
fn tells_confused_words_apart_by_the_sentence() {
    let engine = english();
    let slips = include_str!("../../../tools/confused_en.txt").lines().filter_map(|line| line.split_once(" > "));
    let slips: HashMap<&str, Vec<&str>> = slips.map(|(typed, meant)| (typed, meant.split(' ').collect())).collect();
    let shows = std::env::var("TAPLING_SHOW").is_ok();
    let messages = lines("TAPLING_MESSAGES", include_str!("data/messages.txt"));
    let (mut right, mut broken, mut confused, mut fixed, mut wrong) = (0, 0, 0, 0, 0);
    for message in messages.lines() {
        let words: Vec<&str> = message.split_whitespace().collect();
        for (index, &meant) in words.iter().enumerate() {
            let before: String = words[..index].iter().map(|word| format!("{word} ")).collect();
            let result = |typed: &str| {
                let touches = keyboard::taps(typed);
                let late = words.get(index + 1).and_then(|after| engine.reconsider(&touches, &before, after));
                late.or_else(|| engine.suggest(&touches, &before, 3).correction).unwrap_or(typed.to_owned())
            };
            if slips.contains_key(meant) {
                right += 1;
                let result = result(meant);
                broken += usize::from(result != meant);
                if shows && result != meant {
                    println!("  broken: {message} [{meant} -> {result}]");
                }
            }
            for (typed, _) in slips.iter().filter(|(_, meanings)| meanings.contains(&meant)) {
                let result = result(typed);
                confused += 1;
                fixed += usize::from(result == meant);
                wrong += usize::from(result != meant && result != *typed);
            }
        }
    }
    println!("common slips: {fixed} of {confused} fixed, {wrong} made worse; {broken} of {right} right words broken");
    // breaking a right word is worse than missing a slip
    assert!(broken * 50 <= right);
    assert!(wrong * 50 <= confused);
}

#[test]
fn fixes_misspellings_without_a_sentence() {
    let engine = english();
    let list = lines("TAPLING_MISSPELLINGS", include_str!("data/misspellings.txt"));
    let mut score = Score::default();
    let shows = std::env::var("TAPLING_SHOW").is_ok();
    for (wrong, right) in list.lines().filter(|line| !line.starts_with('#')).filter_map(|line| line.split_once(' ')) {
        let suggestions = engine.suggest(&keyboard::taps(wrong), "5 ", 3);
        score.words += 1;
        score.typos += 1;
        score.offered += usize::from(suggestions.words.iter().any(|word| word == right));
        let result = suggestions.correction.unwrap_or(wrong.to_owned());
        count_change(&mut score, wrong, &result, right, false, shows, "");
        if shows && result == wrong {
            println!("  missed: [{wrong}] for {right}, offered {:?}", suggestions.words);
        }
    }
    score.print("misspellings");
    assert!(score.fixed_share() >= 0.8);
    assert!(score.wrong_share() < 0.03);
}

#[test]
fn leaves_unusual_words_alone() {
    let engine = english();
    let list = include_str!("data/unusual.txt");
    let words: Vec<&str> = list.lines().filter(|line| !line.starts_with('#')).flat_map(str::split_whitespace).collect();
    let changed: Vec<String> = words
        .iter()
        .filter_map(|word| {
            let correction = engine.suggest(&keyboard::taps(word), "5 ", 3).correction?;
            Some(format!("{word} -> {correction}"))
        })
        .collect();
    println!("{} of {} unusual words changed: {changed:?}", changed.len(), words.len());
    assert!(changed.len() * 10 <= words.len());
}

#[test]
fn answers_in_time() {
    let engine = english();
    let mut times: Vec<Duration> = Vec::new();
    for word in ["the", "tomoreow", "becuase", "internationalizatiom", "wuestion", "seperate", "s", "inthe"] {
        for end in 1..=word.len() {
            let touches = keyboard::taps(&word[..end]);
            let start = Instant::now();
            engine.suggest(&touches, "I will see you ", 3);
            times.push(start.elapsed());
        }
    }
    times.sort();
    println!(
        "median {:?}, 95% under {:?}, longest {:?}",
        times[times.len() / 2],
        times[times.len() * 95 / 100],
        times[times.len() - 1]
    );
    // the target on a phone, which is slower than a computer, but other tests run at the same time here
    assert!(times[times.len() * 95 / 100].as_millis() < 50);
}
