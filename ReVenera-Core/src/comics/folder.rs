//! Import one selected directory as one CBZ. Paths inside the CBZ never include the selected root.
use super::{comic_index, Contents, Request, ENTRIES};
use crate::ComicError::{self, InvalidArchive, Limit, Unavailable};
use std::fs::{self, File, Metadata};
use std::io::{self, BufWriter, Read};
use std::path::Path;
use zip::{write::SimpleFileOptions, CompressionMethod, ZipWriter};

fn linked(info: &Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if info.file_attributes() & 0x400 != 0 {
            return true; // Junctions and other reparse points can leave the selected directory.
        }
    }
    info.is_symlink()
}

fn add_directory(
    root: &Path,
    prefix: &str,
    zip: &mut ZipWriter<BufWriter<File>>,
    contents: &mut Contents,
) -> Result<(), ComicError> {
    let info = fs::symlink_metadata(root).map_err(|_| Unavailable)?;
    if !info.is_dir() || linked(&info) {
        return Err(InvalidArchive);
    }
    for entry in fs::read_dir(root).map_err(|_| Unavailable)? {
        let entry = entry.map_err(|_| Unavailable)?;
        let leaf = entry
            .file_name()
            .into_string()
            .map_err(|_| InvalidArchive)?;
        if leaf.starts_with('.') || leaf == "__MACOSX" {
            continue;
        }
        let key = format!("{prefix}{leaf}");
        let info = fs::symlink_metadata(entry.path()).map_err(|_| Unavailable)?;
        if linked(&info) || (!info.is_dir() && !info.is_file()) {
            return Err(InvalidArchive);
        }
        if contents.seen.len() >= ENTRIES {
            return Err(Limit);
        }
        if info.is_dir() {
            contents.select(&key, true, 0, Request::Index { verify: true })?;
            add_directory(&entry.path(), &format!("{key}/"), zip, contents)?;
            continue;
        }
        if !contents.select(&key, false, info.len(), Request::Index { verify: true })? {
            continue;
        }
        let file = File::open(entry.path()).map_err(|_| Unavailable)?;
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
        zip.start_file(key, options).map_err(|_| Unavailable)?;
        let count = io::copy(&mut file.take(info.len() + 1), zip).map_err(|_| Unavailable)?;
        if count != info.len() {
            return Err(InvalidArchive);
        }
    }
    Ok(())
}

/// Destination must be an unused staging file in the host's own private storage.
/// The host holds the directory permission until this function returns.
#[cfg_attr(feature = "ffi", uniffi::export)]
pub fn comic_from_folder(path: String, destination: String) -> Result<(), ComicError> {
    let file = File::create_new(&destination).map_err(|_| Unavailable)?;
    let result = (|| {
        let mut zip = ZipWriter::new(BufWriter::new(file));
        add_directory(Path::new(&path), "", &mut zip, &mut Contents::default())?;
        let writer = zip.finish().map_err(|_| Unavailable)?;
        let file = writer.into_inner().map_err(|_| Unavailable)?;
        file.sync_all().map_err(|_| Unavailable)?;
        drop(file);
        comic_index(destination.clone(), true, String::new(), 0).map(|_| ())
    })();
    if result.is_err() {
        let _ = fs::remove_file(destination);
    }
    result
}
