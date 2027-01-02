// SPDX-License-Identifier: GPL-3.0-only
//! Finds mistakes in the grammar of a sentence: wrong forms, missing and extra words and marks, and words in the wrong
//! place.
//!
//! A small network reads the whole sentence at once, so that every word is judged by all the others, before and behind
//! it. It says three things about each of them: which other word should be there, what is missing before it, and how far
//! it has to move. A word can only become one that is related to it or often mixed up with it, like "go" and "goes" or
//! "our" and "/or", or go away. It was trained on right sentences with the mistakes that people make, in all languages at
//! once.
//!
//! The file is made by `tools/build_grammar.py`. It starts with [`MAGIC`] and the numbers in [`Sizes`]. After that come
//! the tables of the network, each with a scale for every row and then the rows in single bytes, and what to add to their
//! results. At last there is what a word can become, for each language, and the words themselves.

use std::ops::Range;
use std::sync::Arc;

use crate::data::Data;
use crate::net::{Reader, Table};
use crate::recent::Recent;
use crate::text;

const MAGIC: &[u8; 8] = b"FlkGra01";
/// How many languages it knows. Each has its own list of what a word can become.
const LANGUAGES: usize = 2;
/// How far apart two words can be for their distance to matter.
const REACH: usize = 12;
/// How many places a word can move to either side.
const FARTHEST: usize = 6;
/// How many letters the start and the end of a word have.
const PART: usize = 3;
/// Longer sentences are left alone, they were not in the training.
const LONGEST: usize = 60;
/// How many unknown words a sentence can have, as a share. With more it is in another language or no sentence at all.
const MOST_UNKNOWN: f32 = 0.34;

/// The first rows of the table are for everything that is not a word, in this order.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Kind {
    Unknown,
    Number,
    Other,
    Comma,
    Semicolon,
    Colon,
    Period,
    Question,
    Exclamation,
    Ellipsis,
    Hyphen,
    Dash,
    OpenBracket,
    CloseBracket,
    OpenQuote,
    CloseQuote,
    /// The end of a sentence.
    End,
    /// The end of what was written so far.
    More,
    Word,
}

const FIRST_WORD: usize = Kind::Word as usize;

/// The marks at the start of Spanish questions and exclamations.
const OPENING: [char; 2] = ['¿', '¡'];

/// Short words that end with a period inside a sentence.
const ABBREVIATIONS: &str = " z.b d.h u.a o.ä bzw usw ca dr mr mrs ms nr vs st prof inkl evtl ggf vgl etc e.g i.e sog mio \
     mrd tel str bspw jr approx sr sra srta dra ud uds av avda núm pág aprox p.ej ee.uu т.е т.к т.д т.п т.н н.э др пр гг вв г в \
     ул руб тыс млн млрд стр см напр проф ";

/// A word, a mark or a number of a text.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Piece {
    pub kind: Kind,
    pub range: Range<usize>,
    /// The word as it is looked up.
    pub key: String,
}

impl Piece {
    /// Whether this is a mark at the start of a Spanish sentence.
    pub fn is_opening(&self) -> bool {
        self.key.starts_with(OPENING)
    }
}

/// What should change at one place of a sentence.
#[derive(Clone, Debug, PartialEq)]
pub(crate) enum Change {
    /// Another word or mark belongs in place of this one.
    Replace(String),
    Remove,
    /// This is missing before it.
    Insert(String),
    /// It belongs this many places further on, or back if negative.
    Move(isize),
}

/// Everything that counts about the pieces of a sentence: the number of each, its key, and its capitals, see [`case_of`]. The
/// last one is for the end.
type Sentence = Vec<(usize, String, usize)>;

/// A change to the piece with the number `at`, and how likely it is right, from 0 to 1.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Edit {
    pub at: usize,
    pub change: Change,
    pub likelihood: f32,
}

struct Sizes {
    /// How many rows the table of words has.
    known: usize,
    /// How many numbers a word has, and how many a place in the sentence.
    word: usize,
    width: usize,
    heads: usize,
    inner: usize,
    layers: usize,
    /// How many rows there are for the starts of words, and as many for their ends.
    parts: usize,
}

