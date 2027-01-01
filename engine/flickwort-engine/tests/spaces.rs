// SPDX-License-Identifier: GPL-3.0-only
//! Hits the space bar at the wrong moment, or not at all, with everything else as in real messages, and counts how much
//! of that is repaired and how often something is broken that was right.
//!
//! ```text
//! cargo test --release --test spaces -- --nocapture
//! FLICKWORT_SHOW=1 cargo test --release --test spaces -- --nocapture
//! ```

mod keyboard;
mod random;
mod typist;

use flickwort_engine::{Languages, Touch, text};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, Field, GERMAN, HEIGHT, Language, RUSSIAN, SPACE, SPANISH, WIDTH};
use random::Random;
use typist::{Typist, type_word};

/// What goes wrong between or in two words.
#[derive(Clone, Copy, Debug, PartialEq)]
enum Slip {
    None,
    MissingSpace,
    LetterForSpace,
    SpaceForLetter,
    ExtraSpace,
    SpaceTooLate,
    SpaceTooEarly,
}

const SLIPS: [Slip; 7] = [
    Slip::None,
    Slip::MissingSpace,
    Slip::LetterForSpace,
    Slip::SpaceForLetter,
    Slip::ExtraSpace,
    Slip::SpaceTooLate,
    Slip::SpaceTooEarly,
];

fn space_at(x: f32) -> Touch {
    Touch { x, y: 3.1 * HEIGHT, ..SPACE }
}

/// The taps of `first` and `second` with a `slip`, in words with the space before each. `None` if it can't happen there.
fn slipped(
    language: &Language,
    random: &mut Random,
    slip: Slip,
    first: &[Touch],
    second: &[Touch],
) -> Option<Vec<(Touch, Vec<Touch>)>> {
    let (a, b) = (first.to_vec(), second.to_vec());
    let rows = [first, second].concat();
    let anywhere = space_at((2.5 + 5.0 * random.next()) * WIDTH);
    let spaced = |words: Vec<Vec<Touch>>| words.into_iter().map(|word| (SPACE, word)).collect::<Vec<_>>();
    Some(match slip {
        Slip::None => spaced(vec![a, b]),
        Slip::MissingSpace => spaced(vec![rows]),
        Slip::LetterForSpace => {
            let letters: Vec<char> = language.lowest().chars().collect();
            let letter = letters[1 + (random.next() * (letters.len() - 2) as f32) as usize];
            let hit = Touch { x: language.center(letter).0, y: 2.93 * HEIGHT, time_ms: 0, typed: letter };
            spaced(vec![[first, &[hit], second].concat()])
        }
        Slip::SpaceForLetter => {
            let is_low = |touch: &Touch| language.lowest().contains(touch.typed) && !"yzxß".contains(touch.typed);
            let at = (1..a.len().max(1) - 1).find(|&at| a.len() >= 4 && is_low(&a[at]))?;
            vec![(SPACE, a[..at].to_vec()), (space_at(a[at].x), a[at + 1..].to_vec()), (SPACE, b)]
        }
        Slip::ExtraSpace => {
            if a.len() < 4 {
                return None;
            }
            let at = 1 + (random.next() * (a.len() - 1) as f32) as usize;
            vec![(SPACE, a[..at].to_vec()), (anywhere, a[at..].to_vec()), (SPACE, b)]
        }
        Slip::SpaceTooLate if b.len() >= 3 => {
            vec![(SPACE, [first, &b[..1]].concat()), (SPACE, b[1..].to_vec())]
        }
        Slip::SpaceTooEarly if a.len() >= 3 => {
            let (rest, last) = a.split_at(a.len() - 1);
            vec![(SPACE, rest.to_vec()), (SPACE, [last, second].concat())]
        }
        _ => return None,
    })
}

