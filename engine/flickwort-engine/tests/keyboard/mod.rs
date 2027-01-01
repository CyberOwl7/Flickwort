// SPDX-License-Identifier: GPL-3.0-only
//! The keyboards and the data that ship in the app, for tests that type.
#![allow(dead_code)] // each test file uses a part of this

use flickwort_engine::{
    Context, Data, Engine, Finished, Input, Keyboard, Languages, Net, Point, Suggestions, Touch, Words,
};

/// A key of the English keyboard. Others have the same total width.
pub const WIDTH: f32 = 100.0;
pub const HEIGHT: f32 = 145.0;

/// A language as the app knows it, with texts to test it. The texts are only used here.
pub struct Language {
    pub name: &'static str,
    code: &'static str,
    /// Each row of letters, and how many keys fit before it.
    rows: [(&'static str, f32); 3],
    key_width: f32,
    words: &'static str,
    context: &'static [u8],
    net: &'static [u8],
    pub messages: &'static str,
    /// Misspellings that people make, and what they mean by them.
    pub misspellings: &'static str,
    /// Words that no list has.
    pub unusual: &'static str,
    /// Words that are written for each other.
    pub confused: &'static str,
}

pub const ENGLISH: Language = Language {
    name: "English",
    code: "en",
    rows: [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
    key_width: WIDTH,
    words: include_str!("../../../words/words_en.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_en.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_en.bin"),
    messages: include_str!("../data/messages_en.txt"),
    misspellings: include_str!("../data/misspellings_en.txt"),
    unusual: include_str!("../data/unusual_en.txt"),
    confused: include_str!("../../../../tools/confused_en.txt"),
};

pub const GERMAN: Language = Language {
    name: "German",
    code: "de",
    rows: [("qwertzuiopü", 0.0), ("asdfghjklöä", 0.0), ("yxcvbnmß", 1.5)],
    key_width: WIDTH * 10.0 / 11.0,
    words: include_str!("../../../words/words_de.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_de.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_de.bin"),
    messages: include_str!("../data/messages_de.txt"),
    misspellings: include_str!("../data/misspellings_de.txt"),
    unusual: include_str!("../data/unusual_de.txt"),
    confused: include_str!("../../../../tools/confused_de.txt"),
};

pub const DUTCH: Language = Language {
    name: "Dutch",
    code: "nl",
    rows: [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
    key_width: WIDTH,
    words: include_str!("../../../words/words_nl.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_nl.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_nl.bin"),
    messages: include_str!("../data/messages_nl.txt"),
    misspellings: include_str!("../data/misspellings_nl.txt"),
    unusual: include_str!("../data/unusual_nl.txt"),
    confused: include_str!("../../../../tools/confused_nl.txt"),
};

pub const SPANISH: Language = Language {
    name: "Spanish",
    code: "es",
    rows: [("qwertyuiop", 0.0), ("asdfghjklñ", 0.0), ("zxcvbnm", 1.5)],
    key_width: WIDTH,
    words: include_str!("../../../words/words_es.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_es.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_es.bin"),
    messages: include_str!("../data/messages_es.txt"),
    misspellings: include_str!("../data/misspellings_es.txt"),
    unusual: include_str!("../data/unusual_es.txt"),
    confused: include_str!("../../../../tools/confused_es.txt"),
};

pub const RUSSIAN: Language = Language {
    name: "Russian",
    code: "ru",
    rows: [("йцукенгшщзх", 0.0), ("фывапролджэ", 0.0), ("ячсмитьбю", 1.0)],
    key_width: WIDTH * 10.0 / 11.0,
    words: include_str!("../../../words/words_ru.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_ru.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_ru.bin"),
    messages: include_str!("../data/messages_ru.txt"),
    misspellings: include_str!("../data/misspellings_ru.txt"),
    unusual: include_str!("../data/unusual_ru.txt"),
    confused: include_str!("../../../../tools/confused_ru.txt"),
};

pub const AFRIKAANS: Language = Language {
    name: "Afrikaans",
    code: "af",
    rows: [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)],
    key_width: WIDTH,
    words: include_str!("../../../words/words_af.txt"),
    context: include_bytes!("../../../../app/src/main/assets/context_af.bin"),
    net: include_bytes!("../../../../app/src/main/assets/net_af.bin"),
    messages: include_str!("../data/messages_af.txt"),
    misspellings: include_str!("../data/misspellings_af.txt"),
    unusual: include_str!("../data/unusual_af.txt"),
    confused: include_str!("../../../../tools/confused_af.txt"),
};

/// German on the keys that people saw when they recorded their glides: without "ß", so that the lowest row is half a key
/// further to the right.
pub const RECORDED_GERMAN: Language =
    Language { rows: [("qwertzuiopü", 0.0), ("asdfghjklöä", 0.0), ("yxcvbnm", 2.0)], ..GERMAN };

/// The same on narrower keyboards without any letters of its own.
pub const RECORDED_QWERTZ: Language =
    Language { rows: [("qwertzuiop", 0.0), ("asdfghjkl", 0.5), ("yxcvbnm", 1.5)], key_width: WIDTH, ..GERMAN };
pub const RECORDED_QWERTY: Language =
    Language { rows: [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)], key_width: WIDTH, ..GERMAN };

impl Language {
    pub fn keyboard(&self) -> Keyboard {
        let mut keys = Vec::new();
        for (row, (letters, indent)) in self.rows.iter().enumerate() {
            for (column, letter) in letters.chars().enumerate() {
                let x = (column as f32 + indent + 0.5) * self.key_width;
                keys.push((letter, x, (row as f32 + 0.5) * HEIGHT));
            }
        }
        Keyboard { keys, key_width: self.key_width, key_height: HEIGHT }
    }

    /// The same with the row of digits above the letters.
    pub fn keyboard_with_digits(&self) -> Keyboard {
        let mut keyboard = self.keyboard();
        let digits = "1234567890".chars().enumerate();
        keyboard.keys.extend(digits.map(|(column, digit)| (digit, (column as f32 + 0.5) * WIDTH, DIGITS)));
        keyboard
    }

    /// The engine as the app sets it up, or with the files that are named to try others:
    /// `FLICKWORT_ENGLISH_CONTEXT=context.bin` or `FLICKWORT_GERMAN_NET=net.bin`. `none` leaves the file out.
    pub fn engine(&self) -> Engine {
        let file = |kind: &str, shipped: &'static [u8]| -> Option<Data> {
            let path = std::env::var(format!("FLICKWORT_{}_{kind}", self.name.to_uppercase()));
            match path.as_deref() {
                Ok("none") => None,
                Ok(path) => Some(std::fs::read(path).expect("the file is readable").into()),
                Err(_) => Some(shipped.into()),
            }
        };
        let context = file("CONTEXT", self.context).map(|context| Context::read(context).expect("a context file"));
        let net = file("NET", self.net).map(|net| Net::read(net).expect("a network"));
        let mut engine = Engine::new(Words::parse(self.words), context, net);
        engine.allow_rude(true); // the default in the app
        engine.set_keyboard(self.keyboard());
        engine
    }

    /// The same with these packs turned on.
    pub fn engine_with(&self, packs: &[&str]) -> Engine {
        let mut engine = self.engine();
        engine.set_packs(&packs.iter().map(|pack| self.pack(pack)).collect::<String>());
        engine
    }

    /// The words of a pack, as they ship in the app.
    pub fn pack(&self, name: &str) -> String {
        let path = format!("{}/../../app/src/main/assets/pack_{name}_{}.txt", env!("CARGO_MANIFEST_DIR"), self.code);
        std::fs::read_to_string(&path).unwrap_or_else(|error| panic!("{path}: {error}"))
    }

    /// The same on the keys of another language.
    pub fn engine_on(&self, keys: &Language) -> Engine {
        let mut engine = self.engine();
        engine.set_keyboard(keys.keyboard());
        engine
    }

    /// The same where all lengths are in keys.
    pub fn engine_in_keys(&self, keys: &Language) -> Engine {
        let mut keyboard = keys.keyboard();
        for key in &mut keyboard.keys {
            *key = (key.0, key.1 / keyboard.key_width, key.2 / keyboard.key_height);
        }
        (keyboard.key_width, keyboard.key_height) = (1.0, 1.0);
        let mut engine = self.engine();
        engine.set_keyboard(keyboard);
        engine
    }

    /// The center of a letter key. Everything else is typed on another page, far away from the letters.
    pub fn center(&self, letter: char) -> (f32, f32) {
        let keys = self.keyboard().keys;
        let key = keys.iter().find(|key| letter.to_lowercase().eq([key.0]));
        key.map_or((-1000.0, -1000.0), |key| (key.1, key.2))
    }

    /// The letter whose key is at this point, or the one that is closest in the same row.
    pub fn key_at(&self, x: f32, y: f32) -> char {
        let (letters, indent) = self.rows[(y / HEIGHT).clamp(0.0, 2.0) as usize];
        let column = (x / self.key_width - indent).clamp(0.0, letters.chars().count() as f32 - 1.0);
        letters.chars().nth(column as usize).unwrap()
    }

    /// The letters right above the space bar.
    pub fn lowest(&self) -> &str {
        self.rows[2].0
    }

    /// Taps in the middle of each key of `text`.
    pub fn taps(&self, text: &str) -> Vec<Touch> {
        let tap = |(index, typed): (usize, char)| {
            let (x, y) = self.center(typed);
            Touch { x, y, time_ms: index as i64 * 150, typed }
        };
        text.chars().enumerate().map(tap).collect()
    }
}

/// One language, or several at once.
pub trait Speller {
    fn suggest(&self, touches: &[Touch], before: &str) -> Suggestions;
    fn revise(&self, words: &[Finished], before: &str, ends: bool) -> Vec<Option<String>>;
    fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before: &str) -> Option<String>;
}

