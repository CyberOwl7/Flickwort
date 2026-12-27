// SPDX-License-Identifier: GPL-3.0-only
//! A small neural network that says which keys a gliding finger meant, and when.
//!
//! It goes along the path and only sees how the finger moves. For each point it says how likely every place around the
//! finger is the key that was meant there, or that none was. So it knows nothing about letters, words or languages, and
//! works for any keyboard. It learned that from about a million recorded glides, see `tools/build_glide.py`, which
//! explains the parts and has the same numbers.
//!
//! What it says is turned into the cost of a word in [`crate::glide`], by adding up all ways to pass its letters in their
//! order.

use std::sync::LazyLock;

use crate::net::{Reader, add};
use crate::recent::Recent;
use crate::{Keyboard, Point};

/// It is so small, and the same for all languages, that it is a part of the engine.
static NET: LazyLock<GlideNet> =
    LazyLock::new(|| GlideNet::read(include_bytes!("glide.bin")).expect("the network of this version"));
/// What it said about the latest paths. All languages ask about the same ones.
static RECENT: LazyLock<Recent<Glide, Option<Meant>, 8>> = LazyLock::new(Recent::default);

const MAGIC: &[u8; 8] = b"TapGld01";
/// How many points a path is made of: some for each key that it is long, and some more.
const POINTS_PER_KEY: f32 = 2.5;
const MORE_POINTS: f32 = 6.0;
const FEWEST_POINTS: usize = 12;
const MOST_POINTS: usize = 160;
/// Longer paths than this are no words, in keys.
const LONGEST: f32 = 150.0;
/// How many numbers it sees of each point.
const INPUTS: usize = 5;
/// The places around the finger that it can point at, in keys, both across and down.
const PLACES: [f32; 5] = [-2.0, -1.0, 0.0, 1.0, 2.0];
/// The numbers that say how a key lies around the finger.
const FEATURES: usize = 5 + PLACES.len() * PLACES.len();
/// How unlikely keys that are far away are from the beginning.
const FAR: f32 = -4.0;
/// How far below the lowest letters a path has to begin or end to come from the space bar or go there, in rows from the
/// middle of the letters. It is hit by accident in about 1 of 200 glides.
const SPACE: f32 = 0.65;
/// The lowest chance that is counted, so that no word is impossible.
const LEAST: f32 = 1e-6;
/// Points that are this much less likely than others are not where the finger leaves for the space bar.
const RARE_STOP: f32 = 0.01;

/// A path with its keyboard.
type Glide = (Vec<Point>, Keyboard);

/// Weights with one row for each input, and what to add to each output.
struct Layer {
    weights: Vec<f32>,
    bias: Vec<f32>,
}

impl Layer {
    /// In the file there is one row for each output.
    fn read(reader: &mut Reader, inputs: usize, outputs: usize) -> Option<Self> {
        let rows = reader.weights(outputs, inputs)?;
        let weights = (0..inputs * outputs).map(|at| rows[at % outputs * inputs + at / outputs]).collect();
        Some(Layer { weights, bias: reader.floats(outputs)? })
    }

    fn apply(&self, input: &[f32]) -> Vec<f32> {
        let mut output = self.bias.clone();
        add(&mut output, &self.weights, input.iter().copied());
        output
    }
}

/// Makes the numbers of one point comparable with those of others.
struct Norm {
    scale: Vec<f32>,
    shift: Vec<f32>,
}

impl Norm {
    fn read(reader: &mut Reader, width: usize) -> Option<Self> {
        Some(Norm { scale: reader.floats(width)?, shift: reader.floats(width)? })
    }

    fn apply(&self, values: &mut [f32]) {
        let count = values.len() as f32;
        let mean = values.iter().sum::<f32>() / count;
        let variance = values.iter().map(|value| (value - mean).powi(2)).sum::<f32>() / count;
        let size = (variance + 1e-5).sqrt();
        for ((value, scale), shift) in values.iter_mut().zip(&self.scale).zip(&self.shift) {
            *value = (*value - mean) / size * scale + shift;
        }
    }
}

/// Looks at the points around each one, and then at each by itself.
struct Block {
    dilation: usize,
    /// The weights of each point around, one row for each.
    along: Layer,
    norm: Norm,
    wide: Layer,
    back: Layer,
}

