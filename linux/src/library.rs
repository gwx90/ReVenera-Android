pub mod backup;
use crate::{comic, modules::Layout, navigation::Section};
use serde::{Deserialize, Serialize};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::{self, File},
    io::{self, Write},
    path::{Path, PathBuf},
};
use tempfile::NamedTempFile;

#[derive(Clone, Default, Serialize, Deserialize)]
pub struct Position {
    pub page: u32,
    pub total: u32,
    #[serde(default)]
    pub order: i64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub key: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub chapter: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub group: String,
}

impl Position {
    pub fn location(&self) -> String {
        [&self.group[..], &self.chapter[..]]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join(" · ")
    }
}

#[derive(Clone, Serialize, Deserialize)]
pub struct LocalPicture {
    pub id: String,
    pub position: Position,
}
impl LocalPicture {
    fn bookmark(&self) -> String {
        revenera_core::reader_bookmark_key(
            self.id.clone(),
            self.position.key.clone(),
            self.position.page as i32,
        )
    }
    pub fn matches(&self, other: &Self) -> bool {
        self.bookmark() == other.bookmark()
    }
}

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize, PartialEq, Eq)]
pub enum Mode {
    #[default]
    Paged,
    RightToLeft,
    Vertical,
    Spread,
    SpreadRightToLeft,
    PagedVertical,
    Horizontal,
    HorizontalRightToLeft,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct State {
    #[serde(default)]
    pub profile: crate::preferences::Profile,
    #[serde(default)]
    pub pictures: Vec<LocalPicture>,
    #[serde(default)]
    pub automatic_updates: bool,
    #[serde(default)]
    pub notify_updates: bool,
    #[serde(default)]
    pub favorite_folder: String,
    #[serde(default)]
    pub follow_folder: String,
    #[serde(default)]
    pub direct_read: bool,
    version: u32,
    pub layout: Layout,
    #[serde(default)]
    pub online: crate::browse::Preferences,
    pub favorites: BTreeSet<String>,
    history: Vec<String>,
    #[serde(default)]
    titles: BTreeMap<String, String>,
    #[serde(default)]
    opens: BTreeMap<String, u64>,
    pub pages: BTreeMap<String, Position>,
    pub section: Section,
    pub size: (i32, i32),
    #[serde(default = "auto_hide_default")]
    pub auto_hide: bool,
    #[serde(default)]
    pub mode: Mode,
}

fn auto_hide_default() -> bool {
    true
}

impl State {
    // A local sequence also orders visits made within the same clock tick.
    // Old libraries have zeroes and retain their existing list order.
    fn next_order(&self, current: Option<i64>) -> i64 {
        let latest = self
            .pages
            .values()
            .map(|p| p.order)
            .chain(self.online.progress.values().map(|p| p.order))
            .max()
            .unwrap_or_default();
        if latest > 0 && current == Some(latest) {
            latest
        } else {
            latest.saturating_add(1)
        }
    }

