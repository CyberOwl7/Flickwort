// SPDX-License-Identifier: GPL-3.0-only
//! Reads a whole text and says what to change in it: spelling, grammar, marks and spaces.
//!
//! Misspelled words come first, because the network for the grammar only knows right ones. It then reads each sentence
//! again and again, with what it has changed so far, until nothing is left. What is different in the end is what to fix.

use std::ops::Range;

use crate::check::{Checked, Verdict, check, sentences as sentences_of_words};
use crate::correct::{Judge, Typed};
use crate::grammar::{CLOSE_QUOTE, Change, Edit, Grammar, Kind, OPEN_QUOTE, Piece, sentences};
use crate::meant::candidates;
use crate::mistakes::mistakes;
use crate::rules::{is_in, paired};
use crate::{Engine, text};

/// Changes that are less likely than this are never looked at.
const LEAST: f32 = 0.15;
/// How often a sentence is read again.
const MOST_ROUNDS: usize = 4;
/// How many other suggestions there are for a misspelled word.
const SUGGESTIONS: usize = 4;
/// How likely a suggestion must be, compared to the best one, once the grammar has had its say.
const FITS: f32 = 0.05;
/// How likely it must be to make it a certain one.
const SURE_OF_FIT: f32 = 0.95;
/// Doubts of the network about a suggestion that are less likely than this are ignored, and it is never surer than that.
const LEAST_OBJECTION: f32 = 0.1;
const MOST_OBJECTION: f32 = 0.995;
/// How likely a form of a word must not fit, to offer another one before it.
const UNFIT: f32 = 0.7;
/// What makes another form of a word.
const ENDINGS: [&str; 7] = ["s", "es", "ed", "d", "n", "en", "t"];
/// Texts with more words than this in a sentence that could be anything are not in a known language.
const MOST_UNSURE: usize = 4;

/// A language that a text can be in: its words, and the network that knows its grammar if there is one.
#[derive(Clone, Copy)]
pub struct Reader<'a> {
    pub engine: &'a Engine,
    pub grammar: Option<&'a Grammar>,
}

/// How likely each kind of change must be.
struct Needed {
    word: f32,
    /// A word next to another one that has to change.
    together: f32,
    slash: f32,
    mark: f32,
    missing: f32,
    extra: f32,
    /// In English, where most people disagree about commas, and in German, where the rules are clear.
    comma: [f32; 2],
    quote: f32,
    order: f32,
    /// A period between two sentences that have nothing there.
    period: f32,
}

/// To change it without a question, when the user wants everything fixed.
const SHOWN: Needed = Needed {
    word: 0.7,
    together: 0.5,
    slash: 0.75,
    mark: 0.9,
    missing: 0.7,
    extra: 0.8,
    comma: [0.8, 0.6],
    quote: 0.65,
    order: 0.7,
    period: 0.7,
};
/// To show it, so that the user can decide.
const UNSURE: Needed = Needed {
    word: 0.5,
    together: 0.5,
    slash: 0.5,
    mark: 0.65,
    missing: 0.55,
    extra: 0.75,
    comma: [0.65, 0.5],
    quote: 0.4,
    order: 0.6,
    period: 0.55,
};
/// The same two for the networks of the other languages, which have not learned from the same kinds of mistakes.
const SHOWN_ELSEWHERE: Needed = Needed {
    word: 0.7,
    together: 0.9,
    slash: 0.75,
    mark: 0.9,
    missing: 0.75,
    extra: 0.9,
    comma: [0.9, 0.6],
    quote: 0.65,
    order: 0.8,
    period: 0.9,
};
const UNSURE_ELSEWHERE: Needed = Needed {
    word: 0.5,
    together: 0.75,
    slash: 0.5,
    mark: 0.65,
    missing: 0.55,
    extra: 0.75,
    comma: [0.75, 0.5],
    quote: 0.4,
    order: 0.65,
    period: 0.65,
};
/// How much less it takes to add an accent in a language where people often leave them out, and to say where a question
/// starts if it has an end.
const LEFT_OUT: f32 = 0.15;
const NO_START: f32 = 0.35;
/// How likely it must be that another word was meant than the one that is there, for the first look at a sentence, for the
/// last one, and to ask the user.
const MEANT: f32 = 0.6;
const MEANT_AT_LAST: f32 = 0.6;
const MAYBE_MEANT: f32 = 0.4;
/// The same to put it there at the end of a sentence, while the user types.
const CERTAINLY_MEANT: f32 = 0.9;
/// The most words of a text that are not the ones that were meant.
const MOST_MEANT: usize = 4;
/// How likely another word must be to put it there while the user types, at the end of a sentence and as long as it may go
/// on.
const CERTAIN: [f32; 2] = [0.95, 0.97];
/// The same for the networks of the other languages.
const CERTAIN_ELSEWHERE: [f32; 2] = [0.92, 0.95];
/// The same if only an apostrophe is missing or too much, as in "phones ringing", or the accents that Spanish texts often
/// leave out. There are few other ways to read those.
const CERTAIN_APOSTROPHE: f32 = 0.85;

/// Stands for a word that is not typed yet.
const NEXT_WORD: &str = " x";

/// Words that nobody writes twice in a row on purpose.
const NEVER_TWICE: &str = " the a an to of in and is for with my your at on it und ist ich zu in mit für ein eine nicht von auf \
     den dem im wir de el los las un una que y con por para en es se mi tu su в на с и что я не к по за из от для это мы он ";

/// Short forms that people choose in chats. They are no mistakes.
const SHORT: &str = " u ur r n k y cause sooo soo b c mon tue wed thu thur thurs fri plz pls thx tho cuz cos coz bc gonna wanna gotta kinda ya yea yeah nah ne nen \
     nem nix isses haste kannste biste vllt evtl bzw lg vg q xq pq tb tmb tqm bn ntp dnd xfa pa щас ща чё че чо шо спс пжл пж плз норм \
     инфа чел ваще мож ток прив ";

