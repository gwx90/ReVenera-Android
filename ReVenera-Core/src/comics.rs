//! Read members in place. Neither the archive nor a saved position supplies a filesystem path.
mod folder;
pub use folder::comic_from_folder;

use crate::archive::{auxiliary, plan, split, ArchiveChapter, Directory, Problem, ENTRIES, INDEX};
use crate::reader::saved_position;
use image::{ImageFormat, ImageReader};
use serde::{Deserialize, Serialize};
use sevenz_rust2::{Archive, BlockDecoder, Password};
use std::collections::HashSet;
use std::fs::File;
use std::io::{self, BufReader, Cursor, Read, Seek};
use zip::ZipArchive;

const BOOK: u64 = 8 << 30;
const MEMBER: u64 = 256 << 20;
const META: u64 = 4 << 20;

#[cfg_attr(feature = "ffi", derive(uniffi::Error))]
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum ComicError {
    #[error("Cannot open the local book")]
    Unavailable,
    #[error("Unsupported or damaged comic archive")]
    InvalidArchive,
    #[error("Unsupported or damaged image")]
    InvalidImage,
    #[error("Book exceeds the reader's limits")]
    Limit,
    #[error("Page no longer exists")]
    MissingPage,
}
use ComicError::*;
type Result<T> = std::result::Result<T, ComicError>;

#[derive(Serialize)]
struct Page<'a> {
    key: &'a str,
    group: &'a str,
    chapter: &'a str,
    #[serde(rename = "chapterStart")]
    chapter_start: bool,
}

#[derive(Serialize)]
struct Index<'a> {
    title: &'a str,
    cover: &'a str,
    pages: Vec<Page<'a>>,
    resume: usize,
    missing: bool,
}

#[derive(Default, Deserialize)]
struct Metadata {
    title: Option<String>,
    chapters: Option<Vec<ArchiveChapter>>,
}

impl From<Problem> for ComicError {
    fn from(problem: Problem) -> Self {
        match problem {
            Problem::Invalid => InvalidArchive,
            Problem::Limit => Limit,
        }
    }
}

#[derive(Default)]
struct Contents {
    images: Vec<String>,
    metadata: Option<Metadata>,
    page: Option<Vec<u8>>,
    directory: Directory,
    total: u64,
}

#[derive(Clone, Copy)]
enum Request<'a> {
    Index { verify: bool },
    Page(&'a str),
}

impl Contents {
    /// Visit the directory before reading any solid block. Only selected members need decoding.
    fn select(&mut self, raw: &str, dir: bool, size: u64, request: Request<'_>) -> Result<bool> {
        let name = if dir {
            raw.strip_suffix('/').unwrap_or(raw)
        } else {
            raw
        };
        self.directory.register(name)?;
        if size > MEMBER || self.total + size > BOOK {
            return Err(Limit);
        }
        self.total += size;
        let leaf = split(name).1;
        if dir || auxiliary(name) {
            return Ok(false);
        }
        if leaf.eq_ignore_ascii_case("metadata.json") {
            if size > META {
                return Err(Limit);
            }
            return Ok(matches!(request, Request::Index { .. }));
        }
        match leaf
            .rsplit_once('.')
            .map(|(_, ext)| ext.to_ascii_lowercase())
            .as_deref()
        {
            Some("jpg" | "jpeg" | "jpe" | "png" | "gif" | "webp" | "bmp") => (),
            Some(
                "avif" | "heic" | "heif" | "tiff" | "tif" | "jxl" | "jp2" | "svg" | "ico" | "psd",
            ) => return Err(InvalidImage),
            _ => return Ok(false),
        }
        if size == 0 {
            return Err(InvalidImage);
        }
        match request {
            Request::Index { verify } => {
                self.images.push(name.to_owned());
                Ok(verify)
            }
            Request::Page(key) => Ok(name == key),
        }
    }

    fn consume(
        &mut self,
        name: &str,
        size: u64,
        reader: &mut dyn Read,
        request: Request<'_>,
        visitor: &mut Option<&mut Visit<'_>>,
    ) -> Result<()> {
        let mut data = Vec::new();
        reader
            .take(size + 1)
            .read_to_end(&mut data)
            .map_err(|_| InvalidArchive)?;
        if data.len() as u64 != size {
            return Err(InvalidArchive);
        }
        if split(name).1.eq_ignore_ascii_case("metadata.json") {
            if self.metadata.is_some() {
                return Err(InvalidArchive);
            }
            // Android falls back to directory titles for broken optional
            // metadata. Parsed chapter tables still require exact coverage.
            self.metadata = Some(match serde_json::from_slice(&data) {
                Ok(meta) => meta,
                Err(error) if error.is_syntax() || error.is_eof() => Metadata::default(),
                Err(_) => return Err(InvalidArchive),
            });
        } else if let Some(visit) = visitor {
            let bytes = decode(data, true)?.ok_or(InvalidImage)?;
            if !visit(name, bytes) {
                return Err(Unavailable);
            }
        } else {
            self.page = decode(data, matches!(request, Request::Page(_)))?;
        }
        Ok(())
    }

