// SPDX-License-Identifier: GPL-3.0-only
//! Types English on a standard layout with the words and the context that ship in the app.

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Finished, Input, Languages, Touch};
use keyboard::{ENGLISH, Field, WIDTH, Written};

fn taps(text: &str) -> Vec<Touch> {
    ENGLISH.taps(text)
}

static ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());

fn suggest(text: &str) -> Vec<String> {
    ENGINE.suggest(&taps(text), "", 3).words
}

/// What becomes of the last word of `text`.
fn correct(text: &str) -> String {
    let start = text.rfind(' ').map_or(0, |space| space + 1);
    let (before, word) = text.split_at(start);
    ENGINE.suggest(&taps(word), before, 3).correction.unwrap_or(word.to_owned())
}

/// What becomes of the last word but one of `text`, once the last one is there.
fn reconsider(text: &str) -> String {
    let (start, after) = text.rsplit_once(' ').unwrap();
    let (before, word) = start.split_at(start.rfind(' ').map_or(0, |space| space + 1));
    let mut field = Field { start: before.to_owned(), words: Vec::new() };
    field.words.push(Written { touches: taps(word), shown: word.to_owned() });
    field.finish(&*ENGINE, taps(after));
    field.words.swap_remove(0).shown
}

/// What becomes of a whole text.
fn write(text: &str) -> String {
    keyboard::write(&ENGLISH, &*ENGINE, text)
}

/// What becomes of a whole sentence, once a full stop ends it.
fn write_sentence(text: &str) -> String {
    keyboard::write_sentence(&ENGLISH, &*ENGINE, text)
}

#[test]
fn leaves_right_words_alone() {
    for word in ["the", "hello", "keyboard", "tomorrow", "you", "of", "a", "were", "well", "don't", "I'm"] {
        assert_eq!(ENGINE.suggest(&taps(word), "and ", 3).correction, None, "{word}");
    }
    for text in
        ["I like tea", "Is that a tow", "He was form", "Wear a hat", "We ate at the bar", "to sue", "on the sue"]
    {
        assert_eq!(correct(text), text.rsplit(' ').next().unwrap(), "{text}");
    }
}

#[test]
fn corrects_what_is_certain() {
    let texts = [
        ("I saw teh", "the"),
        ("Just say hwllo", "hello"),
        ("See you tomoreow", "tomorrow"),
        ("I will definately", "definitely"),
        ("It was becuase", "because"),
        ("I dont", "don't"),
        ("and i", "I"),
        ("on monday", "Monday"),
        ("Teh", "The"),
        ("we live inthe", "in the"),
    ];
    for (text, right) in texts {
        assert_eq!(correct(text), right, "{text}");
    }
}

#[test]
fn adds_apostrophes_to_words_that_exist_without_them() {
    for (text, right) in [
        ("Hes", "He's"),
        ("But hes", "he's"),
        ("Shes", "She's"),
        ("I know whats", "what's"),
        ("I cant", "can't"),
        ("Cant", "Can't"),
    ] {
        assert_eq!(correct(text), right, "{text}");
    }
    for (text, right) in [
        ("Hes stealing our brainpower for himself", "He's stealing our brainpower for himself"),
        ("Whats going on", "What's going on"),
        ("Wheres the dog", "Where's the dog"),
        ("yes hows it going", "yes how's it going"),
        ("Cant wait for it", "Can't wait for it"),
    ] {
        assert_eq!(write(text), right);
    }
}

#[test]
fn leaves_names_codes_and_unusual_capitals_alone() {
    for text in
        ["this is Ngozi", "with Eilidh", "my iPhnoe", "the b2b", "a1b2", "use SQLite", "so x", "qqqqqqq", "brb", "lol"]
    {
        assert_eq!(correct(text), text.rsplit(' ').next().unwrap(), "{text}");
    }
}

#[test]
fn the_sentence_decides_between_words() {
    // the same taps, right between two keys
    let mut touches = taps("fot");
    touches[2].x = (ENGLISH.center('t').0 + ENGLISH.center('r').0) / 2.0 + 0.02 * WIDTH;
    assert_eq!(ENGINE.suggest(&touches, "This is ", 3).words[0], "for");
    assert_eq!(ENGINE.suggest(&taps("got"), "I ", 3).correction, None);
}

#[test]
fn the_next_word_settles_the_one_before() {
    assert_eq!(reconsider("I will see you their soon"), "there");
    assert_eq!(reconsider("I hope your going"), "you're");
    assert_eq!(reconsider("He is taller then me"), "than");
    assert_eq!(reconsider("I like your house"), "your");
    assert_eq!(correct("The cat and its"), "its");
    assert_eq!(reconsider("The cat and its owner"), "its");
    assert_eq!(reconsider("They sold their house"), "their");
    assert_eq!(reconsider("It is over there now"), "there");
}

