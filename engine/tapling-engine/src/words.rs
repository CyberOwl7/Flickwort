// SPDX-License-Identifier: GPL-3.0-only
//! The word list, stored as a trie over lowercase letters.

/// What a word costs for each step of 10 in its SCOWL size level, where higher levels hold rarer words.
const COST_PER_10_LEVELS: f32 = 0.6;
/// What every letter costs that the user has not typed yet, so that short completions come first.
pub(crate) const COST_PER_MISSING_LETTER: f32 = 0.25;

/// The highest Zipf frequency a word can have. SCOWL size levels start at 10, so they are never mistaken for one.
const HIGHEST_ZIPF: f32 = 8.0;
/// What a word costs for each step it is below [`HIGHEST_ZIPF`]. The rarest words cost as much as in SCOWL.
const COST_PER_ZIPF: f32 = 0.6;

pub(crate) const ROOT: usize = 0;

#[derive(Default)]
struct Node {
    /// Index of the first child. Children are next to each other, sorted by letter.
    first_child: u32,
    children: u16,
    letter: char,
    /// Index into [`Words::words`], plus one. Zero if no word ends here.
    word: u32,
    /// The lowest cost of ending at this node or anywhere below it.
    best: f32,
}

fn cost(level: f32) -> f32 {
    if level <= HIGHEST_ZIPF { (HIGHEST_ZIPF - level) * COST_PER_ZIPF } else { level / 10.0 * COST_PER_10_LEVELS }
}

pub struct Words {
    nodes: Vec<Node>,
    words: Vec<(String, f32)>,
}

impl Words {
    /// Reads lines of a word, a tab, and how common it is: a SCOWL size level from 10 on, where higher levels hold rarer
    /// words, or a Zipf frequency up to 8, where higher means more common. Lines that don't have this form are skipped.
    pub fn parse(text: &str) -> Self {
        let mut entries: Vec<(Vec<char>, String, f32)> = text
            .lines()
            .filter_map(|line| {
                let (word, level) = line.split_once('\t')?;
                let level: f32 = level.trim().parse().ok()?;
                if word.is_empty() || !level.is_finite() {
                    return None;
                }
                Some((word.to_lowercase().chars().collect(), word.to_owned(), cost(level)))
            })
            .collect();
        entries.sort_by(|a, b| a.0.cmp(&b.0).then(a.2.total_cmp(&b.2)));
        entries.dedup_by(|later, first| later.0 == first.0);

        // Build breadth first, so that the children of a node end up next to each other.
        let mut nodes = vec![Node { best: f32::INFINITY, ..Node::default() }];
        let mut pending = vec![(ROOT, 0..entries.len(), 0)];
        let mut next = 0;
        while next < pending.len() {
            let (node, mut range, depth) = pending[next].clone();
            next += 1;
            if range.start < range.end && entries[range.start].0.len() == depth {
                nodes[node].word = range.start as u32 + 1;
                range.start += 1;
            }
            nodes[node].first_child = nodes.len() as u32;
            while range.start < range.end {
                let letter = entries[range.start].0[depth];
                let end = range.start + entries[range.clone()].partition_point(|entry| entry.0[depth] <= letter);
                pending.push((nodes.len(), range.start..end, depth + 1));
                nodes.push(Node { letter, best: f32::INFINITY, ..Node::default() });
                nodes[node].children += 1;
                range.start = end;
            }
        }
        let words: Vec<(String, f32)> = entries.into_iter().map(|(_, word, cost)| (word, cost)).collect();
        // Children always come after their parent, so going backwards sees them first.
        for index in (0..nodes.len()).rev() {
            let own = nodes[index].word.checked_sub(1).map_or(f32::INFINITY, |word| words[word as usize].1);
            let below = Self::child_range(&nodes[index])
                .map(|child| nodes[child].best + COST_PER_MISSING_LETTER)
                .fold(f32::INFINITY, f32::min);
            nodes[index].best = own.min(below);
        }
        Words { nodes, words }
    }

    pub fn len(&self) -> usize {
        self.words.len()
    }

    pub fn is_empty(&self) -> bool {
        self.words.is_empty()
    }

    fn child_range(node: &Node) -> std::ops::Range<usize> {
        node.first_child as usize..node.first_child as usize + node.children as usize
    }

    pub(crate) fn children(&self, node: usize) -> impl Iterator<Item = (usize, char)> + '_ {
        Self::child_range(&self.nodes[node]).map(|child| (child, self.nodes[child].letter))
    }

    /// The lowest cost of a word that starts with the letters up to `node`.
    pub(crate) fn best(&self, node: usize) -> f32 {
        self.nodes[node].best
    }

    /// The word that ends at `node`, and its cost.
    pub(crate) fn word(&self, node: usize) -> Option<(&str, f32)> {
        let index = self.nodes[node].word.checked_sub(1)?;
        let (word, cost) = &self.words[index as usize];
        Some((word, *cost))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn find(words: &Words, prefix: &str) -> Option<usize> {
        prefix.chars().try_fold(ROOT, |node, letter| words.children(node).find(|c| c.1 == letter).map(|c| c.0))
    }

    #[test]
    fn finds_words_and_best_costs() {
        let words = Words::parse("the\t10\nthen\t20\nMonday\t10\nbroken line\n\t10\nx\tlevel\n");
        assert_eq!(words.len(), 3);
        assert_eq!(words.word(find(&words, "monday").unwrap()).unwrap().0, "Monday");
        assert_eq!(words.word(find(&words, "th").unwrap()), None);
        let missing_one = words.best(find(&words, "th").unwrap());
        assert!((missing_one - (COST_PER_10_LEVELS + COST_PER_MISSING_LETTER)).abs() < 1e-6);
        assert_eq!(find(&words, "tx"), None);
    }

    #[test]
    fn keeps_the_more_common_spelling() {
        let words = Words::parse("Polish\t50\npolish\t35\n");
        assert_eq!(words.word(find(&words, "polish").unwrap()).unwrap().0, "polish");
    }

    #[test]
    fn understands_zipf_frequencies() {
        let words = Words::parse("die\t7.36\ndiät\t3.59\n");
        let cost = |word| words.word(find(&words, word).unwrap()).unwrap().1;
        assert!(cost("die") < cost("diät"));
    }

    #[test]
    fn empty_list_has_no_words() {
        assert!(Words::parse("").is_empty());
    }
}