    fn index(self, saved: &str, fallback: u32) -> Result<String> {
        let metadata = self.metadata.unwrap_or_default();
        let ranges = metadata.chapters.unwrap_or_default();
        let explicit = !ranges.is_empty();
        let layout = plan(&self.images, ranges)?;
        let mut chapters = layout.chapters.iter().peekable();
        let mut pages = Vec::with_capacity(layout.pages.len());
        for (offset, &i) in layout.pages.iter().enumerate() {
            let key = self.images[i as usize].as_str();
            let (group, leaf) = split(split(key).0);
            let mut chapter = if leaf.is_empty() { "正文" } else { leaf };
            let page = offset as i32 + 1;
            let mut chapter_start = offset == 0;
            if let Some(&range) = chapters.peek() {
                chapter_start = range.start == page;
                if explicit && !range.title.trim().is_empty() {
                    chapter = &range.title;
                }
                if range.end == page {
                    chapters.next();
                }
            }
            pages.push(Page {
                key,
                group,
                chapter,
                chapter_start,
            });
        }
        let found = saved_position(pages.iter().map(|p| p.key), saved);
        let index = Index {
            title: metadata.title.as_deref().unwrap_or_default().trim(),
            cover: &self.images[layout.cover as usize],
            resume: found.unwrap_or_else(|| (fallback as usize).min(pages.len() - 1)),
            missing: !saved.is_empty() && found.is_none(),
            pages,
        };
        let json = serde_json::to_string(&index).map_err(|_| InvalidArchive)?;
        if json.len() > INDEX {
            return Err(Limit);
        }
        Ok(json)
    }
}

fn decode(bytes: Vec<u8>, output: bool) -> Result<Option<Vec<u8>>> {
    let format = image::guess_format(&bytes).map_err(|_| InvalidImage)?;
    let mut reader = ImageReader::with_format(Cursor::new(&bytes), format);
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(MEMBER);
    limits.max_image_width = Some(65_536);
    limits.max_image_height = Some(65_536);
    reader.limits(limits);
    let image = reader.decode().map_err(|_| InvalidImage)?;
    if !output {
        return Ok(None);
    }
    if matches!(format, ImageFormat::Png | ImageFormat::Jpeg) {
        return Ok(Some(bytes));
    }
    // Make the first frame readable even on hosts lacking GIF/WebP codecs.
    let mut png = Cursor::new(Vec::new());
    image
        .write_to(&mut png, ImageFormat::Png)
        .map_err(|_| InvalidImage)?;
    if png.position() > MEMBER {
        return Err(Limit);
    }
    Ok(Some(png.into_inner()))
}

fn scan(path: &str, request: Request<'_>) -> Result<Contents> {
    // Contain decoder errors at the same boundary for native Rust, Swift and C callers.
    std::panic::catch_unwind(|| {
        let file = File::open(path).map_err(|_| Unavailable)?;
        if !file.metadata().map_err(|_| Unavailable)?.is_file() {
            return Err(Limit);
        }
        read_archive(file, request, None)
    })
    .unwrap_or(Err(InvalidArchive))
}

type Visit<'a> = dyn FnMut(&str, Vec<u8>) -> bool + 'a;

/// Forward validated images (including the cover) once, in physical archive
/// order. The caller must stage them until the *whole* index validates. A false
/// return aborts the scan before the next image, including within a solid block.
#[cfg(feature = "shelf")]
pub(crate) fn comic_unpack(reader: impl Read + Seek, visit: &mut Visit<'_>) -> Result<String> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        read_archive(reader, Request::Index { verify: true }, Some(visit))?.index("", 0)
    }))
    .unwrap_or(Err(InvalidArchive))
}

