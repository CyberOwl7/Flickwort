// SPDX-License-Identifier: GPL-3.0-only
//! Turns each `words_<code>.txt` of a folder into the `words_<code>.bin` that ships in the app. The build runs this.
//!
//! usage: pack-words <folder with lists> <folder for the results>

use std::error::Error;
use std::path::PathBuf;

use flickwort_engine::Words;

fn main() -> Result<(), Box<dyn Error>> {
    let folders: Vec<PathBuf> = std::env::args_os().skip(1).map(PathBuf::from).collect();
    let [from, to] = &folders[..] else {
        return Err("usage: pack-words <folder with lists> <folder for the results>".into());
    };
    std::fs::create_dir_all(to)?;
    for file in std::fs::read_dir(from)? {
        let path = file?.path();
        if path.extension().is_none_or(|extension| extension != "txt") {
            continue;
        }
        let words = Words::parse(&std::fs::read_to_string(&path)?);
        if words.is_empty() {
            return Err(format!("{} has no words", path.display()).into());
        }
        let name = path.with_extension("bin");
        std::fs::write(to.join(name.file_name().ok_or("a file without a name")?), words.bytes())?;
    }
    Ok(())
}