struct Layer {
    /// What to look for, what can be found, and what to take from there.
    look: Table,
    out: Table,
    /// How much each distance counts, for each head.
    distances: Vec<f32>,
    scales: [Vec<f32>; 2],
    inner: Table,
    inner_bias: Vec<f32>,
    result: Table,
}

/// What a word of one language can become.
struct Choices {
    /// Where the list of each word starts in the file, as numbers of four bytes, and one end.
    starts: usize,
    /// The numbers of the words in all lists.
    words: usize,
    /// Whether each word can be too much, one byte each.
    removable: usize,
}

pub struct Grammar {
    data: Data,
    sizes: Sizes,
    words: Table,
    parts: Table,
    cases: Table,
    word_bias: Vec<f32>,
    input: Table,
    input_scale: Vec<f32>,
    layers: Vec<Layer>,
    output_scale: Vec<f32>,
    choose: Table,
    /// How much speaks for the word that is there, and for no word at all.
    keep: Table,
    keep_bias: Vec<f32>,
    insert: Table,
    insert_bias: Vec<f32>,
    shift: Table,
    shift_bias: Vec<f32>,
    choices: Vec<Choices>,
    /// How much more likely each word is in the second language than in the first, one signed byte each.
    leanings: usize,
    /// What can be missing. The first one is nothing.
    missing: Vec<String>,
    /// Where each word starts in the file, and one end.
    word_starts: Vec<u32>,
    /// All edits of the latest sentences. The same ones are read again with other limits, and each time that the text around
    /// them changes.
    recent: Recent<Sentence, Arc<[Edit]>, 64>,
}

