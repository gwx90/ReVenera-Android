#![cfg(feature = "comics")]

use image::{ImageFormat, ImageReader};
use revenera_core::{comic_index, comic_page, ComicError};
use serde_json::Value;
use sevenz_rust2::{ArchiveEntry, ArchiveWriter, SourceReader};
use std::io::{Cursor, Write};
use tempfile::NamedTempFile;
use zip::{write::SimpleFileOptions, ZipWriter};

const BOOK: &str = "../protocol/reading/chapters.cbz";
const KEY: &str = "卷二/第10话/2.png";

fn index(path: &str, key: &str, fallback: u32) -> Value {
    let json = comic_index(path.into(), true, key.into(), fallback).unwrap();
    serde_json::from_str(&json).unwrap()
}

fn zip(entries: &[(&str, &[u8])]) -> NamedTempFile {
    let file = NamedTempFile::new().unwrap();
    let mut archive = ZipWriter::new(file.as_file());
    for (name, bytes) in entries {
        archive
            .start_file(*name, SimpleFileOptions::default())
            .unwrap();
        archive.write_all(bytes).unwrap();
    }
    archive.finish().unwrap();
    file
}

fn path(file: &NamedTempFile) -> &str {
    file.path().to_str().unwrap()
}

fn picture() -> Vec<u8> {
    comic_page(BOOK.into(), KEY.into()).unwrap()
}

#[test]
fn directory_order_cover_and_pixels() {
    let book = index(BOOK, KEY, 0);
    assert_eq!(book["cover"], "cover.png");
    assert_eq!(book["pages"].as_array().unwrap().len(), 4);
    assert_eq!(book["pages"][0]["key"], "卷一/第2话/1.png");
    assert_eq!(book["pages"][2]["group"], "卷二");
    assert_eq!(book["pages"][2]["chapter"], "第10话");
    assert_eq!(book["pages"][3]["key"], "卷二/第10话/10.png");
    assert_eq!(book["resume"], 2);
    assert_eq!(book["missing"], false);
    let image = image::load_from_memory(&picture()).unwrap().into_rgb8();
    assert_eq!(image.get_pixel(0, 0).0, [24, 130, 107]);
    assert_eq!(
        comic_page(BOOK.into(), "missing.png".into()),
        Err(ComicError::MissingPage)
    );
}

#[test]
fn resume_uses_original_member_after_insertion_and_reports_deleted_page() {
    let png = picture();
    let file = zip(&[(KEY, &png), ("卷一/第1话/1.png", &png)]);
    let updated = zip(&[
        (KEY, &png),
        ("卷一/第1话/1.png", &png),
        ("卷一/第2话/1.png", &png),
    ]);
    assert_eq!(index(path(&file), KEY, 1)["resume"], 1);
    assert_eq!(index(path(&updated), KEY, 1)["resume"], 2);
    let missing = index(path(&file), "卷一/第2话/1.png", 10);
    assert_eq!(missing["resume"], 1);
    assert_eq!(missing["missing"], true);
    assert_eq!(index(path(&file), "", 9)["missing"], false);
}

#[test]
fn modern_and_ordinal_metadata_require_exact_coverage() {
    let png = picture();
    for (start, end, valid) in [
        (3, 4, true),
        (2, 3, true),
        (2, 4, false),
        (4, 4, false),
        (3, 3, false),
    ] {
        let metadata = format!(
            r#"{{"title":"测试","chapters":[{{"title":"甲","start":1,"end":2}},{{"title":"乙","start":{start},"end":{end}}}]}}"#
        );
        let file = zip(&[
            ("a/1.png", &png),
            ("a/2.png", &png),
            ("a/3.png", &png),
            ("a/4.png", &png),
            ("a/cover.png", &png),
            ("a/metadata.json", metadata.as_bytes()),
        ]);
        let json = comic_index(path(&file).into(), false, "".into(), 2);
        if valid {
            let book: Value = serde_json::from_str(&json.unwrap()).unwrap();
            assert_eq!(book["title"], "测试");
            assert_eq!(book["cover"], "a/cover.png");
            assert_eq!(book["pages"][2]["chapter"], "乙");
            assert_eq!(book["pages"][1]["chapter"], "甲");
            assert_eq!(
                comic_page(path(&file).into(), "a/metadata.json".into()),
                Err(ComicError::MissingPage)
            );
        } else {
            assert_eq!(json, Err(ComicError::InvalidArchive));
        }
    }
}

#[test]
fn refuses_invalid_members_or_partial_imports() {
    let png = picture();
    for name in [
        "../x.png",
        "/x.png",
        "C:/x.png",
        "a\\b.png",
        "a//1.png",
        "a/./b.png",
        "1.PNG",
        "bad.avif",
        "bad.svg",
        "bad.heic",
    ] {
        let file = zip(&[("1.png", &png), (name, &png)]);
        assert!(
            comic_index(path(&file).into(), true, "".into(), 0).is_err(),
            "{name}"
        );
    }
    let file = zip(&[("1.png", &png), ("2.png", b"not an image")]);
    assert_eq!(
        comic_index(path(&file).into(), true, "".into(), 0),
        Err(ComicError::InvalidImage)
    );
    assert_eq!(
        comic_page(path(&file).into(), "2.png".into()),
        Err(ComicError::InvalidImage)
    );
    let file = zip(&[("cover.png", &png)]);
    assert_eq!(
        comic_index(path(&file).into(), true, "".into(), 0),
        Err(ComicError::InvalidArchive)
    );
    let file = zip(&[("1.png", &png), ("metadata.json", &vec![0; (4 << 20) + 1])]);
    assert_eq!(
        comic_index(path(&file).into(), true, "".into(), 0),
        Err(ComicError::Limit)
    );
    let name = path(&file).to_owned();
    file.close().unwrap();
    assert_eq!(
        comic_page(name, "1.png".into()),
        Err(ComicError::Unavailable)
    );
}

