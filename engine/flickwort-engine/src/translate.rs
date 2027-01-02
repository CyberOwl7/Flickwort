// SPDX-License-Identifier: GPL-3.0-only
//! Translates texts from one language into another, on the phone.
//!
//! The networks are the ones that Firefox translates websites with. Mozilla trains and publishes them, and they are used
//! here just as they are, see [`marian`](crate::marian). One part reads a whole sentence at once, and another one writes
//! the translation piece by piece, always the likeliest next one. A piece is a word or a part of it.

use std::collections::HashMap;
use std::ops::Range;

use crate::data::Data;
use crate::grammar;
use crate::marian::{Bytes, Kind, Model, Piece, Vocabulary};
use crate::text;

/// How many numbers are multiplied at once.
const GROUP: usize = 32;
/// How many heads the networks have. Their files don't say that in a way that is easy to read.
const HEADS: usize = 8;
/// The largest number that goes into a table while it is computed.
const FINEST: f32 = 2047.0;
/// The end of a sentence is a piece too.
const END: usize = 0;
/// What no piece has.
const UNKNOWN: usize = 1;
/// What SentencePiece writes for a space.
const SPACE: char = '▁';
/// How much worse than the worst piece it is to spell out a character in bytes.
const SPELL_OUT: f32 = 10.0;
/// Longer sentences are cut, because there were few in the training. In pieces.
const LONGEST: usize = 120;
/// How much longer than a sentence its translation can become.
const MOST_GROWTH: usize = 3;
const MOST_MORE: usize = 12;
/// What to add before the root of a variance.
const LEAST_VARIANCE: f32 = 1e-6;

/// The weights from one layer to the next, one row for each result, and what to add.
struct Table {
    weights: Bytes,
    bias: Vec<f32>,
}

/// Keeps the numbers of a layer in a small range.
struct Norm {
    scale: Vec<f32>,
    bias: Vec<f32>,
}

/// Looks for what matters in a sentence.
struct Attention {
    query: Table,
    key: Table,
    value: Table,
    out: Table,
    norm: Norm,
}

struct Inner {
    first: Table,
    second: Table,
    norm: Norm,
}

/// Remembers what was written so far.
struct Memory {
    input: Table,
    forget: Table,
    norm: Norm,
}

struct ReadingLayer {
    look: Attention,
    inner: Inner,
}

struct WritingLayer {
    memory: Memory,
    look: Attention,
    inner: Inner,
}

struct Network {
    data: Data,
    /// How many numbers there are for each place.
    width: usize,
    /// What each piece means, both when it is read and when it is written.
    pieces: Table,
    readers: Vec<ReadingLayer>,
    writers: Vec<WritingLayer>,
}

impl Network {
    /// Finds all tables in a file of Mozilla's. The names are those of Marian. Returns `None` if one is missing.
    fn read(data: Data) -> Option<Self> {
        let model = Model::read(&data)?;
        let &[_, width] = &model.bytes("Wemb")?.shape;
        let inner = model.floats("encoder_l1_ffn_b1")?.len();
        if width == 0 || width % GROUP != 0 || width % HEADS != 0 || inner % GROUP != 0 {
            return None;
        }
        // the ones between two layers are stored with a row for each result
        let table = |name: String, outputs: usize, inputs: usize, bias: Option<String>| {
            let bias =
                bias.map_or(Some(Vec::new()), |bias| model.floats(&bias).filter(|bias| bias.len() == outputs))?;
            let weights = model.bytes(&name).filter(|weights| weights.shape == [inputs, outputs])?;
            Some(Table { weights: Bytes { shape: [outputs, inputs], ..weights }, bias })
        };
        let norm = |name: String| {
            let floats = |kind: &str| model.floats(&format!("{name}_ln_{kind}")).filter(|floats| floats.len() == width);
            Some(Norm { scale: floats("scale")?, bias: floats("bias")? })
        };
        let attention = |name: String| {
            let part = |part: &str| table(format!("{name}_W{part}"), width, width, Some(format!("{name}_b{part}")));
            let (query, key, value, out) = (part("q")?, part("k")?, part("v")?, part("o")?);
            Some(Attention { query, key, value, out, norm: norm(format!("{name}_Wo"))? })
        };
        let between = |name: String| {
            let first = table(format!("{name}_W1"), inner, width, Some(format!("{name}_b1")))?;
            let second = table(format!("{name}_W2"), width, inner, Some(format!("{name}_b2")))?;
            Some(Inner { first, second, norm: norm(format!("{name}_ffn"))? })
        };
        let layers = |kind: &'static str| {
            (1..).map(move |layer| format!("{kind}_l{layer}")).take_while(|name| model.has(&format!("{name}_ffn_b2")))
        };
        let readers = layers("encoder").map(|name| {
            Some(ReadingLayer { look: attention(format!("{name}_self"))?, inner: between(format!("{name}_ffn"))? })
        });
        let writers = layers("decoder").map(|name| {
            let memory = Memory {
                input: table(format!("{name}_rnn_W"), width, width, None)?,
                forget: table(format!("{name}_rnn_Wf"), width, width, Some(format!("{name}_rnn_bf")))?,
                norm: norm(format!("{name}_rnn_ffn"))?,
            };
            let (look, inner) = (attention(format!("{name}_context"))?, between(format!("{name}_ffn"))?);
            Some(WritingLayer { memory, look, inner })
        });
        let (readers, writers) = (readers.collect::<Option<Vec<_>>>()?, writers.collect::<Option<Vec<_>>>()?);
        // this one is stored with a row for each piece
        let weights = model.bytes("Wemb")?;
        let bias = model.floats("decoder_ff_logit_out_b").filter(|bias| bias.len() == weights.shape[0])?;
        let is_whole = !readers.is_empty() && !writers.is_empty() && bias.len() > UNKNOWN;
        is_whole.then_some(Network { width, pieces: Table { weights, bias }, readers, writers, data })
    }
}