impl Grammar {
    /// Reads a file made by `tools/build_grammar.py`. Returns `None` if it is something else.
    pub fn read(data: impl Into<Data>) -> Option<Self> {
        let data = data.into();
        let mut reader = Reader::new(&data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let mut number = || reader.number();
        let sizes = Sizes {
            known: number()?,
            word: number()?,
            width: number()?,
            heads: number()?,
            inner: number()?,
            layers: number()?,
            parts: number()?,
        };
        let (missing, choices, text) = (number()?, [(); LANGUAGES].map(|()| number()), number()?);
        let Sizes { known, word, width, heads, inner, .. } = sizes;
        let is_usable = known > FIRST_WORD && sizes.parts > 1 && heads > 0 && width % heads == 0 && missing > 0;
        if !is_usable {
            return None;
        }
        let words = reader.table(known, word)?;
        let parts = reader.table(sizes.parts.checked_mul(2)?, word)?;
        let cases = reader.table(3, word)?;
        let word_bias = reader.floats(known)?;
        let input = reader.table(word, width)?;
        let input_scale = reader.floats(width)?;
        let mut layers = Vec::new();
        for _ in 0..sizes.layers {
            layers.push(Layer {
                look: reader.table(width, width.checked_mul(3)?)?,
                out: reader.table(width, width)?,
                distances: reader.floats(heads.checked_mul(2 * REACH + 1)?)?,
                scales: [reader.floats(width)?, reader.floats(width)?],
                inner: reader.table(width, inner)?,
                inner_bias: reader.floats(inner)?,
                result: reader.table(inner, width)?,
            });
        }
        let output_scale = reader.floats(width)?;
        let choose = reader.table(width, word)?;
        let (keep, keep_bias) = (reader.table(width, 2)?, reader.floats(2)?);
        let (insert, insert_bias) = (reader.table(width, missing)?, reader.floats(missing)?);
        let moves = 2 * FARTHEST + 1;
        let (shift, shift_bias) = (reader.table(width, moves)?, reader.floats(moves)?);
        let mut all_choices = Vec::new();
        for count in choices {
            let count = count?;
            let starts = reader.at();
            let mut last = 0;
            for _ in 0..=known {
                let start = reader.number()?;
                if start < last || start > count {
                    return None;
                }
                last = start;
            }
            let words = reader.at();
            for _ in 0..count {
                if reader.number()? >= known {
                    return None;
                }
            }
            let removable = reader.at();
            reader.bytes(known)?;
            all_choices.push(Choices { starts, words, removable });
        }
        let leanings = reader.at();
        reader.bytes(known)?;
        let start = reader.at();
        let lines = str::from_utf8(reader.bytes(text)?).ok()?;
        if !reader.is_at_end() {
            return None;
        }
        // first what can be missing, and then the words
        let missing: Vec<String> = lines.split('\n').take(missing).map(str::to_owned).collect();
        let start = start + missing.iter().map(|word| word.len() + 1).sum::<usize>();
        let mut word_starts = vec![start as u32];
        word_starts.extend((start..data.len()).filter(|&at| data[at] == b'\n').map(|at| at as u32 + 1));
        word_starts.push(data.len() as u32 + 1);
        (word_starts.len() == known - FIRST_WORD + 1).then_some(Grammar {
            data,
            sizes,
            words,
            parts,
            cases,
            word_bias,
            input,
            input_scale,
            layers,
            output_scale,
            choose,
            keep,
            keep_bias,
            insert,
            insert_bias,
            shift,
            shift_bias,
            choices: all_choices,
            leanings,
            missing,
            word_starts,
            recent: Recent::default(),
        })
    }

    fn word(&self, number: usize) -> &str {
        let index = number - FIRST_WORD;
        let range = self.word_starts[index] as usize..self.word_starts[index + 1] as usize - 1;
        str::from_utf8(&self.data[range]).unwrap_or_default()
    }

    fn find(&self, key: &str) -> Option<usize> {
        let (mut low, mut high) = (FIRST_WORD, self.sizes.known);
        while low < high {
            let middle = low + (high - low) / 2;
            if self.word(middle) < key { low = middle + 1 } else { high = middle }
        }
        (low < self.sizes.known && self.word(low) == key).then_some(low)
    }

    /// The number of the row of a piece. Zero for unknown words.
    fn number(&self, piece: &Piece) -> usize {
        if piece.kind != Kind::Word {
            // a network that knows Spanish has rows for these
            let own = piece.is_opening().then(|| self.find(&piece.key)).flatten();
            return own.unwrap_or(piece.kind as usize);
        }
        let shared = || if piece.key.ends_with(SHORT_IS) { self.find(SHORT_IS) } else { None };
        self.find(&piece.key).or_else(shared).unwrap_or(0)
    }

    /// Adds up the rows that stand for a word: its own, and those of its end and its start.
    fn add_word(&self, number: usize, key: &str, output: &mut [f32]) {
        let mut add = |table: &Table, row: usize| {
            output.iter_mut().zip(table.row(&self.data, row)).for_each(|(output, value)| *output += value);
        };
        add(&self.words, number);
        // everything else shares the first row of each kind of part
        let is_word = number == Kind::Unknown as usize || number >= FIRST_WORD;
        let end = key.char_indices().rev().take(PART).last().map_or(0, |(index, _)| index);
        let start = key.char_indices().nth(PART).map_or(key.len(), |(index, _)| index);
        let count = self.sizes.parts;
        add(&self.parts, if is_word { 1 + hash(&format!("-{}", &key[end..])) % (count - 1) } else { 0 });
        add(
            &self.parts,
            count * usize::from(is_word) + if is_word { hash(&format!("{}-", &key[..start])) % count } else { 0 },
        );
    }

    /// Whether it is the one for English and German. In the others, no word of one of the two places has choices.
    pub(crate) fn has_two_languages(&self) -> bool {
        self.choices.iter().all(|choices| choices.words < choices.removable)
    }

    /// Which language a sentence is in: 0 for English and 1 for German.
    pub(crate) fn language(&self, pieces: &[Piece]) -> usize {
        self.language_of(&pieces.iter().map(|piece| self.number(piece)).collect::<Vec<usize>>())
    }

    fn language_of(&self, numbers: &[usize]) -> usize {
        let leaning: f32 = numbers.iter().map(|&number| f32::from(self.data[self.leanings + number] as i8)).sum();
        usize::from(leaning > 0.0)
    }

    /// Finds everything that is likely wrong in a sentence, where `text` is all of the text that `pieces` are from.
    /// If it is not `finished`, more words may follow. Only changes with a likelihood of `least` or more are returned.
    pub(crate) fn edits(&self, text: &str, pieces: &[Piece], finished: bool, least: f32) -> Vec<Edit> {
        if pieces.is_empty() || pieces.len() > LONGEST {
            return Vec::new();
        }
        let row = |piece: &Piece| (self.number(piece), piece.key.clone(), case_of(piece, &text[piece.range.clone()]));
        let mut sentence: Sentence = pieces.iter().map(row).collect();
        let words = pieces.iter().filter(|piece| piece.kind == Kind::Word).count();
        let unknown = sentence.iter().filter(|piece| piece.0 == Kind::Unknown as usize).count();
        if words < 2 || unknown as f32 > MOST_UNKNOWN * words as f32 {
            return Vec::new();
        }
        sentence.push((if finished { Kind::End } else { Kind::More } as usize, String::new(), 0));
        let edits = self.recent.answer(sentence, |sentence| self.all_edits(sentence).into());
        edits.iter().filter(|edit| edit.likelihood >= least).cloned().collect()
    }

    /// The same with all changes that are likelier than what is there, however unlikely they are.
    fn all_edits(&self, sentence: &[(usize, String, usize)]) -> Vec<Edit> {
        let end = sentence.len() - 1;
        let numbers: Vec<usize> = sentence[..end].iter().map(|piece| piece.0).collect();
        let language = self.language_of(&numbers);
        let places = self.read_sentence(sentence);
        let mut edits = Vec::new();
        for (at, (place, (number, key, _))) in places.chunks_exact(self.sizes.width).zip(sentence).enumerate() {
            let mut add = |change, likelihood| edits.push(Edit { at, change, likelihood });
            if let Some((choice, share)) = best(&self.result(&self.insert, &self.insert_bias, place), 0) {
                add(Change::Insert(self.missing[choice].clone()), share);
            }
            if at == end {
                break;
            }
            if let Some((choice, share)) = best(&self.result(&self.shift, &self.shift_bias, place), FARTHEST) {
                add(Change::Move(choice as isize - FARTHEST as isize), share);
            }
            if *number != Kind::Unknown as usize {
                self.choose(language, place, *number, key, &mut add);
            }
        }
        edits
    }

    /// Passes on what should be in place of the word with this `number`, if it is something else.
    fn choose(&self, language: usize, place: &[f32], number: usize, key: &str, add: &mut impl FnMut(Change, f32)) {
        let read = |at: usize| u32::from_le_bytes(self.data[at..at + 4].try_into().unwrap_or_default()) as usize;
        let Choices { starts, words, removable } = self.choices[language];
        let others = read(starts + 4 * number)..read(starts + 4 * number + 4);
        let can_go = self.data[removable + number] != 0;
        if others.is_empty() && !can_go {
            return;
        }
        let mut wanted = vec![0.0; self.sizes.word];
        self.choose.add(&self.data, 0, &mut wanted, place.iter().copied());
        let keep = self.result(&self.keep, &self.keep_bias, place);
        let score = |number: usize, key: &str| {
            let mut row = vec![0.0; self.sizes.word];
            self.add_word(number, key, &mut row);
            row.iter().zip(&wanted).map(|(a, b)| a * b).sum::<f32>() + self.word_bias[number]
        };
        let others: Vec<usize> = others.map(|index| read(words + 4 * index)).collect();
        let own = if number >= FIRST_WORD { self.word(number) } else { key };
        let mut scores = vec![score(number, own) + keep[0]];
        scores.extend(others.iter().map(|&other| score(other, if other < FIRST_WORD { "" } else { self.word(other) })));
        if can_go {
            scores.push(keep[1]);
        }
        if let Some((choice, share)) = best(&scores, 0) {
            let name = |&other: &usize| match self.name(other).as_str() {
                SHORT_IS => format!("{}{SHORT_IS}", key.strip_suffix('s').unwrap_or(key)),
                PLURAL => format!("{}s", key.strip_suffix(SHORT_IS).unwrap_or(key)),
                name => name.to_owned(),
            };
            add(others.get(choice - 1).map_or(Change::Remove, |other| Change::Replace(name(other))), share);
        }
    }

    /// The word or mark with this number as it is written in lowercase.
    fn name(&self, number: usize) -> String {
        const MARKS: [&str; FIRST_WORD] =
            ["", "", "", ",", ";", ":", ".", "?", "!", "…", "-", "–", "(", ")", OPEN_QUOTE, CLOSE_QUOTE, "", ""];
        MARKS.get(number).map_or_else(|| self.word(number), |mark| mark).to_owned()
    }

    fn result(&self, table: &Table, bias: &[f32], place: &[f32]) -> Vec<f32> {
        let mut result = bias.to_vec();
        table.add(&self.data, 0, &mut result, place.iter().copied());
        result
    }

    /// Runs the network. Returns what it makes of each piece and of the end, one after the other.
    fn read_sentence(&self, sentence: &[(usize, String, usize)]) -> Vec<f32> {
        let Sizes { word, width, heads, inner, .. } = self.sizes;
        let count = sentence.len();
        let mut places = vec![0.0; count * width];
        for ((number, key, case), place) in sentence.iter().zip(places.chunks_exact_mut(width)) {
            let mut row = vec![0.0; word];
            self.add_word(*number, key, &mut row);
            row.iter_mut().zip(self.cases.row(&self.data, *case)).for_each(|(row, value)| *row += value);
            self.input.add(&self.data, 0, place, row.into_iter());
            normalize(place, &self.input_scale);
        }
        let head_width = width / heads;
        for layer in &self.layers {
            let mut looks = vec![0.0; count * 3 * width];
            for (place, look) in places.chunks_exact(width).zip(looks.chunks_exact_mut(3 * width)) {
                let mut place = place.to_vec();
                normalize(&mut place, &layer.scales[0]);
                layer.look.add(&self.data, 0, look, place.into_iter());
            }
            let part = |at: usize, kind: usize, head: usize| {
                let start = (at * 3 + kind) * width + head * head_width;
                &looks[start..start + head_width]
            };
            for at in 0..count {
                let mut taken = vec![0.0; width];
                for (head, taken) in taken.chunks_exact_mut(head_width).enumerate() {
                    let query = part(at, 0, head);
                    let distances = &layer.distances[head * (2 * REACH + 1)..];
                    let weights: Vec<f32> = (0..count)
                        .map(|other| {
                            let fit: f32 = query.iter().zip(part(other, 1, head)).map(|(a, b)| a * b).sum();
                            let distance = (other + REACH).saturating_sub(at).min(2 * REACH);
                            fit / (head_width as f32).sqrt() + distances[distance]
                        })
                        .collect();
                    for (other, share) in shares(&weights).into_iter().enumerate() {
                        taken.iter_mut().zip(part(other, 2, head)).for_each(|(taken, value)| *taken += share * value);
                    }
                }
                let place = &mut places[at * width..(at + 1) * width];
                layer.out.add(&self.data, 0, place, taken.into_iter());
                let mut input = place.to_vec();
                normalize(&mut input, &layer.scales[1]);
                let mut between = layer.inner_bias.clone();
                debug_assert_eq!(between.len(), inner);
                layer.inner.add(&self.data, 0, &mut between, input.into_iter());
                layer.result.add(&self.data, 0, place, between.into_iter().map(|value| value.max(0.0)));
            }
        }
        places.chunks_exact_mut(width).for_each(|place| normalize(place, &self.output_scale));
        places
    }
}

/// How a missing quote is named, whatever it looks like in the text.
/// Stands for all words like "phone's" that have no row of their own, and for what "phones" can become.
const SHORT_IS: &str = "'s";
/// Stands for "phones" where "phone's" was written.
const PLURAL: &str = "-'s";

pub(crate) const OPEN_QUOTE: &str = "<open>";
pub(crate) const CLOSE_QUOTE: &str = "<close>";

/// The likeliest choice and how likely it is, unless that is the `usual` one.
fn best(scores: &[f32], usual: usize) -> Option<(usize, f32)> {
    let shares = shares(scores);
    let (choice, &share) = shares.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1))?;
    (choice != usual).then_some((choice, share))
}

