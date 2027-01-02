// SPDX-License-Identifier: GPL-3.0-only
//! Checks whole texts and sentences that are being typed, with both languages turned on.
//!
//! `FLICKWORT_GRAMMAR` can name files, separated by ":", with a wrong sentence, a tab and the right one in each line. For
//! each fix it is counted whether it makes the text more like the right one or less. Where both are the same, every fix is
//! a false alarm. With `FLICKWORT_PRINT=1`, the wrong ones are printed.
//!
//! `FLICKWORT_MISSPELLED` does the same for sentences with one word that does not exist, and counts how often the right
//! one is offered first, or at all.
//!
//! The language of a file is at the end of its name, as in "pairs_es.tsv". Without one, it is English or German.
//!
//! ```text
//! FLICKWORT_GRAMMAR=pairs.tsv cargo test --release --test grammar -- --nocapture
//! ```

mod keyboard;

use std::sync::LazyLock;

use flickwort_engine::{Engine, Fix, FixKind, Grammar, Languages, Reader, mend, prefer, proofread};
use keyboard::{AFRIKAANS, DUTCH, ENGLISH, GERMAN, RUSSIAN, SPANISH};

static ENGLISH_ENGINE: LazyLock<Engine> = LazyLock::new(|| ENGLISH.engine());
static GERMAN_ENGINE: LazyLock<Engine> = LazyLock::new(|| GERMAN.engine());
static DUTCH_ENGINE: LazyLock<Engine> = LazyLock::new(|| DUTCH.engine());
static GRAMMAR: LazyLock<Grammar> = LazyLock::new(|| read(include_bytes!("../../../app/src/main/assets/grammar.bin")));

static SPANISH_ENGINE: LazyLock<Engine> = LazyLock::new(|| SPANISH.engine());
static RUSSIAN_ENGINE: LazyLock<Engine> = LazyLock::new(|| RUSSIAN.engine());
static AFRIKAANS_ENGINE: LazyLock<Engine> = LazyLock::new(|| AFRIKAANS.engine());
static SPANISH_GRAMMAR: LazyLock<Grammar> =
    LazyLock::new(|| read(include_bytes!("../../../app/src/main/assets/grammar_es.bin")));
static RUSSIAN_GRAMMAR: LazyLock<Grammar> =
    LazyLock::new(|| read(include_bytes!("../../../app/src/main/assets/grammar_ru.bin")));

static AFRIKAANS_GRAMMAR: LazyLock<Grammar> =
    LazyLock::new(|| read(include_bytes!("../../../app/src/main/assets/grammar_af.bin")));

fn read(data: &[u8]) -> Grammar {
    Grammar::read(data.to_vec()).expect("the file fits this version")
}

fn engines() -> [&'static Engine; 2] {
    [&ENGLISH_ENGINE, &GERMAN_ENGINE]
}

fn readers() -> [Reader<'static>; 2] {
    engines().map(|engine| Reader { engine, grammar: Some(&GRAMMAR) })
}

fn spanish() -> [Reader<'static>; 2] {
    let [english, _] = readers();
    [Reader { engine: &SPANISH_ENGINE, grammar: Some(&SPANISH_GRAMMAR) }, english]
}

fn russian() -> [Reader<'static>; 2] {
    let [english, _] = readers();
    [Reader { engine: &RUSSIAN_ENGINE, grammar: Some(&RUSSIAN_GRAMMAR) }, english]
}

fn afrikaans() -> [Reader<'static>; 2] {
    let [english, _] = readers();
    [Reader { engine: &AFRIKAANS_ENGINE, grammar: Some(&AFRIKAANS_GRAMMAR) }, english]
}

fn fixes(text: &str) -> Vec<Fix> {
    proofread(&readers(), text)
}

fn with<'a>(text: &str, fixes: impl DoubleEndedIterator<Item = &'a Fix>) -> String {
    let mut text = text.to_owned();
    fixes.rev().for_each(|fix| text.replace_range(fix.range.clone(), &fix.text));
    text
}