struct GlideNet {
    start: Layer,
    blocks: Vec<Block>,
    norm: Norm,
    end: Layer,
}

impl GlideNet {
    fn read(data: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(data);
        if reader.bytes(MAGIC.len())? != MAGIC {
            return None;
        }
        let (width, hidden, kernel) = (reader.number()?, reader.number()?, reader.number()?);
        let count = reader.number()?;
        let dilations: Vec<usize> = (0..count).map(|_| reader.number()).collect::<Option<_>>()?;
        let start = Layer::read(&mut reader, INPUTS, width)?;
        let block = |dilation| {
            Some(Block {
                dilation,
                along: Layer::read(&mut reader, kernel, width)?,
                norm: Norm::read(&mut reader, width)?,
                wide: Layer::read(&mut reader, width, 2 * hidden)?,
                back: Layer::read(&mut reader, hidden, width)?,
            })
        };
        let blocks = dilations.into_iter().map(block).collect::<Option<_>>()?;
        let norm = Norm::read(&mut reader, width)?;
        let end = Layer::read(&mut reader, width, 1 + FEATURES)?;
        reader.is_at_end().then_some(GlideNet { start, blocks, norm, end })
    }

    /// For each point, how sure it is that a key is meant there, and what tells which one.
    fn run(&self, inputs: &[[f32; INPUTS]]) -> Vec<Vec<f32>> {
        let mut points: Vec<Vec<f32>> = inputs.iter().map(|input| self.start.apply(input)).collect();
        for block in &self.blocks {
            let kernel = block.along.weights.len() / block.along.bias.len();
            let changes: Vec<Vec<f32>> = (0..points.len())
                .map(|at| {
                    let mut seen = block.along.bias.clone();
                    for (index, weights) in block.along.weights.chunks_exact(seen.len()).enumerate() {
                        let other = (at + index * block.dilation).checked_sub(kernel / 2 * block.dilation);
                        if let Some(other) = other.and_then(|other| points.get(other)) {
                            let products = other.iter().zip(weights).map(|(value, weight)| value * weight);
                            seen.iter_mut().zip(products).for_each(|(seen, product)| *seen += product);
                        }
                    }
                    block.norm.apply(&mut seen);
                    let mut wide = block.wide.apply(&seen);
                    let (values, gates) = wide.split_at_mut(block.back.weights.len() / seen.len());
                    values.iter_mut().zip(gates).for_each(|(value, gate)| *value *= sigmoid(*gate));
                    block.back.apply(values)
                })
                .collect();
            for (point, change) in points.iter_mut().zip(changes) {
                point.iter_mut().zip(change).for_each(|(value, change)| *value += change);
            }
        }
        for point in &mut points {
            self.norm.apply(point);
            *point = self.end.apply(point);
        }
        points
    }
}

fn sigmoid(value: f32) -> f32 {
    1.0 / (1.0 + (-value).exp())
}

/// What the network says about one path.
#[derive(Clone)]
pub(crate) struct Meant {
    /// The letters with the number of their place.
    letters: Vec<(char, usize)>,
    /// The place on the space bar that the path comes from, and the one it goes to, if it does.
    pub from_space: Option<usize>,
    pub to_space: Option<usize>,
    /// How likely nothing is meant at each point, and then how likely each place is.
    chances: Vec<Vec<f32>>,
}

impl Meant {
    /// Returns `None` if the path is not a word.
    pub fn new(keyboard: &Keyboard, path: &[Point]) -> Option<Self> {
        RECENT.answer((path.to_vec(), keyboard.clone()), |(path, keyboard)| Self::read(keyboard, path))
    }