pub(crate) fn shares(scores: &[f32]) -> Vec<f32> {
    let most = scores.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let mut shares: Vec<f32> = scores.iter().map(|score| (score - most).exp()).collect();
    let total: f32 = shares.iter().sum();
    shares.iter_mut().for_each(|share| *share /= total);
    shares
}

fn normalize(values: &mut [f32], scales: &[f32]) {
    let square = values.iter().map(|value| value * value).sum::<f32>() / values.len() as f32;
    let factor = 1.0 / (square + 1e-6).sqrt();
    values.iter_mut().zip(scales).for_each(|(value, scale)| *value *= factor * scale);
}

fn hash(text: &str) -> usize {
    let hash = text.bytes().fold(0x811C_9DC5_u32, |hash, byte| (hash ^ u32::from(byte)).wrapping_mul(0x0100_0193));
    (hash ^ (hash >> 15)) as usize
}

/// 0 for a word in lowercase, 1 for one with a capital, and 2 if there is nothing else.
fn case_of(piece: &Piece, written: &str) -> usize {
    if piece.kind != Kind::Word || !written.chars().any(char::is_uppercase) {
        0
    } else if written.chars().nth(1).is_some() && !written.chars().any(char::is_lowercase) {
        2
    } else {
        1
    }
}

/// Splits a text into sentences, and those into pieces. The marks that end a sentence belong to it.
pub(crate) fn sentences(text: &str) -> Vec<Vec<Piece>> {
    let mut sentences = Vec::new();
    let mut sentence: Vec<Piece> = Vec::new();
    let mut has_ended = false;
    let mut at = 0;
    while let Some(first) = text[at..].chars().next() {
        if first == '\n' {
            sentences.push(std::mem::take(&mut sentence));
            has_ended = false;
        }
        let Some(piece) = piece_at(text, at) else {
            at += first.len_utf8();
            continue;
        };
        at = piece.range.end;
        let is_mark = matches!(piece.kind, Kind::Period | Kind::Question | Kind::Exclamation | Kind::Ellipsis);
        if has_ended && !is_mark && !matches!(piece.kind, Kind::CloseQuote | Kind::CloseBracket) {
            sentences.push(std::mem::take(&mut sentence));
            has_ended = false;
        }
        if is_mark && !has_ended {
            let last = sentence.last().map_or("", |last| &text[last.range.clone()]);
            has_ended = piece.kind != Kind::Period || !continues(last, text[at..].len() > 1);
        }
        sentence.push(piece);
    }
    sentences.push(sentence);
    sentences.retain(|sentence| !sentence.is_empty());
    sentences
}