impl Speller for Engine {
    fn suggest(&self, touches: &[Touch], before: &str) -> Suggestions {
        self.suggest(touches, before, 3)
    }

    fn revise(&self, words: &[Finished], before: &str, ends: bool) -> Vec<Option<String>> {
        self.revise(words, before, ends)
    }

    fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before: &str) -> Option<String> {
        self.rejoin(first, space, second, before)
    }
}

impl Speller for Languages<'_> {
    fn suggest(&self, touches: &[Touch], before: &str) -> Suggestions {
        self.suggest(touches, before, 3)
    }

    fn revise(&self, words: &[Finished], before: &str, ends: bool) -> Vec<Option<String>> {
        self.revise(words, before, ends)
    }

    fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before: &str) -> Option<String> {
        self.rejoin(first, space, second, before)
    }
}

pub const PACKS: [&str; 5] = ["gaming", "twitch", "internet", "anime", "tech"];

/// A tap in the middle of the space bar.
pub const SPACE: Touch = Touch { x: 5.0 * WIDTH, y: 3.5 * HEIGHT, time_ms: 0, typed: ' ' };

/// The middle of the row of digits, which is a bit lower than the others.
pub const DIGITS: f32 = -0.4 * HEIGHT;

/// How many words before the cursor the app has judged again.
const REVISED: usize = 4;

