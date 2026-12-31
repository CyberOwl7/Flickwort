// SPDX-License-Identifier: GPL-3.0-only
//! Reads the files that Mozilla publishes its translation models in: a network in the format of
//! [Marian](https://marian-nmt.github.io), and a vocabulary in the format of
//! [SentencePiece](https://github.com/google/sentencepiece).

use std::collections::HashMap;
use std::ops::Range;

use crate::net::Reader;

/// What the numbers of a table are, as Marian calls it.
const FLOATS: u64 = 0x404;
const BYTES: u64 = 0x4101;

/// The tables of a network by their names.
pub(crate) struct Model<'a> {
    data: &'a [u8],
    tables: HashMap<&'a str, Entry>,
}

struct Entry {
    kind: u64,
    shape: Vec<usize>,
    range: Range<usize>,
}

/// A table of single bytes.
pub(crate) struct Bytes {
    /// How many rows it has, and how many numbers are in each.
    pub shape: [usize; 2],
    /// Where it is in the file.
    pub range: Range<usize>,
    /// What to multiply each byte with.
    pub scale: f32,
}

impl<'a> Model<'a> {
    /// Returns `None` if this is something else.
    pub fn read(data: &'a [u8]) -> Option<Self> {
        let mut reader = Reader::new(data);
        let long = |reader: &mut Reader| Some(u64::from_le_bytes(reader.bytes(8)?.try_into().ok()?));
        if long(&mut reader)? != 1 {
            return None;
        }
        let count = long(&mut reader)? as usize;
        // for each table the length of its name, its type, how many dimensions it has, and its length in bytes
        let mut headers = Vec::new();
        for _ in 0..count {
            headers.push([long(&mut reader)?, long(&mut reader)?, long(&mut reader)?, long(&mut reader)?]);
        }
        let mut names = Vec::new();
        for header in &headers {
            names.push(str::from_utf8(reader.bytes(header[0] as usize)?).ok()?.trim_end_matches('\0'));
        }
        let mut shapes = Vec::new();
        for header in &headers {
            shapes.push((0..header[2]).map(|_| reader.number()).collect::<Option<Vec<usize>>>()?);
        }
        let padding = long(&mut reader)? as usize;
        reader.bytes(padding)?;
        let mut tables = HashMap::new();
        for ((name, shape), [_, kind, _, length]) in names.into_iter().zip(shapes).zip(headers) {
            let start = reader.at();
            reader.bytes(length as usize)?;
            tables.insert(name, Entry { kind, shape, range: start..reader.at() });
        }
        Some(Model { data, tables })
    }

    pub fn has(&self, name: &str) -> bool {
        self.tables.contains_key(name)
    }

    pub fn floats(&self, name: &str) -> Option<Vec<f32>> {
        let entry = self.tables.get(name).filter(|entry| entry.kind == FLOATS)?;
        let count = entry.shape.iter().try_fold(1usize, |all, &size| all.checked_mul(size))?;
        Reader::new(&self.data[entry.range.clone()]).floats(count)
    }

    pub fn bytes(&self, name: &str) -> Option<Bytes> {
        let entry = self.tables.get(name).filter(|entry| entry.kind == BYTES)?;
        let &[rows, width] = &entry.shape[..] else { return None };
        let size = rows.checked_mul(width)?;
        let mut reader = Reader::new(&self.data[entry.range.clone()]);
        reader.bytes(size)?;
        // behind the bytes there is what they were multiplied with
        let scale = 1.0 / reader.floats(1)?[0];
        let start = entry.range.start;
        scale.is_finite().then_some(Bytes { shape: [rows, width], range: start..start + size, scale })
    }
}

/// How a text is cut into the pieces that the network knows.
#[derive(Default)]
pub(crate) struct Vocabulary {
    /// The pieces in the order of their numbers.
    pub pieces: Vec<Piece>,
    /// What characters to replace before that, as SentencePiece stores it.
    pub replacements: Vec<u8>,
}

/// A word or a part of one.
pub(crate) struct Piece {
    pub text: String,
    /// How likely it is, as a logarithm.
    pub score: f32,
    pub kind: Kind,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Kind {
    Ordinary,
    /// Stands for one byte of a character that is not in any other piece.
    Byte,
    /// The end of a sentence, for example.
    Other,
}

/// A field in a file of Google's Protocol Buffers.
enum Field<'a> {
    Number(u64),
    Bytes(&'a [u8]),
}

/// The fields of a message with their numbers.
fn fields(data: &[u8]) -> Option<Vec<(u64, Field<'_>)>> {
    let mut reader = Reader::new(data);
    let mut fields = Vec::new();
    while !reader.is_at_end() {
        let tag = varint(&mut reader)?;
        let field = match tag & 7 {
            0 => Field::Number(varint(&mut reader)?),
            1 => Field::Bytes(reader.bytes(8)?),
            2 => {
                let length = varint(&mut reader)?;
                Field::Bytes(reader.bytes(length as usize)?)
            }
            5 => Field::Bytes(reader.bytes(4)?),
            _ => return None,
        };
        fields.push((tag >> 3, field));
    }
    Some(fields)
}

fn varint(reader: &mut Reader) -> Option<u64> {
    let mut value = 0;
    for shift in (0..64).step_by(7) {
        let byte = reader.bytes(1)?[0];
        value |= u64::from(byte & 0x7f) << shift;
        if byte < 0x80 {
            return Some(value);
        }
    }
    None
}

impl Vocabulary {
    /// Returns `None` if this is something else.
    pub fn read(data: &[u8]) -> Option<Self> {
        // see sentencepiece_model.proto
        const PIECES: u64 = 1;
        const NORMALIZER: u64 = 3;
        const NORMALIZER_CHARACTERS: u64 = 2;
        let mut vocabulary = Vocabulary::default();
        for (number, field) in fields(data)? {
            let Field::Bytes(bytes) = field else { continue };
            if number == PIECES {
                let mut piece = Piece { text: String::new(), score: 0.0, kind: Kind::Ordinary };
                for field in fields(bytes)? {
                    match field {
                        (1, Field::Bytes(text)) => piece.text = str::from_utf8(text).ok()?.to_owned(),
                        (2, Field::Bytes(score)) => piece.score = f32::from_le_bytes(score.try_into().ok()?),
                        (3, Field::Number(kind)) => {
                            piece.kind = match kind {
                                1 => Kind::Ordinary,
                                6 => Kind::Byte,
                                _ => Kind::Other,
                            }
                        }
                        _ => {}
                    }
                }
                vocabulary.pieces.push(piece);
            } else if number == NORMALIZER {
                for field in fields(bytes)? {
                    if let (NORMALIZER_CHARACTERS, Field::Bytes(characters)) = field {
                        vocabulary.replacements = characters.to_vec();
                    }
                }
            }
        }
        (!vocabulary.pieces.is_empty()).then_some(vocabulary)
    }
}
