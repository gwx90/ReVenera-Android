//! Durable metadata comes from the shared shelf. The desktop owns scheduling,
//! local file references, navigation and preferences for desktop notifications.
use crate::browse::{Book, Chapter, Detail, Progress, Reading, Work};
use crate::sources::perform;
use revenera_core::SourceShelf;
use serde::Deserialize;
use serde_json::json;
use std::{
    collections::{BTreeMap, BTreeSet},
    sync::Arc,
};

pub const LOCAL: &str = "@local";
pub const DEFAULT: &str = "默认收藏";

pub fn local(id: &str, title: &str) -> Book {
    Book {
        key: LOCAL.into(),
        id: id.into(),
        title: title.into(),
        subtitle: "本地漫画".into(),
        ..Book::default()
    }
}

#[derive(Deserialize)]
pub struct Collection {
    pub revision: u64,
    pub folders: Vec<String>,
    pub order: String,
    #[serde(default)]
    pub insert: String,
    #[serde(default)]
    pub imported: String,
    #[serde(default)]
    pub added: usize,
    pub favorites: Vec<Favorite>,
    pub pictures: Vec<Picture>,
    pub downloads: Vec<Job>,
    #[serde(rename = "queuedJobs")]
    queued_jobs: Option<Vec<String>>,
    #[serde(rename = "cacheBytes")]
    pub cache_bytes: u64,
    #[serde(default)]
    pub failures: u32,
}

#[derive(Deserialize)]
pub struct Favorite {
    pub book: Book,
    pub folder: String,
    pub updated: bool,
    pub following: bool,
    pub latest: String,
}

#[derive(Deserialize)]
pub struct Picture {
    pub book: Book,
    pub chapter: Chapter,
    pub page: u32,
    pub cover: String,
}

#[derive(Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    Queued,
    Paused,
    Failed,
    Complete,
}

#[derive(Deserialize)]
pub struct Job {
    pub job: String,
    pub book: Book,
    pub chapter: Chapter,
    pub status: Status,
    pub done: u32,
    pub total: u32,
    pub error: String,
    pub bytes: u64,
    #[serde(default)]
    pub archive: bool,
    #[serde(default, rename = "totalBytes")]
    pub total_bytes: u64,
}