/// `text` with all fixes that are certain.
fn fixed(text: &str) -> String {
    fixed_by(&readers(), text)
}

fn fixed_by(readers: &[Reader], text: &str) -> String {
    with(text, proofread(readers, text).iter().filter(|fix| fix.is_certain))
}

/// Types `text` word by word, and changes what is certainly wrong after each of them.
fn typed(text: &str) -> String {
    typed_by(&readers(), text)
}

fn typed_by(readers: &[Reader], text: &str) -> String {
    let mut typed = String::new();
    for word in text.split_inclusive(' ') {
        typed.push_str(word);
        typed = with(&typed, mend(readers, &typed, false).iter());
    }
    typed
}

#[test]
fn adds_apostrophes_that_were_left_out() {
    for (text, right) in [
        ("Hes stealing our brainpower for himself.", "He's stealing our brainpower for himself."),
        ("Shes not wrong.", "She's not wrong."),
        ("I know whats wrong.", "I know what's wrong."),
    ] {
        assert_eq!(fixed(text), right);
        assert_eq!(with(text, mend(&readers(), text, true).iter()), right);
    }
}

#[test]
fn right_sentences_stay_as_they_are() {
    for text in [
        "I think we should go to the cinema tomorrow.",
        "Do you know where she put the keys?",
        "He said he would call me, but he never did.",
        "Ich glaube, dass wir morgen ins Kino gehen sollten.",
        "Weißt du, wo sie die Schlüssel hingelegt hat?",
        "Er hat gesagt, er ruft mich an, aber das hat er nie getan.",
        "Ok",
        "😀 www.example.com",
        "",
    ] {
        assert_eq!(fixed(text), text);
        assert_eq!(typed(text), text);
    }
}

#[test]
fn typical_english_mistakes_are_fixed() {
    for (wrong, right) in [
        ("I look forward to meet you.", "I look forward to meeting you."),
        ("Me and him goes to the park every day.", "He and I go to the park every day."),
        ("Thank you for invite me.", "Thank you for inviting me."),
        ("I decided going home early.", "I decided to go home early."),
        ("The window was broke by the kids.", "The window was broken by the kids."),
        ("I have been here since three days.", "I have been here for three days."),
        ("They have been married since six years.", "They have been married for six years."),
        ("I have this car since two years.", "I have had this car for two years."),
        ("We arrived to the airport late.", "We arrived at the airport late."),
        ("She is more tall than me.", "She is taller than me."),
        ("That's the worse day of my life.", "That's the worst day of my life."),
        ("He doesn't have no friends.", "He doesn't have any friends."),
        ("Why you didn't call me?", "Why didn't you call me?"),
        ("She sings beautiful.", "She sings beautifully."),
        ("How much people are coming?", "How many people are coming?"),
        ("If you need help let me know.", "If you need help, let me know."),
        ("I'm tired I want to sleep.", "I'm tired. I want to sleep."),
        ("I need more informations.", "I need more information."),
    ] {
        assert_eq!(fixed(wrong), right);
        assert_eq!(fixed(right), right);
    }
    for text in ["Good, see you at home.", "What happened to yours?", "We'd been driving for hours.", "Sending it now."]
    {
        assert_eq!(fixed(text), text);
        assert_eq!(typed(text), text);
    }
}

#[test]
fn right_spanish_sentences_stay_as_they_are() {
    for text in [
        "Creo que deberíamos ir al cine mañana.",
        "¿Sabes dónde ha puesto las llaves?",
        "Dijo que me llamaría, pero nunca lo hizo.",
        "El agua está fría.",
        "Me gustan mucho las películas de miedo.",
        "¡Qué bonito!",
        "Si tuviera más tiempo, leería más.",
        "😀 www.example.com",
    ] {
        assert_eq!(fixed_by(&spanish(), text), text);
        assert_eq!(typed_by(&spanish(), text), text);
    }
}