impl Table {
    fn rows<'a>(&self, data: &'a [u8]) -> &'a [u8] {
        &data[self.weights.range.clone()]
    }

    /// Multiplies the rows with `inputs`, and adds the bias. `data` is the whole file.
    fn apply(&self, data: &[u8], inputs: &[f32]) -> Vec<f32> {
        // whole numbers are much faster to add up, and these are fine enough and never too large for that
        let step = inputs.iter().fold(f32::MIN_POSITIVE, |largest, value| value.abs().max(largest)) / FINEST;
        let values: Vec<i16> = inputs.iter().map(|value| (value / step) as i16).collect();
        let scale = self.weights.scale * step;
        let rows = self.rows(data).chunks_exact(inputs.len());
        let mut results: Vec<f32> = rows.map(|row| scale * fit(row, &values) as f32).collect();
        results.iter_mut().zip(&self.bias).for_each(|(result, bias)| *result += bias);
        results
    }

    fn row<'a>(&self, data: &'a [u8], index: usize) -> impl Iterator<Item = f32> + use<'a> {
        let (width, scale) = (self.weights.shape[1], self.weights.scale);
        self.rows(data)[index * width..][..width].iter().map(move |&weight| f32::from(weight as i8) * scale)
    }
}

/// Multiplies the numbers of a row with `values` and adds everything up.
fn fit(row: &[u8], values: &[i16]) -> i32 {
    // in parts of a fixed size, which compilers turn into much faster code
    let parts = row.as_chunks::<GROUP>().0.iter().zip(values.as_chunks::<GROUP>().0);
    parts
        .map(|(row, values)| row.iter().zip(values).map(|(&a, &b)| i32::from(a as i8) * i32::from(b)).sum::<i32>())
        .sum()
}

impl Norm {
    /// Adds `change` to `values` and brings the result back into a small range.
    fn add(&self, values: &mut [f32], change: &[f32]) {
        values.iter_mut().zip(change).for_each(|(value, change)| *value += change);
        let count = values.len() as f32;
        let mean = values.iter().sum::<f32>() / count;
        let variance = values.iter().map(|value| (value - mean).powi(2)).sum::<f32>() / count;
        let factor = 1.0 / (variance + LEAST_VARIANCE).sqrt();
        for ((value, scale), bias) in values.iter_mut().zip(&self.scale).zip(&self.bias) {
            *value = (*value - mean) * factor * scale + bias;
        }
    }
}

impl Inner {
    fn apply(&self, data: &[u8], place: &mut [f32]) {
        let mut between = self.first.apply(data, place);
        between.iter_mut().for_each(|value| *value = value.max(0.0));
        self.norm.add(place, &self.second.apply(data, &between));
    }
}

