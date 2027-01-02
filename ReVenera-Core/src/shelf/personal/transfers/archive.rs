//! Entry points expose a source's archive ID, never its signed URL. The
//! queue checkpoints compressed bytes, then publishes all chapters together.
use super::*;
use crate::shelf::{SourceCancellation, Transport};
mod chunks;
use std::io::Read;
use ureq::http::Response;

const LIMIT: u64 = 8 << 30;
const CHUNK: usize = 4 << 20;

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(in crate::shelf::personal) struct Archive {
    id: String,
    digest: String,
    #[serde(default)]
    pub(super) length: u64,
}
impl Archive {
    pub(in crate::shelf::personal) fn valid(&self) -> bool {
        !self.id.trim().is_empty()
            && self.id.len() <= 8192
            && self.length <= LIMIT
            && self.digest.len() == 64
            && self.digest.bytes().all(|b| b.is_ascii_hexdigit())
    }
}

impl Job {
    pub(super) fn archive(book: Book, req: &Value) -> Result<Self> {
        let target = Archive {
            id: text(req, "archive").into(),
            digest: text(req, "scriptDigest").into(),
            length: 0,
        };
        if !target.valid()
            || book.key == "@local"
            || req["chapters"].as_array().is_some_and(|a| !a.is_empty())
        {
            return Err("invalid_arguments");
        }
        let chapter = Chapter {
            id: target.id.clone(),
            group: String::new(),
            title: String::new(),
        };
        let mut job = Self::new(book, chapter, 0, false)?;
        job.archive = Some(target);
        Ok(job)
    }

    fn compressed_bytes(&self) -> u64 {
        self.pages.iter().map(|b| b.size as u64).sum()
    }
}

struct Incoming {
    stream: Box<dyn Read + Send>,
    length: Option<u64>,
    signature: String,
    start: u64,
}

fn response(reply: Response<Box<dyn Read + Send>>, address: &str, offset: u64) -> Result<Incoming> {
    let (header, stream) = reply.into_parts();
    let one = |name: &str| -> Result<Option<&str>> {
        let mut all = header.headers.get_all(name).iter();
        let first = all
            .next()
            .map(|h| h.to_str().map_err(|_| "source_error"))
            .transpose()?;
        if all.next().is_some() {
            return Err("source_error");
        }
        Ok(first)
    };
    if header.status == 401 {
        return Err("login_required");
    }
    if one("content-encoding")?.is_some_and(|s| !s.eq_ignore_ascii_case("identity")) {
        return Err("source_error");
    }
    let number = |s: &str| s.parse::<u64>().map_err(|_| "source_error");
    let count = one("content-length")?.map(number).transpose()?;
    let (start, length) = match (header.status.as_u16(), one("content-range")?) {
        (200, None) => (0, count),
        (206, Some(range)) if offset > 0 => {
            let (interval, total) = range
                .strip_prefix("bytes ")
                .and_then(|s| s.split_once('/'))
                .ok_or("source_error")?;
            let size = number(total)?;
            let (first, last) = interval.split_once('-').ok_or("source_error")?;
            if number(first)? != offset
                || offset >= size
                || number(last)? != size - 1
                || count.is_some_and(|n| n != size - offset)
            {
                return Err("source_error");
            }
            (offset, Some(size))
        }
        _ => return Err("source_error"),
    };
    if length.is_some_and(|n| n == 0 || n > LIMIT) {
        return Err("limit");
    }
    let etag = one("etag")?.unwrap_or_default();
    let signature = length
        .and_then(|n| {
            crate::download_archive_plan(
                n as i64,
                address.into(),
                address.into(),
                etag.into(),
                vec![],
            )
        })
        .map(|p| p.signature)
        .unwrap_or_default();
    Ok(Incoming {
        stream,
        length,
        signature,
        start,
    })
}