/// Forms that follow a rule where the right ones don't. They look more like other words than like the right ones, so no
/// list of similar words has these. The network turns them into the form that the sentence needs.
const TOO_REGULAR: &str = "beated=beat becomed=became begined=began beginned=began bited=bit blowed=blew breaked=broke \
     bringed=brought builded=built buyed=bought catched=caught childs=children choosed=chose comed=came costed=cost \
     cutted=cut doed=did drawed=drew drinked=drank drived=drove eated=ate falled=fell feeled=felt fighted=fought \
     finded=found flied=flew foots=feet forgetted=forgot forgeted=forgot getted=got gived=gave goed=went gooder=better \
     growed=grew haved=had heared=heard hitted=hit holded=held hurted=hurt keeped=kept knowed=knew leaved=left \
     losed=lost maked=made meaned=meant meeted=met mouses=mice payed=paid putted=put readed=read rided=rode \
     runned=ran sayed=said selled=sold sended=sent sitted=sat sleeped=slept speaked=spoke \
     spended=spent standed=stood stealed=stole swimmed=swam taked=took teached=taught telled=told thinked=thought \
     throwed=threw tooths=teeth understanded=understood waked=woke weared=wore winned=won womans=women writed=wrote \
     gebleibt=geblieben gebringt=gebracht geesst=gegessen gefahrt=gefahren gefindet=gefunden gegebt=gegeben \
     gegeht=gegangen gehelft=geholfen gekommt=gekommen gelest=gelesen genehmt=genommen geschlaft=geschlafen \
     geschreibt=geschrieben geseht=gesehen gesprecht=gesprochen getrinkt=getrunken gewerdet=geworden \
     abrido=abierto escribido=escrito ponido=puesto rompido=roto volvido=vuelto morido=muerto hacido=hecho \
     cubrido=cubierto descubrido=descubierto devolvido=devuelto resolvido=resuelto veido=visto andé=anduve \
     conducí=conduje traducí=traduje";

/// Names that are also other words. At the start of a sentence, nothing else shows that they are names.
const NAMES: &str = " том вера надежда любовь роза лев роман марк слава злата лада майя рада нина гена коля света рая паша \
     rosa pilar dolores mercedes consuelo paz luz mar sol rocío ángel ángeles marina leo clara blanca bruno victoria ";

/// Words that some lists have because many people write them, but that are no good English.
const NOT_WORDS: &str = "informations=information advices=advice homeworks=homework furnitures=furniture luggages=luggage \
     baggages=baggage knowledges=knowledge equipments=equipment feedbacks=feedback softwares=software \
     hisself=himself theirselves=themselves theirself=themselves ourself=ourselves goodest=best \
     worser=worse bestest=best worstest=worst";

/// Marks that have no space before them.
const CLOSES: [Kind; 8] = [
    Kind::Comma,
    Kind::Semicolon,
    Kind::Colon,
    Kind::Period,
    Kind::Question,
    Kind::Exclamation,
    Kind::Ellipsis,
    Kind::CloseBracket,
];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FixKind {
    Spelling,
    /// Another, a missing or an extra word.
    Grammar,
    /// The same words in another order.
    Order,
    /// Only marks, spaces and capitals.
    Marks,
}

/// Something to change in a text.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Fix {
    /// What to replace, in bytes. Empty if something is only missing.
    pub range: Range<usize>,
    /// What to put there. Empty if something is only too much.
    pub text: String,
    /// What else it could be.
    pub others: Vec<String>,
    pub kind: FixKind,
    /// Whether it is likely enough to do it without asking about this one.
    pub is_certain: bool,
}

/// A piece of a sentence that is being changed, and the spaces before it.
struct Part {
    space: String,
    text: String,
}

/// Finds everything to fix in `text`, in order. The first one of `readers` has the language that is most likely.
pub fn proofread(readers: &[Reader], text: &str) -> Vec<Fix> {
    let engines: Vec<&Engine> = readers.iter().map(|reader| reader.engine).collect();
    let mut checked = check(&engines, text, SUGGESTIONS);
    for word in &mut checked {
        let wrong = Typed::of(text[word.range.clone()].to_owned());
        let right = match word.verdict {
            Verdict::Misspelled => paired(TOO_REGULAR, &wrong.key).or_else(|| paired(NOT_WORDS, &wrong.key)),
            // "Informations-" can be the start of a German word
            _ if text[word.range.end..].starts_with('-') => None,
            _ => paired(NOT_WORDS, &wrong.key),
        };
        if let Some(right) = right {
            *word = Checked {
                suggestions: vec![wrong.match_case(right)],
                likelihoods: vec![1.0],
                verdict: Verdict::Misspelled,
                is_certain: true,
                ..word.clone()
            };
        }
    }
    let mut fixes = Vec::new();
    let mut end = 0;
    for pieces in sentences(text) {
        let Some(mut range) = range_of(&pieces) else { continue };
        // the apostrophe of "'n" is not in a piece
        range.start = text::without_article(&text[..pieces[0].range.end]).len().min(range.start);
        let sentence = &text[range.clone()];
        let reader = reader_of(readers, sentence);
        let words =
            checked.iter_mut().filter(|word| range.contains(&word.range.start) && word.verdict != Verdict::Right);
        let mut words: Vec<&mut Checked> = words.collect();
        if let Some((_, grammar)) = &reader {
            fit(grammar, text, range.clone(), &mut words);
        }
        let words: Vec<&Checked> = words.into_iter().map(|word| &*word).collect();
        let (better, maybe) = improve(reader.as_ref(), sentence, range.start, &words);
        let gap = &text[end..range.start];
        if end > 0 && gap.len() > 1 && gap.chars().all(|c| c == ' ') {
            fixes.push(fix(end..range.start, " ", FixKind::Marks));
        }
        let mut found = differences(sentence, &better, range.start, &words);
        for unsure in differences(sentence, &maybe, range.start, &words) {
            if found.iter().all(|fix| are_apart(&fix.range, &unsure.range)) {
                found.push(Fix { is_certain: false, ..unsure });
            }
        }
        let key_at = |range: &Range<usize>| text::key(&text[range.clone()]);
        for word in words.into_iter().filter(|word| !word.is_certain) {
            let Some((first, others)) = word.suggestions.split_first() else { continue };
            let (mut text, mut others) = (first.clone(), others.to_vec());
            // a capital alone does not make "mik" a word
            let own =
                found.iter().position(|fix| fix.range == word.range && text::key(&fix.text) == key_at(&word.range));
            if let Some(own) = own {
                found.remove(own);
                text = text::starting_upper(&text);
                others.iter_mut().for_each(|other| *other = text::starting_upper(other));
            }
            if found.iter().all(|fix| are_apart(&fix.range, &word.range)) {
                found.push(Fix { range: word.range.clone(), text, others, kind: FixKind::Spelling, is_certain: false });
            }
        }
        found.sort_by_key(|fix| (fix.range.start, fix.range.end));
        fixes.extend(found);
        end = range.end;
    }
    fixes
}