/// What can be found at each place of a sentence, and what to take from there.
struct Found {
    keys: Vec<Vec<f32>>,
    values: Vec<Vec<f32>>,
}

impl Attention {
    fn find(&self, data: &[u8], places: &[Vec<f32>]) -> Found {
        Found {
            keys: places.iter().map(|place| self.key.apply(data, place)).collect(),
            values: places.iter().map(|place| self.value.apply(data, place)).collect(),
        }
    }

    fn apply(&self, data: &[u8], place: &mut [f32], found: &Found) {
        let query = self.query.apply(data, place);
        let head_width = query.len() / HEADS;
        let mut taken = vec![0.0; query.len()];
        for head in 0..HEADS {
            let part = head * head_width..(head + 1) * head_width;
            let query = &query[part.clone()];
            let scores: Vec<f32> = found
                .keys
                .iter()
                .map(|key| {
                    query.iter().zip(&key[part.clone()]).map(|(a, b)| a * b).sum::<f32>() / (head_width as f32).sqrt()
                })
                .collect();
            let taken = &mut taken[part.clone()];
            for (share, value) in grammar::shares(&scores).into_iter().zip(&found.values) {
                taken.iter_mut().zip(&value[part.clone()]).for_each(|(taken, value)| *taken += share * value);
            }
        }
        self.norm.add(place, &self.out.apply(data, &taken));
    }
}

impl Network {
    /// What the network starts with for a piece at the place `at`, or for nothing at all.
    fn start(&self, piece: Option<usize>, at: usize) -> Vec<f32> {
        let width = self.width;
        let factor = (width as f32).sqrt();
        let mut place: Vec<f32> = match piece {
            Some(piece) => self.pieces.row(&self.data, piece).map(|value| value * factor).collect(),
            None => vec![0.0; width],
        };
        // waves of different lengths, so that every place looks different
        let (sines, cosines) = place.split_at_mut(width / 2);
        let slower = 10_000f32.ln() / (width as f32 / 2.0 - 1.0);
        for (index, (sine, cosine)) in sines.iter_mut().zip(cosines).enumerate() {
            let angle = at as f32 * (-slower * index as f32).exp();
            *sine += angle.sin();
            *cosine += angle.cos();
        }
        place
    }

    /// Translates a sentence. `goes_on` is asked before every piece.
    fn translate(&self, pieces: &[usize], goes_on: &dyn Fn() -> bool) -> Option<Vec<usize>> {
        let data = &self.data;
        let mut places: Vec<Vec<f32>> =
            pieces.iter().chain([&END]).enumerate().map(|(at, &piece)| self.start(Some(piece), at)).collect();
        for layer in &self.readers {
            if !goes_on() {
                return None;
            }
            let found = layer.look.find(data, &places);
            for place in &mut places {
                layer.look.apply(data, place, &found);
                layer.inner.apply(data, place);
            }
        }
        let found: Vec<Found> = self.writers.iter().map(|layer| layer.look.find(data, &places)).collect();
        let mut remembered = vec![vec![0.0; self.width]; self.writers.len()];
        let mut written = Vec::new();
        while written.len() < pieces.len() * MOST_GROWTH + MOST_MORE {
            if !goes_on() {
                return None;
            }
            let mut place = self.start(written.last().copied(), written.len());
            for ((layer, found), remembered) in self.writers.iter().zip(&found).zip(&mut remembered) {
                layer.memory.apply(data, &mut place, remembered);
                layer.look.apply(data, &mut place, found);
                layer.inner.apply(data, &mut place);
            }
            let mut scores = self.pieces.apply(data, &place);
            scores[UNKNOWN] = f32::NEG_INFINITY;
            let best = scores.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1))?.0;
            if best == END {
                break;
            }
            written.push(best);
        }
        Some(written)
    }
}

impl Memory {
    fn apply(&self, data: &[u8], place: &mut [f32], remembered: &mut [f32]) {
        let (input, forget) = (self.input.apply(data, place), self.forget.apply(data, place));
        for ((remembered, input), forget) in remembered.iter_mut().zip(input).zip(forget) {
            let kept = 1.0 / (1.0 + (-forget).exp());
            *remembered = kept * *remembered + (1.0 - kept) * input;
        }
        let output: Vec<f32> = remembered.iter().map(|value| value.max(0.0)).collect();
        self.norm.add(place, &output);
    }
}

