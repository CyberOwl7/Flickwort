// SPDX-License-Identifier: GPL-3.0-only
//! Turns taps on a keyboard into ranked words.
//!
//! The engine knows nothing about Android. It gets the points that were touched and the text before the cursor, and
//! returns the words that explain them best. A word can use letters next to the ones that were hit, and it can go on
//! after the last tap.

mod decode;
mod words;

pub use words::Words;

/// One tap: where it landed, when, and the character the keyboard typed for it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Touch {
    pub x: f32,
    pub y: f32,
    pub time_ms: i64,
    pub typed: char,
}

/// The centers of the letter keys, in the same units as [`Touch`].
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Keyboard {
    pub keys: Vec<(char, f32, f32)>,
    pub key_width: f32,
    pub key_height: f32,
}

/// A word the user may have meant. Lower cost is better.
#[derive(Clone, Debug, PartialEq)]
pub struct Candidate {
    pub word: String,
    pub cost: f32,
}

/// Everything needed to answer one key press.
pub struct Engine {
    words: Words,
    keyboard: Keyboard,
}

impl Engine {
    pub fn new(words: Words) -> Self {
        Engine { words, keyboard: Keyboard::default() }
    }

    pub fn set_keyboard(&mut self, keyboard: Keyboard) {
        self.keyboard = keyboard;
    }

    /// Returns up to `limit` words for `touches`, best first.
    ///
    /// `before` is the text before the word being typed. It is not used yet: it is here so that the context model can
    /// be added without changing the interface.
    pub fn suggest(&self, touches: &[Touch], before: &str, limit: usize) -> Vec<Candidate> {
        let _ = before;
        decode::decode(&self.words, &self.keyboard, touches, limit)
    }
}