/// Finds the words of the last sentence of `text` that are certainly wrong, to change them while the user types. `text`
/// is all that was written before the cursor and ends with a finished word or a mark. `ends` says whether the sentence
/// ends there, if there is no mark yet.
pub fn mend(readers: &[Reader], text: &str, ends: bool) -> Vec<Fix> {
    let Some(pieces) = sentences(text).pop() else { return Vec::new() };
    let Some(range) = range_of(&pieces) else { return Vec::new() };
    let is_finished =
        ends || pieces.last().is_some_and(|piece| ends_sentence(piece.kind)) || text[range.end..].contains('\n');
    let Some((judge, grammar)) = reader_of(readers, &text[range.clone()]) else { return Vec::new() };
    let limits = if grammar.has_two_languages() { CERTAIN } else { CERTAIN_ELSEWHERE };
    let needed = limits[usize::from(!is_finished)];
    let edits = grammar.edits(text, &pieces, is_finished, CERTAIN_APOSTROPHE);
    let replaced = edits.into_iter().filter_map(|edit| {
        let Change::Replace(new) = &edit.change else { return None };
        let piece = &pieces[edit.at];
        // words that have nothing behind them are judged when there is
        if piece.kind != Kind::Word || !is_finished && edit.at + 1 == pieces.len() {
            return None;
        }
        // "and/or" has no space
        if new.starts_with('/') && edit.at > 0 && edit.likelihood >= needed {
            return Some(fix(pieces[edit.at - 1].range.end..piece.range.end, new, FixKind::Grammar));
        }
        if is_fine(&pieces, text, edit.at, new) {
            return None;
        }
        let old = &text[piece.range.clone()];
        let is_same =
            text::key(old).replace('\'', "") == new.replace('\'', "") || judge.leaves_out_marks(&piece.key, new);
        if is_own(&judge, old)
            || is_name(&judge, text, &pieces, edit.at)
            || edit.likelihood < if is_same { CERTAIN_APOSTROPHE } else { needed }
        {
            return None;
        }
        let new = replacement(&judge, old, new, &text[..piece.range.start], edit.at == 0)?;
        (new != old).then(|| fix(piece.range.clone(), &new, FixKind::Grammar))
    });
    let mut fixes: Vec<Fix> = replaced.collect();
    let last = pieces.iter().rfind(|piece| piece.kind == Kind::Word).map_or(0, |piece| piece.range.start);
    for (range, right) in known_mistakes(&judge, grammar, text, &pieces, is_finished) {
        // small letters can be a choice
        if text[range.clone()].to_lowercase() == right.to_lowercase() {
            continue;
        }
        fixes.retain(|fix| are_apart(&fix.range, &range));
        // the last word is judged when there is something behind it
        if is_finished || range.end <= last {
            fixes.push(fix(range, &right, FixKind::Grammar));
        }
    }
    // one at a time, because each says more about the others
    if is_finished && fixes.is_empty() {
        let sentence = &text[range.clone()];
        let meant = find_meant(&judge, grammar, sentence, &sentences(sentence), CERTAINLY_MEANT);
        fixes.extend(meant.map(|(at, new)| fix(range.start + at.start..range.start + at.end, &new, FixKind::Grammar)));
    }
    fixes.sort_by_key(|fix| fix.range.start);
    fixes
}

fn fix(range: Range<usize>, text: &str, kind: FixKind) -> Fix {
    Fix { range, text: text.to_owned(), others: Vec::new(), kind, is_certain: true }
}

/// Whether both have nothing in common, also if one of them is empty.
fn are_apart(one: &Range<usize>, other: &Range<usize>) -> bool {
    (one.end <= other.start || other.end <= one.start) && one != other
}

fn range_of(pieces: &[Piece]) -> Option<Range<usize>> {
    Some(pieces.first()?.range.start..pieces.last()?.range.end)
}

fn ends_sentence(kind: Kind) -> bool {
    matches!(kind, Kind::Period | Kind::Question | Kind::Exclamation | Kind::Ellipsis)
}

/// Which of `engines` has the language of the last sentence of `text`, or `None` if no networks for grammar, marks and commas
/// have learned that.
pub fn language_of(engines: &[&Engine], text: &str) -> Option<usize> {
    let range = sentences(text).last().and_then(|pieces| range_of(pieces));
    let Some((language, judge)) = range.and_then(|range| judge_of(engines, &text[range])) else { return Some(0) };
    judge.words.has_grammar().then_some(language)
}

/// The judge and the grammar for the language of `sentence`, if there are both.
fn reader_of<'a>(readers: &[Reader<'a>], sentence: &str) -> Option<(Judge<'a>, &'a Grammar)> {
    let engines: Vec<&Engine> = readers.iter().map(|reader| reader.engine).collect();
    let (language, judge) = judge_of(&engines, sentence)?;
    let grammar = readers[language].grammar.filter(|_| judge.words.has_grammar())?;
    Some((judge, grammar))
}

/// Which of `engines` has the language of `sentence`, and its judge.
fn judge_of<'a>(engines: &[&'a Engine], sentence: &str) -> Option<(usize, Judge<'a>)> {
    let cost =
        |judge: &Judge| -> f32 { sentences_of_words(sentence).iter().map(|runs| judge.cost_of_sentence(runs)).sum() };
    let judges = engines.iter().map(|engine| engine.judge()).enumerate();
    // the first one of equal ones
    judges.map(|judge| (cost(&judge.1), judge)).min_by(|a, b| a.0.total_cmp(&b.0)).map(|(_, judge)| judge)
}