/// Cuts texts into pieces and puts them together again.
struct Pieces {
    all: Vec<Piece>,
    numbers: HashMap<String, usize>,
    /// The piece for each byte of a character that has none of its own.
    bytes: Vec<usize>,
    /// The length of the longest one, in bytes.
    longest: usize,
    worst: f32,
    replacements: Vec<u8>,
}

impl Pieces {
    fn new(vocabulary: Vocabulary) -> Option<Self> {
        let Vocabulary { pieces: all, replacements } = vocabulary;
        let of = |kind: Kind| all.iter().enumerate().filter(move |(_, piece)| piece.kind == kind);
        let numbers = of(Kind::Ordinary).map(|(number, piece)| (piece.text.clone(), number)).collect();
        let bytes: Vec<usize> = of(Kind::Byte).map(|(number, _)| number).collect();
        let longest = of(Kind::Ordinary).map(|(_, piece)| piece.text.len()).max()?;
        let worst = of(Kind::Ordinary).map(|(_, piece)| piece.score).fold(0.0, f32::min);
        (bytes.len() == 256).then_some(Pieces { all, numbers, bytes, longest, worst, replacements })
    }

    /// Writes characters like the texts of the training: "ﬁ" as "fi", and with one space before every word.
    fn normalize(&self, text: &str) -> String {
        let mut normal = String::from(SPACE);
        let mut at = 0;
        while let Some(first) = text[at..].chars().next() {
            let (length, new) = match self.replacement(&text.as_bytes()[at..]) {
                Some(found) if text.is_char_boundary(at + found.0) => found,
                _ => (first.len_utf8(), &text[at..at + first.len_utf8()]),
            };
            at += length;
            for character in new.chars() {
                let character = if character == ' ' { SPACE } else { character };
                if character != SPACE || !normal.ends_with(SPACE) {
                    normal.push(character);
                }
            }
        }
        normal.trim_end_matches(SPACE).to_owned()
    }

    /// The longest start of `text` that is replaced by something else, and what that is. The table is a double array, as
    /// in <https://github.com/s-yata/darts-clone>.
    fn replacement(&self, text: &[u8]) -> Option<(usize, &str)> {
        let number = |at: usize| Some(u32::from_le_bytes(self.replacements.get(at..at + 4)?.try_into().ok()?));
        let size = number(0)? as usize;
        let unit = |at: usize| if at < size / 4 { number(4 + 4 * at) } else { None };
        let offset = |unit: u32| ((unit >> 10) << ((unit & (1 << 9)) >> 6)) as usize;
        let mut at = offset(unit(0)?);
        let mut found = None;
        for (index, &byte) in text.iter().enumerate() {
            at ^= usize::from(byte);
            let Some(next) = unit(at).filter(|unit| unit & (1 << 31 | 0xff) == u32::from(byte)) else { break };
            at ^= offset(next);
            if next >> 8 & 1 == 1 {
                found = Some((index + 1, unit(at)? & 0x7fff_ffff));
            }
        }
        let (length, start) = found?;
        let rest = self.replacements.get(4 + size + start as usize..)?;
        let end = rest.iter().position(|&byte| byte == 0)?;
        Some((length, str::from_utf8(&rest[..end]).ok()?))
    }

    /// Finds the likeliest way to cut `text` into pieces.
    fn cut(&self, text: &str) -> Vec<usize> {
        let text = self.normalize(text);
        // for each place the score of the best way there, and where its last piece starts and which one that is
        let mut ways: Vec<(f32, usize, Option<usize>)> = vec![(f32::NEG_INFINITY, 0, None); text.len() + 1];
        ways[0].0 = 0.0;
        for (start, character) in text.char_indices() {
            let score = ways[start].0;
            let mut end = start;
            for next in text[start..].chars() {
                end += next.len_utf8();
                if end - start > self.longest {
                    break;
                }
                if let Some(&number) = self.numbers.get(&text[start..end])
                    && score + self.all[number].score > ways[end].0
                {
                    ways[end] = (score + self.all[number].score, start, Some(number));
                }
            }
            let next = start + character.len_utf8();
            let spelled = score + self.worst - SPELL_OUT;
            if spelled > ways[next].0 {
                ways[next] = (spelled, start, None);
            }
        }
        let mut pieces = Vec::new();
        let mut end = text.len();
        while end > 0 {
            let (_, start, number) = ways[end];
            match number {
                Some(number) => pieces.push(number),
                None => {
                    pieces.extend(text.as_bytes()[start..end].iter().rev().map(|&byte| self.bytes[usize::from(byte)]))
                }
            }
            end = start;
        }
        pieces.reverse();
        pieces
    }

