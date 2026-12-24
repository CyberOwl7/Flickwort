// SPDX-License-Identifier: GPL-3.0-only
//! A standard keyboard and the English data that ships in the app, for tests that type.
#![allow(dead_code)] // each test file uses a part of this

use tapling_engine::{Context, Engine, Keyboard, Touch, Words};

pub const WIDTH: f32 = 100.0;
pub const HEIGHT: f32 = 145.0;
const ROWS: [(&str, f32); 3] = [("qwertyuiop", 0.5), ("asdfghjkl", 1.0), ("zxcvbnm", 2.0)];

pub fn keyboard() -> Keyboard {
    let mut keys = Vec::new();
    for (row, (letters, indent)) in ROWS.iter().enumerate() {
        for (column, letter) in letters.chars().enumerate() {
            keys.push((letter, (column as f32 + indent) * WIDTH, (row as f32 + 0.5) * HEIGHT));
        }
    }
    Keyboard { keys, key_width: WIDTH, key_height: HEIGHT }
}

pub fn english() -> Engine {
    let words = Words::parse(include_str!("../../../../app/src/main/assets/words_en.txt"));
    let context = Context::read(include_bytes!("../../../../app/src/main/assets/context_en.bin").to_vec());
    let mut engine = Engine::new(words, Some(context.expect("the context file is readable")));
    engine.set_keyboard(keyboard());
    engine
}

/// The center of a letter key. Everything else is typed on another page, far away from the letters.
pub fn center(letter: char) -> (f32, f32) {
    let letter = letter.to_ascii_lowercase();
    let keys = keyboard().keys;
    keys.iter().find(|key| key.0 == letter).map_or((-1000.0, -1000.0), |key| (key.1, key.2))
}

/// Taps in the middle of each key of `text`.
pub fn taps(text: &str) -> Vec<Touch> {
    let tap = |(index, typed): (usize, char)| {
        let (x, y) = center(typed);
        Touch { x, y, time_ms: index as i64 * 150, typed }
    };
    text.chars().enumerate().map(tap).collect()
}