/// Sorts the suggestions for the misspelled `words` of a `sentence` by how well they fit its grammar, and leaves out the
/// ones that don't. The sentence is a part of the `whole` text.
fn fit(grammar: &Grammar, whole: &str, sentence: Range<usize>, words: &mut [&mut Checked]) {
    let (start, sentence) = (sentence.start, &whole[sentence]);
    if words.iter().filter(|word| !word.is_certain).count() > MOST_UNSURE {
        return;
    }
    for index in 0..words.len() {
        if words[index].is_certain || words[index].suggestions.len() < 2 {
            continue;
        }
        let likelihoods: Vec<f32> = (0..words[index].suggestions.len())
            .map(|choice| {
                // the others as they most likely should be
                let (mut text, mut at) = (sentence.to_owned(), 0);
                for (other, word) in words.iter().enumerate().rev() {
                    let choice = if other == index { choice } else { 0 };
                    let Some(new) = word.suggestions.get(choice) else { continue };
                    let range = word.range.start - start..word.range.end - start;
                    if other == index {
                        at = range.start;
                    } else if other < index {
                        at = (at + new.len()).saturating_sub(range.len());
                    }
                    text.replace_range(range, new);
                }
                words[index].likelihoods[choice] * (1.0 - objection(grammar, &text, at, true))
            })
            .collect();
        let word = &mut *words[index];
        // the rest is how likely it is right as it is
        let rest = 1.0 - word.likelihoods.iter().sum::<f32>().min(1.0);
        let mut choices: Vec<(String, f32)> = word.suggestions.drain(..).zip(likelihoods).collect();
        choices.sort_by(|a, b| b.1.total_cmp(&a.1));
        let total = rest + choices.iter().map(|choice| choice.1).sum::<f32>();
        let least = choices[0].1 * FITS;
        choices.retain(|choice| choice.1 >= least);
        // it may still be a name
        let is_capital = whole[word.range.clone()].starts_with(char::is_uppercase);
        word.is_certain = !is_capital && choices[0].1 / total >= SURE_OF_FIT;
        (word.suggestions, word.likelihoods) = choices.into_iter().unzip();
    }
}

/// Puts another form of the first of `words`, which are offered for the one being typed after `before`, in its place if
/// only that fits the grammar of the sentence, like "like" for "likes" after "I".
pub fn prefer(readers: &[Reader], before: &str, words: &mut [String]) {
    let Some(first) = words.first().map(|word| text::key(word)) else { return };
    let is_form = |word: &String| {
        let key = text::key(word);
        let changes_ending = readers.iter().any(|reader| reader.engine.words.changes_endings());
        changes_ending && text::differ_in_ending(&key, &first)
            || ENDINGS.iter().any(|end| key.strip_suffix(end) == Some(&first) || first.strip_suffix(end) == Some(&key))
    };
    let Some(other) = words.iter().position(is_form) else { return };
    let start = sentences(before).last().and_then(|pieces| range_of(pieces)).map_or(0, |range| range.start);
    let before = &before[start..];
    // at the start of a sentence, it is the first language
    let grammar = if before.is_empty() {
        readers.first().and_then(|reader| reader.grammar.filter(|_| reader.engine.words.has_grammar()))
    } else {
        reader_of(readers, before).map(|(_, grammar)| grammar)
    };
    let Some(grammar) = grammar else { return };
    let objection = |word: &str| objection(grammar, &format!("{before}{word}"), before.len(), false);
    if objection(&words[0]) >= UNFIT && objection(&words[other]) < 1.0 - UNFIT {
        words[..=other].rotate_right(1);
    }
}

/// How likely the word at `at` in `text` does not fit there. If the text is not `finished`, more words may follow.
fn objection(grammar: &Grammar, text: &str, at: usize, finished: bool) -> f32 {
    let pieces = sentences(text).into_iter().find(|pieces| range_of(pieces).is_some_and(|range| range.contains(&at)));
    let Some(pieces) = pieces else { return 0.0 };
    let Some(piece) = pieces.iter().position(|piece| piece.range.contains(&at)) else { return 0.0 };
    let edits = grammar.edits(text, &pieces, finished, LEAST_OBJECTION);
    let is_near = |edit: &&Edit| match &edit.change {
        Change::Replace(_) | Change::Remove => edit.at.abs_diff(piece) <= 1 && pieces[edit.at].kind == Kind::Word,
        Change::Insert(new) => (piece..=piece + 1).contains(&edit.at) && new.starts_with(char::is_alphabetic),
        Change::Move(_) => false,
    };
    edits.iter().filter(is_near).map(|edit| edit.likelihood).fold(0.0, f32::max).min(MOST_OBJECTION)
}

/// The mistakes in a sentence of `text` that need no network to find them. There are lists for English and German only.
///
/// If the sentence is not `finished`, another word may follow, and "she makes my homework" can still get "easier".
fn known_mistakes(
    judge: &Judge,
    grammar: &Grammar,
    text: &str,
    pieces: &[Piece],
    finished: bool,
) -> Vec<(Range<usize>, String)> {
    let Some(range) = range_of(pieces).filter(|_| grammar.has_two_languages()) else { return Vec::new() };
    let is_german = grammar.language(pieces) == 1;
    let mut line = text[range.clone()].to_owned();
    if !finished && pieces.last().is_some_and(|piece| piece.kind == Kind::Word) {
        line.push_str(NEXT_WORD);
    }
    let mut found = mistakes(&line, is_german, &|word| judge.is_listed(&text::key(word)));
    found.retain(|known| known.range.end <= range.len());
    let found =
        found.into_iter().map(|known| (range.start + known.range.start..range.start + known.range.end, known.right));
    found.filter(|(range, _)| !is_own(judge, &text[range.clone()])).collect()
}

/// Puts the words into an English `text` that were meant instead of others, if they are at least as likely as `least`.
fn put_meant(judge: &Judge, grammar: &Grammar, text: &str, least: f32) -> String {
    let mut better = text.to_owned();
    // each one says more about the others
    for _ in 0..MOST_MEANT {
        let Some((range, new)) = find_meant(judge, grammar, &better, &sentences(&better), least) else { break };
        better.replace_range(range, &new);
    }
    better
}

