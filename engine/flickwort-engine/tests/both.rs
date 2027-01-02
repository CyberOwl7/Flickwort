// SPDX-License-Identifier: GPL-3.0-only
//! Types English, German, and a mix of both, while both languages are on and without saying which one is next.
//!
//! What comes out is compared with an engine that was told the right language. To see the numbers and every mistake:
//!
//! ```text
//! FLICKWORT_SHOW=1 cargo test --release --test both -- --nocapture
//! ```

mod keyboard;
mod random;
mod typist;

use std::cell::Cell;
use std::sync::LazyLock;
use std::time::Instant;

use flickwort_engine::{Capitals, Engine, Finished, Languages, Suggestions, Touch, text};
use keyboard::{ENGLISH, Field, GERMAN, Language, Speller, write};
use random::Random;
use typist::{NORMAL, Typist, type_word};

/// Like most people: some capitals are missing, and all spelling is right.
const TYPIST: Typist = Typist { misspells: 0.0, ..NORMAL };

/// Messages in German with English words in between, and the other way around.
const MIXED: &str = include_str!("data/messages_mixed.txt");

#[derive(Default)]
struct Score {
    words: usize,
    typos: usize,
    /// Typos that were put right, and right words that were changed.
    fixed: usize,
    broken: usize,
}

impl Score {
    fn fixed_share(&self) -> f32 {
        self.fixed as f32 / self.typos.max(1) as f32
    }
}

/// Listens to both languages until the text is certainly in one of them, and only to that one from then on, as the
/// keyboard does unless the user wants to mix them. Every message starts anew.
struct Locking<'a> {
    engines: [&'a Engine; 2],
    now: Cell<Option<usize>>,
}

impl<'a> Locking<'a> {
    fn new(engines: &'a [Engine; 2]) -> Self {
        Locking { engines: [&engines[0], &engines[1]], now: Cell::new(None) }
    }

    fn current(&self) -> Languages<'a> {
        self.now.get().map_or_else(|| Languages::new(&self.engines), |index| Languages::new(&[self.engines[index]]))
    }
}

impl Speller for Locking<'_> {
    fn suggest(&self, touches: &[Touch], before: &str) -> Suggestions {
        let now = self.now.get().filter(|_| !before.is_empty());
        self.now.set(now.or_else(|| Languages::new(&self.engines).settled(before)));
        self.current().suggest(touches, before, 3)
    }

    fn revise(&self, words: &[Finished], before: &str, ends: bool) -> Vec<Option<String>> {
        self.current().revise(words, before, ends)
    }

    fn rejoin(&self, first: &[Touch], space: &Touch, second: &[Touch], before: &str) -> Option<String> {
        self.current().rejoin(first, space, second, before)
    }
}

/// Types all `messages`, short collections several times, on the keys of `keys`. Capitals don't count.
fn replay(name: &str, messages: &str, keys: &Language, speller: &impl Speller) -> Score {
    let shows = std::env::var("FLICKWORT_SHOW").is_ok();
    let mut random = Random(3);
    let mut score = Score::default();
    let rounds = 1 + 100 / messages.lines().count();
    for message in std::iter::repeat_n(messages, rounds).flat_map(str::lines) {
        let aim = (TYPIST.aim * random.normal(), TYPIST.aim * random.normal());
        let mut field = Field::default();
        let words: Vec<&str> = message.split_whitespace().collect();
        let mut typed = Vec::new();
        for (index, word) in words.iter().enumerate() {
            let touches = type_word(keys, &mut random, &TYPIST, &reachable(word, keys), aim, index == 0);
            typed.push(touches.iter().map(|touch| touch.typed).collect::<String>());
            field.finish(speller, touches);
        }
        for ((word, typed), shown) in words.iter().zip(&typed).zip(&field.words) {
            let is_right = |text: &str| text::key(text) == text::key(word);
            score.words += 1;
            score.typos += usize::from(!is_right(typed));
            score.fixed += usize::from(!is_right(typed) && is_right(&shown.shown));
            score.broken += usize::from(is_right(typed) && !is_right(&shown.shown));
            if shows && !is_right(&shown.shown) {
                let what = if is_right(typed) { "broken" } else { "missed" };
                println!("  {what}: {} [{typed} -> {}] for {word}", field.text(), shown.shown);
            }
        }
    }
    println!(
        "{name:55} {} words, {:.1}% typos, {:.1}% of them fixed, {} right words broken",
        score.words,
        100.0 * score.typos as f32 / score.words as f32,
        100.0 * score.fixed_share(),
        score.broken,
    );
    score
}

