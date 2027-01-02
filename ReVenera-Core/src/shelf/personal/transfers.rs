use super::*;
mod archive;
use crate::{
    download_checkpoint, download_complete, download_order, download_transition, DownloadOrder,
    DownloadRow,
};
pub(super) use archive::Archive;
use base64::{engine::general_purpose::STANDARD, Engine};

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Job {
    job: String,
    pub book: Book,
    pub chapter: Chapter,
    // Queue operations may move a job. They must never move the chapter in the reader.
    #[serde(default)]
    pub position: usize,
    status: String,
    error: String,
    total: usize,
    signature: String,
    pub pages: Vec<Blob>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(super) archive: Option<Archive>,
    // Preserve how to repair a locally indexed chapter. It must never be
    // requested as a source episode or published again as an entire book.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(super) published_from: Option<Archive>,
}
impl Job {
    pub(super) fn new(book: Book, chapter: Chapter, position: usize, paused: bool) -> Result<Self> {
        Ok(Self {
            job: storage::ticket()?,
            book,
            chapter,
            position,
            status: if paused { "paused" } else { "queued" }.into(),
            total: 0,
            error: String::new(),
            signature: String::new(),
            pages: vec![],
            archive: None,
            published_from: None,
        })
    }
    pub fn id(&self) -> &str {
        &self.job
    }
    pub fn complete(&self) -> bool {
        self.archive.is_none()
            && self.status == "complete"
            && download_complete(self.pages.len() as i64, self.total as i64)
    }
    pub fn valid(&self) -> bool {
        self.archive.as_ref().is_none_or(Archive::valid)
            && self.published_from.as_ref().is_none_or(Archive::valid)
            && self.pages.len() <= self.total
            && match self.status.as_str() {
                "complete" => self.complete(),
                "paused" | "queued" | "failed" => true,
                _ => false,
            }
    }
    pub fn fail(&mut self, reason: &str) {
        let (state, event) = if reason == "missing_page" {
            if self.archive.is_none() && self.published_from.is_some() {
                self.archive = self.published_from.clone();
                self.pages.clear();
                self.signature.clear();
                self.total = 0;
            }
            (self.status.clone(), "missingPage")
        } else {
            ("running".into(), "fail")
        };
        self.status = download_transition(state, event.into()).expect("valid download failure");
        self.error = reason.into();
    }
    pub fn view(&self) -> Value {
        let mut book = self.book.view();
        if self.complete() {
            book["cover"] = json!(self.pages[0].reference());
        }
        json!({"job":self.job,"book":book,"chapter":self.chapter,"done":self.pages.len(),"total":self.total,
        "archive":self.archive.is_some(),"totalBytes":self.archive.as_ref().map_or(0,|a| a.length),
        "bytes": self.pages.iter().map(|p|p.size).sum::<usize>(),"status":self.status,"error":self.error})
    }
}

impl Library {
    pub(super) fn download_order(&self, promote: Option<String>) -> Option<DownloadOrder> {
        let rows = self
            .downloads
            .iter()
            .map(|j| DownloadRow {
                id: j.job.clone(),
                status: j.status.clone(),
            })
            .collect();
        download_order(rows, promote)
    }
    pub(super) fn queued_jobs(&self) -> Vec<String> {
        self.download_order(None)
            .map(|o| o.queued_jobs)
            .unwrap_or_default()
    }

    pub(super) fn queue(&mut self, req: &Value) -> Result<()> {
        let op = text(req, "op");
        if op == "enqueue" {
            let book = book(req)?;
            let mut same = self
                .downloads
                .iter()
                .filter(|j| j.book.matches(&book.key, &book.id));
            if req.get("archive").is_some_and(|v| !v.is_null()) {
                if same.next().is_some() {
                    return Err("duplicate");
                }
                self.downloads.push(Job::archive(book, req)?);
                return Ok(());
            }
            if same.any(|j| j.archive.is_some()) {
                return Err("duplicate");
            }
            let list = chapters(&req["chapters"])?;
            if list.is_empty() || book.key == "@local" {
                return Err("invalid_arguments");
            }
            let positions = if req["positions"].is_null() {
                (0..list.len()).collect::<Vec<_>>()
            } else {
                let positions: Vec<usize> = serde_json::from_value(req["positions"].clone())
                    .map_err(|_| "invalid_arguments")?;
                if positions.len() != list.len() || positions.iter().any(|&i| i >= 65536) {
                    return Err("invalid_arguments");
                }
                positions
            };
            let mut exists: HashSet<_> = self
                .downloads
                .iter()
                .filter(|j| j.book.matches(&book.key, &book.id))
                .map(|j| (j.chapter.id.clone(), j.chapter.group.clone()))
                .collect();
            for (chapter, position) in list.into_iter().zip(positions) {
                if exists.insert((chapter.id.clone(), chapter.group.clone())) {
                    self.downloads
                        .push(Job::new(book.clone(), chapter, position, false)?);
                }
            }
            return Ok(());
        }
        let i = self
            .downloads
            .iter()
            .position(|j| j.job == text(req, "job"))
            .ok_or("stale")?;
        if op == "prioritize" {
            let order = self
                .download_order(Some(self.downloads[i].job.clone()))
                .ok_or("stale")?;
            let rank: HashMap<_, _> = order
                .ordered
                .into_iter()
                .enumerate()
                .map(|(n, id)| (id, n))
                .collect();
            self.downloads.sort_by_key(|j| rank[&j.job]);
            return Ok(());
        }
        let job = &mut self.downloads[i];
        let status = download_transition(job.status.clone(), op.into()).ok_or("stale")?;
        if status == "removed" {
            self.downloads.remove(i);
        } else {
            job.status = status;
            job.error.clear();
        }
        Ok(())
    }
}