/// The word in some English `sentences` of `text` that most likely is not the one that was meant, and what was.
fn find_meant(
    judge: &Judge,
    grammar: &Grammar,
    text: &str,
    sentences: &[Vec<Piece>],
    least: f32,
) -> Option<(Range<usize>, String)> {
    let is_english = |pieces: &&Vec<Piece>| grammar.has_two_languages() && grammar.language(pieces) == 0;
    let objection = |text: &str, at: usize| objection(grammar, text, at, true);
    let found = sentences
        .iter()
        .filter(is_english)
        .flat_map(|pieces| candidates(judge, grammar, text, pieces, &objection, least));
    let found = found.filter(|meant| !is_own(judge, &text[meant.range.clone()]));
    let best = found.max_by(|a, b| a.likelihood.total_cmp(&b.likelihood))?;
    let before = &text[..best.range.start];
    let is_first = before.chars().all(|character| !character.is_alphanumeric());
    let new = replacement(judge, &text[best.range.clone()], &best.key, before, is_first)?;
    Some((best.range, new))
}

/// What a `sentence` should be, and the same with everything that is only likely. It starts at `start` in the text that
/// the misspelled `words` are from. Without a `reader`, only these change.
fn improve(reader: Option<&(Judge, &Grammar)>, sentence: &str, start: usize, words: &[&Checked]) -> (String, String) {
    let mut better = sentence.to_owned();
    for word in words.iter().rev().filter(|word| word.is_certain) {
        better.replace_range(word.range.start - start..word.range.end - start, &word.suggestions[0]);
    }
    let Some((judge, grammar)) = reader else { return (better.clone(), better) };
    for pieces in sentences(&better).into_iter().rev() {
        for (range, right) in known_mistakes(judge, grammar, &better, &pieces, true).into_iter().rev() {
            better.replace_range(range, &right);
        }
    }
    better = put_meant(judge, grammar, &better, MEANT);
    let read_again = |text: &str, needed: &Needed| {
        // what was one sentence can be two by now
        let mut next = text.to_owned();
        for pieces in sentences(text).into_iter().rev() {
            let edits = choose(
                judge,
                text,
                &pieces,
                grammar.edits(text, &pieces, true, LEAST),
                needed,
                grammar.language(&pieces),
            );
            let Some(range) = range_of(&pieces) else { continue };
            next.replace_range(range, &rewrite(judge, text, &pieces, &edits));
        }
        next
    };
    let (shown, unsure) =
        if grammar.has_two_languages() { (&SHOWN, &UNSURE) } else { (&SHOWN_ELSEWHERE, &UNSURE_ELSEWHERE) };
    let mut seen = vec![better.clone()];
    for _ in 0..MOST_ROUNDS {
        let next = read_again(&better, shown);
        // it must not go back and forth
        if seen.contains(&next) {
            break;
        }
        seen.push(next.clone());
        better = next;
    }
    // now that the rest is right, it says more
    better = put_meant(judge, grammar, &better, MEANT_AT_LAST);
    let maybe = put_meant(judge, grammar, &read_again(&better, unsure), MAYBE_MEANT);
    (better, maybe)
}

/// Picks the edits that are likely enough and don't get in the way of each other.
fn choose(
    judge: &Judge,
    text: &str,
    pieces: &[Piece],
    mut edits: Vec<Edit>,
    limits: &Needed,
    language: usize,
) -> Vec<Edit> {
    let comma = limits.comma[language];
    let all = edits.clone();
    let is_word_change = |edit: &Edit| {
        let is_word = pieces.get(edit.at).is_some_and(|old| old.kind == Kind::Word);
        is_word && matches!(&edit.change, Change::Remove | Change::Replace(_))
    };
    let has = |kind: Kind| pieces.iter().any(|piece| piece.kind == kind);
    let lacks_start = has(Kind::Question) && !pieces.iter().any(Piece::is_opening);
    edits.retain(|edit| {
        let old = pieces.get(edit.at);
        let is_word = old.is_some_and(|old| old.kind == Kind::Word);
        let needed = match &edit.change {
            Change::Replace(new) if new.starts_with('/') => limits.slash,
            // the next word decides between "a" and "an", so there is nothing else it could be
            Change::Replace(new) if is_article(new) && old.is_some_and(|old| is_article(&text[old.range.clone()])) => {
                limits.together
            }
            Change::Replace(new) if is_word => {
                let old = old.map_or("", |old| old.key.as_str());
                limits.word - if judge.leaves_out_marks(old, new) { LEFT_OUT } else { 0.0 }
            }
            Change::Replace(_) => limits.mark,
            Change::Remove if is_word => limits.extra,
            Change::Remove => comma,
            Change::Move(_) => limits.order,
            Change::Insert(new) => match new.as_str() {
                OPEN_QUOTE | CLOSE_QUOTE => limits.quote,
                "," => comma,
                // nobody has to end a message with a period, but two sentences need one between them
                "." | "!" if edit.at == pieces.len() => return false,
                "¿" if lacks_start => limits.missing - NO_START,
                "¿" | "¡" => limits.missing,
                "." => limits.period,
                "?" | "!" | ":" | "-" => limits.mark,
                _ => limits.missing,
            },
        };
        let is_own = is_word
            && !matches!(edit.change, Change::Insert(_))
            && old.is_some_and(|old| is_own(judge, &text[old.range.clone()]) || is_name(judge, text, pieces, edit.at));
        let is_fine = matches!(&edit.change, Change::Replace(new) if is_fine(pieces, text, edit.at, new));
        // "suggested to go" needs two changes at once, and the network is less sure about each of them
        let is_together = |edit: &Edit| {
            let is_near = |other: &&Edit| other.at.abs_diff(edit.at) == 1;
            let is_sure = |other: &Edit| is_word_change(other) && other.likelihood >= limits.extra;
            is_word_change(edit) && edit.likelihood >= limits.together && all.iter().filter(is_near).any(is_sure)
        };
        (edit.likelihood >= needed || is_together(edit)) && !is_own && !is_fine
    });
    // Spanish marks at the start need one at the end, which many people write alone
    let ends_with = |kind: Kind, mark: &str| {
        let is_added = |edit: &Edit| matches!(&edit.change, Change::Insert(new) | Change::Replace(new) if new == mark);
        has(kind) || edits.iter().any(is_added)
    };
    let (asks, exclaims) = (ends_with(Kind::Question, "?"), ends_with(Kind::Exclamation, "!"));
    edits.retain(|edit| match &edit.change {
        Change::Insert(new) if new == "¿" => asks,
        Change::Insert(new) if new == "¡" => exclaims,
        _ => true,
    });
    // quotes only come in pairs
    let count = |quote: &str, kind: Kind| {
        let missing = edits.iter().filter(|edit| edit.change == Change::Insert(quote.to_owned())).count();
        missing + pieces.iter().filter(|piece| piece.kind == kind).count()
    };
    if count(OPEN_QUOTE, Kind::OpenQuote) != count(CLOSE_QUOTE, Kind::CloseQuote) {
        edits.retain(|edit| !matches!(&edit.change, Change::Insert(new) if new == OPEN_QUOTE || new == CLOSE_QUOTE));
    }
    edits.sort_by(|a, b| b.likelihood.total_cmp(&a.likelihood));
    let mut chosen: Vec<Edit> = Vec::new();
    for edit in edits {
        let reach = |edit: &Edit| match edit.change {
            Change::Move(places) => {
                let to = edit.at.saturating_add_signed(places);
                edit.at.min(to)..edit.at.max(to) + 1
            }
            _ => edit.at..edit.at + 1,
        };
        let own = reach(&edit);
        if let Change::Move(_) = edit.change
            && (own.end > pieces.len() || pieces[own.clone()].iter().any(|piece| piece.kind != Kind::Word))
        {
            continue;
        }
        // "¿" can come before a word that changes
        let is_opening = |edit: &Edit| matches!(&edit.change, Change::Insert(new) if new == "¿" || new == "¡");
        let is_replaced = |edit: &Edit| matches!(edit.change, Change::Replace(_));
        let is_free = |other: &Edit| {
            if is_opening(&edit) && is_replaced(other) || is_opening(other) && is_replaced(&edit) {
                return true;
            }
            let other = reach(other);
            other.end <= own.start || own.end <= other.start
        };
        if chosen.iter().all(is_free) {
            chosen.push(edit);
        }
    }
    // the last one first, so that the places of the others stay the same
    chosen.sort_by_key(|edit| (std::cmp::Reverse(edit.at), matches!(edit.change, Change::Insert(_))));
    chosen
}