/// What people type for `word` on keys that lack some of its letters.
fn reachable(word: &str, keys: &Language) -> String {
    let plain = |letter: char| match letter {
        'ä' => "a",
        'ö' => "o",
        'ü' => "u",
        'ß' => "ss",
        'Ä' => "A",
        'Ö' => "O",
        'Ü' => "U",
        _ => "",
    };
    let mut result = String::new();
    for letter in word.chars() {
        if keys.center(letter).0 < 0.0 && !plain(letter).is_empty() {
            result += plain(letter);
        } else {
            result.push(letter);
        }
    }
    result
}

fn messages(name: &str, default: &str) -> String {
    let path = std::env::var(format!("FLICKWORT_{name}_MESSAGES")).ok();
    path.map_or(default.to_owned(), |path| std::fs::read_to_string(path).expect("the file is readable"))
}

/// Types on the keys of one language, which is also the one to expect at first.
fn finds_the_language(keys: &Language, other: &Language) {
    let engines = [keys.engine(), other.engine_on(keys)];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    for (language, index) in [(keys, 0), (other, 1)] {
        let messages = messages(&language.name.to_uppercase(), language.messages);
        let name = |mode: &str| format!("{} on {} keys, {mode}", language.name, keys.name);
        let told = replay(&name("told"), &messages, keys, &engines[index]);
        let score = replay(&name("both"), &messages, keys, &both);
        let locking = replay(&name("locking"), &messages, keys, &Locking::new(&engines));
        assert!(locking.fixed_share() >= score.fixed_share() - 0.01 && locking.broken <= score.broken, "why lock?");
        assert!(score.fixed_share() >= told.fixed_share() - 0.04, "fixes too little");
        assert!(score.broken <= told.broken + score.words / 300, "breaks too much");
    }
    let mixed = messages("MIXED", MIXED);
    let name = |mode: &str| format!("Mixed on {} keys, {mode}", keys.name);
    let one = replay(&name(&format!("told {}", keys.name)), &mixed, keys, &engines[0]);
    let two = replay(&name(&format!("told {}", other.name)), &mixed, keys, &engines[1]);
    let score = replay(&name("both"), &mixed, keys, &both);
    // who mixes languages all the time should turn that on
    let locking = replay(&name("locking"), &mixed, keys, &Locking::new(&engines));
    assert!(locking.broken <= locking.words / 50, "breaks too much of what is in the other language");
    assert!(score.fixed_share() >= one.fixed_share().max(two.fixed_share()) + 0.2, "why listen to both?");
    assert!(score.broken <= score.words / 100, "breaks too much");
}

/// Types `text` and returns what is there in the end, with the keys and the language to expect of `keys`.
fn result(text: &str, keys: &Language) -> String {
    static ENGINES: LazyLock<[[Engine; 2]; 2]> = LazyLock::new(|| {
        [[ENGLISH.engine(), GERMAN.engine_on(&ENGLISH)], [GERMAN.engine(), ENGLISH.engine_on(&GERMAN)]]
    });
    let [first, second] = &ENGINES[usize::from(keys.name == GERMAN.name)];
    write(keys, &Languages::new(&[first, second]), text)
}

#[test]
fn leaves_right_words_of_both_languages_alone() {
    for text in [
        "I have a Meeting with the Hausmeister",
        "wir haben morgen ein Meeting about the project",
        "that is typisch and you know it",
        "ich will the same thing",
        "he said also gut and left",
        "die Band war gut",
        "I want to die in my bed",
    ] {
        assert_eq!(result(text, &ENGLISH), text);
        assert_eq!(result(text, &GERMAN), text);
    }
}