// Only the digest of the ordered source image list survives a restart.
// An expired or changed plan can never splice pages from different versions.
pub(super) struct Plan {
    refs: Vec<String>,
    signature: String,
    next_index: usize,
}

impl SourceShelf {
    fn plan(&self, job: &Job, lane: &str) -> Result<Plan> {
        let data = self.background(&json!({"op":"pages","key":job.book.key,"id":job.book.id,
            "chapter":job.chapter.id,"group":job.chapter.group,"lane":lane}))?;
        let refs: Vec<String> =
            serde_json::from_value(data["images"].clone()).map_err(|_| "source_error")?;
        let inner = self.inner.lock().map_err(|_| "storage")?;
        let urls = refs
            .iter()
            .map(|reference| {
                inner
                    .media
                    .get(&job.book.key, reference)
                    .map(|asset| asset.url.clone())
            })
            .collect::<Result<_>>()?;
        drop(inner);
        let checkpoint =
            download_checkpoint(urls, Some(job.signature.clone())).ok_or("source_error")?;
        // Verify once on restart (or after expiration), outside both locks.
        // A same-length edit is invisible to the cheap manifest size check.
        let next_index = if checkpoint.reuse && job.total == refs.len() {
            job.pages
                .iter()
                .position(|b| b.read(&self.personal).is_err())
                .unwrap_or(job.pages.len())
        } else {
            0
        };
        Ok(Plan {
            refs,
            signature: checkpoint.signature,
            next_index,
        })
    }
    fn fetch_page(&self, job: &Job, plan: &Plan, lane: &str) -> Result<Vec<u8>> {
        let url = plan.refs.get(plan.next_index).ok_or("source_error")?;
        let image =
            self.background(&json!({"op":"image","key":job.book.key,"url":url,"lane":lane}))?;
        STANDARD
            .decode(text(&image, "bytes"))
            .map_err(|_| "source_error")
    }

    pub(super) fn step(&self, id: &str) -> Result<()> {
        let generation = storage::ticket()?;
        let (job, plan) = {
            let mut work = self.personal.lock()?;
            let job = work
                .library()
                .downloads
                .iter()
                .find(|j| j.job == id)
                .ok_or("stale")?;
            if download_transition(job.status.clone(), "start".into()).is_none()
                || work.active.contains_key(id)
            {
                return Ok(());
            }
            let job = job.clone();
            work.active.insert(id.into(), generation.clone());
            (job, work.plans.remove(id))
        };
        if let Some(target) = &job.archive {
            return self.archive_step(&job, target, &generation);
        }
        let received = (|| {
            let mut plan = match plan {
                Some(plan) => plan,
                None => self.plan(&job, &generation)?,
            };
            let data = match self.fetch_page(&job, &plan, &generation) {
                Err("stale") => {
                    plan = self.plan(&job, &generation)?;
                    self.fetch_page(&job, &plan, &generation)?
                }
                result => result?,
            };
            Ok((plan, data))
        })();

        let mut work = self.personal.lock()?;
        if work.active.get(id) != Some(&generation) {
            return Ok(());
        }
        work.active.remove(id);
        let mut state = work.library().clone();
        let job = state
            .downloads
            .iter_mut()
            .find(|j| j.job == id)
            .ok_or("stale")?;
        // An offline lookup can discover a missing page and truncate the
        // prefix while a later page is still being fetched.
        if job.status != "queued" {
            return Ok(());
        }
        let mut added = None;
        let mut next = None;
        match received {
            Ok((mut plan, bytes)) => match Blob::write(&self.personal, &bytes) {
                Ok(blob) => {
                    added = Some(blob.clone());
                    job.pages.truncate(plan.next_index);
                    job.total = plan.refs.len();
                    job.signature = plan.signature.clone();
                    job.pages.push(blob);
                    let action = if download_complete(job.pages.len() as i64, job.total as i64) {
                        "publish"
                    } else {
                        plan.next_index += 1;
                        next = Some(plan);
                        "checkpoint"
                    };
                    job.status =
                        download_transition("running".into(), action.into()).ok_or("stale")?;
                }
                Err(reason) => job.fail(reason),
            },
            Err(reason) => job.fail(reason),
        }
        if let Err(reason) = self.personal.commit(&mut work, state) {
            if let Some(blob) = added {
                blob.remove(&self.personal);
            }
            // A full disk may reject even a status write. Stop the scheduler
            // in this process and leave the last committed checkpoint intact.
            let mut previous = work.library().clone();
            if let Some(job) = previous.downloads.iter_mut().find(|j| j.job == id) {
                job.fail(reason);
            }
            previous.revision += 1;
            work.state = Some(previous);
        } else if let Some(plan) = next {
            work.plans.insert(id.into(), plan);
        }
        Ok(())
    }
}
