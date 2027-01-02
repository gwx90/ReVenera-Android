use super::*;
use crate::backup::{exclude, id, Archive, Entry, Page, Transfer, FORMAT, INVALID, MAX};
use crate::shelf::{media, network};
use base64::{engine::general_purpose::STANDARD, Engine};
fn remap(mut b: Book, map: &Value) -> Result<Book> {
    if b.key == "@local" && !map.is_null() {
        if let Some(to) = map.as_object().ok_or(INVALID)?.get(&b.id) {
            b.id = to.as_str().filter(|s| id(s)).ok_or(INVALID)?.to_owned();
        }
    }
    Ok(b)
}

impl Archive {
    fn validate_images(&self) -> Result<()> {
        for p in &self.pictures {
            media::response(STANDARD.decode(&p.image).map_err(|_| INVALID)?)?;
        }
        Ok(())
    }
    fn reviewed(content: &str, excluded: &HashSet<&str>) -> Result<Self> {
        let archive = Self::parse(content, excluded)?;
        archive.validate_images()?;
        Ok(archive)
    }
    fn preview(&self, revision: u64) -> Value {
        let count = |name: &str| self.host[name].as_array().map_or(0, Vec::len);
        let local: Vec<_> = self
            .favorites
            .iter()
            .filter(|f| f.book.key == "@local")
            .map(|f| &f.book.id)
            .collect();
        let android_only = self.android_only();
        json!({"host":self.host,"revision":revision,"omitsData":self.skipped != 0 || android_only > 0,
                "androidOnly":android_only,
                "fileHints":self.file_hints,"skipped":self.skipped,"rollback":self.rollback(),"localFavorites":local,
        "summary":{"local":count("local"),"online":count("online"),"folders":self.folders.len(),
        "favorites":self.favorites.len(),"downloads":self.downloads.len(),"pictures":self.pictures.len()+count("pictures")}})
    }
}

impl Store {
    fn archive(&self, req: &Value, excluded: &HashSet<&str>) -> Result<Archive> {
        let work = self.lock()?;
        let db = work.library();
        let mut a = Archive {
            format: FORMAT.into(),
            version: 1,
            host: req.get("host").cloned().unwrap_or_else(|| json!({})),
            order: Some(db.order.clone()),
            insert: Some(db.insert.clone()),
            folders: db.folders.clone(),
            favorites: vec![],
            downloads: vec![],
            pictures: vec![],
            skipped: 0,
            file_hints: HashMap::new(),
        };
        if !excluded.contains("favorites") {
            for f in &db.favorites {
                a.favorites.push(Entry {
                    folder: f.folder.clone(),
                    book: remap(f.book.clone(), &req["localMap"])?,
                    latest: f.latest.clone(),
                    updated: f.updated,
                });
            }
        }
        if !excluded.contains("downloads") {
            a.downloads = db
                .downloads
                .iter()
                // Android v1 transfers are source episode IDs. Neither an
                // archive option nor a host-generated chapter is an episode.
                .filter(|j| j.archive.is_none() && j.published_from.is_none())
                .map(|j| Transfer {
                    book: j.book.clone(),
                    chapter: j.chapter.clone(),
                    position: j.position,
                })
                .collect();
        }
        if !excluded.contains("pictures") {
            let mut remaining = MAX;
            for p in &db.pictures {
                remaining = remaining
                    .checked_sub(p.blob.size.div_ceil(3) * 4)
                    .ok_or("limit")?;
                a.pictures.push(Page {
                    book: p.book.clone(),
                    chapter: p.chapter.clone(),
                    page: p.page + 1,
                    image: STANDARD.encode(p.blob.read(self)?),
                });
            }
        }
        drop(work);
        a.select(excluded)?;
        a.validate()?;
        a.validate_images()?;
        Ok(a)
    }