/// Whether the word at `at` is right although `new` is more common there: "Good, see you", "at yours", "we'd been", "you
/// look good in that" and "does either of you".
fn is_fine(pieces: &[Piece], text: &str, at: usize, new: &str) -> bool {
    let old = text::key(&text[pieces[at].range.clone()]);
    let word = |at: usize| pieces.get(at).map_or("", |piece| piece.key.as_str());
    old == "good" && new == "well" && (at == 0 || pieces[at - 1].kind == Kind::Comma)
        || old == "yours" && new == "you"
        || old == "in" && new == "at" && at > 1 && word(at - 1) == "good" && word(at - 2).starts_with("look")
        || ["does", "has", "is"].contains(&old.as_str()) && ["either", "neither", "each"].contains(&word(at + 1))
        || RIGHT_AS_WELL.contains(&(old.as_str(), new))
        || new.strip_suffix("'ve").is_some_and(|start| old.strip_suffix("'d") == Some(start))
}

/// Afrikaans words that are right about as often as what the network puts in their place.
const RIGHT_AS_WELL: [(&str, &str); 14] = [
    ("aantekenings", "aantekeninge"),
    ("dié", "die"),
    ("hierdie", "die"),
    ("hul", "hulle"),
    ("julle", "jy"),
    ("na", "vir"),
    ("ná", "na"),
    ("nié", "nie"),
    ("nóg", "nog"),
    ("ten", "den"),
    ("voor", "vir"),
    ("vir", "voor"),
    ("waarvoor", "wat"),
    ("word", "is"),
];

fn is_article(word: &str) -> bool {
    ["a", "an"].contains(&word)
}

/// Whether the word at `at` is a name, in a language where hardly anything else has a capital.
fn is_name(judge: &Judge, text: &str, pieces: &[Piece], at: usize) -> bool {
    let typed = Typed::of(text[pieces[at].range.clone()].to_owned());
    let is_inside = at > 0 && matches!(pieces[at - 1].kind, Kind::Word | Kind::Comma);
    judge.words.changes_endings() && typed.starts_upper && !typed.is_upper && (is_inside || is_in(&typed.key, NAMES))
}

/// Whether the user writes `word` like that on purpose, or nothing is known about it, as about "'n".
fn is_own(judge: &Judge, word: &str) -> bool {
    is_only_learned(judge, word) || is_in(&text::key(word), SHORT)
}

fn is_only_learned(judge: &Judge, word: &str) -> bool {
    let key = text::key(word);
    // the list may know it only from texts, which says nothing against the user or their packs
    judge.is_wanted(&key) && judge.words.find(&key).is_none_or(|entry| entry.hidden)
}

/// How to write `key` in place of `old`, or `None` if this is a word that is not offered.
fn replacement(judge: &Judge, old: &str, key: &str, before: &str, is_first: bool) -> Option<String> {
    if key.starts_with('/') {
        return Some(key.to_owned());
    }
    // "Phones" and "Phone's"
    let stem = old.len() - old.chars().next_back().map_or(0, char::len_utf8);
    if key.strip_suffix("'s") == Some(&text::key(&old[..stem])) && old.ends_with(['s', 'S']) {
        return Some(format!("{}'{}", &old[..stem], &old[stem..]));
    }
    if let Some((stem, end)) = old.rsplit_once(['\'', '’'])
        && text::key(&format!("{stem}{end}")) == key
    {
        return Some(format!("{stem}{end}"));
    }
    let written = listed(judge, key, before)?;
    let old = Typed::of(old.to_owned());
    // "I" is always a capital
    let is_letter = old.key.chars().nth(1).is_none();
    Some(match is_letter {
        true if is_first && old.starts_upper => text::starting_upper(&written),
        true => written,
        false => old.match_case(&written),
    })
}

