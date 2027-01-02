// SPDX-License-Identifier: GPL-3.0-only
//! Types sentences without their commas, and counts how many come back and how many are added where none belongs.
//!
//! `FLICKWORT_COMMAS` can name files, separated by ":", with one sentence per line that has all its commas.
//!
//! ```text
//! FLICKWORT_COMMAS=sentences.txt cargo test --release --test commas -- --nocapture
//! ```

use std::collections::HashSet;

use flickwort_engine::Commas;

/// How many percent of the commas in the German and Russian messages must be found, where the rules are clear. Most
/// others are between two sentences, which is up to the writer.
const FEWEST_FOUND: usize = 50;

/// The network for a language. English and German share one.
fn commas_for(language: &str) -> Commas {
    let data: &[u8] = match language {
        "Spanish" => include_bytes!("../../../app/src/main/assets/commas_es.bin"),
        "Russian" => include_bytes!("../../../app/src/main/assets/commas_ru.bin"),
        "Afrikaans" => include_bytes!("../../../app/src/main/assets/commas_af.bin"),
        _ => include_bytes!("../../../app/src/main/assets/commas.bin"),
    };
    Commas::read(data.to_vec()).expect("the file fits this version")
}

fn commas() -> Commas {
    commas_for("English")
}

/// Types `sentence` word by word, and puts in the commas that are found after each word.
fn typed(commas: &Commas, sentence: &str) -> String {
    let mut text = String::new();
    for word in sentence.split(' ') {
        if !text.is_empty() {
            text.push(' ');
        }
        text.push_str(word);
        for place in commas.missing(&text).into_iter().rev() {
            text.insert(place, ',');
        }
    }
    text
}

/// The words of `sentence` that have a comma behind them, by their number.
fn places(sentence: &str) -> HashSet<usize> {
    sentence.split(' ').enumerate().filter(|(_, word)| word.ends_with(',')).map(|(index, _)| index).collect()
}

/// Returns how many commas were found, how many there are, and how many were added elsewhere.
fn measure<'a>(commas: &Commas, name: &str, sentences: impl Iterator<Item = &'a str>, prints: bool) -> [usize; 3] {
    let (mut count, mut counts) = (0, [0; 3]);
    for sentence in sentences {
        let result = typed(commas, &sentence.replace(',', ""));
        let (expected, found) = (places(sentence), places(&result));
        let wrong = found.difference(&expected).count();
        if prints && wrong > 0 {
            println!("  wrong: {result}");
        } else if prints && found != expected {
            println!("  missed: {result}");
        }
        count += 1;
        counts[0] += found.len() - wrong;
        counts[1] += expected.len();
        counts[2] += wrong;
    }
    println!("{name}: {} of {} commas in {count} sentences found, {} added elsewhere", counts[0], counts[1], counts[2]);
    counts
}

#[test]
fn finds_the_missing_commas_in_messages() {
    let with_commas = include_str!("data/commas.txt");
    let known: HashSet<String> = with_commas.lines().map(|line| line.replace(',', "")).collect();
    let mut found = [0; 3];
    for (name, messages) in [
        ("English", include_str!("data/messages_en.txt")),
        ("German", include_str!("data/messages_de.txt")),
        ("mixed", include_str!("data/messages_mixed.txt")),
        ("Spanish", include_str!("data/messages_es.txt")),
        ("Russian", include_str!("data/messages_ru.txt")),
        ("Afrikaans", include_str!("data/messages_af.txt")),
    ] {
        let right = messages.lines().filter(|line| !known.contains(*line));
        let all = right.chain(with_commas.lines().filter(|line| messages.lines().any(|m| m == line.replace(',', ""))));
        let counts = measure(&commas_for(name), name, all, true);
        (0..3).for_each(|index| found[index] += counts[index]);
        let [right, all, _] = counts;
        assert!(
            !["German", "Russian"].contains(&name) || right * 100 >= all * FEWEST_FOUND,
            "only {right} of {all} found"
        );
    }
    assert_eq!(found[1], with_commas.matches(',').count(), "all commas are in the messages");
    assert_eq!(found[2], 0, "{} added where none belongs", found[2]);
}

#[test]
fn finds_the_missing_commas_in_other_texts() {
    let Ok(files) = std::env::var("FLICKWORT_COMMAS") else { return };
    for file in files.split(':') {
        let languages = [("_es", "Spanish"), ("_ru", "Russian"), ("_af", "Afrikaans")];
        let language = languages.into_iter().find(|(end, _)| file.contains(end));
        let commas = commas_for(language.map_or("English", |language| language.1));
        let text = std::fs::read_to_string(file).expect("the file is readable");
        measure(&commas, file, text.lines(), text.lines().count() < 1000);
    }
}

#[test]
fn adds_commas_only_between_words_of_the_last_sentence() {
    let commas = commas();
    assert_eq!(commas.missing("Ich glaube dass"), [10]);
    assert_eq!(commas.missing("Schön. Ich glaube dass"), [18]);
    for text in [
        "",
        " ",
        "dass",
        "Ich glaube, dass",
        "Ich glaube  dass",
        "Ich glaube. dass",
        "Ich glaube \"dass",
        "Ich glaube\ndass",
    ] {
        assert_eq!(commas.missing(text), [], "{text}");
    }
}