#[test]
fn fixes_typos_in_the_language_of_the_sentence() {
    for (typed, right) in [
        ("we will meet tomorriw", "we will meet tomorrow"),
        ("wir treffen uns morgrn", "wir treffen uns morgen"),
        ("ich hab dir den Link geschickt becuase you asked", "ich hab dir den Link geschickt because you asked"),
        ("can you bring the Schlüsswl please", "can you bring the Schlüssel please"),
        // "god" is a word in the German list too
        ("he did a god job", "he did a good job"),
        ("und i think so", "und I think so"),
    ] {
        assert_eq!(result(typed, &GERMAN), right);
        if !typed.contains('ü') {
            assert_eq!(result(typed, &ENGLISH), right);
        }
    }
    // these keys have no umlauts, so both "schon" and "schön" are typed the same way
    assert_eq!(result("ich habe das schon fur dich gemacht", &ENGLISH), "ich habe das schon für dich gemacht");
    assert_eq!(result("das ist schon fur dich", &ENGLISH), "das ist schön für dich");
}

#[test]
fn tells_a_missing_apostrophe_from_a_german_word() {
    for (typed, right) in [
        ("Im so tired today", "I'm so tired today"),
        ("I think im going home", "I think I'm going home"),
        ("wir treffen uns im office", "wir treffen uns im office"),
        ("Im Home Office war es gut", "Im Home Office war es gut"),
        ("das war im stream gestern", "das war im stream gestern"),
    ] {
        assert_eq!(result(typed, &GERMAN), right);
    }
}

#[test]
fn names_that_one_list_has_only_from_texts_get_their_capital() {
    let text = "ich habe gestern sarah getroffen und mit chris und mike geredet";
    let right = "ich habe gestern Sarah getroffen und mit Chris und Mike geredet";
    for keys in [&ENGLISH, &GERMAN] {
        assert_eq!(result(text, keys), right);
        assert_eq!(result(right, keys), right);
        assert_eq!(result("mein iphone ist kaputt", keys), "mein iPhone ist kaputt");
        // a noun in German, so that says nothing about English, and a word that only looks like the name "Ned"
        assert_eq!(result("i want a chipset for it", keys), "I want a chipset for it");
        assert_eq!(result("das war ned so gut", keys), "das war ned so gut");
    }
    let engines = [GERMAN.engine(), ENGLISH.engine_on(&GERMAN)];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    assert_eq!(both.suggest(&GERMAN.taps("sar"), "ich habe gestern ", 3).words[0], "Sarah");
}

#[test]
fn types_what_the_smoke_test_expects() {
    assert_eq!(result("Wir treffen uns morgrn after wrok", &ENGLISH), "Wir treffen uns morgen after work");
    assert_eq!(result("Hey zu süß", &GERMAN), "Hey zu süß");
    let text = "Wir essen das essen ich hoffe das er kommt";
    assert_eq!(result(text, &GERMAN), "Wir essen das Essen ich hoffe dass er kommt");
    let engines = [GERMAN.engine(), ENGLISH.engine_on(&GERMAN)];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    assert_eq!(both.suggest(&GERMAN.taps("deutschla"), "Hey zu süß ", 3).words[0], "Deutschland");
}

#[test]
fn knows_the_words_of_both() {
    let engines = [ENGLISH.engine(), GERMAN.engine()];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    assert!(both.knows("tomorrow") && both.knows("übermorgen") && !both.knows("tomorrgen"));
    assert!(both.is_slip("tomorow", "see you ") && both.is_slip("warscheinlich", "sehr "));
    assert!(!both.is_slip("Dönerteller", "ein "));
    assert_eq!(both.suggest(&[], "", 3).words.len(), 0);
    assert!(both.revise(&[], "", true).is_empty());
    assert!(both.glide(&[], Capitals::None, "", 3).is_empty());
}