fn listed(judge: &Judge, key: &str, before: &str) -> Option<String> {
    let entry = judge.find(key).filter(|entry| !entry.hidden)?;
    Some(judge.write(&judge.before(before), entry).0)
}

/// Makes the `edits` in a sentence, and puts its spaces and capitals right.
fn rewrite(judge: &Judge, text: &str, pieces: &[Piece], edits: &[Edit]) -> String {
    let mut parts: Vec<Part> = Vec::with_capacity(pieces.len() + 1);
    let mut end = pieces[0].range.start;
    for (at, piece) in pieces.iter().enumerate() {
        let mut space = text[end..piece.range.start].to_owned();
        let is_after = |kinds: &[Kind]| at > 0 && kinds.contains(&pieces[at - 1].kind);
        if space.chars().all(|character| character == ' ') {
            if CLOSES.contains(&piece.kind) && !is_after(&[Kind::Other, Kind::Dash]) && at > 0 {
                space.clear();
            } else if space.len() > 1 || is_after(&[Kind::Comma]) && piece.kind == Kind::Word {
                space = " ".to_owned();
            }
        }
        parts.push(Part { space, text: text[piece.range.clone()].to_owned() });
        end = piece.range.end;
    }
    let first_word = pieces.iter().position(|piece| piece.kind == Kind::Word);
    let is_first = |at: usize| Some(at) == first_word;
    for edit in edits {
        let at = edit.at;
        let before = &text[..pieces.get(at).map_or(end, |piece| piece.range.start)];
        match &edit.change {
            Change::Replace(new) if pieces[at].kind == Kind::Word => {
                if let Some(new) = replacement(judge, &parts[at].text, new, before, is_first(at)) {
                    if new.starts_with('/') {
                        parts[at].space.clear();
                    }
                    parts[at].text = new;
                }
            }
            Change::Replace(new) => parts[at].text.clone_from(new),
            Change::Remove => remove(judge, &mut parts, at, is_first(at)),
            Change::Insert(new) => insert(judge, &mut parts, at, new, before, is_first(at)),
            &Change::Move(places) => {
                let to = at.saturating_add_signed(places);
                let (low, high) = (at.min(to), at.max(to));
                if is_first(low) {
                    parts[low].text = without_capital(judge, &parts[low].text);
                }
                let mut texts: Vec<String> =
                    parts[low..=high].iter_mut().map(|part| std::mem::take(&mut part.text)).collect();
                if at < to {
                    texts.rotate_left(1)
                } else {
                    texts.rotate_right(1)
                }
                parts[low..=high].iter_mut().zip(texts).for_each(|(part, text)| part.text = text);
            }
        }
    }
    if edits.is_empty() {
        for at in (1..pieces.len()).rev() {
            let key = text::key(&parts[at].text);
            if key == text::key(&parts[at - 1].text) && is_in(&key, NEVER_TWICE) {
                parts.remove(at);
            }
        }
    }
    let starts_with_word = first_word
        .is_some_and(|first| pieces[..first].iter().all(|piece| piece.kind == Kind::OpenQuote || piece.is_opening()));
    let mut words = parts.iter_mut().filter(|part| part.text.chars().any(char::is_alphanumeric));
    let mut first = words.next();
    // "'n Man"
    let is_article = |part: &Part| {
        text::without_article(&format!("{}{}", &text[..pieces[0].range.start], part.text)).len()
            <= pieces[0].range.start
    };
    if first.as_deref().is_some_and(is_article) {
        first = words.next();
    }
    if let Some(first) = first
        && starts_with_word
        && !is_only_learned(judge, &first.text)
    {
        first.text = text::starting_upper(&first.text);
    }
    parts.iter().flat_map(|part| [part.space.as_str(), &part.text]).collect()
}

fn remove(judge: &Judge, parts: &mut Vec<Part>, at: usize, is_first: bool) {
    let removed = parts.remove(at);
    let Some(next) = parts.get_mut(at) else { return };
    if at == 0 || next.space.is_empty() && !removed.space.is_empty() && next.text.starts_with(char::is_alphanumeric) {
        next.space = removed.space;
    }
    if is_first {
        next.text =
            listed(judge, &text::key(&next.text), "").map_or(next.text.clone(), |text| text::starting_upper(&text));
    }
}

fn insert(judge: &Judge, parts: &mut Vec<Part>, at: usize, new: &str, before: &str, is_first: bool) {
    let has = |quotes: &[char]| parts.iter().any(|part| part.text.contains(quotes));
    // the kind that the sentence already has
    let [open, close] = if has(&['«', '»']) {
        ["«", "»"]
    } else if has(&['„']) {
        ["„", "“"]
    } else if has(&['“', '”']) {
        ["“", "”"]
    } else {
        ["\"", "\""]
    };
    let is_word = new.starts_with(char::is_alphanumeric);
    if is_word || new.starts_with('/') {
        let Some(mut word) = (if is_word { listed(judge, new, before) } else { Some(new.to_owned()) }) else { return };
        let mut space = if is_word && at > 0 { " " } else { "" }.to_owned();
        if let Some(next) = parts.get_mut(at) {
            if is_first {
                next.text = without_capital(judge, &next.text);
                word = text::starting_upper(&word);
            }
            // what was before the next word is before this one now
            space = std::mem::replace(
                &mut next.space,
                if next.text.starts_with(char::is_alphanumeric) { " " } else { "" }.to_owned(),
            );
            // "Ek weet nie waar hy is nie."
            if space.is_empty() && is_word && at > 0 && parts[at - 1].text.ends_with(char::is_alphanumeric) {
                space = " ".to_owned();
            }
        }
        return parts.insert(at, Part { space, text: word });
    }
    match new {
        "¿" | "¡" | OPEN_QUOTE => {
            if let Some(next) = parts.get_mut(at) {
                next.text.insert_str(0, if new == OPEN_QUOTE { open } else { new });
            }
        }
        _ if at == 0 => {}
        CLOSE_QUOTE => parts[at - 1].text.push_str(close),
        "-" => {
            if let Some(next) = parts.get_mut(at) {
                next.space = "-".to_owned();
            }
        }
        mark => {
            parts[at - 1].text.push_str(mark);
            if let Some(next) = parts.get_mut(at).filter(|next| next.space.is_empty()) {
                next.space = " ".to_owned();
            }
        }
    }
}

