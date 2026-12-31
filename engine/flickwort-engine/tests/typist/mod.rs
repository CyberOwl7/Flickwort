// SPDX-License-Identifier: GPL-3.0-only
//! Simulated people who type.
#![allow(dead_code)] // each test file uses a part of this

use flickwort_engine::Touch;

use crate::keyboard::{HEIGHT, Language, WIDTH};
use crate::random::Random;

/// How someone types.
#[derive(Clone, Copy)]
pub struct Typist {
    /// How far taps scatter around where they are aimed, in key sizes.
    pub scatter: f32,
    /// How far off the center they aim, different for each message.
    pub aim: f32,
    /// How often a letter is left out, typed twice, or swapped with the next one.
    pub slip: f32,
    /// How often a word with a known misspelling is typed that way.
    pub misspells: f32,
    /// How often capitals and apostrophes are left out.
    pub lazy: f32,
}

pub const CAREFUL: Typist = Typist { scatter: 0.18, aim: 0.05, slip: 0.002, misspells: 0.1, lazy: 0.3 };
pub const NORMAL: Typist = Typist { scatter: 0.225, aim: 0.08, slip: 0.004, misspells: 0.3, lazy: 0.6 };
pub const HASTY: Typist = Typist { scatter: 0.28, aim: 0.10, slip: 0.008, misspells: 0.3, lazy: 0.9 };

/// Types `word` the way `typist` would, starting with a capital if the keyboard is in that state.
pub fn type_word(
    language: &Language,
    random: &mut Random,
    typist: &Typist,
    word: &str,
    aim: (f32, f32),
    is_shifted: bool,
) -> Vec<Touch> {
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
    let has_key = |letter: char| !letter.is_alphabetic() || language.center(letter).0 >= 0.0;
    let forgets_marks = !letters.iter().all(|&letter| has_key(letter)) && random.chance(typist.lazy);
    for (index, letter) in letters.into_iter().enumerate() {
        // a letter without a key is held for, or the plain one is typed
        let letter = if !has_key(letter) && forgets_marks { plain(letter) } else { letter };
        let (mut x, mut y) = language.center(letter);
        let mut typed = letter;
        if letter.is_alphabetic() && has_key(letter) {
            x += (aim.0 + typist.scatter * random.normal()) * WIDTH;
            y += (aim.1 + typist.scatter * random.normal()) * HEIGHT;
            y = y.clamp(0.0, 3.0 * HEIGHT - 1.0); // below is the space bar
            typed = language.key_at(x, y);
        }
        if letter.is_uppercase() || index == 0 && is_shifted {
            typed = typed.to_uppercase().next().unwrap();
        }
        touches.push(Touch { x, y, time_ms: 0, typed });
    }
    touches
}

/// What people type for a letter that has no key, if they don't care about its mark.
fn plain(letter: char) -> char {
    let marked = "áàäâéèëêíìïîóòöôúùüûñçъÁÉÍÓÚÑÜ";
    let plain = "aaaaeeeeiiiioooouuuuncьAEIOUNU";
    marked.chars().zip(plain.chars()).find(|pair| pair.0 == letter).map_or(letter, |pair| pair.1)
}