/// Whether a period behind `last` does not end the sentence.
fn continues(last: &str, has_more: bool) -> bool {
    let is_short_number = !last.is_empty() && last.len() < 3 && last.bytes().all(|byte| byte.is_ascii_digit());
    let is_abbreviation = !last.is_empty() && ABBREVIATIONS.contains(&format!(" {} ", text::key(last)));
    is_abbreviation || is_short_number && has_more
}

/// Reads what starts at `at`, or `None` if that is nothing that counts, such as a space.
fn piece_at(text: &str, at: usize) -> Option<Piece> {
    let rest = &text[at..];
    let first = rest.chars().next()?;
    let one = first.len_utf8();
    let while_in = |marks: &str| rest.find(|c| !marks.contains(c)).unwrap_or(rest.len());
    let before = text[..at].chars().next_back();
    let is_open_before = before.is_none_or(char::is_whitespace);
    let after = |length: usize| rest[length..].chars().next();
    let (kind, length) = match first {
        _ if first.is_alphanumeric() => {
            let length = end_of_word(rest);
            let kind = match &rest[..length] {
                word if is_word(word) => Kind::Word,
                _ if first.is_numeric() => Kind::Number,
                _ => Kind::Other,
            };
            (kind, length)
        }
        '/' if choice_after_slash(rest).is_some() => (Kind::Word, choice_after_slash(rest)?),
        '"' | '“' | '”' | '„' | '«' | '»' | '‟' => {
            let is_open_side = is_open_before || matches!(before, Some('(' | '-' | '–' | '—'));
            let is_followed = after(one).is_some_and(|next| !next.is_whitespace());
            (if first == '„' || is_followed && is_open_side { Kind::OpenQuote } else { Kind::CloseQuote }, one)
        }
        '.' => {
            let length = while_in(".");
            (if length == 1 { Kind::Period } else { Kind::Ellipsis }, length)
        }
        '…' => (Kind::Ellipsis, one),
        '!' | '?' => {
            let length = while_in("!?");
            (if rest[..length].contains('?') { Kind::Question } else { Kind::Exclamation }, length)
        }
        ',' => (Kind::Comma, one),
        ';' => (Kind::Semicolon, one),
        ':' => (Kind::Colon, one),
        '(' => (Kind::OpenBracket, one),
        ')' => (Kind::CloseBracket, one),
        '–' | '—' => (Kind::Dash, one),
        '-' => {
            let stands_alone = is_open_before && after(one).is_none_or(char::is_whitespace);
            (if stands_alone { Kind::Dash } else { Kind::Hyphen }, one)
        }
        '\'' | '’' | '‘' | '*' | '~' | '_' => return None,
        _ if first.is_whitespace() => return None,
        _ => (Kind::Other, one),
    };
    let has_key = kind == Kind::Word || OPENING.contains(&first);
    let key = if has_key { text::key(&rest[..length]) } else { String::new() };
    Some(Piece { kind, range: at..at + length, key })
}