/// `word` as it is written when it does not start the sentence any more.
fn without_capital(judge: &Judge, word: &str) -> String {
    let typed = Typed::of(word.to_owned());
    if typed.is_upper || !typed.starts_upper {
        return word.to_owned();
    }
    listed(judge, &typed.key, "a ").unwrap_or_else(|| word.to_owned())
}

/// A word, a space or a mark, for comparing texts.
fn units(text: &str) -> Vec<Range<usize>> {
    let mut units: Vec<Range<usize>> = Vec::new();
    let is_part = |character: char| character.is_alphanumeric() || text::is_apostrophe(character);
    let mut last = ' ';
    for (at, character) in text.char_indices() {
        let end = at + character.len_utf8();
        match units.last_mut() {
            Some(unit) if is_part(last) && is_part(character) || last == ' ' && character == ' ' && at > 0 => {
                unit.end = end
            }
            _ => units.push(at..end),
        }
        last = character;
    }
    units
}

/// What has to change to make `new` out of `old`, which starts at `base` in the text.
fn differences(old: &str, new: &str, base: usize, words: &[&Checked]) -> Vec<Fix> {
    if old == new {
        return Vec::new();
    }
    let (old_units, new_units) = (units(old), units(new));
    let same = |a: usize, b: usize| old[old_units[a].clone()] == new[new_units[b].clone()];
    let worth = |a: usize| if old[old_units[a].clone()].trim().is_empty() { 1 } else { 4 };
    // how much the rest of both has in common, where words count more than spaces
    let width = new_units.len() + 1;
    let mut common = vec![0u32; (old_units.len() + 1) * width];
    for a in (0..old_units.len()).rev() {
        let worth = worth(a);
        for b in (0..new_units.len()).rev() {
            let skipped = common[(a + 1) * width + b].max(common[a * width + b + 1]);
            common[a * width + b] =
                if same(a, b) { skipped.max(common[(a + 1) * width + b + 1] + worth) } else { skipped };
        }
    }
    // the parts that are different, as ranges of units
    let mut hunks: Vec<(Range<usize>, Range<usize>)> = Vec::new();
    let (mut a, mut b) = (0, 0);
    while a < old_units.len() || b < new_units.len() {
        let here = common[a * width + b];
        let is_same = a < old_units.len()
            && b < new_units.len()
            && same(a, b)
            && here == common[(a + 1) * width + b + 1] + worth(a);
        if is_same {
            (a, b) = (a + 1, b + 1);
            continue;
        }
        if hunks.last().is_none_or(|(old, new)| old.end != a || new.end != b) {
            hunks.push((a..a, b..b));
        }
        let hunk = hunks.last_mut().expect("it was just added");
        if a < old_units.len() && here == common[(a + 1) * width + b] {
            a += 1;
            hunk.0.end = a;
        } else {
            b += 1;
            hunk.1.end = b;
        }
    }
    let slice = |text: &str, units: &[Range<usize>], hunk: &Range<usize>| -> Range<usize> {
        let end = units.get(hunk.start).map_or(text.len(), |unit| unit.start);
        if hunk.is_empty() { end..end } else { units[hunk.start].start..units[hunk.end - 1].end }
    };
    // a word that went to another place, and the two quotes around something, only make sense together
    let mut index = 0;
    let mut moved = Vec::new();
    while index < hunks.len() {
        let partner = (index + 1..hunks.len()).rev().find(|&other| {
            let text = |hunk: &(Range<usize>, Range<usize>)| {
                (
                    old[slice(old, &old_units, &hunk.0)].trim().to_lowercase(),
                    new[slice(new, &new_units, &hunk.1)].trim().to_lowercase(),
                )
            };
            let (first, last) = (text(&hunks[index]), text(&hunks[other]));
            let is_word = |text: &str| text.chars().any(char::is_alphanumeric);
            let is_moved = |from: &str, to: &str| is_word(from) && from == to;
            let has_quote = |(old, new): &(String, String)| {
                new.contains(['"', '„', '“', '”']) && !old.contains(['"', '„', '“', '”'])
            };
            is_moved(&first.0, &last.1)
                || is_moved(&first.1, &last.0)
                || has_quote(&first) && has_quote(&last) && other == index + 1
        });
        if let Some(partner) = partner {
            let last = hunks.drain(index + 1..=partner).next_back().expect("there is at least one");
            hunks[index].0.end = last.0.end;
            hunks[index].1.end = last.1.end;
            moved.push(index);
        }
        index += 1;
    }
    let is_misspelled = |range: &Range<usize>| {
        words.iter().any(|word| {
            word.verdict == Verdict::Misspelled && word.range.start < range.end && range.start < word.range.end
        })
    };
    let fixes = hunks.iter().enumerate().map(|(index, hunk)| {
        let (from, to) = (slice(old, &old_units, &hunk.0), slice(new, &new_units, &hunk.1));
        let range = base + from.start..base + from.end;
        let letters = |text: &str| -> String {
            text.chars().filter(|character| character.is_alphanumeric()).flat_map(char::to_lowercase).collect()
        };
        let kind = if is_misspelled(&range) {
            FixKind::Spelling
        } else if letters(&old[from.clone()]) == letters(&new[to.clone()]) {
            FixKind::Marks
        } else if moved.contains(&index) {
            FixKind::Order
        } else {
            FixKind::Grammar
        };
        // "and/or" is one thing to change
        if new[to.clone()].trim_start().starts_with('/') {
            let start = old[..from.start].trim_end().rfind(char::is_whitespace).map_or(0, |space| space + 1);
            let text = format!("{}{}", old[start..from.start].trim_end(), new[to].trim());
            return Fix { range: base + start..base + from.end, text, others: Vec::new(), kind, is_certain: true };
        }
        let others = words
            .iter()
            .filter(|word| word.is_certain && word.range == range && word.suggestions[0] == new[to.clone()]);
        let others = others.flat_map(|word| word.suggestions[1..].to_vec()).collect();
        Fix { range, text: new[to].to_owned(), others, kind, is_certain: true }
    });
    fixes.collect()
}