#[test]
fn later_words_change_earlier_ones() {
    let slips = [
        ("He did a god job", "He did a good job"),
        ("He did a god job today", "He did a good job today"),
        ("I want to go hone now", "I want to go home now"),
        ("This is the bets way", "This is the best way"),
        ("Let me now when you arrive", "Let me know when you arrive"),
        ("He have a new car", "He has a new car"),
        ("I has a question", "I have a question"),
        ("It was an long day", "It was a long day"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
        assert_eq!(write(right), right);
    }
}

/// Words further away than the two before and after count too.
#[test]
fn the_whole_sentence_counts() {
    let slips = [
        ("Can you send me the file form yesterday", "Can you send me the file from yesterday"),
        ("Thanks for you help", "Thanks for your help"),
        ("I hope you have a grate day", "I hope you have a great day"),
        ("I think we should meat tomorrow", "I think we should meet tomorrow"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), right);
        assert_eq!(write(right), right);
    }
}

#[test]
fn the_end_of_a_sentence_settles_its_last_word() {
    let slips = [
        ("I'm going to bed know", "I'm going to bed now"),
        ("Can you call me when you get hone", "Can you call me when you get home"),
        ("I was thinking we could go to the beech", "I was thinking we could go to the beach"),
    ];
    for (typed, right) in slips {
        assert_eq!(write(typed), typed, "more could follow");
        assert_eq!(write_sentence(typed), right);
        assert_eq!(write_sentence(right), right);
    }
    for text in ["I can't wait to see you", "The meeting has been moved to Monday", "Is it okay if I bring a friend"] {
        assert_eq!(write_sentence(text), text);
    }
}

#[test]
fn leaves_right_sentences_alone() {
    for text in [
        "He believes in God and prays",
        "The dog and the cat",
        "I was there for a week",
        "Yea that is fine",
        "Yes and she is friendly too",
        "I have to go now",
        "That is a bit too much",
        "We met at a bar near the sea",
    ] {
        assert_eq!(write(text), text);
    }
}

#[test]
fn never_revises_what_the_user_has_decided() {
    let (god, job) = (taps("god"), taps("job"));
    let revise = |input| {
        ENGINE.revise(
            &[Finished { input, shown: "god" }, Finished { input: Input::Taps(&job), shown: "job" }],
            "He did a ",
            false,
        )
    };
    assert_eq!(revise(Input::Taps(&god)), [Some("good".to_owned()), None]);
    assert_eq!(revise(Input::Decided), [None, None]);
}

#[test]
fn types_what_the_smoke_test_expects() {
    assert_eq!(correct("I see teh"), "the");
    // a real word stays until more of the sentence is there
    assert_eq!(correct("I see teh teh see you their"), "their");
    assert_eq!(reconsider("I see teh teh see you their went"), "there");
    assert_eq!(correct("I see teh teh see you there went too"), "too");
    assert_eq!(reconsider("I see teh teh see you there went too the"), "to");
}

#[test]
fn leaves_words_made_of_two_together() {
    for word in ["changelog", "watchstreak", "homelab", "gamepad", "voicechat", "gardenlamp", "streamchat"] {
        assert_eq!(correct(&format!("I looked at the {word}")), word);
    }
    // the strip has the other way to write it
    assert!(suggest("voicechat").contains(&"voice chat".to_owned()));
    for (typed, right) in [("nextweek", "next week"), ("goodmorning", "good morning"), ("andthen", "and then")] {
        assert_eq!(correct(typed), right);
    }
}

#[test]
fn completes_words() {
    assert_eq!(suggest("tomorr")[0], "tomorrow");
    assert!(suggest("keyb").contains(&"keyboard".to_owned()));
}

#[test]
fn does_not_offer_what_is_already_typed() {
    for word in ["the", "hello", "Monday"] {
        assert!(!suggest(word).contains(&word.to_owned()));
    }
}

#[test]
fn a_tap_near_the_edge_makes_the_neighbor_likelier() {
    // Both taps typed an "r", but the second one landed right beside the "t".
    let mut touches = taps("wair");
    touches[3].x = ENGLISH.center('r').0 + 0.45 * WIDTH;
    assert_eq!(ENGINE.suggest(&touches, "Please ", 3).correction.as_deref(), Some("wait"));
}

