//! The exchange format is an explicit allow-list. Device options, credentials,
//! sources and paths never pass through these types.
use super::*;
use crate::{browse::Progress, preferences::Theme};
use revenera_core::{backup_copy_plan, BackupCopy, BackupPageRef};
use ring::digest::{Context, SHA256};
use std::io::Read;

const MODES: [&str; 8] = [
    "ltr",
    "rtl",
    "vertical",
    "spread",
    "spread-rtl",
    "paged-vertical",
    "scroll-ltr",
    "scroll-rtl",
];
const SECTIONS: [(Section, &str); 7] = [
    (Section::Home, "home"),
    (Section::Explore, "explore"),
    (Section::Categories, "categories"),
    (Section::Favorites, "favorites"),
    (Section::History, "history"),
    (Section::Updates, "follow"),
    (Section::Local, "library"),
];
fn mode(key: &str) -> Option<Mode> {
    MODES.iter().position(|s| *s == key).map(|i| Mode::ALL[i])
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Local {
    id: String,
    digest: String,
    page: u32,
    total: u32,
    page_key: String,
    title: String,
    chapter: String,
    group: String,
    mode: String,
}
impl Local {
    fn position(&self) -> Result<Position, String> {
        Ok(Position {
            page: self.page.checked_sub(1).ok_or("invalid_arguments")?,
            total: self.total.max(self.page),
            key: self.page_key.clone(),
            chapter: self.chapter.clone(),
            group: self.group.clone(),
        })
    }
}

#[derive(Serialize, Deserialize)]
struct Online {
    book: String,
    chapter: String,
    page: u32,
    #[serde(default)]
    total: u32,
}
#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Portable {
    #[serde(skip_serializing_if = "String::is_empty")]
    mode: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    start: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    theme: Option<Theme>,
}
#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Host {
    local: Vec<Local>,
    pictures: Vec<Local>,
    online: Vec<Online>,
    preferences: Portable,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Inspection {
    #[serde(default)]
    local_favorites: Vec<String>,
    #[serde(default)]
    file_hints: BTreeMap<String, String>,
    #[serde(default)]
    pub omits_data: bool,
    #[serde(default)]
    pub skipped: usize,
    host: Host,
    pub revision: u64,
    pub summary: Summary,
}
#[derive(Deserialize, Default)]
#[serde(default)]
pub struct Summary {
    pub local: usize,
    pub online: usize,
    pub folders: usize,
    pub favorites: usize,
    pub downloads: usize,
    pub pictures: usize,
}

pub struct Plan {
    before: Vec<u8>,
    next: State,
    pub revision: u64,
    pub map: BTreeMap<String, String>,
    fingerprints: BTreeMap<String, String>,
    pub missing: usize,
    pub skipped: usize,
    pub summary: Summary,
}

fn digest(path: &Path) -> io::Result<String> {
    if !path.symlink_metadata()?.is_file() {
        return Err(io::Error::other("invalid book"));
    }
    let mut file = File::open(path)?;
    let mut hasher = Context::new(&SHA256);
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher
        .finish()
        .as_ref()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect())
}

impl Library {
    pub fn backup_host(&self, exclude: &[String]) -> Result<Host, String> {
        if self.read_only {
            return Err("storage".into());
        }
        let includes = |v: &str| !exclude.iter().any(|x| x == v);
        let s = &self.state;
        let mut host = Host::default();
        let mut digests = BTreeMap::new();
        let mut local = |id: &str, p: &Position| -> Result<Local, String> {
            if !digests.contains_key(id) {
                digests.insert(
                    id.to_string(),
                    digest(&self.path(id)).map_err(|_| "storage")?,
                );
            }
            Ok(Local {
                id: id.to_string(),
                digest: digests[id].clone(),
                title: self.display_name(id).to_string(),
                page: p.page + 1,
                total: p.total,
                page_key: p.key.clone(),
                chapter: p.chapter.clone(),
                group: p.group.clone(),
                mode: String::new(),
            })
        };
        if includes("history") {
            for id in self.history() {
                if let Some(p) = s.pages.get(&id) {
                    let mut item = local(&id, p)?;
                    if let Some(mode) = s
                        .profile
                        .overrides
                        .get(&id)
                        .filter(|_| includes("preferences"))
                    {
                        item.mode = MODES[*mode as usize].into();
                    }
                    host.local.push(item);
                }
            }
            let mut seen = BTreeSet::new();
            for id in s.online.recent.iter().chain(s.online.progress.keys()) {
                if !seen.insert(id) {
                    continue;
                }
                if let Some(p) = s.online.progress.get(id) {
                    host.online.push(Online {
                        book: id.clone(),
                        chapter: p.chapter.clone(),
                        page: p.page.checked_add(1).ok_or("invalid_arguments")?,
                        total: p.total,
                    });
                }
            }
        }
        if includes("pictures") {
            for picture in s.pictures.iter().filter(|p| self.books.contains(&p.id)) {
                host.pictures.push(local(&picture.id, &picture.position)?);
            }
        }
        if includes("preferences") {
            host.preferences = Portable {
                start: SECTIONS
                    .iter()
                    .find(|(key, _)| Some(*key) == s.profile.start)
                    .map_or("", |s| s.1)
                    .into(),
                theme: Some(s.profile.theme),
                mode: MODES[s.mode as usize].into(),
            };
        }
        Ok(host)
    }