/// Where "/or" ends if `text` starts with it. It is a word of its own, so that "and our" can become "and/or".
fn choice_after_slash(text: &str) -> Option<usize> {
    ["/oder", "/or"].into_iter().map(str::len).zip(["/oder", "/or"]).find_map(|(length, word)| {
        let rest = text.strip_prefix(word)?;
        rest.chars().next().is_none_or(|next| !next.is_alphanumeric() && next != '_').then_some(length)
    })
}

fn end_of_word(text: &str) -> usize {
    let mut end = 0;
    let mut characters = text.char_indices().peekable();
    while let Some((index, character)) = characters.next() {
        if character.is_alphanumeric() {
            end = index + character.len_utf8();
            continue;
        }
        let next = characters.peek().map(|(_, next)| *next);
        let joins = if text::is_apostrophe(character) {
            next.is_some_and(char::is_alphabetic)
        } else {
            matches!(character, '.' | '@' | '/' | ':' | '&' | '_') && next.is_some_and(char::is_alphanumeric)
        };
        if !joins || choice_after_slash(&text[index..]).is_some() {
            break;
        }
    }
    end
}

/// Whether all of `text` is letters and apostrophes.
fn is_word(text: &str) -> bool {
    text.chars().all(|character| character.is_alphabetic() || text::is_apostrophe(character))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A network that knows "go", "goes" and "/or". The first two can become each other, and "goes" can be too much.
    fn tiny() -> Vec<u8> {
        let words = ["/or", "go", "goes"];
        let (known, word, width, heads, inner, layers, parts) = (FIRST_WORD + words.len(), 2, 4, 2, 3, 1, 5);
        let missing = ["", ","];
        let text = [&missing[..], &words[..]].concat().join("\n");
        let mut data = MAGIC.to_vec();
        let numbers = |data: &mut Vec<u8>, numbers: &[usize]| {
            numbers.iter().for_each(|&number| data.extend((number as u32).to_le_bytes()));
        };
        numbers(&mut data, &[known, word, width, heads, inner, layers, parts, missing.len(), 2, 0, text.len()]);
        let table = |data: &mut Vec<u8>, rows: usize, width: usize| {
            (0..rows).for_each(|_| data.extend(0.01f32.to_le_bytes()));
            data.extend((0..rows * width).map(|at| (at % 7) as u8 * 30));
        };
        let floats = |data: &mut Vec<u8>, count: usize| {
            (0..count).for_each(|at| data.extend((at as f32 / 10.0).to_le_bytes()));
        };
        [known, 2 * parts, 3].into_iter().for_each(|rows| table(&mut data, rows, word));
        floats(&mut data, known);
        table(&mut data, word, width);
        floats(&mut data, width);
        table(&mut data, width, 3 * width);
        table(&mut data, width, width);
        [heads * (2 * REACH + 1), width, width].into_iter().for_each(|count| floats(&mut data, count));
        table(&mut data, width, inner);
        floats(&mut data, inner);
        table(&mut data, inner, width);
        floats(&mut data, width);
        table(&mut data, width, word);
        for results in [2, missing.len(), 2 * FARTHEST + 1] {
            table(&mut data, width, results);
            floats(&mut data, results);
        }
        let (go, goes) = (FIRST_WORD + 1, FIRST_WORD + 2);
        let starts: Vec<usize> = (0..=known).map(|at| at.saturating_sub(go)).collect();
        numbers(&mut data, &starts);
        numbers(&mut data, &[goes, go]);
        data.extend((0..known).map(|at| u8::from(at == goes)));
        numbers(&mut data, &vec![0; known + 1]);
        data.extend(vec![0; known]);
        data.extend(vec![0; known]);
        data.extend(text.as_bytes());
        data
    }

    #[test]
    fn words_only_become_what_they_can() {
        let grammar = Grammar::read(tiny()).unwrap();
        let text = "Go goes, go/or go.";
        let pieces = sentences(text).remove(0);
        assert_eq!(pieces.len(), 7);
        let edits = grammar.edits(text, &pieces, true, 0.0);
        assert!(!edits.is_empty());
        for edit in edits {
            assert!((0.0..=1.0).contains(&edit.likelihood));
            match edit.change {
                Change::Replace(word) => match pieces[edit.at].key.as_str() {
                    "go" => assert_eq!(word, "goes"),
                    "goes" => assert_eq!(word, "go"),
                    other => panic!("{other:?} can't become {word}"),
                },
                Change::Remove => assert_eq!(pieces[edit.at].key, "goes"),
                Change::Insert(mark) => assert_eq!(mark, ","),
                Change::Move(places) => assert!(places != 0 && places.unsigned_abs() <= FARTHEST),
            }
        }
    }

    #[test]
    fn reads_only_whole_files() {
        let data = tiny();
        for end in 0..data.len() {
            assert!(Grammar::read(data[..end].to_vec()).is_none(), "cut off after {end} bytes");
        }
        assert!(Grammar::read([data, vec![0]].concat()).is_none());
    }

    #[test]
    fn takes_a_text_apart() {
        let show = |text: &str| -> Vec<String> {
            let sentences = sentences(text);
            let show = |pieces: Vec<Piece>| {
                pieces.iter().map(|piece| &text[piece.range.clone()]).collect::<Vec<_>>().join("|")
            };
            sentences.into_iter().map(show).collect()
        };
        assert_eq!(
            show("It’s 5pm, e.g. now... Go to example.com!?"),
            ["It’s|5pm|,|e.g|.|now|...", "Go|to|example.com|!?"]
        );
        assert_eq!(show("er/sie und/oder a-b – c\nneu"), ["er/sie|und|/oder|a|-|b|–|c", "neu"]);
        assert!(show(" \n* ").is_empty());
        let kinds = |text: &str| sentences(text).concat().iter().map(|piece| piece.kind).collect::<Vec<_>>();
        assert_eq!(kinds("\"a\""), [Kind::OpenQuote, Kind::Word, Kind::CloseQuote]);
        assert_eq!(kinds("„a“ 😀 12"), [Kind::OpenQuote, Kind::Word, Kind::CloseQuote, Kind::Other, Kind::Number]);
    }
}