/// A text field with the words that were typed into it, and what the engine made of them. Works like the app.
#[derive(Default)]
pub struct Field {
    /// The text before the first word.
    pub start: String,
    pub words: Vec<Written>,
}

pub struct Written {
    /// Empty if the word can't change any more.
    pub touches: Vec<Touch>,
    /// Empty if the word was joined with the one before it.
    pub shown: String,
}

impl Field {
    /// The text before the word with this index.
    pub fn before(&self, index: usize) -> String {
        self.words[..index]
            .iter()
            .filter(|word| !word.shown.is_empty())
            .fold(self.start.clone(), |text, word| text + &word.shown + " ")
    }

    pub fn text(&self) -> String {
        self.before(self.words.len()).trim_end().to_owned()
    }

    /// Finishes a word with a space. Returns the earlier words that this changed: their index and what they were.
    pub fn finish(&mut self, engine: &impl Speller, touches: Vec<Touch>) -> Vec<(usize, String)> {
        self.finish_after(engine, &SPACE, touches)
    }

    /// The same, where `space` is the tap on the space bar before the word.
    pub fn finish_after(&mut self, engine: &impl Speller, space: &Touch, touches: Vec<Touch>) -> Vec<(usize, String)> {
        if let Some(index) = self.words.len().checked_sub(1)
            && let Some(joined) = engine.rejoin(&self.words[index].touches, space, &touches, &self.before(index))
        {
            let (first, second) = joined.split_once(' ').unwrap_or((&joined, ""));
            let old = std::mem::replace(&mut self.words[index].shown, first.to_owned());
            self.words[index].touches.clear();
            self.words.push(Written { touches: Vec::new(), shown: second.to_owned() });
            let mut changes = vec![(index, old)];
            changes.extend(self.revise(engine, false));
            return changes;
        }
        let typed = touches.iter().map(|touch| touch.typed).collect();
        let shown = engine.suggest(&touches, &self.before(self.words.len())).correction.unwrap_or(typed);
        self.words.push(Written { touches, shown });
        self.revise(engine, false)
    }