#[test]
fn settles_on_a_language_when_it_is_certain() {
    let engines = [ENGLISH.engine(), GERMAN.engine()];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    assert_eq!(both.settled(""), None);
    assert_eq!(both.settled("wir treffen"), None); // two words could be a quote or a name
    assert_eq!(both.settled("wir treffen uns morgen"), Some(1));
    assert_eq!(both.settled("see you tomorrow at the station"), Some(0));
    assert_eq!(both.settled("larry ewing ist"), None);
    assert_eq!(both.settled("sorry ich war gerade noch im Gym und komme gleich"), Some(1));
    for (index, messages) in [ENGLISH.messages, GERMAN.messages].into_iter().enumerate() {
        for message in messages.lines() {
            let ends = message.match_indices(' ').map(|(end, _)| end).chain([message.len()]);
            let first = ends.map(|end| &message[..end]).find_map(|text| Some((text, both.settled(text)?)));
            assert!(first.is_none_or(|(_, found)| found == index), "{first:?}");
        }
    }
}

#[test]
fn settles_sooner_on_a_language_that_the_user_prefers() {
    let mut engines = [ENGLISH.engine(), GERMAN.engine()];
    let settled = |engines: &[Engine; 2], text: &str| Languages::new(&[&engines[0], &engines[1]]).settled(text);
    assert_eq!((settled(&engines, "wir treffen"), settled(&engines, "see you")), (None, None));
    engines[0].set_rank(1);
    assert_eq!((settled(&engines, "wir treffen"), settled(&engines, "see you")), (Some(1), None));
    assert_eq!(settled(&engines, "see you tomorrow at the station"), Some(0));
    assert_eq!(settled(&engines, "wir"), None); // one word is never enough
    engines[0].set_rank(0);
    engines[1].set_rank(1);
    assert_eq!((settled(&engines, "wir treffen"), settled(&engines, "see you")), (None, Some(0)));
    assert_eq!(settled(&engines, "wir treffen uns morgen um acht am Bahnhof"), Some(1));
}

#[test]
fn chooses_words_of_the_language_that_the_user_prefers() {
    let mut engines = [ENGLISH.engine(), GERMAN.engine_on(&ENGLISH)];
    let next = |engines: &[Engine; 2]| Languages::new(&[&engines[0], &engines[1]]).next("", Capitals::None, 3);
    let of = |engine: &Engine, words: &[String]| words.iter().filter(|word| engine.knows(word)).count();
    engines[0].set_rank(1);
    let german = next(&engines);
    assert_eq!(of(&engines[1], &german), 3, "{german:?}");
    engines[0].set_rank(0);
    engines[1].set_rank(1);
    let english = next(&engines);
    assert_eq!(of(&engines[0], &english), 3, "{english:?}");
    assert_ne!(german, english);
    // what the text says is stronger
    let both = Languages::new(&[&engines[0], &engines[1]]);
    assert_eq!(both.suggest(&ENGLISH.taps("schul"), "wir fahren morgen zur ", 3).words[0], "Schule");
}

#[test]
fn answers_in_time() {
    let engines = [GERMAN.engine(), ENGLISH.engine_on(&GERMAN)];
    let both = Languages::new(&[&engines[0], &engines[1]]);
    let mut times = Vec::new();
    for message in MIXED.lines() {
        for (index, _) in message.char_indices().filter(|(_, letter)| letter.is_alphabetic()) {
            let start = message[..index].rfind(' ').map_or(0, |space| space + 1);
            let before = Instant::now();
            both.suggest(&GERMAN.taps(&message[start..index]), &message[..start], 3);
            times.push(before.elapsed());
        }
    }
    times.sort();
    println!("both: {:.1?} median, {:.1?} for the slowest 5%", times[times.len() / 2], times[times.len() * 95 / 100]);
    assert!(times[times.len() * 95 / 100].as_millis() < 50);
}

#[test]
fn finds_the_language_on_english_keys() {
    finds_the_language(&ENGLISH, &GERMAN);
}

#[test]
fn finds_the_language_on_german_keys() {
    finds_the_language(&GERMAN, &ENGLISH);
}
