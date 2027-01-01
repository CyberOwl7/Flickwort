// SPDX-License-Identifier: GPL-3.0-only
//! Counts how many questions get their question mark, and how many other sentences get one by mistake.
//!
//! `FLICKWORT_MARKED` can name files, separated by ":", with one sentence and its mark per line.
//!
//! ```text
//! FLICKWORT_MARKED=chat.txt cargo test --release --test marks -- --nocapture
//! ```

use std::collections::HashSet;
use std::time::Instant;

use flickwort_engine::Marks;

/// The network for a language. English and German share one.
fn marks_for(language: &str) -> Marks {
    let data: &[u8] = match language {
        "Spanish" => include_bytes!("../../../app/src/main/assets/marks_es.bin"),
        "Russian" => include_bytes!("../../../app/src/main/assets/marks_ru.bin"),
        "Afrikaans" => include_bytes!("../../../app/src/main/assets/marks_af.bin"),
        _ => include_bytes!("../../../app/src/main/assets/marks.bin"),
    };
    Marks::read(data.to_vec()).expect("the file fits this version")
}

fn marks() -> Marks {
    marks_for("English")
}

/// Returns how many percent of the questions were found, and of the other sentences were taken for one.
fn measure(marks: &Marks, name: &str, sentences: &[(&str, bool)]) -> (f32, f32) {
    let (mut counts, mut found) = ([0, 0], [0, 0]);
    let start = Instant::now();
    for &(sentence, is_question) in sentences {
        let guess = marks.is_question(sentence);
        counts[usize::from(is_question)] += 1;
        found[usize::from(is_question)] += usize::from(guess);
        if guess != is_question && sentences.len() < 1000 {
            println!("  {}: {sentence} ({:.2})", if guess { "wrong" } else { "missed" }, marks.likelihood(sentence));
        }
    }
    let time = start.elapsed().as_secs_f64() * 1e6 / sentences.len().max(1) as f64;
    let [wrong, right] = [0, 1].map(|kind| 100.0 * found[kind] as f32 / counts[kind].max(1) as f32);
    println!(
        "{name}: {right:.1}% of {} questions found, {wrong:.2}% of {} others changed, {time:.0} µs each",
        counts[1], counts[0]
    );
    (right, wrong)
}

#[test]
fn finds_the_questions_among_messages() {
    let questions: HashSet<&str> = include_str!("data/questions.txt").lines().collect();
    let mut found = 0;
    for (name, messages) in [
        ("English", include_str!("data/messages_en.txt")),
        ("German", include_str!("data/messages_de.txt")),
        ("mixed", include_str!("data/messages_mixed.txt")),
        ("Spanish", include_str!("data/messages_es.txt")),
        ("Russian", include_str!("data/messages_ru.txt")),
        ("Afrikaans", include_str!("data/messages_af.txt")),
    ] {
        let sentences: Vec<(&str, bool)> = messages.lines().map(|line| (line, questions.contains(line))).collect();
        found += sentences.iter().filter(|sentence| sentence.1).count();
        let (right, wrong) = measure(&marks_for(name), name, &sentences);
        assert!(right >= 70.0, "only {right:.1}% found in {name}");
        assert!(wrong <= 1.0, "{wrong:.1}% changed in {name}");
    }
    assert_eq!(found, questions.len(), "all questions are among the messages");
}

#[test]
fn finds_the_questions_in_other_texts() {
    let Ok(files) = std::env::var("FLICKWORT_MARKED") else { return };
    for file in files.split(':') {
        let languages = [("_es", "Spanish"), ("_ru", "Russian"), ("_af", "Afrikaans")];
        let language = languages.into_iter().find(|(end, _)| file.contains(end));
        let marks = marks_for(language.map_or("English", |language| language.1));
        let text = std::fs::read_to_string(file).expect("the file is readable");
        let sentences: Vec<(&str, bool)> =
            text.lines().map(|line| (line.trim_end_matches(['.', '!', '?']), line.ends_with('?'))).collect();
        measure(&marks, file, &sentences);
    }
}

#[test]
fn reads_only_the_last_sentence() {
    let marks = marks();
    for text in ["Hello how are you", "I'm fine. How are you", "ok\nwhat time is it", "Hallo wie geht es dir"] {
        assert!(marks.is_question(text), "{text}");
    }
    for text in ["", " ", "How are you? I'm fine", "what time is it\nok", "Wie geht es dir? Mir geht es gut"] {
        assert!(!marks.is_question(text), "{text}");
    }
}