    fn join(&self, pieces: &[usize]) -> String {
        let mut text = Vec::new();
        for &piece in pieces {
            match self.all[piece].kind {
                Kind::Ordinary => text.extend(self.all[piece].text.replace(SPACE, " ").bytes()),
                Kind::Byte => text.extend(self.bytes.iter().position(|&byte| byte == piece).map(|byte| byte as u8)),
                Kind::Other => {}
            }
        }
        String::from_utf8_lossy(&text).replace('\u{FFFD}', "").trim().to_owned()
    }
}

/// Translates from one language into another one.
pub struct Translator {
    network: Network,
    pieces: Pieces,
}

impl Translator {
    /// Takes a network and a vocabulary of Mozilla's. Returns `None` if they are something else.
    pub fn read(network: impl Into<Data>, vocabulary: &[u8]) -> Option<Self> {
        let network = Network::read(network.into())?;
        let vocabulary = Vocabulary::read(vocabulary)?;
        let fits = vocabulary.pieces.len() == network.pieces.weights.shape[0];
        Some(Translator { network, pieces: Pieces::new(vocabulary).filter(|_| fits)? })
    }

    /// Translates `text`. Lines, the spaces between sentences and emojis stay as they are. Returns `None` as soon as
    /// `goes_on` says so, which is asked all the time.
    pub fn translate(&self, text: &str, goes_on: &dyn Fn() -> bool) -> Option<String> {
        let mut translated = String::new();
        let mut at = 0;
        for part in parts(text) {
            translated += &text[at..part.start];
            at = part.end;
            translated += &small_article(self.sentence(&text[part], goes_on)?);
        }
        translated += &text[at..];
        Some(translated)
    }

    fn sentence(&self, text: &str, goes_on: &dyn Fn() -> bool) -> Option<String> {
        let pieces = self.pieces.cut(text);
        // not every language has spaces, and a sentence that is never cut would take minutes
        let cut = || middle(text).map(|at| (at, " ")).or_else(|| Some((middle_character(text)?, "")));
        if pieces.len() > LONGEST
            && let Some((at, gap)) = cut()
        {
            let (first, second) = text.split_at(at);
            return Some(self.sentence(first, goes_on)? + gap + &self.sentence(second.trim_start(), goes_on)?);
        }
        Some(self.pieces.join(&self.network.translate(&pieces, goes_on)?))
    }
}

/// The space that is closest to the middle of `text`, better one behind a comma.
fn middle(text: &str) -> Option<usize> {
    let distance = |at: usize| at.abs_diff(text.len() / 2);
    let spaces = || text.match_indices(' ').map(|(at, _)| at).filter(|&at| at > 0);
    let behind_comma = spaces().filter(|&at| text[..at].ends_with([',', ';', ':'])).min_by_key(|&at| distance(at));
    behind_comma.filter(|&at| distance(at) < text.len() / 4).or_else(|| spaces().min_by_key(|&at| distance(at)))
}

/// Where the character that is closest to the middle of `text` begins, better one behind a mark. `None` if there is only one.
fn middle_character(text: &str) -> Option<usize> {
    let distance = |at: usize| at.abs_diff(text.len() / 2);
    let places = || text.char_indices().map(|(at, _)| at).filter(|&at| at > 0);
    let is_behind_mark = |at: usize| text[..at].chars().next_back().is_some_and(|last| !last.is_alphanumeric());
    let behind_mark = places().filter(|&at| is_behind_mark(at)).min_by_key(|&at| distance(at));
    behind_mark.filter(|&at| distance(at) < text.len() / 4).or_else(|| places().min_by_key(|&at| distance(at)))
}

