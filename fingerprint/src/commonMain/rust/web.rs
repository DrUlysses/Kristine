//! What the web app's `sound.worker.mjs` calls: the same as the other devices, but the song's file is read by the page.
//! It loads the library anew for each song, so a crash can't harm the next one.

use crate::{compute, rhythm::rhythm};
use std::io::{Read, Result, Seek, SeekFrom};
use std::path::Path;
use symphonia::core::io::MediaSource;

#[link(wasm_import_module = "env")]
extern "C" {
    /// Reads up to `size` bytes of the file from `position` on; how many there were
    fn read(position: f64, to: *mut u8, size: u32) -> u32;
    fn size() -> f64;
    /// Hands over a list of numbers
    fn give(values: *const i32, count: u32);
    fn give_text(text: *const u8, size: u32);
}

pub struct SongFile {
    position: u64,
    size: u64,
}

impl SongFile {
    pub fn open() -> SongFile {
        SongFile { position: 0, size: unsafe { size() } as u64 }
    }
}

impl Read for SongFile {
    fn read(&mut self, to: &mut [u8]) -> Result<usize> {
        let count = unsafe { read(self.position as f64, to.as_mut_ptr(), to.len() as u32) };
        self.position += u64::from(count);
        Ok(count as usize)
    }
}

impl Seek for SongFile {
    fn seek(&mut self, to: SeekFrom) -> Result<u64> {
        let position = match to {
            SeekFrom::Start(it) => Some(it),
            SeekFrom::Current(it) => self.position.checked_add_signed(it),
            SeekFrom::End(it) => self.size.checked_add_signed(it),
        };
        self.position = position.ok_or(std::io::ErrorKind::InvalidInput)?;
        Ok(self.position)
    }
}

impl MediaSource for SongFile {
    fn is_seekable(&self) -> bool {
        true
    }

    fn byte_len(&self) -> Option<u64> {
        Some(self.size)
    }
}

fn give_list(values: &[i32]) {
    unsafe { give(values.as_ptr(), values.len() as u32) }
}

/// Gives the length in seconds, the raw print and the one for AcoustID; nothing when the file can't be decoded.
#[no_mangle]
pub extern "C" fn web_fingerprint() {
    if let Ok(it) = compute(Path::new("")) {
        give_list(&[it.duration_seconds as i32]);
        give_list(&it.raw);
        unsafe { give_text(it.compressed.as_ptr(), it.compressed.len() as u32) }
    }
}

/// Gives the beats, accents, energies and sections; nothing when the file can't be decoded.
#[no_mangle]
pub extern "C" fn web_rhythm() {
    if let Some(it) = rhythm(String::new()) {
        [it.beats, it.accents, it.energies, it.sections].iter().for_each(|it| give_list(it));
    }
}