    // Never open an imported ID as a path. Only enumerated copies participate.
    // A digest mismatch for a namesake is not a match, even for a favorite.
    pub fn plan(&self, inspection: Inspection) -> Result<Plan, String> {
        if self.read_only {
            return Err("storage".into());
        }
        let Inspection {
            mut host,
            revision,
            summary,
            skipped,
            local_favorites,
            file_hints,
            ..
        } = inspection;
        let mut next = self.state.clone();
        let mut map = BTreeMap::new();
        let mut fingerprints = BTreeMap::new();
        let mut missing = BTreeSet::new();
        let entries: Vec<_> = host
            .local
            .iter()
            .chain(&host.pictures)
            .map(|p| BackupCopy {
                id: p.id.clone(),
                digest: p.digest.clone(),
            })
            .chain(local_favorites.iter().map(|id| BackupCopy {
                id: id.clone(),
                digest: String::new(),
            }))
            .chain(
                file_hints
                    .into_iter()
                    .map(|(id, digest)| BackupCopy { id, digest }),
            )
            .collect();
        let mut copies: Vec<_> = self
            .books
            .iter()
            .filter(|id| self.path(id).symlink_metadata().is_ok_and(|m| m.is_file()))
            .map(|id| BackupCopy {
                id: id.clone(),
                digest: String::new(),
            })
            .collect();
        let targets = loop {
            let plan = backup_copy_plan(entries.clone(), copies.clone());
            if plan.fingerprint.is_empty() {
                break plan.targets;
            }
            for n in plan.fingerprint {
                let copy = &mut copies[n as usize];
                copy.digest = digest(&self.path(&copy.id)).map_err(|_| "storage")?;
            }
        };
        let known: BTreeSet<_> = copies.iter().map(|copy| &copy.id).collect();
        for (row, target) in entries.into_iter().zip(targets) {
            if let Some(copy) = copies.get(target as usize) {
                map.insert(row.id, copy.id.clone());
                fingerprints.insert(copy.id.clone(), copy.digest.clone());
            } else if !row.digest.is_empty() && known.contains(&row.id) {
                return Err("different_file".into());
            } else {
                missing.insert(row.id);
            }
        }
        for id in local_favorites
            .iter()
            .filter_map(|original| map.get(original))
        {
            next.favorites.insert(id.clone());
        }

        // Resolve all bookmarks for the same copy from a single real catalog.
        let mut grouped: BTreeMap<&String, Vec<&mut Local>> = BTreeMap::new();
        for entry in host.local.iter_mut().chain(&mut host.pictures) {
            if let Some(id) = map.get(&entry.id) {
                grouped.entry(id).or_default().push(entry);
            }
        }
        for (id, entries) in grouped {
            let refs = entries
                .iter()
                .map(|entry| BackupPageRef {
                    key: entry.page_key.clone(),
                    page: entry.page as i32,
                })
                .collect();
            let positions = crate::comic::backup_positions(&self.path(id), refs)?;
            for (entry, position) in entries.into_iter().zip(positions) {
                entry.page = position.page + 1;
                entry.total = position.total;
                entry.page_key = position.key;
                entry.group = position.group;
                entry.chapter = position.chapter;
            }
        }
        for item in host.local.into_iter().rev() {
            let Some(id) = map.get(&item.id) else {
                continue;
            };
            next.pages.insert(id.clone(), item.position()?);
            next.history.retain(|k| k != id);
            next.history.insert(0, id.clone());
            if valid_title(&item.title) {
                next.titles.entry(id.clone()).or_insert(item.title);
            }
            if let Some(mode) = mode(&item.mode) {
                next.profile.overrides.insert(id.clone(), mode);
            }
        }
        for item in host.pictures.into_iter().rev() {
            let Some(id) = map.get(&item.id) else {
                continue;
            };
            let mark = LocalPicture {
                id: id.clone(),
                position: item.position()?,
            };
            next.pictures.retain(|other| !other.matches(&mark));
            next.pictures.insert(0, mark);
        }
        for item in host.online.into_iter().rev() {
            let progress = Progress {
                chapter: item.chapter,
                page: item.page.checked_sub(1).ok_or("invalid_arguments")?,
                total: item.total.max(item.page),
            };
            next.online.recent.retain(|k| k != &item.book);
            next.online.recent.insert(0, item.book.clone());
            next.online.progress.insert(item.book, progress);
        }
        let prefs = host.preferences;
        if let Some(mode) = mode(&prefs.mode) {
            next.mode = mode;
        }
        if let Some(section) = SECTIONS.iter().find(|s| s.1 == prefs.start) {
            next.profile.start = Some(section.0);
        }
        if let Some(theme) = prefs.theme {
            next.profile.theme = theme;
        }
        if !next.valid() {
            return Err("invalid_arguments".into());
        }
        Ok(Plan {
            fingerprints,
            before: serde_json::to_vec(&self.state).map_err(|_| "storage")?,
            next,
            revision,
            summary,
            skipped,
            map,
            missing: missing.len(),
        })
    }

