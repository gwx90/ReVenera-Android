//! Expose verified checkpoints as one seekable archive. Keep just the current
//! block in memory and never require room for a second copy of the download.
use super::{Blob, SourceCancellation, Store};
use std::io::{self, Read, Seek, SeekFrom};

pub(super) struct Chunks<'a> {
    store: &'a Store,
    cancel: &'a SourceCancellation,
    parts: &'a [Blob],
    ends: Vec<u64>,
    position: u64,
    loaded: Option<usize>,
    bytes: Vec<u8>,
}

impl<'a> Chunks<'a> {
    pub fn new(store: &'a Store, cancel: &'a SourceCancellation, parts: &'a [Blob]) -> Self {
        let mut total = 0;
        let ends = parts
            .iter()
            .map(|part| {
                total += part.size as u64;
                total
            })
            .collect();
        Self {
            store,
            cancel,
            parts,
            ends,
            position: 0,
            loaded: None,
            bytes: Vec::new(),
        }
    }
}

impl Seek for Chunks<'_> {
    fn seek(&mut self, request: SeekFrom) -> io::Result<u64> {
        self.position = match request {
            SeekFrom::Start(offset) => Some(offset),
            SeekFrom::Current(offset) => self.position.checked_add_signed(offset),
            SeekFrom::End(offset) => self
                .ends
                .last()
                .copied()
                .unwrap_or_default()
                .checked_add_signed(offset),
        }
        .ok_or(io::ErrorKind::InvalidInput)?;
        Ok(self.position)
    }
}

impl Read for Chunks<'_> {
    fn read(&mut self, output: &mut [u8]) -> io::Result<usize> {
        if self.cancel.is_cancelled() {
            return Err(io::Error::other("cancelled"));
        }
        let block = self.ends.partition_point(|&end| end <= self.position);
        if block == self.parts.len() || output.is_empty() {
            return Ok(0);
        }
        if self.loaded != Some(block) {
            self.bytes = self.parts[block]
                .read(self.store)
                .map_err(io::Error::other)?;
            self.loaded = Some(block);
        }
        let start = self.ends[block] - self.bytes.len() as u64;
        let count = (&self.bytes[(self.position - start) as usize..]).read(output)?;
        self.position += count as u64;
        Ok(count)
    }
}