    fn valid(&self) -> bool {
        self.version == 1
            && self
                .pictures
                .iter()
                .all(|p| book_name(&p.id) && p.position.page < p.position.total)
            && self.layout.valid()
            && self.online.valid()
            && self.opens.keys().all(|id| book_name(id))
            && self
                .titles
                .iter()
                .all(|(id, text)| book_name(id) && valid_title(text))
            && self
                .history
                .iter()
                .chain(&self.favorites)
                .all(|id| book_name(id))
            && self
                .pages
                .iter()
                .all(|(id, p)| book_name(id) && p.page < p.total)
    }
}

impl Default for State {
    fn default() -> Self {
        Self {
            version: 1,
            profile: crate::preferences::Profile::default(),
            pictures: vec![],
            automatic_updates: false,
            notify_updates: false,
            favorite_folder: String::new(),
            follow_folder: String::new(),
            direct_read: false,
            layout: Layout::default(),
            online: crate::browse::Preferences::default(),
            favorites: BTreeSet::new(),
            history: vec![],
            titles: BTreeMap::new(),
            opens: BTreeMap::new(),
            pages: BTreeMap::new(),
            section: Section::Home,
            size: (1080, 780),
            auto_hide: auto_hide_default(),
            mode: Mode::default(),
        }
    }
}

pub fn valid_title(text: &str) -> bool {
    !text.trim().is_empty() && text.chars().count() <= 256 && !text.chars().any(char::is_control)
}

fn title(book: &str) -> &str {
    book.rsplit_once('.').map_or(book, |(name, _)| name)
}

pub const FORMATS: [&str; 5] = ["pdf", "zip", "cbz", "7z", "cb7"];

fn book_name(file: &str) -> bool {
    !file.starts_with('.')
        && !file.contains('/')
        && !file.chars().any(char::is_control)
        && !title(file).trim().is_empty()
        && file.rsplit_once('.').is_some_and(|(_, ext)| {
            FORMATS
                .iter()
                .any(|format| ext.eq_ignore_ascii_case(format))
        })
}

#[derive(Clone)]
pub struct Library {
    root: PathBuf,
    pub books: Vec<String>,
    pub state: State,
    pub read_only: bool,
}

impl Library {
    pub fn open(root: PathBuf) -> io::Result<Self> {
        let folder = root.join("Books");
        fs::create_dir_all(&folder)?;
        if folder.is_symlink() {
            return Err(io::Error::other("书库副本目录不能是符号链接。"));
        }
        let mut books = Vec::new();
        for entry in fs::read_dir(&folder)? {
            let entry = entry?;
            if entry.file_type()?.is_file() {
                if let Ok(name) = entry.file_name().into_string() {
                    if book_name(&name) {
                        books.push(name);
                    }
                }
            }
        }
        books.sort();
        let saved = match fs::read(root.join("Library.json")) {
            Ok(bytes) => serde_json::from_slice::<State>(&bytes)
                .ok()
                .filter(State::valid),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Some(State::default()),
            Err(_) => None,
        };
        Ok(Self {
            root,
            books,
            read_only: saved.is_none(),
            state: saved.unwrap_or_default(),
        })
    }

    pub fn import_folder(&self) -> PathBuf {
        self.root.join("Books")
    }

    pub fn path(&self, name: &str) -> PathBuf {
        // The caller always obtains this key from the enumerated or imported files.
        assert!(book_name(name));
        self.import_folder().join(name)
    }

    pub fn history(&self) -> Vec<String> {
        self.state
            .history
            .iter()
            .filter(|id| self.books.contains(id))
            .cloned()
            .collect()
    }

    /// The grid uses a local filename or a hex digest. Its online entries
    /// may still be waiting for the matching source, favorite or download.
    pub fn recent(&self) -> Vec<String> {
        let online = &self.state.online;
        let mut ids = self.history();
        let mut rows: Vec<_> = ids
            .iter()
            .map(|id| revenera_core::ReaderEntry {
                book: revenera_core::reader_identity(crate::collection::LOCAL.into(), id.clone()),
                chapter: String::new(),
                order: self.state.pages.get(id).map_or(0, |p| p.order),
            })
            .collect();
        for id in online.recent.iter().chain(online.progress.keys()) {
            if let Some(point) = online.progress.get(id) {
                ids.push(id.clone());
                rows.push(revenera_core::ReaderEntry {
                    book: id.clone(),
                    chapter: point.chapter.clone(),
                    order: point.order,
                });
            }
        }
        revenera_core::reader_history(rows, 0, false, vec![])
            .recent
            .into_iter()
            .map(|i| ids[i as usize].clone())
            .collect()
    }

    pub fn display_name<'a>(&'a self, book: &'a str) -> &'a str {
        self.state
            .titles
            .get(book)
            .map_or_else(|| title(book), String::as_str)
    }

