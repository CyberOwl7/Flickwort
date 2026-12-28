// SPDX-License-Identifier: GPL-3.0-only
//! Splits text into words, the same way when counting a corpus and when reading what is before the cursor.

use std::ops::Range;

/// A piece of text that matters for which word comes next.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Token<'a> {
    /// Letters, with apostrophes only inside, as they were written.
    Word(&'a str),
    /// Something that is not an ordinary word, such as a number or a part of an address.
    Other,
    /// The end of a sentence or a line.
    Break,
}

/// Whether `character` can stand for an apostrophe.
pub fn is_apostrophe(character: char) -> bool {
    matches!(character, '\'' | '’' | 'ʼ')
}

/// Reads the tokens of `text` in order. Never returns two breaks in a row.
pub fn tokens(text: &str) -> impl Iterator<Item = Token<'_>> {
    spans(text).map(|(_, token)| token)
}

/// The same with where each token is, in bytes.
pub fn spans(text: &str) -> impl Iterator<Item = (Range<usize>, Token<'_>)> {
    let mut rest = text;
    let mut after_break = false;
    std::iter::from_fn(move || {
        while let Some(first) = rest.chars().next() {
            let start = text.len() - rest.len();
            if first.is_alphanumeric() || first == '_' {
                let end = end_of_word(rest);
                let (word, after) = rest.split_at(end);
                rest = after;
                after_break = false;
                let is_word = word.chars().all(|c| c.is_alphabetic() || is_apostrophe(c));
                return Some((start..start + end, if is_word { Token::Word(word) } else { Token::Other }));
            }
            let after = &rest[first.len_utf8()..];
            let ends_sentence =
                first == '\n' || matches!(first, '.' | '!' | '?' | '…') && !after.starts_with(char::is_alphanumeric);
            rest = after;
            if ends_sentence && !after_break {
                after_break = true;
                return Some((start..start + first.len_utf8(), Token::Break));
            }
        }
        None
    })
}

/// Where the word at the start of `text` ends. Letters joined by a dot, an at sign or a slash are one word.
fn end_of_word(text: &str) -> usize {
    let mut end = 0;
    let mut characters = text.char_indices().peekable();
    while let Some((index, character)) = characters.next() {
        if character.is_alphanumeric() || character == '_' {
            end = index + character.len_utf8();
            continue;
        }
        let joins = is_apostrophe(character) || matches!(character, '.' | '@' | '/' | ':' | '&');
        if !joins || !characters.peek().is_some_and(|(_, next)| next.is_alphanumeric()) {
            break;
        }
    }
    end
}

/// The form of a word that is looked up: lowercase, with plain apostrophes.
pub fn key(word: &str) -> String {
    word.chars().map(|c| if is_apostrophe(c) { '\'' } else { c }).flat_map(char::to_lowercase).collect()
}

/// `word` with a capital at the start.
pub fn capitalized(word: &str) -> String {
    with_capital(word).collect()
}

/// `word` as it starts a sentence. One that has its capitals further on, like "iPhone", stays as it is.
pub fn starting_upper(word: &str) -> String {
    if word.chars().skip(1).any(char::is_uppercase) { word.to_owned() } else { capitalized(word) }
}

/// Whether `text` is `word` with a capital at the start.
pub fn is_capitalized(text: &str, word: &str) -> bool {
    text.chars().eq(with_capital(word))
}

fn with_capital(word: &str) -> impl Iterator<Item = char> {
    // "ij" is one letter in Dutch, as in "IJsland", and other languages have no words that start with it
    let count = if word.starts_with("ij") { 2 } else { 1 };
    word.chars().take(count).flat_map(char::to_uppercase).chain(word.chars().skip(count))
}

#[cfg(test)]
mod tests {
    use super::Token::{Break, Other, Word};
    use super::*;

    #[test]
    fn reads_words_and_sentences() {
        let read: Vec<Token> = tokens("Hi, it’s \"me\"!! At 5pm? see www.example.com/x\n\nok...").collect();
        let expected = [
            Word("Hi"),
            Word("it’s"),
            Word("me"),
            Break,
            Word("At"),
            Other,
            Break,
            Word("see"),
            Other,
            Break,
            Word("ok"),
            Break,
        ];
        assert_eq!(read, expected);
    }

    #[test]
    fn leaves_quotes_out_of_words() {
        assert_eq!(
            tokens("'tis the boys' 'x'").collect::<Vec<_>>(),
            [Word("tis"), Word("the"), Word("boys"), Word("x")]
        );
    }

    #[test]
    fn keys_are_lowercase_with_plain_apostrophes() {
        assert_eq!(key("Don’t"), "don't");
        assert_eq!(key("Äpfel"), "äpfel");
    }

    #[test]
    fn capitals_are_whole_letters() {
        assert_eq!(capitalized("ijs"), "IJs");
        assert_eq!(starting_upper("ijsland"), "IJsland");
        assert_eq!(capitalized("idee"), "Idee");
        assert!(is_capitalized("IJs", "ijs") && !is_capitalized("Ijs", "ijs"));
    }
}
