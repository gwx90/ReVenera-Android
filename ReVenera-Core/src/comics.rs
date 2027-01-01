//! Read members in place. Neither the archive nor a saved position supplies a filesystem path.
mod folder;
pub use folder::comic_from_folder;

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
const ENTRIES: usize = 65_536;
const INDEX: usize = 32 << 20;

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
    chapters: Option<Vec<Range>>,
}

#[derive(Deserialize)]
struct Range {
    title: String,
    start: usize,
    end: usize,
}

#[derive(Default)]
struct Contents {
    images: Vec<String>,
    metadata: Option<Metadata>,
    page: Option<Vec<u8>>,
    seen: HashSet<String>,
    name_bytes: usize,
    total: u64,
}

#[derive(Clone, Copy)]
enum Request<'a> {
    Index { verify: bool },
    Page(&'a str),
}

fn split(path: &str) -> (&str, &str) {
    path.rsplit_once('/').unwrap_or(("", path))
}

// Match the Android reader's directory-first order, including ties such as 2.png / 02.png.
fn natural(path: &str) -> String {
    let mut output = String::with_capacity(path.len());
    let mut rest = path;
    while !rest.is_empty() {
        let digits = rest.as_bytes()[0].is_ascii_digit();
        let len = rest
            .bytes()
            .take_while(|b| b.is_ascii_digit() == digits)
            .count();
        if digits {
            output.extend(std::iter::repeat_n('0', 20usize.saturating_sub(len)));
        }
        output.push_str(&rest[..len]);
        rest = &rest[len..];
    }
    output
}

impl Contents {
    /// Visit the directory before reading any solid block. Only selected members need decoding.
    fn select(&mut self, raw: &str, dir: bool, size: u64, request: Request<'_>) -> Result<bool> {
        let name = if dir {
            raw.strip_suffix('/').unwrap_or(raw)
        } else {
            raw
        };
        self.name_bytes += name.len();
        if name.len() > 4096 || self.name_bytes > 8 << 20 || name.matches('/').count() > 64 {
            return Err(Limit);
        }
        if name.contains('\\')
            || name.chars().any(char::is_control)
            || name.split('/').any(|s| {
                s.trim().is_empty()
                    || s == "."
                    || s == ".."
                    || (s.len() == 2 && s.ends_with(':') && s.as_bytes()[0].is_ascii_alphabetic())
            })
            || !self.seen.insert(name.to_lowercase())
        {
            return Err(InvalidArchive);
        }
        if size > MEMBER || self.total + size > BOOK {
            return Err(Limit);
        }
        self.total += size;
        let leaf = split(name).1;
        if dir || name.starts_with("__MACOSX/") || leaf.starts_with("._") {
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
            self.metadata = Some(serde_json::from_slice(&data).map_err(|_| InvalidArchive)?);
        } else {
            let output = matches!(request, Request::Page(_));
            self.page = decode(data, output)?;
        }
        Ok(())
    }

    fn index(mut self, saved: &str, fallback: u32) -> Result<String> {
        // A cover in an individual chapter is a page unless it wraps the whole book.
        let common = self.images.first().ok_or(InvalidArchive)?;
        let mut parent = split(common).0;
        for name in &self.images {
            while !parent.is_empty()
                && !name
                    .strip_prefix(parent)
                    .is_some_and(|s| s.starts_with('/'))
            {
                parent = split(parent).0;
            }
        }
        let mut cover = None;
        for (i, name) in self.images.iter().enumerate() {
            let (folder, leaf) = split(name);
            if (folder.is_empty() || folder == parent)
                && leaf
                    .rsplit_once('.')
                    .is_some_and(|(stem, _)| stem.eq_ignore_ascii_case("cover"))
                && cover.replace(i).is_some()
            {
                return Err(InvalidArchive);
            }
        }
        let cover = cover.map(|i| self.images.swap_remove(i));
        let mut names: Vec<_> = self.images.iter().map(String::as_str).collect();
        names.sort_by_cached_key(|&name| {
            let (dir, file) = split(name);
            (natural(dir), dir, natural(file), file)
        });
        let first = *names.first().ok_or(InvalidArchive)?;
        let mut pages: Vec<_> = names
            .iter()
            .map(|&key| {
                let (group, chapter) = split(split(key).0);
                Page {
                    key,
                    group,
                    chapter: if chapter.is_empty() {
                        "正文"
                    } else {
                        chapter
                    },
                }
            })
            .collect();
        let metadata = self.metadata.unwrap_or_default();
        assign_chapters(&mut pages, metadata.chapters.as_deref().unwrap_or_default())?;
        let found = pages.iter().position(|page| page.key == saved);
        let index = Index {
            title: metadata.title.as_deref().unwrap_or_default().trim(),
            cover: cover.as_deref().unwrap_or(first),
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

fn assign_chapters<'a>(pages: &mut [Page<'a>], ranges: &'a [Range]) -> Result<()> {
    if !ranges.is_empty() {
        // Early Flutter exports wrote a chapter ordinal as "start". Accept only complete coverage.
        let ordinal = ranges.iter().enumerate().all(|(i, ch)| ch.start == i + 1);
        let mut next = 0;
        let mut bytes = 0;
        for ch in ranges {
            if ch.start == 0
                || ch.start > ch.end
                || ch.end > pages.len()
                || (!ordinal && ch.start != next + 1)
            {
                return Err(InvalidArchive);
            }
            let end = next + (ch.end - ch.start + 1);
            bytes += ch.title.len() * (end - next);
            if bytes > INDEX {
                return Err(Limit);
            }
            for page in pages.get_mut(next..end).ok_or(InvalidArchive)? {
                if !ch.title.trim().is_empty() {
                    page.chapter = &ch.title;
                }
            }
            next = end;
        }
        if next != pages.len() {
            return Err(InvalidArchive);
        }
    }
    Ok(())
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
    std::panic::catch_unwind(|| read_archive(path, request)).unwrap_or(Err(InvalidArchive))
}

fn read_archive(path: &str, request: Request<'_>) -> Result<Contents> {
    let mut file = BufReader::new(File::open(path).map_err(|_| Unavailable)?);
    let stat = file.get_ref().metadata().map_err(|_| Unavailable)?;
    if !stat.is_file() || stat.len() > BOOK {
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
                contents.consume(&name, stream.size(), &mut stream, request)?;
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
                .is_none_or(|end| end > stat.len().saturating_sub(32))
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
                            contents.consume(&entry.name, entry.size, stream, request)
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