    fn read(keyboard: &Keyboard, path: &[Point]) -> Option<Self> {
        let (width, height) = (keyboard.key_width, keyboard.key_height);
        let mut places: Vec<(f32, f32)> = Vec::new();
        let mut letters = Vec::new();
        for &(letter, x, y) in keyboard.keys.iter().filter(|key| key.0.is_alphabetic()) {
            letters.push((letter, places.len()));
            places.push((x / width, y / height));
        }
        if places.is_empty() {
            return None;
        }
        let points = points_along(path.iter().map(|point| (point.x / width, point.y / height, point.time_ms)))?;
        // for the network, the space bar is a key like all others, right where the finger was
        let lowest = places.iter().map(|place| place.1).fold(f32::NEG_INFINITY, f32::max);
        let mut space = |point: &[f32; 3]| {
            (point[1] > lowest + SPACE).then(|| {
                places.push((point[0], point[1]));
                places.len() - 1
            })
        };
        let (from_space, to_space) = (space(&points[0]), space(&points[points.len() - 1]));
        let outputs = NET.run(&inputs(&points));
        let chances = points.iter().zip(outputs).map(|(point, output)| chances(point, &output, &places)).collect();
        Some(Meant { letters, from_space, to_space, chances })
    }

    pub fn place(&self, letter: char) -> Option<usize> {
        self.letters.iter().find(|other| other.0 == letter).map(|other| other.1)
    }

    pub fn chances(&self) -> &[Vec<f32>] {
        &self.chances
    }

    /// For each point, how likely nothing but the way to the space bar is left there, and at last the same for the end of
    /// the path. If it does not go to the space bar, a word can only end there.
    pub fn stops(&self) -> Vec<f32> {
        let mut stops = vec![0.0; self.chances.len() + 1];
        let Some(space) = self.to_space else {
            stops[self.chances.len()] = 1.0;
            return stops;
        };
        // how likely the rest is if the finger is on the space bar already, and if nothing more is meant
        let (mut stays, mut nothing) = (1.0, 1.0);
        for (index, chances) in self.chances.iter().enumerate().rev() {
            let reaches = chances[space + 1];
            stops[index] = reaches * stays;
            nothing *= chances[0];
            stays = reaches * stays + nothing;
        }
        // all others would only take time
        let least = stops.iter().copied().fold(0.0, f32::max) * RARE_STOP;
        stops.iter_mut().filter(|stop| **stop < least).for_each(|stop| *stop = 0.0);
        stops
    }

    /// How many letters there seem to be, and spaces before and after them.
    pub fn count(&self) -> f32 {
        self.chances.iter().map(|chances| 1.0 - chances[0]).sum()
    }
}

/// Points along a path, evenly spaced in the average of time and distance, so that there are some where the finger is
/// slow and some where it is fast. The third number is the share of the time that has passed.
fn points_along(path: impl Iterator<Item = (f32, f32, i64)>) -> Option<Vec<[f32; 3]>> {
    let mut path: Vec<(f32, f32, i64)> = path.filter(|point| point.0.is_finite() && point.1.is_finite()).collect();
    for index in 1..path.len() {
        path[index].2 = path[index].2.max(path[index - 1].2);
    }
    let mut distances = vec![0.0; path.len()];
    for index in 1..path.len() {
        let (a, b) = (path[index - 1], path[index]);
        distances[index] = distances[index - 1] + (a.0 - b.0).hypot(a.1 - b.1);
    }
    let (&length, first, last) = (distances.last()?, path[0], path[path.len() - 1]);
    if !(length > 0.0 && length < LONGEST) {
        return None;
    }
    let count = (length * POINTS_PER_KEY).ceil() + MORE_POINTS;
    let count = (count as usize).clamp(FEWEST_POINTS, MOST_POINTS);
    let time = (last.2 - first.2) as f32;
    let shares: Vec<(f32, f32)> = path
        .iter()
        .zip(&distances)
        .map(|(point, distance)| {
            let share = distance / length;
            let passed = if time > 0.0 { (point.2 - first.2) as f32 / time } else { share };
            ((share + passed) / 2.0, passed)
        })
        .collect();
    let mut next = 1;
    let point = |index: usize| {
        let at = index as f32 / (count - 1) as f32;
        while next + 1 < path.len() && shares[next].0 < at {
            next += 1;
        }
        let (a, b) = (next - 1, next);
        let part = shares[b].0 - shares[a].0;
        let share = if part > 0.0 { ((at - shares[a].0) / part).clamp(0.0, 1.0) } else { 0.0 };
        let between = |a: f32, b: f32| a + (b - a) * share;
        [between(path[a].0, path[b].0), between(path[a].1, path[b].1), between(shares[a].1, shares[b].1)]
    };
    Some((0..count).map(point).collect())
}