/// Returns how often each of the [`SLIPS`] was tried and how often the right text came out.
fn repair(language: &Language, scatter: f32) -> Vec<(Slip, usize, usize)> {
    let other = if language.name == "English" { &GERMAN } else { &ENGLISH };
    let (own, other) = (language.engine(), other.engine_on(language));
    let engine = Languages::new(&[&own, &other]);
    let typist = Typist { scatter, aim: 0.0, slip: 0.0, misspells: 0.0, lazy: 0.0 };
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let mut results: Vec<(Slip, usize, usize)> = SLIPS.iter().map(|&slip| (slip, 0, 0)).collect();
    let mut random = Random(3);
    for message in language.messages.lines() {
        let words: Vec<&str> = message.split_whitespace().collect();
        for index in (0..words.len().saturating_sub(1)).step_by(4) {
            let mut touches = |word: &str| type_word(language, &mut random, &typist, word, (0.0, 0.0), false);
            let (first, second) = (touches(words[index]), touches(words[index + 1]));
            let start: String = words[..index].iter().map(|word| format!("{word} ")).collect();
            let after = words.get(index + 2);
            for (slip, tries, right) in &mut results {
                let Some(typed) = slipped(language, &mut random, *slip, &first, &second) else { continue };
                let mut field = Field { start: start.clone(), words: Vec::new() };
                for (space, word) in typed {
                    field.finish_after(&engine, &space, word);
                }
                if let Some(after) = after {
                    field.finish(&engine, language.taps(after));
                }
                let meant = words[..words.len().min(index + 3)].join(" ");
                *tries += 1;
                if text::key(&field.text()) == text::key(&meant) {
                    *right += 1;
                } else if shows {
                    println!("  {slip:?}: {meant} => {}", field.text());
                }
            }
        }
    }
    results
}

fn repairs_slips_around_the_space_bar(language: &Language, name: &str, scatter: f32) {
    for (slip, tries, right) in repair(language, scatter) {
        let share = 100.0 * right as f32 / tries as f32;
        let goal = match slip {
            Slip::None => 97.0,
            Slip::MissingSpace => 70.0,
            Slip::LetterForSpace | Slip::ExtraSpace => 75.0,
            Slip::SpaceForLetter | Slip::SpaceTooLate | Slip::SpaceTooEarly => 85.0,
        };
        println!("{:8} {name:6} {slip:?}: {right} of {tries} right, {share:.0}%", language.name);
        assert!(share >= goal, "{} {name} {slip:?}: {share:.0}% is less than {goal}%", language.name);
    }
}

#[test]
fn repairs_english_with_exact_taps() {
    repairs_slips_around_the_space_bar(&ENGLISH, "exact", 0.0);
}

#[test]
fn repairs_english_with_normal_taps() {
    repairs_slips_around_the_space_bar(&ENGLISH, "normal", 0.225);
}

#[test]
fn repairs_german_with_exact_taps() {
    repairs_slips_around_the_space_bar(&GERMAN, "exact", 0.0);
}

#[test]
fn repairs_german_with_normal_taps() {
    repairs_slips_around_the_space_bar(&GERMAN, "normal", 0.225);
}

#[test]
fn repairs_dutch_with_exact_taps() {
    repairs_slips_around_the_space_bar(&DUTCH, "exact", 0.0);
}

#[test]
fn repairs_dutch_with_normal_taps() {
    repairs_slips_around_the_space_bar(&DUTCH, "normal", 0.225);
}

#[test]
fn repairs_spanish_with_exact_taps() {
    repairs_slips_around_the_space_bar(&SPANISH, "exact", 0.0);
}

#[test]
fn repairs_spanish_with_normal_taps() {
    repairs_slips_around_the_space_bar(&SPANISH, "normal", 0.225);
}

#[test]
fn repairs_russian_with_exact_taps() {
    repairs_slips_around_the_space_bar(&RUSSIAN, "exact", 0.0);
}

#[test]
fn repairs_afrikaans_with_exact_taps() {
    repairs_slips_around_the_space_bar(&AFRIKAANS, "exact", 0.0);
}

#[test]
fn repairs_russian_with_normal_taps() {
    repairs_slips_around_the_space_bar(&RUSSIAN, "normal", 0.225);
}

#[test]
fn repairs_afrikaans_with_normal_taps() {
    repairs_slips_around_the_space_bar(&AFRIKAANS, "normal", 0.225);
}
