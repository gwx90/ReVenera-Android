//! Decode on the blocking pool. The index stays with one reader and is rebuilt
//! on open/retry, so an updated archive can be matched by entry key.
use crate::{
    library::Position,
    pdf::{self, Raster},
};
use gtk::{cairo, gdk::prelude::*, gdk_pixbuf::PixbufLoader};
use serde::Deserialize;
use std::path::Path;

type Result<T> = std::result::Result<T, &'static str>;

#[derive(Deserialize)]
struct Sheet {
    key: String,
    group: String,
    chapter: String,
    #[serde(rename = "chapterStart")]
    chapter_start: bool,
}

#[derive(Default, Deserialize)]
pub struct Index {
    title: String,
    cover: String,
    pub resume: u32,
    #[serde(default)]
    pub missing: bool,
    pages: Vec<Sheet>,
    #[serde(skip)]
    pub starts: Vec<i32>,
}

pub struct Chapter {
    pub label: String,
    pub start: u32,
    pub end: u32,
}

fn checked_path(path: &Path) -> Result<String> {
    if path.is_symlink() || !path.is_file() {
        return Err("无法访问书库副本，请检查权限。");
    }
    path.to_str().map(String::from).ok_or("无法识别书库路径。")
}

fn pdf(path: &Path) -> bool {
    path.extension()
        .is_some_and(|ext| ext.eq_ignore_ascii_case("pdf"))
}

pub fn validate(path: &Path, verify: bool) -> Result<String> {
    if pdf(path) {
        return pdf::validate(path).map(|_| String::new());
    }
    let index = Index::open(path, verify, String::new(), 0)?;
    image(path, &index.cover, 400, 0, 1)?;
    Ok(index.title)
}

pub fn backup_positions(
    path: &Path,
    entries: Vec<revenera_core::BackupPageRef>,
) -> Result<Vec<Position>> {
    let index = Index::open(path, false, String::new(), 0).map_err(|_| "different_file")?;
    let total = if pdf(path) {
        pdf::page_count(path).map_err(|_| "different_file")?
    } else {
        index.pages.len() as i32
    };
    let keys = index.pages.iter().map(|p| p.key.clone()).collect();
    revenera_core::backup_pages(keys, total, entries)
        .into_iter()
        .map(|n| {
            let page = u32::try_from(n).map_err(|_| "different_file")?;
            Ok(index.position(page, total as u32))
        })
        .collect()
}

pub fn cover(path: &Path) -> Result<Raster> {
    if pdf(path) {
        return pdf::render(path, 0, 400);
    }
    let index = Index::open(path, false, String::new(), 0)?;
    image(path, &index.cover, 400, 0, 1)
}

impl Index {
    pub fn open(path: &Path, verify: bool, key: String, fallback: u32) -> Result<Self> {
        if pdf(path) {
            return Ok(Self {
                resume: fallback,
                ..Self::default()
            });
        }
        let json = revenera_core::comic_index(checked_path(path)?, verify, key, fallback)
            .map_err(|_| "无法打开漫画，请检查压缩包和图片是否完整、未加密且格式受支持。")?;
        let mut index: Self = serde_json::from_str(&json).map_err(|_| "无法读取漫画目录。")?;
        index.starts = index
            .pages
            .iter()
            .enumerate()
            .skip(1)
            .filter_map(|(i, page)| page.chapter_start.then_some(i as i32))
            .collect();
        Ok(index)
    }

    pub fn render(&self, path: &Path, page: u32, width: i32) -> Result<Raster> {
        if pdf(path) {
            return pdf::render(path, page, width);
        }
        let sheet = self.pages.get(page as usize).ok_or("页码超出范围。")?;
        image(path, &sheet.key, width, page, self.pages.len() as u32)
    }

    pub fn position(&self, page: u32, total: u32) -> Position {
        let mut pos = Position {
            page,
            total,
            ..Position::default()
        };
        if let Some(sheet) = self.pages.get(page as usize) {
            pos.key = sheet.key.clone();
            pos.group = sheet.group.clone();
            pos.chapter = sheet.chapter.clone();
        }
        pos
    }

