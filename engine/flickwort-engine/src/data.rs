// SPDX-License-Identifier: GPL-3.0-only
//! The bytes of a data file, wherever they are.

use std::fs::File;
use std::io;
use std::ops::Deref;

use memmap2::{Mmap, MmapOptions};

/// The contents of a file. A mapped one takes no memory of its own: the system reads the parts that are used, and can
/// drop them again when memory is short.
pub enum Data {
    Mapped(Mmap),
    Static(&'static [u8]),
    Owned(Vec<u8>),
}

impl Data {
    /// Maps `length` bytes of `file` from `start`. The file can be closed after this.
    ///
    /// # Safety
    /// Nobody may change that part of the file as long as this is used.
    pub unsafe fn map(file: &File, start: u64, length: usize) -> io::Result<Self> {
        let mapped = unsafe { MmapOptions::new().offset(start).len(length).map(file)? };
        // only a hint, to have the file ready before the first word
        #[cfg(unix)]
        let _ = mapped.advise(memmap2::Advice::WillNeed);
        Ok(Data::Mapped(mapped))
    }
}

impl Deref for Data {
    type Target = [u8];

    fn deref(&self) -> &[u8] {
        match self {
            Data::Mapped(bytes) => bytes,
            Data::Static(bytes) => bytes,
            Data::Owned(bytes) => bytes,
        }
    }
}

impl From<Vec<u8>> for Data {
    fn from(bytes: Vec<u8>) -> Self {
        Data::Owned(bytes)
    }
}

impl From<&'static [u8]> for Data {
    fn from(bytes: &'static [u8]) -> Self {
        Data::Static(bytes)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_a_part_of_a_file() {
        let path = std::env::temp_dir().join(format!("flickwort-data-{}", std::process::id()));
        std::fs::write(&path, b"before, the part, behind").unwrap();
        let file = File::open(&path).unwrap();
        let data = unsafe { Data::map(&file, 8, 8) }.unwrap();
        drop(file);
        assert_eq!(&*data, b"the part");
        drop(data);
        std::fs::remove_file(path).unwrap();
    }
}
