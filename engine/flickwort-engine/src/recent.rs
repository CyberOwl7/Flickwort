// SPDX-License-Identifier: GPL-3.0-only
//! Remembers the latest answers to questions that take long and come again.
//!
//! What the taps of a word can mean is asked with the last tap, and again each time that a word behind it is finished.

use std::collections::VecDeque;
use std::sync::{Mutex, MutexGuard, PoisonError};

/// The last `COUNT` answers. Several threads can ask at once.
pub(crate) struct Recent<Question, Answer, const COUNT: usize>(Mutex<VecDeque<(Question, Answer)>>);

impl<Question: PartialEq, Answer: Clone, const COUNT: usize> Recent<Question, Answer, COUNT> {
    /// Returns the answer from before, or finds and remembers it.
    pub fn answer(&self, question: Question, find: impl FnOnce(&Question) -> Answer) -> Answer {
        if let Some((_, answer)) = self.all().iter().find(|known| known.0 == question) {
            return answer.clone();
        }
        // the others don't have to wait for this one
        let answer = find(&question);
        let mut all = self.all();
        all.truncate(COUNT - 1);
        all.push_front((question, answer.clone()));
        answer
    }

    fn all(&self) -> MutexGuard<'_, VecDeque<(Question, Answer)>> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

impl<Question, Answer, const COUNT: usize> Default for Recent<Question, Answer, COUNT> {
    fn default() -> Self {
        Recent(Mutex::default())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn asks_again_only_after_a_while() {
        let recent = Recent::<u32, u32, 2>::default();
        let asked = |question| {
            let mut asked = false;
            let answer = recent.answer(question, |question| {
                asked = true;
                question * 10
            });
            assert_eq!(answer, question * 10);
            asked
        };
        assert_eq!([1, 1, 2, 1, 3, 2, 1].map(asked), [true, false, true, false, true, false, true]);
    }
}