    pub fn chapters(&self, total: u32) -> Vec<Chapter> {
        let mut chapters: Vec<_> = std::iter::once(0)
            .chain(self.starts.iter().map(|&n| n as u32))
            .map(|start| Chapter {
                label: if self.pages.is_empty() {
                    "正文".into()
                } else {
                    self.position(start, total).location()
                },
                start,
                end: total,
            })
            .collect();
        for i in 1..chapters.len() {
            chapters[i - 1].end = chapters[i].start;
        }
        chapters
    }
}

fn image(path: &Path, key: &str, width: i32, page: u32, total: u32) -> Result<Raster> {
    const ERROR: &str = "无法解码漫画图片。";
    let bytes = revenera_core::comic_page(checked_path(path)?, key.into()).map_err(|_| ERROR)?;
    decode(&bytes, width, page, total)
}

pub fn decode(bytes: &[u8], width: i32, page: u32, total: u32) -> Result<Raster> {
    const ERROR: &str = "无法解码漫画图片。";
    // The canvas scales small pages. Avoid allocating a full-size raster
    // per thumbnail, neighbour or comic strip when the original is smaller.
    let loader = PixbufLoader::new();
    loader.connect_size_prepared(move |loader, w, h| {
        let scale = (f64::from(width) / f64::from(w)).min(f64::from(width * 2) / f64::from(h));
        if scale < 1. {
            loader.set_size(
                (f64::from(w) * scale).round().max(1.) as i32,
                (f64::from(h) * scale).round().max(1.) as i32,
            );
        }
    });
    let write = loader.write(bytes);
    write.and(loader.close()).map_err(|_| ERROR)?;
    let pixels = loader.pixbuf().ok_or(ERROR)?;
    let surface =
        cairo::ImageSurface::create(cairo::Format::ARgb32, pixels.width(), pixels.height())
            .map_err(|_| ERROR)?;
    {
        let context = cairo::Context::new(&surface).map_err(|_| ERROR)?;
        context.set_source_pixbuf(&pixels, 0., 0.);
        context.paint().map_err(|_| ERROR)?;
    }
    Raster::from_surface(surface, page, total)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::{import, Library};
    use std::fs;
    const BOOK: &[u8] = include_bytes!("../../protocol/reading/chapters.cbz");

    #[test]
    fn batch_import_keeps_successes_and_never_changes_history() {
        let dir = tempfile::tempdir().unwrap();
        let mut library = Library::open(dir.path().join("data")).unwrap();
        let folder = library.import_folder();
        let previous = "已有.cbz";
        fs::write(dir.path().join(previous), BOOK).unwrap();
        let original = import(&folder, &dir.path().join(previous)).unwrap();
        library.add_imports(&[original]).unwrap();
        library.toggle(previous).unwrap();
        let index = Index::open(&library.path(previous), false, String::new(), 0).unwrap();
        let position = index.position(2, 4);
        library.record(previous, position.clone(), true).unwrap();
        let mut successes = Vec::new();
        let mut failed = Vec::new();
        for (name, bytes) in [
            (previous, b"different".as_slice()),
            ("第一本.cbz", BOOK),
            ("坏包.zip", b"invalid".as_slice()),
            ("第二本.zip", BOOK),
        ] {
            let path = dir.path().join(name);
            fs::write(&path, bytes).unwrap();
            match import(&folder, &path) {
                Ok(book) => successes.push(book),
                Err(_) => failed.push(name),
            }
            assert_eq!(fs::read(path).unwrap(), bytes);
        }
        assert_eq!(failed, [previous, "坏包.zip"]);
        successes[1].1 = "本地书名".into();
        library.add_imports(&successes).unwrap();
        assert_eq!(library.books, ["第一本.cbz", "第二本.zip", previous]);
        let library = Library::open(dir.path().join("data")).unwrap();
        assert_eq!(library.display_name("第二本.zip"), "本地书名");
        assert_eq!(library.history(), [previous]);
        assert_eq!(library.state.pages.len(), 1);
        assert_eq!(library.state.pages[previous].key, position.key);
        assert_eq!(library.opens(previous), 1);
        assert!(library.state.favorites.contains(previous));
        assert_eq!(fs::read(library.path(previous)).unwrap(), BOOK);
        assert_eq!(fs::read_dir(&folder).unwrap().count(), 3);
    }

    #[test]
    fn picture_directory_becomes_one_validated_book_with_untouched_originals() {
        let dir = tempfile::tempdir().unwrap();
        let library = Library::open(dir.path().join("data")).unwrap();
        let folder = dir.path().join("分组");
        let source = folder.join("第二卷/第十话");
        fs::create_dir_all(&source).unwrap();
        let books = library.import_folder();
        assert!(import(&books, &folder).is_err());
        assert!(import(&books, dir.path()).is_err());
        assert_eq!(fs::read_dir(&books).unwrap().count(), 0);
        let fixture = dir.path().join("book.cbz");
        fs::write(&fixture, BOOK).unwrap();
        let bytes =
            revenera_core::comic_page(fixture.to_str().unwrap().into(), "卷二/第10话/2.png".into())
                .unwrap();
        fs::write(source.join("02.png"), &bytes).unwrap();
        let (name, _) = import(&books, &folder).unwrap();
        assert_eq!(name, "分组.cbz");
        assert!(import(&books, &folder).is_err());
        assert_eq!(fs::read_dir(&books).unwrap().count(), 1);
        let index = Index::open(&library.path(&name), false, String::new(), 0).unwrap();
        assert_eq!(index.position(0, 1).key, "第二卷/第十话/02.png");
        assert_eq!(fs::read(source.join("02.png")).unwrap(), bytes);
    }

    #[test]
    fn grouped_archive_resumes_by_key_and_removal_only_touches_the_copy() {
        let dir = tempfile::tempdir().unwrap();
        let original = dir.path().join("分卷.CBZ");
        let root = dir.path().join("data");
        let mut library = Library::open(root.clone()).unwrap();
        fs::write(&original, b"corrupt").unwrap();
        assert!(import(&library.import_folder(), &original).is_err());
        assert_eq!(fs::read_dir(library.import_folder()).unwrap().count(), 0);
        fs::write(&original, BOOK).unwrap();
        let (name, _) = import(&library.import_folder(), &original).unwrap();
        let copy = library.path(&name);
        assert!(import(&library.import_folder(), &original).is_err());
        let index = Index::open(&copy, false, String::new(), 0).unwrap();
        assert_eq!(
            index
                .pages
                .iter()
                .map(|p| p.chapter_start)
                .collect::<Vec<_>>(),
            [true, false, true, false]
        );
        let chapters = index.chapters(4);
        assert_eq!(chapters.len(), 2);
        assert_eq!((chapters[1].start, chapters[1].end), (2, 4));
        let position = index.position(2, 4);
        assert_eq!(position.location(), "卷二 · 第10话");
        assert_eq!(position.key, "卷二/第10话/2.png");
        library.record(&name, position, true).unwrap();
        library.toggle(&name).unwrap();
        library.rename(&name, "  海风与月  ").unwrap();
        assert!(library.rename(&name, "     ").is_err());
        let mut library = Library::open(root).unwrap();
        assert_eq!(library.display_name(&name), "海风与月");
        assert_eq!(library.search("海风"), std::slice::from_ref(&name));
        assert_eq!(library.search("分卷"), std::slice::from_ref(&name));
        let key = library.state.pages[&name].key.clone();
        let index = Index::open(&copy, false, key, 0).unwrap();
        assert_eq!(index.resume, 2);
        assert!(
            Index::open(&copy, false, "missing".into(), 10)
                .unwrap()
                .missing
        );
        let mut picture = index.render(&copy, 2, 144).unwrap().surface().unwrap();
        assert_eq!(&picture.data().unwrap()[..4], &[107, 130, 24, 255]);
        library.forget(|id| id == name).unwrap();
        assert!(library.history().is_empty());
        assert!(library.state.pages.is_empty());
        assert!(library.state.favorites.contains(&name));
        assert!(copy.exists());
        library.record(&name, index.position(1, 4), true).unwrap();
        library.read_only = true;
        assert!(library.remove(&name).is_err());
        assert!(copy.exists());
        library.read_only = false;
        library.remove(&name).unwrap();
        assert!(library.books.is_empty());
        assert!(library.history().is_empty());
        assert!(library.state.pages.is_empty());
        assert!(library.state.favorites.is_empty());
        assert!(!copy.exists());
        assert_eq!(fs::read(original).unwrap(), BOOK);
    }
}