    /// Ends the sentence after the last word, as a full stop does. Returns the words that this changed.
    pub fn end(&mut self, engine: &impl Speller) -> Vec<(usize, String)> {
        self.revise(engine, true)
    }

    fn revise(&mut self, engine: &impl Speller, ends: bool) -> Vec<(usize, String)> {
        let first = self.words.len().saturating_sub(REVISED);
        let finished: Vec<Finished> = self.words[first..]
            .iter()
            .map(|word| {
                let input = if word.touches.is_empty() { Input::Decided } else { Input::Taps(&word.touches) };
                Finished { input, shown: &word.shown }
            })
            .collect();
        let revised = engine.revise(&finished, &self.before(first), ends);
        let changes = revised.into_iter().enumerate().filter_map(|(index, change)| Some((first + index, change?)));
        changes.map(|(index, change)| (index, std::mem::replace(&mut self.words[index].shown, change))).collect()
    }
}

/// Types `text` into an empty field and returns what is there in the end.
pub fn write(language: &Language, engine: &impl Speller, text: &str) -> String {
    type_words(language, engine, text).text()
}

/// The same, when a full stop ends the sentence. The full stop is left out of what is returned.
pub fn write_sentence(language: &Language, engine: &impl Speller, text: &str) -> String {
    let mut field = type_words(language, engine, text);
    field.end(engine);
    field.text()
}

fn type_words(language: &Language, engine: &impl Speller, text: &str) -> Field {
    let mut field = Field::default();
    for word in text.split(' ') {
        field.finish(engine, language.taps(word));
    }
    field
}

/// A line of recorded glides: what was glided, the text before it, and the path in keys.
pub fn read_recording(line: &str) -> (&str, &str, Vec<Point>) {
    let fields: Vec<&str> = line.split('\t').collect();
    let &[glided, before, path] = &fields[..] else { panic!("not a glide: {line}") };
    let point = |point: &str| {
        let numbers: Vec<f32> = point.split(',').map(|number| number.parse().unwrap()).collect();
        Point { x: numbers[0], y: numbers[1], time_ms: numbers[2] as i64 }
    };
    (glided, before, path.split(' ').map(point).collect())
}
