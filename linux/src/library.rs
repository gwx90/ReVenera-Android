use crate::{navigation::Section, pdf};
use revenera_core::{resolve_layout, LayoutConfig, LayoutEntry};
use serde::{Deserialize, Serialize};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::{self, File},
    io::{self, Write},
    path::{Path, PathBuf},
};
use tempfile::NamedTempFile;

pub const SHORTCUTS: &str = "local.shortcuts";
pub const RECENT: &str = "local.recent";

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Layout {
    pub order: [String; 2],
    pub hidden: BTreeSet<String>,
}

impl Default for Layout {
    fn default() -> Self {
        Self {
            order: [SHORTCUTS.into(), RECENT.into()],
            hidden: BTreeSet::new(),
        }
    }
}

impl Layout {
    fn valid(&self) -> bool {
        self.order.contains(&SHORTCUTS.to_string())
            && self.order.contains(&RECENT.to_string())
            && self.hidden.iter().all(|key| self.order.contains(key))
    }

    pub fn visible(&self) -> Vec<String> {
        let entries = [SHORTCUTS, RECENT].map(|id| LayoutEntry {
            id: id.into(),
            hidden_by_default: false,
        });
        let saved = LayoutConfig {
            schema_version: 1,
            ordered_ids: self.order.to_vec(),
            hidden_ids: self.hidden.iter().cloned().collect(),
            is_customized: true,
        };
        resolve_layout(entries.into(), Some(saved))
            .expect("built-in module IDs")
            .visible_ids
    }
}

#[derive(Clone, Serialize, Deserialize)]
pub struct Position {
    pub page: u32,
    pub total: u32,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct State {
    version: u32,
    pub layout: Layout,
    pub favorites: BTreeSet<String>,
    history: Vec<String>,
    pub pages: BTreeMap<String, Position>,
    pub section: Section,
    pub size: (i32, i32),
    #[serde(default = "auto_hide_default")]
    pub auto_hide: bool,
}

fn auto_hide_default() -> bool {
    true
}

impl State {
    fn valid(&self) -> bool {
        self.version == 1
            && self.layout.valid()
            && self
                .history
                .iter()
                .chain(&self.favorites)
                .all(|id| pdf_name(id))
            && self
                .pages
                .iter()
                .all(|(id, p)| pdf_name(id) && p.page < p.total)
    }
}

impl Default for State {
    fn default() -> Self {
        Self {
            version: 1,
            layout: Layout::default(),
            favorites: BTreeSet::new(),
            history: vec![],
            pages: BTreeMap::new(),
            section: Section::Home,
            size: (1080, 780),
            auto_hide: auto_hide_default(),
        }
    }
}

pub fn title(book: &str) -> &str {
    book.rsplit_once('.').map_or(book, |(name, _)| name)
}

fn pdf_name(file: &str) -> bool {
    !file.starts_with('.')
        && !file.contains('/')
        && !file.chars().any(char::is_control)
        && !title(file).trim().is_empty()
        && file
            .rsplit_once('.')
            .is_some_and(|(_, ext)| ext.eq_ignore_ascii_case("pdf"))
}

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
        let mut books = Vec::new();
        for entry in fs::read_dir(&folder)? {
            let entry = entry?;
            if entry.file_type()?.is_file() {
                if let Ok(name) = entry.file_name().into_string() {
                    if pdf_name(&name) {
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
        assert!(pdf_name(name));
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

    pub fn search(&self, term: &str) -> Vec<String> {
        let needle = term.trim().to_lowercase();
        self.books
            .iter()
            .filter(|name| {
                title(name).to_lowercase().contains(&needle) || "本地漫画".contains(&needle)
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
        if !next.layout.valid() {
            return Err("首页布局无效。");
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

    pub fn record(&mut self, name: &str, page: u32, total: u32) -> Result<(), &'static str> {
        if page >= total {
            return Err("页码超出范围。");
        }
        self.save(|s| {
            s.history.retain(|item| item != name);
            s.history.insert(0, name.into());
            s.pages.insert(name.into(), Position { page, total });
        })
    }
}

// Keep temporary files hidden and on the same filesystem. A concurrent import
// cannot overwrite another book between validation and the final rename.
pub fn import(folder: &Path, source: &Path) -> Result<String, &'static str> {
    let name = source
        .file_name()
        .and_then(|s| s.to_str())
        .filter(|s| pdf_name(s))
        .ok_or("请选择文件名有效的 PDF。")?;
    let dest = folder.join(name);
    const EXISTS: &str = "已有同名漫画。请更改文件名后再导入。";
    const DENIED: &str = "文件已移动或无权读取，请重新选择。";
    const WRITE: &str = "无法保存副本，请检查书库权限和磁盘空间。";
    if dest.exists() {
        return Err(EXISTS);
    }
    if !source.is_file() {
        return Err(DENIED);
    }
    let mut input = File::open(source).map_err(|_| DENIED)?;
    let mut copy = NamedTempFile::new_in(folder).map_err(|_| WRITE)?;
    io::copy(&mut input, &mut copy).map_err(|_| "复制失败，请检查文件权限和磁盘空间。")?;
    copy.flush().map_err(|_| WRITE)?;
    pdf::validate(copy.path())?;
    copy.as_file().sync_all().map_err(|_| WRITE)?;
    copy.persist_noclobber(dest).map_err(|e| {
        if e.error.kind() == io::ErrorKind::AlreadyExists {
            EXISTS
        } else {
            WRITE
        }
    })?;
    Ok(name.into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;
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
        assert!(!pdf_name("../风.pdf"));
        assert!(!pdf_name(".hidden.pdf"));
        assert!(pdf_name("风眼.PDF"));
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
            state.pages.insert(id.into(), Position { page, total });
            let bytes = serde_json::to_vec(&state).unwrap();
            fs::write(&path, &bytes).unwrap();
            let mut lib = Library::open(dir.path().into()).unwrap();
            assert!(lib.read_only);
            assert!(lib.state.pages.is_empty());
            assert!(lib.record("新书.pdf", 1, 2).is_err());
            assert_eq!(fs::read(&path).unwrap(), bytes);
        }
    }

    #[test]
    fn legacy_libraries_keep_layout_and_acquire_a_reader_preference() {
        let dir = tempdir().unwrap();
        let mut original = State::default();
        original.layout.order.reverse();
        let mut json = serde_json::to_value(&original).unwrap();
        json.as_object_mut().unwrap().remove("auto_hide");
        fs::write(dir.path().join("Library.json"), json.to_string()).unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        assert!(!lib.read_only && lib.state.auto_hide);
        assert_eq!(lib.state.layout, original.layout);
        lib.save(|s| s.auto_hide = false).unwrap();
        assert!(!Library::open(dir.path().into()).unwrap().state.auto_hide);
    }

    #[test]
    fn restart_and_protect_future_data() {
        let dir = tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        for name in ["River.pdf", "月.pdf"] {
            fs::write(lib.path(name), b"test").unwrap();
        }
        lib.toggle("River.pdf").unwrap();
        lib.record("月.pdf", 0, 3).unwrap();
        lib.record("River.pdf", 1, 2).unwrap();
        assert!(lib.record("River.pdf", 2, 2).is_err());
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