// Discard all staged pages on cancellation or a failed manifest commit.
struct Unpacked<'a> {
    store: &'a Store,
    saved: Vec<Blob>,
    chapters: Vec<Job>,
}
impl Drop for Unpacked<'_> {
    fn drop(&mut self) {
        for blob in &self.saved {
            blob.remove(self.store);
        }
    }
}

fn unpack<'a>(store: &'a Store, job: &Job, token: &SourceCancellation) -> Result<Unpacked<'a>> {
    let reader = chunks::Chunks::new(store, token, &job.pages);
    let mut out = Unpacked {
        store,
        saved: vec![],
        chapters: vec![],
    };
    let mut indexed = HashMap::new();
    let mut error = "source_error";
    let index = crate::comics::comic_unpack(reader, &mut |key, data| {
        if token.is_cancelled() {
            error = "cancelled";
            return false;
        }
        match Blob::write(store, &data) {
            Ok(blob) => {
                out.saved.push(blob.clone());
                indexed.insert(key.to_owned(), blob);
                true
            }
            Err(code) => {
                error = code;
                false
            }
        }
    })
    .map_err(|_| {
        if token.is_cancelled() {
            "cancelled"
        } else {
            error
        }
    })?;
    let index: Value = serde_json::from_str(&index).map_err(|_| "source_error")?;
    for page in index["pages"].as_array().ok_or("source_error")? {
        let key = text(page, "key");
        let group = text(page, "group");
        let title = text(page, "chapter");
        if page["chapterStart"] == true {
            let chapter = Chapter {
                id: format!("archive-{}", files::hash(key.as_bytes())),
                title: title.into(),
                group: group.into(),
            };
            if !chapter.valid() {
                return Err("limit");
            }
            out.chapters.push(Job::new(
                job.book.clone(),
                chapter,
                out.chapters.len(),
                false,
            )?);
        }
        let entry = out.chapters.last_mut().ok_or("source_error")?;
        entry.pages.push(indexed.remove(key).ok_or("source_error")?);
    }
    for entry in &mut out.chapters {
        entry.total = entry.pages.len();
        entry.status =
            crate::download_transition("running".into(), "publish".into()).ok_or("storage")?;
        entry.published_from = job.archive.clone();
    }
    if job.published_from.is_some() {
        out.chapters.retain(|j| j.chapter.same(&job.chapter));
        let repaired = out.chapters.first_mut().ok_or("stale")?;
        repaired.position = job.position;
        let keep: HashSet<_> = repaired.pages.iter().map(Blob::reference).collect();
        out.saved.retain(|blob| {
            if keep.contains(&blob.reference()) {
                return true;
            }
            blob.remove(store);
            false
        });
    }
    // A separate cover is useful to local importers, but is not a reading page.
    if let Some(cover) = indexed.remove(text(&index, "cover")) {
        cover.remove(store);
    }
    if out.chapters.is_empty() || !indexed.is_empty() {
        return Err("source_error");
    }
    Ok(out)
}

impl SourceShelf {
    fn archive_stream(
        &self,
        job: &Job,
        transport: &Transport,
        address: &str,
        token: &SourceCancellation,
    ) -> Result<Incoming> {
        let offset = if job.signature.is_empty() {
            0
        } else {
            job.compressed_bytes()
        };
        let request = |n| transport.archive(address, n, token);
        let first = request(offset)?;
        if offset == 0 || first.status() == 200 {
            return response(first, address, 0);
        }
        if first.status() != 416 {
            let incoming = response(first, address, offset)?;
            if incoming.signature == job.signature {
                return Ok(incoming);
            }
        }
        // Changed content or an expired checkpoint: never append a different book.
        response(request(0)?, address, 0)
    }

