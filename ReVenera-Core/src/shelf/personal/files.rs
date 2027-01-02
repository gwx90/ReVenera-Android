use super::*;
use crate::shelf::{media, LIMIT};
use base64::{
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
    Engine,
};
use ring::digest;
use std::fs;
use std::io::{ErrorKind, Read};
use std::sync::MutexGuard;

pub(super) fn hash(data: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(digest::digest(&digest::SHA256, data))
}
fn ticket(id: &str) -> bool {
    id.len() == 24
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Blob {
    token: String,
    pub size: usize,
    digest: String,
}

impl Blob {
    pub fn reference(&self) -> String {
        format!("offline:{}", self.token)
    }
    fn path(&self, store: &Store) -> Result<PathBuf> {
        if !ticket(&self.token) {
            return Err("storage");
        }
        Ok(store.dir.join(format!("page_{}", self.token)))
    }
    pub fn write(store: &Store, data: &[u8]) -> Result<Self> {
        if data.is_empty() || data.len() > media::MAX_IMAGE {
            return Err("limit");
        }
        let blob = Self {
            token: storage::ticket()?,
            digest: hash(data),
            size: data.len(),
        };
        storage::atomic(&blob.path(store)?, data)?;
        Ok(blob)
    }
    fn exists(&self, store: &Store) -> bool {
        self.size <= media::MAX_IMAGE
            && self
                .path(store)
                .and_then(|path| fs::symlink_metadata(path).map_err(|_| "storage"))
                .is_ok_and(|m| m.is_file() && m.len() == self.size as u64)
    }
    pub(super) fn read(&self, store: &Store) -> Result<Vec<u8>> {
        if !self.exists(store) {
            return Err("missing_page");
        }
        let mut data = Vec::new();
        fs::File::open(self.path(store)?)
            .and_then(|file| file.take(self.size as u64 + 1).read_to_end(&mut data))
            .map_err(|_| "storage")?;
        if data.len() != self.size || hash(&data) != self.digest {
            return Err("missing_page");
        }
        Ok(data)
    }
    pub fn remove(&self, store: &Store) {
        if let Ok(path) = self.path(store) {
            let _ = fs::remove_file(path);
        }
    }
}

impl Library {
    fn blobs(&self) -> impl Iterator<Item = &Blob> {
        self.pictures
            .iter()
            .map(|p| &p.blob)
            .chain(self.favorites.iter().filter_map(|f| f.cover.as_ref()))
            .chain(self.downloads.iter().flat_map(|j| j.pages.iter()))
    }
    fn image(&self, key: &str, url: &str) -> Result<&Blob> {
        let token = url.strip_prefix("offline:").ok_or("invalid_arguments")?;
        self.pictures
            .iter()
            .filter(|p| p.book.key == key)
            .map(|p| &p.blob)
            .chain(
                self.favorites
                    .iter()
                    .filter(|f| f.book.key == key)
                    .filter_map(|f| f.cover.as_ref()),
            )
            .chain(
                self.downloads
                    .iter()
                    .filter(|j| j.book.key == key && j.complete())
                    .flat_map(|j| j.pages.iter()),
            )
            .find(|b| b.token == token)
            .ok_or("stale")
    }
    fn reconcile(&mut self, store: &Store) -> bool {
        let mut changed = false;
        for job in &mut self.downloads {
            if let Some(i) = job.pages.iter().position(|p| !p.exists(store)) {
                job.pages.truncate(i);
                job.fail("missing_page");
                changed = true;
            }
        }
        changed
    }
}
impl Work {
    pub(super) fn library(&self) -> &Library {
        self.state.as_ref().expect("Store::lock loads the library")
    }
}

impl Store {
    pub(in crate::shelf) fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            work: Mutex::new(Work::default()),
        }
    }
    fn path(&self) -> PathBuf {
        self.dir.join("library.json")
    }
    pub(super) fn lock(&self) -> Result<MutexGuard<'_, Work>> {
        let mut work = self.work.lock().map_err(|_| "storage")?;
        fs::create_dir_all(&self.dir).map_err(|_| "storage")?;
        if !fs::symlink_metadata(&self.dir).is_ok_and(|m| m.is_dir()) {
            return Err("storage");
        }
        if work.state.is_none() {
            let path = self.path();
            let mut state: Library = match fs::symlink_metadata(&path) {
                Ok(m) if m.is_file() && m.len() <= LIMIT as u64 => {
                    serde_json::from_slice(&fs::read(path).map_err(|_| "storage")?)
                        .map_err(|_| "storage")?
                }
                Err(e) if e.kind() == ErrorKind::NotFound => Library::default(),
                _ => return Err("storage"),
            };
            if state.version != 1
                || !state.folders.iter().any(|f| f == DEFAULT)
                || state.blobs().any(|b| !ticket(&b.token))
                || state.downloads.iter().any(|j| !j.valid())
                || state.download_order(None).is_none()
            {
                return Err("storage");
            }
            if state.reconcile(self) {
                self.commit(&mut work, state)?;
            } else {
                work.state = Some(state);
            }
            // A crash between the page rename and manifest commit leaves a
            // private unreferenced blob. Never follow paths read from a source.
            let keep: HashSet<_> = work.library().blobs().map(|b| b.token.as_str()).collect();
            for entry in fs::read_dir(&self.dir).map_err(|_| "storage")?.flatten() {
                let file = entry.file_name();
                let Some(name) = file.to_str() else { continue };
                let orphan = name
                    .strip_prefix("page_")
                    .is_some_and(|t| ticket(t) && !keep.contains(t));
                let temp = name.split_once('.').is_some_and(|(n, x)| {
                    ticket(x) && (n == "library" || n.strip_prefix("page_").is_some_and(ticket))
                });
                if orphan || temp {
                    let _ = fs::remove_file(entry.path());
                }
            }
        }
        Ok(work)
    }
    pub(super) fn commit(&self, work: &mut Work, mut state: Library) -> Result<()> {
        state.revision = state.revision.checked_add(1).ok_or("limit")?;
        let data = serde_json::to_vec(&state).map_err(|_| "storage")?;
        if data.len() > LIMIT {
            return Err("limit");
        }
        storage::atomic(&self.path(), &data)?;
        if let Some(old) = work.state.replace(state) {
            // Replacing a damaged prefix or an entire archive can both add
            // and discard pages in the same manifest transaction.
            let keep: HashSet<_> = work.library().blobs().map(|b| &b.token).collect();
            for blob in old.blobs().filter(|b| !keep.contains(&b.token)) {
                blob.remove(self);
            }
        }
        Ok(())
    }

    pub(super) fn offline(&self, req: &Value) -> Result<Value> {
        let key = text(req, "key");
        let id = text(req, "id");
        let mut work = self.lock()?;
        if text(req, "op") == "image" {
            let url = text(req, "url");
            let blob = work.library().image(key, url)?;
            let bytes = blob.read(self);
            if bytes.is_err() {
                let mut state = work.library().clone();
                for job in &mut state.downloads {
                    if let Some(i) = job.pages.iter().position(|b| b.token == blob.token) {
                        job.pages.truncate(i);
                        job.fail("missing_page");
                    }
                }
                self.commit(&mut work, state)?;
            }
            return Ok(json!({"bytes":STANDARD.encode(bytes?)}));
        }
        let mut state = work.library().clone();
        if state.reconcile(self) {
            self.commit(&mut work, state)?;
        }
        let mut jobs = work
            .library()
            .downloads
            .iter()
            .filter(|j| j.book.matches(key, id) && j.complete());
        if text(req, "op") == "offlinePages" {
            let chapter = text(req, "chapter");
            let group = text(req, "group");
            let job = jobs
                .find(|j| j.chapter.id == chapter && j.chapter.group == group)
                .ok_or("not_downloaded")?;
            return Ok(
                json!({"images":job.pages.iter().map(Blob::reference).collect::<Vec<_>>() }),
            );
        }
        let mut ordered: Vec<_> = jobs.collect();
        ordered.sort_by_key(|j| j.position);
        let &first = ordered.first().ok_or("not_downloaded")?;
        let mut book = first.book.view();
        book["cover"] = json!(first.pages[0].reference());
        let list: Vec<_> = ordered.into_iter().map(|j| &j.chapter).collect();
        Ok(
            json!({"book":book,"author":first.book.subtitle,"description":"","rating":"","chapters":list,
            "related":[],"thumbnails":[],"comments":[],"remote":false,"offline":true}),
        )
    }
}