#[test]
fn right_russian_sentences_stay_as_they_are() {
    for text in [
        "Я думаю, что завтра нам стоит пойти в кино.",
        "Ты знаешь, куда она положила ключи?",
        "Он сказал, что позвонит, но так и не позвонил.",
        "Мне очень нравятся старые фильмы.",
        "Она живёт в маленьком городе у моря.",
        "Том сказал, что Вера уже ушла.",
        "Как дела?",
        "Мы давно не виделись, поэтому долго разговаривали.",
        "😀 www.example.com",
    ] {
        assert_eq!(fixed_by(&russian(), text), text);
        assert_eq!(typed_by(&russian(), text), text);
    }
}

#[test]
fn right_afrikaans_sentences_stay_as_they_are() {
    for text in [
        "Ek dink ons moet môre gaan fliek.",
        "Weet jy waar sy die sleutels neergesit het?",
        "Hy het gesê dat hy sou bel, maar hy het nooit gebel nie.",
        "’n Man het vandag na jou gevra.",
        "Dit is 'n mooi huis met 'n groot tuin.",
        "Ons het nog nooit so lekker geëet nie.",
        "As jy honger is, kan jy solank begin eet.",
        "Dis nie myne nie, dis Anna se boek.",
        "Hoe gaan dit met jou?",
        "😀 www.example.com",
    ] {
        assert_eq!(fixed_by(&afrikaans(), text), text);
        assert_eq!(typed_by(&afrikaans(), text), text);
    }
}

#[test]
fn finds_mistakes_in_afrikaans() {
    for (wrong, right) in [
        ("Ek weet nie waar hy is.", "Ek weet nie waar hy is nie."),
        ("Ek het gister nie gewerk.", "Ek het gister nie gewerk nie."),
        ("Ons het gister baie lekker eet.", "Ons het gister baie lekker geëet."),
        ("Dit is n baie mooi huis.", "Dit is 'n baie mooi huis."),
        ("Dit is 'n goed idee.", "Dit is 'n goeie idee."),
        ("Die vrou wat ek het gesien, was my tante.", "Die vrou wat ek gesien het, was my tante."),
        ("Hy is siek maar hy werk nog.", "Hy is siek, maar hy werk nog."),
    ] {
        assert_eq!(fixed_by(&afrikaans(), wrong), right);
    }
}

#[test]
fn finds_mistakes_in_spanish() {
    for (wrong, right) in [
        ("Que hora es?", "¿Qué hora es?"),
        ("hola como estas?", "Hola ¿cómo estás?"),
        ("cuando vienes?", "¿Cuándo vienes?"),
        ("Las casa son muy grandes.", "Las casas son muy grandes."),
        ("Me gusta las películas de miedo.", "Me gustan las películas de miedo."),
        ("No sé lo qué estás buscando.", "No sé lo que estás buscando."),
        ("Ha escribido una carta.", "Ha escrito una carta."),
        ("La problema es muy grande.", "El problema es muy grande."),
    ] {
        assert_eq!(fixed_by(&spanish(), wrong), right);
    }
}

#[test]
fn accents_come_back_when_the_sentence_ends() {
    assert_eq!(typed_by(&spanish(), "cuando vienes? "), "cuándo vienes? ");
    assert_eq!(typed_by(&russian(), "мне нравиться этот фильм. "), "мне нравится этот фильм. ");
}

#[test]
fn finds_mistakes_in_russian() {
    for (wrong, right) in [
        ("Я думаю что он придёт.", "Я думаю, что он придёт."),
        ("Она живёт в маленький город.", "Она живёт в маленьком городе."),
        ("Она уже купил хлеб.", "Она уже купила хлеб."),
        ("Он хочет учится дома.", "Он хочет учиться дома."),
        ("Я живу в большой доме.", "Я живу в большом доме."),
        ("У меня нет время.", "У меня нет времени."),
    ] {
        assert_eq!(fixed_by(&russian(), wrong), right);
    }
}