    fn merge(
        &self,
        archive: Archive,
        state: &mut Library,
        map: &Value,
        added: &mut Vec<Blob>,
    ) -> Result<()> {
        let mut names: HashSet<_> = state.folders.iter().cloned().collect();
        state.folders.extend(
            archive
                .folders
                .into_iter()
                .filter(|f| names.insert(f.clone())),
        );
        let mut present: HashSet<_> = state
            .favorites
            .iter()
            .map(|f| (f.folder.clone(), f.book.key.clone(), f.book.id.clone()))
            .collect();
        for f in archive.favorites {
            // A host-supplied map contains only explicitly matched local copies.
            if f.book.key == "@local" && map.is_object() && map.get(&f.book.id).is_none() {
                continue;
            }
            let b = remap(f.book, map)?;
            if present.insert((f.folder.clone(), b.key.clone(), b.id.clone())) {
                let mut entry = Favorite::new(b, &f.folder, state.revision + 1, false);
                entry.updated = f.updated;
                entry.latest = f.latest;
                state.favorites.push(entry);
            }
        }
        let mut jobs: HashSet<_> = state
            .downloads
            .iter()
            .map(|j| (&j.book.key, &j.book.id, &j.chapter.group, &j.chapter.id))
            .map(|(k, b, g, c)| (k.clone(), b.clone(), g.clone(), c.clone()))
            .collect();
        let packages: HashSet<_> = state
            .downloads
            .iter()
            .filter(|j| j.archive.is_some())
            .map(|j| (j.book.key.clone(), j.book.id.clone()))
            .collect();
        for d in archive.downloads {
            if packages.contains(&(d.book.key.clone(), d.book.id.clone())) {
                continue;
            }
            if jobs.insert((
                d.book.key.clone(),
                d.book.id.clone(),
                d.chapter.group.clone(),
                d.chapter.id.clone(),
            )) {
                state
                    .downloads
                    .push(Job::new(d.book, d.chapter, d.position, true)?);
            }
        }
        for item in archive.pictures {
            if state.pictures.iter().any(|p| {
                p.book.matches(&item.book.key, &item.book.id)
                    && p.chapter.same(&item.chapter)
                    && p.page == item.page - 1
            }) {
                continue;
            }
            let image = STANDARD.decode(item.image).map_err(|_| INVALID)?;
            let blob = Blob::write(self, &image)?;
            added.push(blob.clone());
            state.pictures.push(Picture {
                book: item.book,
                chapter: item.chapter,
                page: item.page - 1,
                blob,
            });
        }
        if let Some(order) = archive.order {
            state.order = order;
        }
        if let Some(insert) = archive.insert {
            state.insert = insert;
        }
        Ok(())
    }
}

impl SourceShelf {
    pub(in crate::shelf) fn backup_request(&self, req: &Value) -> Result<Value> {
        let op = text(req, "op");
        if matches!(op, "syncPull" | "syncPush") {
            let push = op == "syncPush";
            let (review, token) = {
                let mut inner = self.inner.lock().map_err(|_| "storage")?;
                (inner.review.take(), inner.begin("@sync"))
            };
            let result: Result<_> = (|| {
                let excluded = exclude(req)?;
                let url = network::dav_url(req)?;
                let write = if push {
                    let archive = Archive::reviewed(text(req, "content"), &excluded)?;
                    let etag = text(req, "etag");
                    let condition = crate::sync_write_condition(etag.into()).ok_or("conflict")?;
                    if !etag.is_empty() {
                        review.ok_or("conflict")?.check(req, &archive)?;
                    }
                    Some((condition, archive.content()?))
                } else {
                    None
                };
                let (etag, data) = network::dav(self.backend.as_ref(), req, &url, write, &token)?;
                if push {
                    return Ok((json!({"etag":etag}), None));
                }
                let archive = Archive::reviewed(&data, &excluded)?;
                // Keep repeated records visible to backupInspect. Serializing
                // a deduplicated file here would erase its skipped count.
                let omitted = archive.omits_data();
                let content = if excluded.is_empty() && omitted {
                    data
                } else {
                    archive.content()?
                };
                let etag = if omitted { "" } else { &etag };
                let next =
                    (!etag.is_empty()).then(|| crate::shelf::dav::Review::new(req, &content, etag));
                Ok((json!({"etag":etag,"content":content}), next))
            })();
            let mut inner = self.finish("@sync", &token)?;
            let (reply, next) = result?;
            inner.review = next;
            return Ok(reply);
        }
        let excluded = exclude(req)?;
        if op == "backupExport" {
            return Ok(json!({"content":self.personal.archive(req,&excluded)?.content()?}));
        }
        let archive = Archive::reviewed(text(req, "content"), &excluded)?;
        let approval = if op == "backupApply" {
            self.prepare_sync(req, &archive)?
        } else {
            None
        };
        let cache = self.cache_size()?;
        let mut work = self.personal.lock()?;
        let revision = crate::backup::review_revision(
            work.library().revision,
            text(req, "content"),
            &excluded,
        );
        if op == "backupInspect" {
            return Ok(archive.preview(revision));
        }
        if req["revision"].as_u64() != Some(revision) {
            return Err("conflict");
        }
        // All imported pages are staged under fresh random names. A failed
        // transaction can only remove those new files, never an old copy.
        let mut state = work.library().clone();
        let mut added = Vec::new();
        let result = self
            .personal
            .merge(archive, &mut state, &req["localMap"], &mut added)
            .and_then(|_| self.personal.commit(&mut work, state));
        if let Err(error) = result {
            for blob in added {
                blob.remove(&self.personal);
            }
            return Err(error);
        }
        if let Some(approval) = approval {
            approval.commit();
        }
        Ok(work.library().view(cache))
    }
}