#[test]
fn follows_the_capitals_that_were_typed() {
    assert_eq!(suggest("Hwllo")[0], "Hello");
    assert_eq!(suggest("HWLLO")[0], "HELLO");
    assert_eq!(suggest("Im")[0], "I'm");
    assert_eq!(suggest("monday")[0], "Monday");
    // these have their capitals further on, also at the start of a sentence
    for (typed, right) in [("Iphone", "iPhone"), ("Ebay", "eBay"), ("iphone", "iPhone"), ("IPHONE", "IPHONE")] {
        assert_eq!(correct(typed), right);
    }
    assert_eq!(suggest("Iphon")[0], "iPhone");
}

#[test]
fn never_changes_a_learned_word() {
    let mut engine = ENGLISH.engine();
    let corrects = |engine: &Engine, word: &str| engine.suggest(&taps(word), "I saw ", 3).correction;
    assert_eq!(corrects(&engine, "teh").as_deref(), Some("the"));
    assert!(!engine.knows("teh"));
    engine.set_learned(["teh", "Eilidh", "i"]);
    assert!(engine.knows("teh"));
    assert_eq!(corrects(&engine, "teh"), None);
    assert_eq!(corrects(&engine, "Teh"), None);
    assert_eq!(corrects(&engine, "i"), None);
    assert_eq!(engine.suggest(&taps("eilid"), "I saw ", 3).words[0], "Eilidh");
    assert_eq!(corrects(&engine, "eilidh").as_deref(), Some("Eilidh"));
    engine.set_learned([]);
    assert_eq!(corrects(&engine, "teh").as_deref(), Some("the"));
}

#[test]
fn learns_words_that_are_only_known_from_texts() {
    let mut engine = ENGLISH.engine();
    let knows = |engine: &Engine, word: &str| Languages::new(&[engine]).knows(word);
    assert!(!knows(&engine, "Kirkman") && !knows(&engine, "Kirkman's"));
    assert!(engine.suggest(&taps("Kirkma"), "I saw ", 3).words.iter().all(|word| word != "Kirkman"));
    engine.set_learned(["Kirkman"]);
    assert!(knows(&engine, "Kirkman") && knows(&engine, "kirkman's"));
    assert_eq!(engine.suggest(&taps("Kirkma"), "I saw ", 3).words[0], "Kirkman");
    assert_eq!(engine.suggest(&taps("kirkman"), "I saw ", 3).correction.as_deref(), Some("Kirkman"));
    // slurs are known, so that nobody has to learn them, and are not offered even then
    assert!(knows(&engine, "tranny"));
}

#[test]
fn abbreviations_stay_unless_everything_is_in_capitals() {
    for text in ["we use JSON", "the SDK", "a CSV", "my RTX", "the JVM"] {
        assert_eq!(write(&format!("{text} for that")), format!("{text} for that"));
    }
    assert_eq!(write("WHAT IS TEH PROBLEM"), "WHAT IS THE PROBLEM");
    assert_eq!(write("TEH DOG IS HERE"), "THE DOG IS HERE");
    assert_eq!(write("I DONT KNOW"), "I DON'T KNOW");
}

#[test]
fn never_offers_a_hidden_word() {
    let mut engine = ENGLISH.engine();
    assert_eq!(engine.suggest(&taps("tomorro"), "see you ", 3).words[0], "tomorrow");
    engine.set_hidden(["Tomorrow"]);
    assert!(engine.suggest(&taps("tomorro"), "see you ", 3).words.iter().all(|word| word != "tomorrow"));
    assert!(engine.knows("tomorrow")); // it is still a right word
    assert_eq!(engine.suggest(&taps("tomorrow"), "see you ", 3).correction, None);
    engine.set_hidden([]);
    assert_eq!(engine.suggest(&taps("tomorro"), "see you ", 3).words[0], "tomorrow");

    // the user's own words are hidden like this while the phone is locked
    engine.set_learned(["Eilidh"]);
    engine.set_hidden(["Eilidh"]);
    for typed in ["eilid", "eilidj", "eili"] {
        let found = engine.suggest(&taps(typed), "I saw ", 3);
        assert!(found.words.iter().chain(&found.correction).all(|word| word != "Eilidh"), "{typed}");
    }
    assert_eq!(engine.suggest(&taps("Eilidh"), "I saw ", 3).correction, None);
}

#[test]
fn accents_that_were_picked_stay() {
    for name in ["René", "Zoë", "Siân", "Núria", "Tomáš", "Bjørn", "Łukasz"] {
        assert_eq!(correct(&format!("I met {name}")), name);
    }
    for word in ["café", "naïve", "crème"] {
        assert!(ENGINE.knows(word), "{word}");
        assert_eq!(correct(&format!("a {word}")), word);
    }
    assert_eq!(correct("in the cafe"), "cafe"); // many write it like that
    assert!(ENGINE.suggest(&taps("cafe"), "in the ", 3).words.contains(&"café".to_owned()));
    assert_eq!(correct("in the cafè"), "café");
}