#[test]
fn forms_that_follow_the_rule_become_the_right_ones() {
    assert_eq!(fixed("She buyed a car."), "She bought a car.");
    assert_eq!(fixed("Er ist nach Hause gegeht."), "Er ist nach Hause gegangen.");
}

#[test]
fn finds_words_that_were_not_meant() {
    for (wrong, right) in [
        ("I drank a class of water.", "I drank a glass of water."),
        ("It was four gears ago.", "It was four years ago."),
        ("Maybe you should consider taking your far.", "Maybe you should consider taking your car."),
        ("Have a nice weakend.", "Have a nice weekend."),
        ("I'm on my why home.", "I'm on my way home."),
    ] {
        assert_eq!(fixed(wrong), right);
        assert_eq!(fixed(right), right);
    }
    // while typing too
    assert_eq!(typed("It was four gears ago"), "It was four years ago");
    // offered, but not certain
    assert_eq!(choices("He is sick and has to stay in bet.", "bet"), ["bed"]);
    for right in [
        "You don't realise how lucky you are.",
        "I remember that she graduated with honours.",
        "I bet you can't do it.",
        "My son is coming home.",
        "The cat is in the car.",
        "Are you free on tue or wed?",
    ] {
        assert!(fixes_words(right).is_empty(), "{right}: {:?}", fixes_words(right));
    }
}

/// What is certainly changed in `text` besides marks and capitals.
fn fixes_words(text: &str) -> Vec<Fix> {
    let is_word = |fix: &Fix| fix.is_certain && fix.text.to_lowercase() != text[fix.range.clone()].to_lowercase();
    fixes(text).into_iter().filter(|fix| is_word(fix) && fix.kind != FixKind::Marks).collect()
}

#[test]
fn knows_what_other_languages_do_to_english() {
    for (wrong, right) in [
        ("How does it look like?", "What does it look like?"),
        ("Can you explain me this?", "Can you explain this to me?"),
        ("I am working here since 2019.", "I have been working here since 2019."),
        ("We have been there last summer.", "We were there last summer."),
        ("I like very much this song.", "I like this song very much."),
        ("What means this word?", "What does this word mean?"),
        ("If I would have time, I would come.", "If I had time, I would come."),
        ("She is taller as me.", "She is taller than me."),
        ("I have a good news.", "I have good news."),
        ("I made my homework.", "I did my homework."),
        ("I drink coffee everyday.", "I drink coffee every day."),
        ("Some times I can't sleep.", "Sometimes I can't sleep."),
        ("He maybe right.", "He may be right."),
        ("I want to workout later.", "I want to work out later."),
        ("There's two people waiting outside.", "There are two people waiting outside."),
        ("I didn't see nobody.", "I didn't see anybody."),
        ("See you son.", "See you soon."),
    ] {
        assert_eq!(fixed(wrong), right);
        assert_eq!(fixed(right), right);
    }
    for right in [
        "Everyday life is boring sometimes.",
        "She makes my homework easier.",
        "I need a new workout plan.",
        "It was time to go to.",
        "I know nobody there.",
        "We are all ready to go.",
        "There's a lot of people here.",
        "You look good in that.",
        "Does either of you have a pen?",
    ] {
        assert!(fixes_words(right).is_empty(), "{right}: {:?}", fixes_words(right));
    }
    // it can go on in another way
    assert_eq!(typed("she makes my homework easier "), "she makes my homework easier ");
}

#[test]
fn finds_what_a_look_at_the_sentence_shows() {
    for (wrong, right) in [
        ("Phones lurking either way.", "Phone's lurking either way."),
        ("Two phone's were stolen.", "Two phones were stolen."),
        ("Can you add an feature?", "Can you add a feature?"),
        ("Ich weiß das er kommt.", "Ich weiß, dass er kommt."),
        ("I could of done it better then him.", "I could have done it better than him."),
    ] {
        assert_eq!(fixed(wrong), right);
    }
    assert!(fixes("Add an feature and our button to check the grammar.").iter().any(|fix| fix.text == "and/or"));
    for (wrong, right) in [
        ("Phones lurking either way. ", "Phone's lurking either way. "),
        ("phones lurking either way. ", "phone's lurking either way. "),
        ("its okay for me ", "it's okay for me "),
    ] {
        assert_eq!(typed(wrong), right);
    }
    for right in
        ["Phones are expensive.", "Kids playing outside.", "I love dogs and cats.", "Our house and our garden are big."]
    {
        assert_eq!(fixed(right), right);
        assert_eq!(typed(right), right);
    }
}