/// What the network sees of each point: where the finger came from and goes to, and how long it took.
fn inputs(points: &[[f32; 3]]) -> Vec<[f32; INPUTS]> {
    let step = |index: usize| match (index.checked_sub(1), points.get(index)) {
        (Some(before), Some(point)) => std::array::from_fn(|axis| point[axis] - points[before][axis]),
        _ => [0.0; 3],
    };
    let input = |index: usize| {
        let (before, after) = (step(index), step(index + 1));
        let time = (before[2] + after[2]) / 2.0 * (points.len() - 1) as f32;
        [before[0], before[1], after[0], after[1], time - 1.0].map(|value| value * 2.0)
    };
    (0..points.len()).map(input).collect()
}

/// How likely nothing and each place is meant at `point`.
fn chances(point: &[f32; 3], output: &[f32], places: &[(f32, f32)]) -> Vec<f32> {
    let (some, weights) = (sigmoid(output[0]), &output[1..]);
    let score = |&(x, y): &(f32, f32)| {
        let (x, y) = (x - point[0], y - point[1]);
        let far = [x, y, x * x / 4.0, y * y / 4.0, x * y / 4.0];
        let around = PLACES.iter().flat_map(|down| PLACES.iter().map(move |across| (across, down)));
        let around = around.map(|(across, down)| (-(x - across).powi(2) - (y - down).powi(2)).exp());
        let sum: f32 = far.into_iter().chain(around).zip(weights).map(|(feature, weight)| feature * weight).sum();
        sum + FAR * (far[2] + far[3])
    };
    let scores: Vec<f32> = places.iter().map(score).collect();
    let most = scores.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let sum: f32 = scores.iter().map(|score| (score - most).exp()).sum();
    let places = scores.iter().map(|score| (some * (score - most).exp() / sum).max(LEAST));
    std::iter::once((1.0 - some).max(LEAST)).chain(places).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_only_whole_files() {
        let data = include_bytes!("glide.bin");
        assert!(GlideNet::read(data).is_some());
        for end in (0..data.len()).step_by(data.len() / 50).chain([data.len() - 1]) {
            assert!(GlideNet::read(&data[..end]).is_none(), "cut off after {end} bytes");
        }
        assert!(GlideNet::read(&[data, &b"\n"[..]].concat()).is_none());
    }

    #[test]
    fn puts_more_points_where_the_finger_is_slow() {
        // two keys to the right in no time, and then two keys down in a second
        let path = [(0.0, 0.0, 0), (2.0, 0.0, 0), (2.0, 2.0, 1000)];
        let points = points_along(path.into_iter()).unwrap();
        assert_eq!((points[0], points[points.len() - 1]), ([0.0; 3], [2.0, 2.0, 1.0]));
        assert_eq!(points.iter().filter(|point| point[1] == 0.0).count(), points.len() / 4);
        // without times only the distance counts
        let points = points_along(path.into_iter().map(|(x, y, _)| (x, y, 7))).unwrap();
        assert_eq!(points.iter().filter(|point| point[1] == 0.0).count(), points.len() / 2);
        for path in [vec![], vec![(1.0, 1.0, 0)], vec![(1.0, 1.0, 0); 3], vec![(0.0, 0.0, 0), (1e9, 0.0, 9)]] {
            assert!(points_along(path.into_iter()).is_none());
        }
    }

    #[test]
    fn sees_which_keys_were_meant() {
        // from the left key to the right one, and slowly around it
        let keys = [('a', 0.5, 0.5), ('b', 2.5, 0.5), ('c', 4.5, 0.5)];
        let keyboard = Keyboard { keys: keys.to_vec(), key_width: 1.0, key_height: 1.0 };
        let point = |index: i64| Point { x: 0.5 + index as f32 / 10.0, y: 0.5, time_ms: index * 8 };
        let meant = Meant::new(&keyboard, &(0..=40).map(point).collect::<Vec<_>>()).unwrap();
        let sum = |place: usize| meant.chances().iter().map(|chances| chances[place + 1]).sum::<f32>();
        assert_eq!(meant.place('c'), Some(2));
        assert!(sum(0) > 0.7 && sum(2) > 0.7 && sum(1) < 0.3, "{} {} {}", sum(0), sum(1), sum(2));
        assert!((1.5..2.8).contains(&meant.count()), "{}", meant.count());
    }
}