impl Job {
    pub fn readable(&self) -> bool {
        !self.archive
            && self.status == Status::Complete
            && revenera_core::download_complete(self.done.into(), self.total.into())
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Remote {
    pub all_id: Option<String>,
    pub folders: Vec<RemoteFolder>,
    pub can_create: bool,
    pub can_delete: bool,
    pub can_modify: bool,
}

#[derive(Deserialize)]
pub struct RemoteFolder {
    pub id: String,
    pub title: String,
    pub selected: bool,
}

#[derive(Default)]
pub struct Filters {
    pub folder: String,
    pub query: String,
    pub sort: String,
    pub remote: Option<String>,
    pub checked_storage: bool,
}

impl Collection {
    pub fn find(&self, work: &Work) -> Option<&Favorite> {
        self.favorites
            .iter()
            .find(|entry| entry.book.work() == *work)
    }

    pub fn favorite_history(&self, mut local: BTreeSet<String>) -> BTreeSet<String> {
        for item in &self.favorites {
            if item.book.key == LOCAL {
                local.insert(item.book.id.clone());
            } else {
                let work = item.book.work();
                local.extend([work.identity(), work.legacy()]);
            }
        }
        local
    }

    /// A digest-only backup can become actionable when a matching
    /// favorite, saved picture, or downloaded chapter is available.
    pub fn history_book(&self, digest: &str) -> Option<&Book> {
        self.favorites
            .iter()
            .map(|item| &item.book)
            .chain(self.downloads.iter().map(|item| &item.book))
            .chain(self.pictures.iter().map(|item| &item.book))
            .filter(|book| book.key != LOCAL)
            .find(|book| {
                let work = book.work();
                work.identity() == digest || work.legacy() == digest
            })
    }

    pub fn can_resume_offline(&self, work: &Work, progress: Option<&Progress>) -> bool {
        self.downloads.iter().any(|job| {
            job.readable()
                && job.book.work() == *work
                && progress.is_none_or(|p| job.chapter.matches_id(&p.chapter))
        })
    }

    pub fn available(&self, work: &Work, chapter: &Chapter) -> bool {
        self.downloads.iter().any(|job| {
            job.readable()
                && job.book.work() == *work
                && job.chapter.identity() == chapter.identity()
        })
    }

    pub fn pending(&self) -> Option<String> {
        let mut queued = self
            .downloads
            .iter()
            .filter(|job| job.status == Status::Queued);
        let Some(order) = &self.queued_jobs else {
            return queued.next().map(|job| job.job.clone());
        };
        // An empty core schedule is intentional. Never promote a paused job.
        order
            .iter()
            .find(|id| queued.clone().any(|job| &job.job == *id))
            .cloned()
    }
}

/// Import pre-F6 stars only where missing. Keep the user's folder assignments
/// and manual order on subsequent launches. Library.json remains authoritative
/// for known local files. A missing file may be an imported reading-list entry:
/// preserve that metadata without making it an accessible file path.
pub fn reconcile(
    shelf: &SourceShelf,
    stars: Option<BTreeMap<String, Option<String>>>,
    default_folder: &str,
) -> Result<Collection, String> {
    let mut state: Collection = perform(shelf, json!({"op":"library"}))?;
    if let Some(stars) = stars {
        let stale: Vec<_> = state
            .favorites
            .iter()
            .filter(|e| e.book.key == LOCAL && stars.get(&e.book.id) == Some(&None))
            .map(|e| json!({"op":"unfavorite","key":LOCAL,"id":e.book.id,"folder":e.folder}))
            .collect();
        for request in stale {
            state = perform(shelf, request)?;
        }
        let target = if state.folders.iter().any(|name| name == default_folder) {
            default_folder
        } else {
            DEFAULT
        };
        for (id, title) in stars {
            let Some(title) = title else { continue };
            if !state
                .favorites
                .iter()
                .any(|e| e.book.key == LOCAL && e.book.id == id)
            {
                state = perform(
                    shelf,
                    json!({"op":"favorite","book":local(&id,&title),"folder":target,"chapters":[]}),
                )?;
            }
        }
    }
    Ok(state)
}

impl Reading {
    pub fn adjacent(&self, delta: i32) -> Option<usize> {
        let current = &self.chapters[self.chapter].group;
        let groups = self
            .chapters
            .iter()
            .map(|ch| Some(i32::from(ch.group == *current)))
            .collect();
        revenera_core::reader_adjacent(groups, self.chapter as i32, delta).map(|i| i as usize)
    }

    /// A picture/selected download always wins over the most recent page.
    /// Honor a stored page only within its own volume and chapter.
    pub fn resolve(
        detail: Detail,
        progress: &[&Progress],
        target: Option<(&Chapter, Option<u32>)>,
        offline: bool,
    ) -> Result<Self, String> {
        if detail.chapters.is_empty() {
            return Err("missing_page".into());
        }
        let selected = target
            .map(|(ch, _)| {
                Chapter::locate(&detail.chapters, &ch.identity(), false)
                    .ok_or("missing_page")
                    .map(|i| i as i32)
            })
            .transpose()?;
        let point = Chapter::target(&detail.chapters, progress, !offline, selected);
        let chapter = usize::try_from(point.index).map_err(|_| "unresolved_chapter")?;
        let page = target.and_then(|(_, p)| p).unwrap_or(point.page as u32);
        Ok(Self {
            work: detail.book.work(),
            book: Arc::new(detail.book),
            chapters: Arc::from(detail.chapters),
            chapter,
            page,
            offline,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn queue_order_uses_only_core_scheduled_runnable_jobs() {
        let job = |id: &str, status: &str| {
            json!({
                "job":id,"book":local("id","title"),"chapter":{"group":"","id":id,"title":id},
                "status":status,"done":0,"total":0,"bytes":0,"error":""
            })
        };
        let mut data = json!({
            "revision":1,"folders":[],"order":"default","favorites":[],"pictures":[],"cacheBytes":0,
            "downloads":[job("a","queued"),job("b","paused"),job("c","complete"),job("d","failed"),job("e","queued")],
        });
        let pending = |data| {
            serde_json::from_value::<Collection>(data)
                .unwrap()
                .pending()
        };
        assert_eq!(pending(data.clone()).as_deref(), Some("a"));
        data["queuedJobs"] = json!(["missing", "b", "c", "d", "e", "a"]);
        assert_eq!(pending(data.clone()).as_deref(), Some("e"));
        data["queuedJobs"] = json!([]);
        assert!(pending(data).is_none());
    }

    #[test]
    fn unstarred_filter_protects_all_folders_and_legacy_digests_only_on_the_same_source() {
        let book = Book {
            key: "f5_a".into(),
            id: "007".into(),
            title: "风眼".into(),
            ..Book::default()
        };
        let favorite = |book: &Book, folder: &str| {
            json!({
                "book":book,"folder":folder,"updated":false,"following":false,"latest":""
            })
        };
        let state: Collection = serde_json::from_value(json!({
            "revision":1,"folders":["A","B"],"order":"default","pictures":[],"cacheBytes":0,"downloads":[],
            "favorites":[favorite(&local("Journey.cbz", "旅程"), "A"),favorite(&book,"B")]
        })).unwrap();
        let keep = state.favorite_history(BTreeSet::from(["Existing.pdf".into()]));
        assert!(keep.contains("Journey.cbz") && keep.contains("Existing.pdf"));
        let work = book.work();
        assert!(keep.contains(&work.identity()) && keep.contains(&work.legacy()));
        let other = Work {
            key: "f5_b".into(),
            ..work
        };
        assert!(!keep.contains(&other.identity()) && !keep.contains(&other.legacy()));
    }

    #[test]
    fn selected_picture_and_partial_download_never_open_the_wrong_chapter() {
        let detail = || {
            serde_json::from_value::<Detail>(json!({
            "book":local("id","title"), "author":"","description":"","rating":"",
            "chapters":[{"group":"一","id":"1","title":"上"},{"group":"二","id":"1","title":"下"}],
            "related":[],"thumbnails":[],"comments":[]
        })).unwrap()
        };
        let mut ch = detail().chapters.remove(1);
        let progress = Progress {
            chapter: ch.identity(),
            page: 9,
            total: 10,
            order: 0,
        };
        let target = Reading::resolve(detail(), &[&progress], Some((&ch, Some(2))), true).unwrap();
        assert_eq!((target.chapter, target.page), (1, 2));
        assert!(target.offline);
        assert_eq!(target.adjacent(-1), None);
        ch.group = "一".into();
        assert_eq!(
            Reading::resolve(detail(), &[&progress], Some((&ch, None)), false)
                .unwrap()
                .page,
            0
        );
        ch.group = "三".into();
        assert!(Reading::resolve(detail(), &[], Some((&ch, None)), true).is_err());
    }

    #[test]
    fn direct_read_does_not_replace_unresolved_position_with_first_page() {
        let detail = || {
            serde_json::from_value::<Detail>(json!({
                "book":local("id","title"), "author":"","description":"","rating":"",
                "chapters":[{"group":"上","id":"1","title":"一"},{"group":"下","id":"1","title":"二"}],
                "related":[],"thumbnails":[],"comments":[]
            })).unwrap()
        };
        let mut chapter = detail().chapters.remove(1);
        chapter.group.clear();
        let saved = Progress {
            chapter: chapter.identity(),
            page: 3,
            total: 8,
            order: 0,
        };
        let check = |catalog, offline| Reading::resolve(catalog, &[&saved], None, offline);
        assert_eq!(
            check(detail(), false).err().as_deref(),
            Some("unresolved_chapter")
        );
        let mut one = detail();
        one.chapters.remove(0);
        assert_eq!(
            check(one, true).err().as_deref(),
            Some("unresolved_chapter")
        );
        let mut unique = detail();
        unique.chapters[0].id = "2".into();
        let resolved = check(unique, false).unwrap();
        assert_eq!((resolved.chapter, resolved.page), (1, 3));
        assert_eq!(
            Reading::resolve(detail(), &[], None, false)
                .unwrap()
                .chapter,
            0
        );
    }

    #[test]
    fn importing_old_stars_keeps_user_folders_and_ignores_removed_files() {
        let dir = tempfile::tempdir().unwrap();
        let shelf = SourceShelf::new(dir.path().to_str().unwrap().into(), true, vec![]).unwrap();
        let stars = BTreeMap::from([
            ("A.pdf".into(), Some("A".into())),
            ("B.cbz".into(), Some("B".into())),
        ]);
        let imported = reconcile(&shelf, Some(stars.clone()), DEFAULT).unwrap();
        assert_eq!(imported.favorites.len(), 2);
        perform::<Collection>(&shelf, json!({"op":"folder","folder":"书架"})).unwrap();
        perform::<Collection>(
            &shelf,
            json!({"op":"favorite","folder":"书架","book":local("B.cbz","B")}),
        )
        .unwrap();
        let mut stars = stars;
        stars.insert("A.pdf".into(), None);
        let after = reconcile(&shelf, Some(stars), DEFAULT).unwrap();
        assert_eq!(after.favorites.len(), 1);
        assert_eq!(after.favorites[0].folder, "书架");
        let content = json!({"name":"旅行","comics":[{"sourceKey":"local","name":"无副本","id":"not-installed"}]}).to_string();
        let data =
            perform::<Collection>(&shelf, json!({"op":"importFolder","content":content})).unwrap();
        assert_eq!(data.imported, "旅行");
        let after = reconcile(&shelf, Some(BTreeMap::new()), DEFAULT).unwrap();
        assert_eq!(after.favorites.len(), 2);
        assert!(!after.favorites[1].following);
        assert_eq!(after.favorites[1].book.title, "无副本");
    }
}