#[test]
fn tells_slips_from_words_to_learn() {
    let languages = Languages::new(&[&*ENGINE]);
    for (before, word) in [
        ("we ", "recieve"),
        ("", "Definately"),
        ("it is ", "wierd"),
        ("", "tommorrow"),
        ("I ", "beleive"),
        ("I met ", "Jonh"),
    ] {
        assert!(languages.is_slip(word, before), "{word}");
    }
    for (before, word) in [("so ", "skibidi"), ("I met ", "Eilidh"), ("I met ", "Ngozi"), ("a ", "rizzler"), ("", "")] {
        assert!(!languages.is_slip(word, before), "{word}");
    }
}

#[test]
fn has_nothing_to_say_about_unknown_text() {
    assert!(suggest("").is_empty());
    assert!(suggest("a1b2").is_empty());
}

#[test]
fn survives_strange_input() {
    let nan = Touch { x: f32::NAN, y: f32::INFINITY, time_ms: 0, typed: 'e' };
    ENGINE.suggest(&[nan; 5], "", 3);
    ENGINE.suggest(&taps(&"e".repeat(300)), "", 3);
    ENGINE.suggest(&taps("emoji 🙂 and ß"), "🙂", 3);
    ENGINE.suggest(&taps("'''"), "' '", 0);
    for input in [Input::Taps(&[nan; 3]), Input::Taps(&[]), Input::Glide(&[]), Input::Decided] {
        ENGINE.revise(&[Finished { input, shown: "'" }, Finished { input, shown: "" }], "'", true);
    }
    ENGINE.revise(&[], "", true);
    ENGINE.knows("");
}

/// What becomes of two words with a space between them that may be a slip.
fn rejoin(text: &str) -> Option<String> {
    let (start, second) = text.rsplit_once(' ').unwrap();
    let (before, first) = start.split_at(start.rfind(' ').map_or(0, |space| space + 1));
    ENGINE.rejoin(&taps(first), &keyboard::SPACE, &taps(second), before)
}

#[test]
fn repairs_a_space_that_is_not_where_it_was_meant() {
    let texts = [
        ("what ti me", "time"),
        ("Tomo rrow", "Tomorrow"),
        ("see you tomo rrow", "tomorrow"),
        ("this is th ecat", "the cat"),
        ("this is thec at", "the cat"),
        ("I dont kn ow", "know"),
    ];
    for (text, right) in texts {
        assert_eq!(rejoin(text).as_deref(), Some(right), "{text}");
    }
}

#[test]
fn leaves_two_words_apart() {
    for text in [
        "I like tea",
        "in to",
        "we can not",
        "to day",
        "every one",
        "a long",
        "for ever",
        "may be",
        "some times",
        "with Eilidh Ngozi",
        "the b2b deal",
        "so x y",
        "an other",
        "New York",
        "MacOS is",
        "I am",
    ] {
        assert_eq!(rejoin(text), None, "{text}");
    }
}

#[test]
fn treats_rude_words_like_others_if_that_is_allowed() {
    let mut engine = ENGLISH.engine();
    let offers = |engine: &Engine, typed: &str, before: &str, word: &str| {
        engine.suggest(&taps(typed), before, 3).words.iter().any(|offered| offered == word)
    };
    let cases = [("assho", "you are an ", "asshole"), ("fuc", "what the ", "fuck"), ("bullsh", "that is ", "bullshit")];
    for (typed, before, word) in cases {
        assert!(offers(&engine, typed, before, word), "{word}");
    }
    assert_eq!(engine.suggest(&taps("asshoel"), "you are an ", 3).correction.as_deref(), Some("asshole"));
    engine.allow_rude(false);
    engine.set_learned(["Asshole"]);
    for (typed, before, word) in cases {
        assert!(!offers(&engine, typed, before, word), "{word}");
        assert_eq!(engine.suggest(&taps(word), before, 3).correction, None, "{word}"); // still a right word
    }
}

#[test]
fn does_not_make_words_rude() {
    for text in
        ["what the duck", "please shut", "I will count", "a nice shot", "the beach", "a new shirt", "he is a chick"]
    {
        assert_eq!(correct(text), text.rsplit(' ').next().unwrap(), "{text}");
    }
    for (typed, right) in [("I need a shrit", "shirt"), ("at the beahc", "beach"), ("we can coutn", "count")] {
        assert_eq!(correct(typed), right, "{typed}");
    }
}

#[test]
fn never_offers_slurs() {
    for typed in ["nigge", "faggo", "trann"] {
        let words = suggest(typed);
        assert!(words.iter().all(|word| !word.starts_with(typed)), "{typed}: {words:?}");
    }
}