fn read_archive(
    reader: impl Read + Seek,
    request: Request<'_>,
    mut visitor: Option<&mut Visit<'_>>,
) -> Result<Contents> {
    let mut file = BufReader::new(reader);
    let size = file.seek(io::SeekFrom::End(0)).map_err(|_| Unavailable)?;
    file.rewind().map_err(|_| Unavailable)?;
    if size > BOOK {
        return Err(Limit);
    }
    let mut header = [0; 6];
    file.read_exact(&mut header)
        .and_then(|_| file.rewind())
        .map_err(|_| InvalidArchive)?;
    let mut contents = Contents::default();
    if header.starts_with(b"PK\x03\x04") {
        let mut zip = ZipArchive::new(file).map_err(|_| InvalidArchive)?;
        if zip.len() > ENTRIES {
            return Err(Limit);
        }
        if zip.has_duplicate_names() {
            return Err(InvalidArchive);
        }
        for i in 0..zip.len() {
            let entry = zip.by_index_data(i).map_err(|_| InvalidArchive)?;
            if entry.encrypted() || entry.is_symlink() {
                return Err(InvalidArchive);
            }
            let name = entry.name().map_err(|_| InvalidArchive)?;
            if contents.select(&name, entry.is_dir(), entry.size(), request)? {
                let name = name.into_owned();
                let mut stream = zip.by_index(i).map_err(|_| InvalidArchive)?;
                contents.consume(&name, stream.size(), &mut stream, request, &mut visitor)?;
            }
        }
    } else if header == *b"7z\xbc\xaf\x27\x1c" {
        // Check the 7z signature header before the decoder allocates the next header.
        let mut signature = [0; 32];
        file.read_exact(&mut signature)
            .and_then(|_| file.rewind())
            .map_err(|_| InvalidArchive)?;
        let offset = u64::from_le_bytes(signature[12..20].try_into().unwrap());
        let length = u64::from_le_bytes(signature[20..28].try_into().unwrap());
        if length > INDEX as u64 {
            return Err(Limit);
        }
        if length == 0
            || offset
                .checked_add(length)
                .is_none_or(|end| end > size.saturating_sub(32))
        {
            return Err(InvalidArchive);
        }
        let password = Password::empty();
        let archive = Archive::read(&mut file, &password).map_err(|_| InvalidArchive)?;
        if archive.files.len() > ENTRIES
            || archive.blocks.iter().any(|b| b.get_unpack_size() > 1 << 30)
        {
            return Err(Limit);
        }
        let mut blocks = std::collections::BTreeSet::new();
        let mut wanted = HashSet::new();
        for (i, entry) in archive.files.iter().enumerate() {
            if entry.is_anti_item || entry.windows_attributes & 0x400 != 0 {
                return Err(InvalidArchive);
            }
            if contents.select(&entry.name, entry.is_directory, entry.size, request)? {
                let block = archive
                    .stream_map
                    .file_block_index
                    .get(i)
                    .copied()
                    .flatten()
                    .ok_or(InvalidArchive)?;
                blocks.insert(block);
                wanted.insert(entry.name.as_str());
            }
        }
        // A solid block must be read in order. Drain preceding members without buffering them.
        for block in blocks {
            let mut failure = None;
            BlockDecoder::new(1, block, &archive, &password, &mut file)
                .for_each_entries(&mut |entry, stream| {
                    if wanted.remove(entry.name.as_str()) {
                        if let Err(error) =
                            contents.consume(&entry.name, entry.size, stream, request, &mut visitor)
                        {
                            failure = Some(error);
                            return Ok(false);
                        }
                    } else {
                        io::copy(stream, &mut io::sink())?;
                    }
                    Ok(!wanted.is_empty())
                })
                .map_err(|_| InvalidArchive)?;
            if let Some(error) = failure {
                return Err(error);
            }
        }
        if !wanted.is_empty() {
            return Err(InvalidArchive);
        }
    } else {
        return Err(InvalidArchive);
    }
    Ok(contents)
}

/// Verify every image on import. Subsequent opens rebuild the directory and resolve a stable key.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn comic_index(path: String, verify: bool, saved_key: String, fallback: u32) -> Result<String> {
    scan(&path, Request::Index { verify })?.index(&saved_key, fallback)
}

/// Return only the selected image, never an arbitrary member or an extracted path.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn comic_page(path: String, key: String) -> Result<Vec<u8>> {
    scan(&path, Request::Page(&key))?.page.ok_or(MissingPage)
}

#[cfg(all(test, feature = "shelf"))]
#[test]
fn download_unpack_preserves_keys_and_aborts_on_cancel() {
    use std::collections::HashMap;
    let book = "../protocol/reading/chapters.cbz";
    let mut staged = HashMap::new();
    let json = comic_unpack(File::open(book).unwrap(), &mut |key, img| {
        staged.insert(key.to_owned(), img).is_none()
    })
    .unwrap();
    assert_eq!(
        json,
        comic_index(book.into(), true, String::new(), 0).unwrap()
    );
    assert_eq!(staged.len(), 5);
    for (key, bytes) in staged {
        assert_eq!(bytes, comic_page(book.into(), key).unwrap());
    }
    let mut calls = 0;
    assert_eq!(
        comic_unpack(File::open(book).unwrap(), &mut |_, _| {
            calls += 1;
            false
        }),
        Err(Unavailable)
    );
    assert_eq!(calls, 1);
}