#[test]
fn knows_mistakes_word_by_word() {
    for (wrong, right) in [
        ("Please bare with me.", "Please bear with me."),
        ("I live here since five years.", "I have lived here for five years."),
        ("She looked threw a phone book.", "She looked through a phone book."),
        ("Wegen dem schlechten Wetter blieben wir zu Hause.", "Wegen des schlechten Wetters blieben wir zu Hause."),
        (
            "Er war für den Notfall gewappnet und hat sie viel leicht gesehen.",
            "Er war für den Notfall gewappnet und hat sie vielleicht gesehen.",
        ),
    ] {
        assert_eq!(fixed(wrong), right);
    }
    assert_eq!(typed("please bare with me for a moment "), "please bear with me for a moment ");
    // it may go on in another way, and small letters can be a choice
    assert_eq!(typed("er hat sie viel leicht"), "er hat sie viel leicht");
    assert_eq!(typed("das haben wir auf lager "), "das haben wir auf lager ");
}

#[test]
fn fixes_are_in_order_and_in_the_text() {
    let text = "😀 yesterday i go to the the store .  Ich weis das er kommt ,oder nicht “ so ”  (they is) \n\n and our";
    let mut end = 0;
    for fix in fixes(text) {
        assert!(end <= fix.range.start && fix.range.start <= fix.range.end, "{fix:?}");
        assert_ne!(text[fix.range.clone()], fix.text);
        end = fix.range.end;
    }
    assert!(end <= text.len());
}

/// The words and marks of `text`.
fn tokens(text: &str) -> Vec<&str> {
    let mut tokens = Vec::new();
    for part in text.split_whitespace() {
        let mut start = 0;
        for (at, character) in part.char_indices() {
            if !character.is_alphanumeric() && !matches!(character, '\'' | '’') {
                tokens.extend([&part[start..at], &part[at..at + character.len_utf8()]]);
                start = at + character.len_utf8();
            }
        }
        tokens.push(&part[start..]);
    }
    tokens.retain(|token| !token.is_empty());
    tokens
}

/// How many words and marks have to change to make `a` out of `b`.
fn distance(a: &str, b: &str) -> usize {
    let (a, b) = (tokens(a), tokens(b));
    let mut row: Vec<usize> = (0..=b.len()).collect();
    for (index, x) in a.iter().enumerate() {
        let mut diagonal = row[0];
        row[0] = index + 1;
        for (at, y) in b.iter().enumerate() {
            let changed = diagonal + usize::from(x != y);
            diagonal = row[at + 1];
            row[at + 1] = changed.min(diagonal + 1).min(row[at] + 1);
        }
    }
    row[b.len()]
}

/// What the misspelled `word` in `text` may be, the likeliest first.
fn choices(text: &str, word: &str) -> Vec<String> {
    let fix = fixes(text).into_iter().find(|fix| &text[fix.range.clone()] == word);
    fix.map(|fix| std::iter::once(fix.text).chain(fix.others).collect()).unwrap_or_default()
}

#[test]
fn choices_fit_the_sentence() {
    for text in ["I ikes brutal stuff.", "Looked interesting as a game. I ikes brutal stuff."] {
        let choices = choices(text, "ikes");
        assert_eq!(choices[0], "like");
        assert!(!choices.iter().any(|word| word == "likes" || word == "yikes"), "{choices:?}");
    }
    assert_eq!(choices("She ikes brutal stuff.", "ikes"), ["likes"]);
    assert_eq!(fixed("If I press send in the kehbaord, it works"), "If I press send in the keyboard, it works");
}