#[test]
fn solid_seven_zip_skips_earlier_members_and_matches_zip() {
    let png = picture();
    let cover = comic_page(BOOK.into(), "cover.png".into()).unwrap();
    let file = NamedTempFile::new().unwrap();
    let mut writer = ArchiveWriter::new(file.as_file()).unwrap();
    writer
        .push_archive_entries(
            vec![
                ArchiveEntry::new_file("cover.png"),
                ArchiveEntry::new_file(KEY),
            ],
            vec![
                SourceReader::new(cover.as_slice()),
                SourceReader::new(png.as_slice()),
            ],
        )
        .unwrap();
    writer.finish().unwrap();
    let book = index(path(&file), KEY, 10);
    assert_eq!(book["resume"], 0);
    assert_eq!(book["pages"][0]["key"], KEY);
    assert_eq!(comic_page(path(&file).into(), KEY.into()).unwrap(), png);
}

#[test]
fn converts_other_supported_formats_for_native_decoders() {
    let page = ImageReader::new(Cursor::new(picture()))
        .with_guessed_format()
        .unwrap()
        .decode()
        .unwrap();
    for (name, format) in [
        ("p.gif", ImageFormat::Gif),
        ("p.bmp", ImageFormat::Bmp),
        ("p.webp", ImageFormat::WebP),
    ] {
        let mut encoded = Cursor::new(Vec::new());
        page.write_to(&mut encoded, format).unwrap();
        let file = zip(&[(name, encoded.get_ref())]);
        let bytes = comic_page(path(&file).into(), name.into()).unwrap();
        assert_eq!(image::guess_format(&bytes).unwrap(), ImageFormat::Png);
        assert_eq!(image::load_from_memory(&bytes).unwrap().width(), 144);
    }
}

#[test]
fn folder_import_copies_only_book_members_without_overwriting_or_leaving_partial_copies() {
    use revenera_core::comic_from_folder;
    use std::fs;
    let temp = tempfile::tempdir().unwrap();
    let root = temp.path().join("图书");
    let source = root.join(KEY);
    let out = temp.path().join("book.cbz");
    let import = || comic_from_folder(root.to_string_lossy().into(), out.to_string_lossy().into());
    fs::create_dir_all(source.parent().unwrap()).unwrap();
    fs::write(&source, b"broken").unwrap();
    assert_eq!(import(), Err(ComicError::InvalidImage));
    assert!(!out.exists());
    fs::write(&source, picture()).unwrap();
    fs::write(root.join("personal.txt"), b"unrelated").unwrap();
    fs::write(root.join(".hidden.png"), b"not a page").unwrap();
    fs::write(root.join("metadata.json"), br#"{"title":"Test"}"#).unwrap();
    #[cfg(unix)]
    {
        let link = root.join("outside");
        std::os::unix::fs::symlink(temp.path(), &link).unwrap();
        assert_eq!(import(), Err(ComicError::InvalidArchive));
        assert!(!out.exists());
        fs::remove_file(link).unwrap();
    }
    import().unwrap();
    let book = index(out.to_str().unwrap(), KEY, 1);
    assert_eq!(book["title"], "Test");
    assert_eq!(book["pages"][0]["key"], KEY);
    assert_eq!(import(), Err(ComicError::Unavailable));
    let zip = zip::ZipArchive::new(fs::File::open(&out).unwrap()).unwrap();
    assert_eq!(zip.len(), 2);
    assert_eq!(fs::read(source).unwrap(), picture());
}

#[test]
fn rejects_oversize_or_incomplete_archive_headers_and_damaged_page_streams() {
    let file = NamedTempFile::new().unwrap();
    let mut header = [0; 32];
    header[..6].copy_from_slice(b"7z\xbc\xaf\x27\x1c");
    for (length, problem) in [
        (1u64 << 32, ComicError::Limit),
        (1u64, ComicError::InvalidArchive),
    ] {
        header[20..28].copy_from_slice(&length.to_le_bytes());
        std::fs::write(file.path(), header).unwrap();
        assert_eq!(
            comic_index(path(&file).into(), true, String::new(), 0),
            Err(problem)
        );
    }

    // Damage an actual image member while retaining the directory and its CRC.
    let mut bytes = std::fs::read(BOOK).unwrap();
    let start = 30
        + u16::from_le_bytes([bytes[26], bytes[27]]) as usize
        + u16::from_le_bytes([bytes[28], bytes[29]]) as usize;
    bytes[start + 10] ^= 1;
    std::fs::write(file.path(), bytes).unwrap();
    assert!(comic_index(path(&file).into(), true, String::new(), 0).is_err());
}