    fn receive_archive(
        &self,
        job: &mut Job,
        generation: &str,
        mut incoming: Incoming,
        token: &SourceCancellation,
    ) -> Result<()> {
        if incoming.start == 0 {
            job.pages.clear();
        }
        job.signature = incoming.signature;
        job.archive.as_mut().unwrap().length = incoming.length.unwrap_or_default();
        let mut offset = incoming.start;
        loop {
            if token.is_cancelled() {
                return Err("cancelled");
            }
            let mut data = Vec::new();
            let bytes = (&mut incoming.stream)
                .take(CHUNK as u64)
                .read_to_end(&mut data)
                .map_err(|_| "offline")?;
            if bytes == 0 {
                break;
            }
            offset += bytes as u64;
            if offset > incoming.length.unwrap_or(LIMIT) {
                return Err("limit");
            }
            let mut work = self.personal.lock()?;
            if work.active.get(job.id()).map(String::as_str) != Some(generation)
                || token.is_cancelled()
            {
                return Err("cancelled");
            }
            let mut state = work.library().clone();
            let active = state
                .downloads
                .iter_mut()
                .find(|j| j.id() == job.id())
                .ok_or("stale")?;
            let part = Blob::write(&self.personal, &data)?;
            job.pages.push(part.clone());
            job.total = job.pages.len() + 1;
            *active = job.clone();
            if let Err(reason) = self.personal.commit(&mut work, state) {
                part.remove(&self.personal);
                return Err(reason);
            }
            if bytes < CHUNK {
                break;
            }
        }
        if offset == 0 || incoming.length.is_some_and(|n| n != offset) {
            return Err("offline");
        }
        Ok(())
    }

    pub(super) fn archive_step(&self, job: &Job, target: &Archive, generation: &str) -> Result<()> {
        let lane = format!("@work:{}:{}", job.book.key, generation);
        let mut invalid = false;
        let result = (|| {
            let url = self.background(
                &json!({"op":"archiveEndpoint","key":job.book.key,"id":job.book.id,"lane":generation,
                "archive":target.id,"scriptDigest":target.digest}),
            )?;
            let (token, transport) = {
                let work = self.personal.lock()?;
                if work.active.get(job.id()).map(String::as_str) != Some(generation) {
                    return Err("cancelled");
                }
                let mut inner = self.inner.lock().map_err(|_| "storage")?;
                let item =
                    &inner.registry.items[inner.registry.lookup(&job.book.key, self.external)?];
                if !item.enabled || item.script_digest() != target.digest {
                    return Err("stale");
                }
                let transport = Transport::new(self.backend.clone(), item)?;
                (inner.begin(&lane), transport)
            };
            let received = (|| {
                let mut staged = job.clone();
                let stream = self.archive_stream(
                    job,
                    &transport,
                    url.as_str().ok_or("source_error")?,
                    &token,
                )?;
                self.receive_archive(&mut staged, generation, stream, &token)?;
                let package = unpack(&self.personal, &staged, &token);
                invalid = matches!(
                    package,
                    Err("source_error" | "missing_page" | "limit" | "stale")
                );
                package
            })();
            self.finish(&lane, &token).map(drop)?;
            received
        })();
        let mut work = self.personal.lock()?;
        if work.active.get(job.id()).map(String::as_str) != Some(generation) {
            return Ok(());
        }
        work.active.remove(job.id());
        let mut state = work.library().clone();
        let pos = state
            .downloads
            .iter()
            .position(|j| j.id() == job.id())
            .ok_or("stale")?;
        let mut published = match result {
            Ok(mut package) => {
                state
                    .downloads
                    .splice(pos..=pos, package.chapters.drain(..));
                Some(package)
            }
            Err(reason) => {
                let current = &mut state.downloads[pos];
                if invalid || current.signature.is_empty() {
                    current.pages.clear();
                    current.total = 0;
                    current.signature.clear();
                }
                current.fail(reason);
                None
            }
        };
        if let Err(reason) = self.personal.commit(&mut work, state) {
            // A failed publication leaves the durable checkpoint untouched.
            let mut previous = work.library().clone();
            previous.downloads[pos].fail(reason);
            previous.revision = previous.revision.saturating_add(1);
            work.state = Some(previous);
        } else if let Some(package) = &mut published {
            package.saved.clear();
        }
        Ok(())
    }
}