impl SourceShelf {
    // Save only already displayed, validated cover bytes. Opening Favorites
    // does not send a list of previously read books to any source.
    pub(super) fn saved_cover(&self, req: &Value) -> Option<Vec<u8>> {
        let book = &req["book"];
        let url = text(book, "cover");
        let (media, data) = {
            let inner = self.inner.lock().ok()?;
            let media = inner.media.get(text(book, "key"), url).ok()?;
            if media.id != text(book, "id") || media.page.is_some() {
                return None;
            }
            (media, inner.media.cached(url)?)
        };
        let data = media.view(self, url, data).ok()?;
        let bytes = STANDARD.decode(text(&data, "bytes")).ok()?;
        let img = image::load_from_memory(&bytes).ok()?;
        let mut out = std::io::Cursor::new(Vec::new());
        img.thumbnail(320, 480)
            .to_rgb8()
            .write_to(&mut out, image::ImageFormat::Jpeg)
            .ok()?;
        Some(out.into_inner())
    }

    pub(super) fn save_picture(&self, req: &Value) -> Result<()> {
        let book = book(req)?;
        let (chapter, page) = picture_location(req)?;
        let url = text(req, "url");
        if url.starts_with("offline:") {
            let work = self.personal.lock()?;
            if !work.library().downloads.iter().any(|j| {
                j.complete()
                    && j.book.matches(&book.key, &book.id)
                    && chapter.same(&j.chapter)
                    && j.pages.get(page).is_some_and(|p| p.reference() == url)
            }) {
                return Err("stale");
            }
        } else {
            let media = self
                .inner
                .lock()
                .map_err(|_| "storage")?
                .media
                .get(&book.key, url)?;
            let position = media.page.as_ref().ok_or("stale")?;
            if media.id != book.id
                || position.chapter != chapter.id
                || position.index != page
                || position
                    .group
                    .as_ref()
                    .is_some_and(|group| group != &chapter.group)
            {
                return Err("stale");
            }
        }
        let image = self.execute(&json!({"op":"image","key":book.key,"url":url}))?;
        let data = STANDARD
            .decode(text(&image, "bytes"))
            .map_err(|_| "source_error")?;
        let mut work = self.personal.lock()?;
        let mut state = work.library().clone();
        state.pictures.retain(|p| {
            !(p.book.matches(&book.key, &book.id) && p.chapter.same(&chapter) && p.page == page)
        });
        let blob = Blob::write(&self.personal, &data)?;
        state.pictures.insert(
            0,
            Picture {
                book,
                chapter,
                page,
                blob: blob.clone(),
            },
        );
        let result = self.personal.commit(&mut work, state);
        if result.is_err() {
            blob.remove(&self.personal);
        }
        result
    }
}