    // Keep the previous state fully written in the same directory, so a
    // revision conflict can roll back even when the disk has just filled.
    pub fn commit_backup<T>(
        &mut self,
        plan: Plan,
        apply: impl FnOnce() -> Result<T, String>,
    ) -> Result<T, String> {
        if self.read_only || serde_json::to_vec(&self.state).map_err(|_| "storage")? != plan.before
        {
            return Err("conflict".into());
        }
        for (id, expected) in &plan.fingerprints {
            if !self.books.contains(id) || digest(&self.path(id)).as_ref().ok() != Some(expected) {
                return Err("conflict".into());
            }
        }
        let mut prior = NamedTempFile::new_in(&self.root).map_err(|_| "storage")?;
        prior
            .write_all(&plan.before)
            .and_then(|_| prior.as_file().sync_all())
            .map_err(|_| "storage")?;
        let old = self.state.clone();
        self.save(|s| *s = plan.next).map_err(|_| "storage")?;
        match apply() {
            Ok(data) => Ok(data),
            Err(code) => {
                self.state = old;
                if let Err(e) = prior.persist(self.root.join("Library.json")) {
                    self.read_only = true;
                    let _ = e.file.keep();
                    return Err("rollback".into());
                }
                Err(code)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::preferences::Language;
    const SAMPLE: &[u8] = include_bytes!("../../../protocol/reading/chapters.cbz");
    fn setup() -> (tempfile::TempDir, Library) {
        let dir = tempfile::tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        let id = "Travel.cbz";
        fs::write(lib.path(id), SAMPLE).unwrap();
        lib.books.push(id.into());
        lib.record(
            id,
            Position {
                page: 3,
                total: 4,
                key: "卷二/第10话/10.png".into(),
                chapter: "第10话".into(),
                group: "卷二".into(),
            },
            true,
        )
        .unwrap();
        lib.save(|s| {
            s.profile.overrides.insert(id.into(), Mode::RightToLeft);
            s.profile.language = Language::English;
            s.profile.conceal = true;
            s.profile.blocked = "do-not-share".into();
            s.online.history.push("private query".into());
            s.online.progress.insert(
                "a".repeat(64),
                Progress {
                    chapter: "b".repeat(64),
                    page: 1,
                    total: 2,
                },
            );
            s.pictures.push(LocalPicture {
                id: id.into(),
                position: s.pages[id].clone(),
            });
        })
        .unwrap();
        (dir, lib)
    }
    fn inspect(host: Host) -> Inspection {
        Inspection {
            host,
            summary: Summary::default(),
            revision: 0,
            local_favorites: vec!["Travel.cbz".into()],
            file_hints: BTreeMap::new(),
            omits_data: false,
            skipped: 0,
        }
    }
    #[test]
    fn allowlist_and_scopes_preserve_chapter_and_remap_by_digest() {
        let (_dir, lib) = setup();
        let host = lib.backup_host(&[]).unwrap();
        assert_eq!(host.local[0].page, 4);
        assert_eq!(host.online[0].page, 2);
        let output = serde_json::to_string(&host).unwrap();
        for private in [
            "do-not-share",
            "english",
            "conceal",
            "private query",
            "Books/",
        ] {
            assert!(!output.contains(private));
        }
        let sparse = lib
            .backup_host(&["pictures".into(), "preferences".into()])
            .unwrap();
        assert!(sparse.pictures.is_empty() && sparse.local[0].mode.is_empty());
        let dir = tempfile::tempdir().unwrap();
        let mut target = Library::open(dir.path().into()).unwrap();
        fs::write(target.path("Rename.cbz"), SAMPLE).unwrap();
        target.books.push("Rename.cbz".into());
        let plan = target.plan(inspect(host)).unwrap();
        assert_eq!(plan.map["Travel.cbz"], "Rename.cbz");
        target.commit_backup(plan, || Ok(())).unwrap();
        let r = Library::open(dir.path().into()).unwrap();
        assert!(r.state.favorites.contains("Rename.cbz"));
        assert_eq!(r.state.pages["Rename.cbz"].page, 3);
        assert_eq!(r.state.pages["Rename.cbz"].location(), "卷二 · 第10话");
        assert_eq!(r.state.online.progress[&"a".repeat(64)].page, 1);
        assert_eq!(r.state.profile.overrides["Rename.cbz"], Mode::RightToLeft);
        assert_eq!(r.state.pictures[0].id, "Rename.cbz");
    }
    #[test]
    fn a_favorite_without_history_still_requires_its_local_copy() {
        let dir = tempfile::tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        let review = || inspect(Host::default());
        assert_eq!(lib.plan(review()).unwrap().missing, 1);

        lib.books.push("Travel.cbz".into());
        assert_eq!(lib.plan(review()).unwrap().missing, 1);
        fs::write(lib.path("Travel.cbz"), b"sample").unwrap();
        assert_eq!(lib.plan(review()).unwrap().missing, 0);

        let saved = lib.backup_host(&[]).unwrap();
        let mut review = inspect(saved);
        review.local_favorites.push("missing.cbz".into());
        review.host.local.push(Local {
            id: "missing.cbz".into(),
            page: 1,
            ..Local::default()
        });
        assert_eq!(lib.plan(review).unwrap().missing, 1);
    }

    #[test]
    fn bad_namesake_stale_preview_and_failed_apply_cannot_overwrite_state() {
        let (_dir, mut lib) = setup();
        let host = lib.backup_host(&[]).unwrap();
        let mut plan = lib.plan(inspect(host)).unwrap();
        plan.next.mode = Mode::Vertical;
        assert_eq!(
            lib.commit_backup::<()>(plan, || Err("storage".into()))
                .unwrap_err(),
            "storage"
        );
        let disk = Library::open(lib.root.clone()).unwrap();
        assert_eq!(disk.state.mode, Mode::Paged);
        let plan = lib.plan(inspect(lib.backup_host(&[]).unwrap())).unwrap();
        lib.save(|s| s.mode = Mode::RightToLeft).unwrap();
        assert_eq!(lib.commit_backup(plan, || Ok(())).unwrap_err(), "conflict");
        let host = lib.backup_host(&[]).unwrap();
        let reviewed = lib.plan(inspect(lib.backup_host(&[]).unwrap())).unwrap();
        fs::write(lib.path("Travel.cbz"), b"different").unwrap();
        assert_eq!(
            lib.commit_backup::<()>(reviewed, || panic!("published a stale plan"))
                .err()
                .as_deref(),
            Some("conflict")
        );
        assert!(matches!(lib.plan(inspect(host)),Err(e) if e=="different_file"));
    }

    #[test]
    fn ambiguity_or_missing_page_does_not_apply_the_fallback_ordinal() {
        let (_dir, source) = setup();
        let dir = tempfile::tempdir().unwrap();
        let mut target = Library::open(dir.path().into()).unwrap();
        for id in ["A.cbz", "B.cbz"] {
            fs::write(target.path(id), SAMPLE).unwrap();
            target.books.push(id.into());
        }
        let plan = target
            .plan(inspect(source.backup_host(&[]).unwrap()))
            .unwrap();
        assert_eq!(plan.missing, 1);
        assert!(
            plan.map.is_empty() && plan.next.favorites.is_empty() && plan.next.pages.is_empty()
        );
        target.books.pop();
        let mut host = source.backup_host(&[]).unwrap();
        host.local[0].page = 1;
        let review = target.plan(inspect(host)).unwrap();
        assert_eq!(review.next.pages["A.cbz"].page, 3);
        let mut host = source.backup_host(&[]).unwrap();
        host.local[0].page_key = "deleted.png".into();
        assert!(target.plan(inspect(host)).is_err());
        let mut favorites = inspect(Host::default());
        favorites
            .file_hints
            .insert("Travel.cbz".into(), digest(&target.path("A.cbz")).unwrap());
        let review = target.plan(favorites).unwrap();
        assert_eq!(review.map["Travel.cbz"], "A.cbz");
        assert!(review.next.favorites.contains("A.cbz"));
        assert!(review.next.pages.is_empty());
    }

    #[test]
    fn shelf_conflict_rolls_back_local_state_and_excluded_scopes_stay_local() {
        use crate::{collection::Collection, sources::perform};
        use revenera_core::SourceShelf;
        use serde_json::{json, Value};
        let dir = tempfile::tempdir().unwrap();
        let mut lib = Library::open(dir.path().into()).unwrap();
        fs::write(
            lib.path("chapters.cbz"),
            include_bytes!("../../../protocol/reading/chapters.cbz"),
        )
        .unwrap();
        lib.books.push("chapters.cbz".into());
        lib.save(|s| {
            s.profile.offline = true;
            s.profile.conceal = true;
            s.profile.language = Language::English;
            s.mode = Mode::Vertical;
        })
        .unwrap();
        let before = fs::read(dir.path().join("Library.json")).unwrap();
        let shelf = SourceShelf::new(
            dir.path().join("Sources").to_str().unwrap().into(),
            false,
            vec![],
        )
        .unwrap();
        let content = include_str!("../../../protocol/library/v1/reading.json");
        let mut request = json!({"op":"backupInspect","exclude":["downloads","favorites","preferences"],"content":content});
        let plan = lib
            .plan(perform::<Inspection>(&shelf, request.clone()).unwrap())
            .unwrap();
        assert_eq!(plan.summary.favorites, 0);
        assert_eq!(plan.summary.downloads, 0);
        assert_eq!(plan.next.mode, Mode::Vertical);
        assert!(plan.next.profile.overrides.is_empty());
        let _: Value = perform(&shelf, json!({"op":"folder","folder":"After preview"})).unwrap();
        request["revision"] = json!(plan.revision);
        request["op"] = json!("backupApply");
        let failed = lib.commit_backup(plan, || perform::<Collection>(&shelf, request));
        assert!(matches!(failed,Err(code) if code=="conflict"));
        assert_eq!(fs::read(lib.root.join("Library.json")).unwrap(), before);
        assert!(
            lib.state.profile.conceal && lib.state.profile.offline && lib.state.pages.is_empty()
        );
    }
    #[test]
    fn android_metadata_resumes_the_right_episode_without_retaining_cleartext_ids() {
        use crate::{
            browse::{Chapter, Work},
            sources::perform,
        };
        use revenera_core::SourceShelf;
        use serde_json::json;
        let (dir, lib) = setup();
        let shelf = SourceShelf::new(
            dir.path().join("Sources").to_str().unwrap().into(),
            true,
            vec![],
        )
        .unwrap();
        let work = Work {
            key: "f5_a".into(),
            id: "007".into(),
        };
        let mut ch = Chapter {
            group: String::new(),
            title: "Return".into(),
            id: "e/2".into(),
        };
        let content=json!({
            "format":"revenera.portable","version":1,
            "host":{"online":[{"book":work.identity(),"chapter":ch.identity(),"page":2,
            "android":{"key":work.key,"id":work.id,"title":"Android fixture","eid":ch.id,"ep":2,"group":2,"read":"[]"}}]}
        }).to_string();
        let preview =
            perform::<Inspection>(&shelf, json!({"op":"backupInspect","content":content})).unwrap();
        let plan = lib.plan(preview).unwrap();
        let position = plan.next.online.resume(&work).unwrap();
        ch.group = "Vol 2".into();
        assert_eq!(Chapter::locate(&[ch], &position.chapter, true), Some(0));
        assert_eq!(position.page, 1);
        let serialized = serde_json::to_string(&plan.next).unwrap();
        assert!(!serialized.contains("Android fixture") && !serialized.contains("e/2"));
    }
}