#[test]
fn finds_slips_in_words_with_a_capital() {
    assert_eq!(fixed("HEllo there, I am home."), "Hello there, I am home.");
    assert_eq!(fixed("HTe weather is beautiful today."), "The weather is beautiful today.");
    assert_eq!(choices("Wie läuft es im Büdo?", "Büdo")[0], "Büro");
    for text in ["I own two TVs and an iPhone.", "I met Siobhan at the party.", "Wir fahren morgen nach Zandvoort."] {
        assert_eq!(fixes(text), [], "{text}");
    }
}

#[test]
fn offers_the_form_that_fits_while_typing() {
    for (before, right) in [("I ", "like"), ("Looked interesting as a game. I ", "like"), ("She ", "likes")] {
        let mut words = Languages::new(&engines()).suggest(&ENGLISH.taps("ikes"), before, 3).words;
        prefer(&readers(), before, &mut words);
        assert_eq!(words[0], right, "{before}");
    }
}

const KINDS: [FixKind; 4] = [FixKind::Spelling, FixKind::Grammar, FixKind::Order, FixKind::Marks];

/// How many fixes make the text better, neither better nor worse, and worse, for each kind. At last the same for whole
/// sentences that were typed.
#[derive(Default)]
struct Counts {
    fixes: [[usize; 3]; KINDS.len() + 1],
    /// How many words and marks are wrong before and after all fixes.
    wrong: [usize; 2],
}

fn count(readers: &[Reader], pairs: &[(&str, &str)], prints: bool) -> Counts {
    let mut counts = Counts::default();
    for (wrong, right) in pairs {
        let old = distance(wrong, right);
        // 0 for less, 1 for the same and 2 for more
        let judge = |new: &str| (distance(new, right).cmp(&old) as i8 + 1) as usize;
        for fix in proofread(readers, wrong).iter().filter(|fix| fix.is_certain) {
            let verdict = judge(&with(wrong, std::iter::once(fix)));
            counts.fixes[KINDS.iter().position(|kind| *kind == fix.kind).unwrap()][verdict] += 1;
            if prints && verdict == 2 {
                println!("  {:?} {:?} -> {:?}: {wrong}", fix.kind, &wrong[fix.range.clone()], fix.text);
            }
        }
        let new = typed_by(readers, wrong);
        if new != *wrong {
            counts.fixes[KINDS.len()][judge(&new)] += 1;
            if prints && judge(&new) == 2 {
                println!("  typed: {wrong} -> {new}");
            }
        }
        counts.wrong[0] += old;
        counts.wrong[1] += distance(&fixed_by(readers, wrong), right);
    }
    counts
}

#[test]
fn measures_pairs() {
    let Ok(paths) = std::env::var("FLICKWORT_GRAMMAR") else { return };
    let prints = std::env::var("FLICKWORT_PRINT").is_ok();
    for path in paths.split(':') {
        let file = std::fs::read_to_string(path).expect("the file is readable");
        let pairs: Vec<(&str, &str)> = file.lines().filter_map(|line| line.split_once('\t')).collect();
        let readers = match path {
            path if path.contains("_es") => spanish(),
            path if path.contains("_ru") => russian(),
            path if path.contains("_af") => afrikaans(),
            _ => readers(),
        };
        let parts: Vec<Counts> = std::thread::scope(|scope| {
            let parts = pairs.chunks(pairs.len().div_ceil(4).max(1));
            let parts: Vec<_> = parts.map(|part| scope.spawn(move || count(&readers, part, prints))).collect();
            parts.into_iter().map(|part| part.join().unwrap()).collect()
        });
        let [before, after] = [0, 1].map(|at| parts.iter().map(|part| part.wrong[at]).sum::<usize>());
        println!("{path}: {} texts, {before} words and marks were wrong, {after} after all fixes", pairs.len());
        for (index, name) in ["spelling", "grammar", "order", "marks", "typed texts"].iter().enumerate() {
            let [better, neither, worse] =
                [0, 1, 2].map(|verdict| parts.iter().map(|part| part.fixes[index][verdict]).sum::<usize>());
            println!("  {name}: {better} better, {neither} neither, {worse} worse");
        }
    }
}