/// The parts of a text to translate on their own. Everything between them stays as it is.
fn parts(text: &str) -> Vec<Range<usize>> {
    let mut parts = Vec::new();
    let mut add = |range: Range<usize>| {
        let part = &text[range.clone()];
        let start = range.start + part.len() - part.trim_start().len();
        // without letters there is nothing to translate
        if part.chars().any(char::is_alphabetic) {
            parts.push(start..start + part.trim().len());
        }
    };
    // the apostrophe of "'n" is not a part of the word there
    let start_of = |sentence: &Vec<grammar::Piece>| {
        let first = &sentence[0].range;
        first.start.min(text::without_article(&text[..first.end]).len())
    };
    let mut starts: Vec<usize> = grammar::sentences(text).iter().map(start_of).collect();
    // "at 5 p.m. on Monday" and "“Really?” she asked" go on after the mark
    starts.retain(|&start| {
        let is_first = text[..start].trim_end_matches([' ', '\t']).chars().next_back().is_none_or(|last| last == '\n');
        is_first || !text[start..].starts_with(char::is_lowercase)
    });
    for (index, &start) in starts.iter().enumerate() {
        // what is before the first piece, such as a quote, belongs to it, but not to the sentence before
        let end = starts.get(index + 1).copied().unwrap_or(text.len());
        let mut from = start;
        for (at, character) in text[start..end].char_indices() {
            if is_picture(character) || character == '\n' {
                add(from..start + at);
                from = start + at + character.len_utf8();
            }
        }
        add(from..end);
    }
    parts
}

/// `text` with "'n" in front instead of "'N". The networks write it both ways, but the Afrikaans word for "a" has no capital.
fn small_article(mut text: String) -> String {
    let article = text.len() - text.trim_start_matches(['\'', '’', '‘']).len();
    if article > 0 && text[article..].starts_with("N ") {
        text.replace_range(article..=article, "n");
    }
    text
}

/// Whether this is an emoji or a part of one.
fn is_picture(character: char) -> bool {
    matches!(u32::from(character), 0x1F000..=0x1FAFF | 0x2600..=0x27BF | 0x2B00..=0x2BFF | 0xFE0F | 0x200D | 0x20E3 | 0xE0020..=0xE007F)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cut(text: &str) -> Vec<&str> {
        parts(text).into_iter().map(|part| &text[part]).collect()
    }

    #[test]
    fn translates_each_sentence_on_its_own() {
        assert_eq!(cut("Hi there!  How are you?\n- fine"), ["Hi there!", "How are you?", "- fine"]);
        assert_eq!(cut("Wir sehen uns am 3. Mai. Bis dann"), ["Wir sehen uns am 3. Mai.", "Bis dann"]);
        assert_eq!(cut("At 5 p.m. on Monday. Ok?"), ["At 5 p.m. on Monday.", "Ok?"]);
        assert_eq!(cut("„Kommst du?“ fragte sie."), ["„Kommst du?“ fragte sie."]);
        assert_eq!(cut("one\ntwo"), ["one", "two"]);
        assert_eq!(cut("Dit is 'n hond. 'n Man kom. Ja"), ["Dit is 'n hond.", "'n Man kom.", "Ja"]);
    }

    #[test]
    fn leaves_out_what_has_no_language() {
        assert_eq!(cut("so good 😂😂 I can't\n\n123"), ["so good", "I can't"]);
        assert_eq!(cut("👨‍👩‍👧"), [""; 0]);
        assert_eq!(cut(""), [""; 0]);
    }

    #[test]
    fn the_afrikaans_article_has_no_capital() {
        for (text, right) in
            [("'N Man", "'n Man"), ("’N Man", "’n Man"), ("'Nou nie", "'Nou nie"), ("N Man", "N Man"), ("", "")]
        {
            assert_eq!(small_article(text.to_owned()), right);
        }
    }

    #[test]
    fn cuts_long_sentences_at_a_comma() {
        let text = "one two three four, five six seven";
        assert_eq!(middle(text), Some(19));
        assert_eq!(middle("one two three"), Some(7));
        assert_eq!(middle("onetwothree"), None);
    }

    #[test]
    fn cuts_texts_without_spaces_between_characters() {
        assert_eq!(middle_character("今日は暑い、水を飲む"), Some("今日は暑い、".len()));
        assert_eq!(middle_character("日本語"), Some("日".len()));
        assert_eq!(middle_character("äöü"), Some(2));
        assert_eq!(middle_character("a"), None);
        assert_eq!(middle_character(""), None);
    }

    #[test]
    fn refuses_other_files() {
        assert!(Translator::read(vec![1; 100], &[]).is_none());
        assert!(Translator::read(Vec::new(), &[]).is_none());
    }
}