    // Files have already been published with persist_noclobber. Merge just
    // the new books into the current state so concurrent reading isn't lost.
    pub fn add_imports(&mut self, books: &[(String, String)]) -> Result<(), &'static str> {
        let ids: BTreeSet<&str> = books.iter().map(|(id, _)| id.as_str()).collect();
        self.books.retain(|id| !ids.contains(id.as_str()));
        self.books
            .splice(0..0, books.iter().map(|(id, _)| id.clone()));
        if books.iter().any(|(_, title)| valid_title(title)) {
            self.save(|s| {
                for (id, title) in books {
                    if valid_title(title) {
                        s.titles.entry(id.clone()).or_insert_with(|| title.clone());
                    }
                }
            })?;
        }
        Ok(())
    }

    pub fn rename(&mut self, book: &str, text: &str) -> Result<(), &'static str> {
        let text = text.trim();
        if !valid_title(text) {
            return Err("请输入 1 到 256 个字符的书名。");
        }
        self.save(|s| {
            s.titles.insert(book.into(), text.into());
        })
    }

    pub fn search(&self, term: &str) -> Vec<String> {
        let needle = term.trim().to_lowercase();
        self.books
            .iter()
            .filter(|name| {
                self.display_name(name).to_lowercase().contains(&needle)
                    || title(name).to_lowercase().contains(&needle)
                    || "本地漫画".contains(&needle)
            })
            .cloned()
            .collect()
    }

    pub fn save(&mut self, edit: impl FnOnce(&mut State)) -> Result<(), &'static str> {
        if self.read_only {
            return Err("书库记录无法读取，已保留原文件。");
        }
        let mut next = self.state.clone();
        edit(&mut next);
        if !next.valid() {
            return Err("书库记录或首页布局无效。");
        }
        let write = || -> io::Result<()> {
            let mut tmp = NamedTempFile::new_in(&self.root)?;
            serde_json::to_writer(tmp.as_file_mut(), &next)?;
            tmp.as_file().sync_all()?;
            tmp.persist(self.root.join("Library.json"))?;
            Ok(())
        };
        write().map_err(|_| "无法保存书库记录，请检查磁盘空间和文件权限。")?;
        self.state = next;
        Ok(())
    }

    pub fn toggle(&mut self, name: &str) -> Result<(), &'static str> {
        self.save(|s| {
            if !s.favorites.remove(name) {
                s.favorites.insert(name.into());
            }
        })
    }

    pub fn opens(&self, book: &str) -> u64 {
        self.state
            .opens
            .get(book)
            .copied()
            .unwrap_or_else(|| u64::from(self.state.pages.contains_key(book)))
    }

    pub fn record_online(
        &mut self,
        reading: &crate::browse::Reading,
        total: u32,
    ) -> Result<(), &'static str> {
        // Skip the disk transaction altogether, including for pre-migration
        // libraries whose existing entries have no recent index.
        if self.state.profile.private_reading {
            return Ok(());
        }
        self.save(|s| {
            let order = s.next_order(s.online.resume(&reading.work).map(|p| p.order));
            s.online
                .record(reading, total, order, s.profile.private_reading);
        })
    }

    pub fn record(
        &mut self,
        name: &str,
        mut position: Position,
        opened: bool,
    ) -> Result<(), &'static str> {
        if position.page >= position.total {
            return Err("页码超出范围。");
        }
        if self.state.profile.private_reading {
            return Ok(());
        }
        position.order = self
            .state
            .next_order(self.state.pages.get(name).map(|p| p.order));
        let count = self.opens(name).saturating_add(u64::from(opened));
        self.save(|s| {
            s.opens.insert(name.into(), count);
            s.history.retain(|item| item != name);
            s.history.insert(0, name.into());
            s.pages.insert(name.into(), position);
        })
    }
    pub fn forget(&mut self, selected: impl Fn(&str) -> bool) -> Result<(), &'static str> {
        self.save(|s| {
            s.history.retain(|id| !selected(id));
            s.pages.retain(|id, _| !selected(id));
            s.opens.retain(|id, _| !selected(id));
            let removed = s
                .online
                .progress
                .keys()
                .filter(|key| selected(key))
                .cloned()
                .collect();
            s.online.merge(vec![], false, removed);
        })
    }

    pub fn remove(&mut self, name: &str) -> Result<(), &'static str> {
        if !self.books.iter().any(|b| b == name) {
            return Err("书库中没有此漫画。");
        }
        if self.import_folder().is_symlink() {
            return Err("书库目录已改变，无法安全删除副本。");
        }
        let path = self.path(name);
        let previous = self.state.clone();
        // Persist metadata first. A failed state write must not delete a book.
        self.save(|s| {
            s.favorites.remove(name);
            s.profile.overrides.remove(name);
            s.pictures.retain(|p| p.id != name);
            s.titles.remove(name);
            s.pages.remove(name);
            s.opens.remove(name);
            s.history.retain(|id| id != name);
        })?;
        if let Err(err) = fs::remove_file(path) {
            if err.kind() != io::ErrorKind::NotFound {
                self.save(|s| *s = previous)?;
                return Err("无法删除书库副本，请检查书库权限。");
            }
        }
        self.books.retain(|id| id != name);
        Ok(())
    }
}