/// What is offered for the misspelled word of each pair: whether the first choice is certain, the place of the right one,
/// and how many there are.
fn offers(readers: &[Reader], pairs: &[(&str, &str)], prints: bool) -> Vec<(bool, Option<usize>, usize)> {
    let offer = |&(wrong, right): &(&str, &str)| {
        let at = wrong.bytes().zip(right.bytes()).take_while(|(a, b)| a == b).count();
        let all = proofread(readers, wrong);
        let word = wrong[..wrong.floor_char_boundary(at)].rfind(' ').map_or(0, |space| space + 1);
        let fix =
            all.iter().find(|fix| word <= fix.range.start && fix.range.start <= at && fix.range.end > at.min(word));
        let Some(fix) = fix else {
            if prints {
                println!("  {wrong}: nothing, {}", &right[word..]);
            }
            return (false, None, 0);
        };
        let choices: Vec<&String> = std::iter::once(&fix.text).chain(&fix.others).collect();
        let is_right = |choice: &&String| {
            let new = format!("{}{choice}{}", &wrong[..fix.range.start], &wrong[fix.range.end..]);
            // other fixes next to the word can come with it
            let words = |text: &str| text.to_lowercase().replace(|c: char| !c.is_alphanumeric() && c != ' ', "");
            words(&new) == words(right)
        };
        let place = choices.iter().position(is_right);
        if prints && place != Some(0) {
            println!("  {wrong}: {choices:?}{}", if fix.is_certain { " certain" } else { "" });
        }
        (fix.is_certain, place, choices.len())
    };
    pairs.iter().map(offer).collect()
}

#[test]
fn measures_misspelled_words() {
    let Ok(paths) = std::env::var("FLICKWORT_MISSPELLED") else { return };
    let prints = std::env::var("FLICKWORT_PRINT").is_ok();
    for path in paths.split(':') {
        let file = std::fs::read_to_string(path).expect("the file is readable");
        let pairs: Vec<(&str, &str)> = file.lines().filter_map(|line| line.split_once('\t')).collect();
        let readers = match path {
            path if path.contains("_nl") => [&DUTCH_ENGINE, &ENGLISH_ENGINE]
                .map(|engine: &LazyLock<Engine>| Reader { engine, grammar: Some(&GRAMMAR) }),
            path if path.contains("_es") => spanish(),
            path if path.contains("_ru") => russian(),
            path if path.contains("_af") => afrikaans(),
            _ => readers(),
        };
        let offers: Vec<_> = std::thread::scope(|scope| {
            let parts = pairs.chunks(pairs.len().div_ceil(4).max(1));
            let parts: Vec<_> = parts.map(|part| scope.spawn(move || offers(&readers, part, prints))).collect();
            parts.into_iter().flat_map(|part| part.join().unwrap()).collect()
        });
        let count =
            |is_it: fn(&(bool, Option<usize>, usize)) -> bool| offers.iter().filter(|offer| is_it(offer)).count();
        println!(
            "{path}: {} texts, right and certain {}, right and first {}, right and another {}, wrong and certain {}, \
             wrong {}, nothing {}, {:.2} choices each",
            offers.len(),
            count(|offer| offer.0 && offer.1 == Some(0)),
            count(|offer| !offer.0 && offer.1 == Some(0)),
            count(|offer| offer.1.is_some_and(|place| place > 0)),
            count(|offer| offer.0 && offer.1.is_none()),
            count(|offer| !offer.0 && offer.1.is_none() && offer.2 > 0),
            count(|offer| offer.2 == 0),
            offers.iter().map(|offer| offer.2).sum::<usize>() as f32 / offers.len() as f32,
        );
    }
}