// Keep temporary files hidden and on the same filesystem. A concurrent import
// cannot overwrite another book between validation and the final rename.
pub fn import(folder: &Path, source: &Path) -> Result<(String, String), &'static str> {
    let directory = source.is_dir();
    let basename = source
        .file_name()
        .and_then(|s| s.to_str())
        .ok_or("请选择有效的书名。")?;
    let name = if directory {
        format!("{basename}.cbz")
    } else {
        basename.to_owned()
    };
    if !book_name(&name) {
        return Err("请选择 PDF、ZIP、CBZ、7Z、CB7 漫画或图片文件夹。");
    }
    let dest = folder.join(&name);
    const EXISTS: &str = "已有同名漫画。请更改文件名后再导入。";
    const DENIED: &str = "文件已移动或无权读取，请重新选择。";
    const WRITE: &str = "无法保存副本，请检查书库权限和磁盘空间。";
    if dest.exists() {
        return Err(EXISTS);
    }
    let staging;
    let copy = if directory {
        if folder
            .canonicalize()
            .map_err(|_| WRITE)?
            .starts_with(source.canonicalize().map_err(|_| DENIED)?)
        {
            return Err("请选择单本漫画的图片文件夹，不能包含书库目录。");
        }
        staging = tempfile::tempdir_in(folder).map_err(|_| WRITE)?;
        let path = staging.path().join("book.cbz");
        revenera_core::comic_from_folder(
            source.to_str().ok_or(DENIED)?.into(),
            path.to_str().ok_or(WRITE)?.into(),
        )
        .map_err(|_| "无法导入图片文件夹，请检查格式、读取权限和磁盘空间。")?;
        tempfile::TempPath::try_from_path(path).map_err(|_| WRITE)?
    } else {
        if !source.is_file() {
            return Err(DENIED);
        }
        let mut input = File::open(source).map_err(|_| DENIED)?;
        let suffix = &name[title(&name).len()..];
        let mut copy = tempfile::Builder::new()
            .suffix(suffix)
            .tempfile_in(folder)
            .map_err(|_| WRITE)?;
        io::copy(&mut input, &mut copy).map_err(|_| "复制失败，请检查文件权限和磁盘空间。")?;
        copy.flush().map_err(|_| WRITE)?;
        copy.into_temp_path()
    };
    let title = comic::validate(&copy, !directory)?;
    File::open(&copy)
        .and_then(|f| f.sync_all())
        .map_err(|_| WRITE)?;
    copy.persist_noclobber(dest).map_err(|e| {
        if e.error.kind() == io::ErrorKind::AlreadyExists {
            EXISTS
        } else {
            WRITE
        }
    })?;
    Ok((name, title))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::modules::{RECENT, SHORTCUTS};
    use tempfile::tempdir;
    #[test]
    fn search_history_survives_reopening_legacy_and_current_files() {
        let dir = tempdir().unwrap();
        let open = || Library::open(dir.path().into()).unwrap();
        let mut old = State::default();
        old.online.history = (0..24).map(|i| format!("历史 {i}")).collect();
        fs::write(
            dir.path().join("Library.json"),
            serde_json::to_vec(&old).unwrap(),
        )
        .unwrap();
        let mut lib = open();
        assert_eq!(lib.state.online.history, old.online.history);
        lib.save(|s| {
            for i in 0..26 {
                s.online.remember(&format!("新书 {i}"));
            }
            s.online.remember(" 历史 3 ");
            s.online.remember("https://books.example/007?token=secret");
        })
        .unwrap();
        let mut current = open();
        let history = &current.state.online.history;
        assert_eq!(history.len(), 50);
        assert_eq!(history[0], "历史 3");
        assert_eq!(history[1], "新书 25");
        assert_eq!(history[49], "历史 23");
        current.save(|s| s.online.forget(Some("历史 3"))).unwrap();
        let mut reopened = open();
        assert_eq!(reopened.state.online.history.len(), 49);
        assert_eq!(reopened.state.online.history[0], "新书 25");
        reopened.save(|s| s.online.forget(None)).unwrap();
        assert!(open().state.online.history.is_empty());
    }

    #[test]
    fn failures_preserve_originals_and_remove_partial_files() {
        let dir = tempdir().unwrap();
        let lib = Library::open(dir.path().join("data")).unwrap();
        let original = dir.path().join("风.pdf");
        assert!(import(&lib.import_folder(), &original).is_err());
        fs::write(&original, b"not a PDF").unwrap();
        assert!(import(&lib.import_folder(), &original).is_err());
        assert_eq!(fs::read_dir(lib.import_folder()).unwrap().count(), 0);
        fs::write(lib.path("风.pdf"), b"saved").unwrap();
        assert!(import(&lib.import_folder(), &original).is_err());
        assert_eq!(fs::read(lib.path("风.pdf")).unwrap(), b"saved");
        assert_eq!(fs::read(&original).unwrap(), b"not a PDF");
        assert!(!book_name("../风.pdf"));
        assert!(!book_name(".hidden.pdf"));
        assert!(book_name("风眼.PDF"));
        let mut library = Library::open(dir.path().join("data")).unwrap();
        fs::rename(lib.import_folder(), dir.path().join("saved")).unwrap();
        std::os::unix::fs::symlink(dir.path(), lib.import_folder()).unwrap();
        assert!(library.remove("风.pdf").is_err());
        assert_eq!(fs::read(original).unwrap(), b"not a PDF");
    }

    #[test]
    fn invalid_saved_pages_cannot_overwrite_progress_or_overflow() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("Library.json");
        for (id, page, total) in [
            ("坏页.pdf", u32::MAX, 2),
            ("空.pdf", 0, 0),
            ("../目录.pdf", 0, 2),
        ] {
            let mut state = State::default();
            state.pages.insert(
                id.into(),
                Position {
                    page,
                    total,
                    ..Position::default()
                },
            );
            let bytes = serde_json::to_vec(&state).unwrap();
            fs::write(&path, &bytes).unwrap();
            let mut lib = Library::open(dir.path().into()).unwrap();
            assert!(lib.read_only);
            assert!(lib.state.pages.is_empty());
            assert!(lib
                .record(
                    "新书.pdf",
                    Position {
                        page: 1,
                        total: 2,
                        ..Position::default()
                    },
                    true,
                )
                .is_err());
            assert_eq!(fs::read(&path).unwrap(), bytes);
        }
    }

    #[test]
    fn legacy_libraries_keep_layout_and_acquire_a_reader_preference() {
        let dir = tempdir().unwrap();
        let mut original = State::default();
        original.layout.order.reverse();
        let mut json = serde_json::to_value(&original).unwrap();
        for key in ["auto_hide", "mode", "titles", "opens"] {
            json.as_object_mut().unwrap().remove(key);
        }
        json["layout"].as_object_mut().unwrap().remove("modules");
        fs::write(dir.path().join("Library.json"), json.to_string()).unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        assert!(!lib.read_only && lib.state.auto_hide);
        assert_eq!(lib.state.layout, original.layout);
        lib.save(|s| s.auto_hide = false).unwrap();
        assert!(!Library::open(dir.path().into()).unwrap().state.auto_hide);
    }

    #[test]
    fn forgetting_a_selection_preserves_other_positions_counts_and_all_favorites() {
        let dir = tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        for name in ["A.pdf", "B.cbz", "C.cb7"] {
            fs::write(lib.path(name), b"copy").unwrap();
            lib.toggle(name).unwrap();
            lib.record(
                name,
                Position {
                    page: 1,
                    total: 2,
                    ..Position::default()
                },
                true,
            )
            .unwrap();
        }
        lib.forget(|id| matches!(id, "A.pdf" | "C.cb7")).unwrap();
        let lib = Library::open(dir.path().into()).unwrap();
        assert_eq!(lib.history(), ["B.cbz"]);
        assert_eq!(lib.state.pages.len(), 1);
        assert_eq!(lib.state.pages["B.cbz"].page, 1);
        assert_eq!(lib.opens("B.cbz"), 1);
        assert_eq!(lib.opens("A.pdf") + lib.opens("C.cb7"), 0);
        assert_eq!(lib.books.len(), 3);
        assert_eq!(lib.state.favorites.len(), 3);
    }

    #[test]
    fn restart_and_protect_future_data() {
        let dir = tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        for name in ["River.pdf", "月.pdf"] {
            fs::write(lib.path(name), b"test").unwrap();
        }
        lib.toggle("River.pdf").unwrap();
        lib.record(
            "月.pdf",
            Position {
                page: 0,
                total: 3,
                ..Position::default()
            },
            true,
        )
        .unwrap();
        lib.record(
            "River.pdf",
            Position {
                page: 1,
                total: 2,
                ..Position::default()
            },
            true,
        )
        .unwrap();
        assert!(lib
            .record(
                "River.pdf",
                Position {
                    page: 2,
                    total: 2,
                    ..Position::default()
                },
                true,
            )
            .is_err());
        lib.save(|s| {
            s.layout.order.reverse();
            s.layout.hidden.extend(s.layout.order.clone());
            s.section = Section::Favorites;
        })
        .unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        assert!(lib.state.layout.visible().is_empty());
        assert_eq!(lib.history(), ["River.pdf", "月.pdf"]);
        assert_eq!(lib.search("riv"), ["River.pdf"]);
        assert_eq!(lib.state.pages["River.pdf"].page, 1);
        assert!(lib.state.favorites.contains("River.pdf"));
        assert_eq!(lib.state.section, Section::Favorites);
        lib.save(|s| s.layout.hidden.clear()).unwrap();
        assert_eq!(lib.state.layout.visible(), [RECENT, SHORTCUTS]);
        fs::remove_file(lib.path("River.pdf")).unwrap();
        assert_eq!(
            Library::open(dir.path().into()).unwrap().history(),
            ["月.pdf"]
        );
        for bytes in [
            b"{".to_vec(),
            serde_json::to_vec(&State {
                version: 2,
                ..State::default()
            })
            .unwrap(),
        ] {
            let path = dir.path().join("Library.json");
            fs::write(&path, &bytes).unwrap();
            let mut locked = Library::open(dir.path().into()).unwrap();
            assert!(locked.read_only);
            assert!(locked.toggle("月.pdf").is_err());
            assert_eq!(fs::read(path).unwrap(), bytes);
        }
    }
}
