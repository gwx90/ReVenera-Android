use super::*;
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
        })
    }
    pub fn id(&self) -> &str {
        &self.job
    }
    pub fn complete(&self) -> bool {
        self.status == "complete" && self.total > 0 && self.total == self.pages.len()
    }
    pub fn valid(&self) -> bool {
        self.pages.len() <= self.total
            && match self.status.as_str() {
                "complete" => self.complete(),
                "paused" | "queued" | "failed" => true,
                _ => false,
            }
    }
    pub fn fail(&mut self, reason: &str) {
        self.status = "failed".into();
        self.error = reason.into();
    }
    pub fn view(&self) -> Value {
        let mut book = self.book.view();
        if self.complete() {
            book["cover"] = json!(self.pages[0].reference());
        }
        json!({"job":self.job,"book":book,"chapter":self.chapter,"done":self.pages.len(),"total":self.total,
        "bytes": self.pages.iter().map(|p|p.size).sum::<usize>(),"status":self.status,"error":self.error})
    }
}

impl Library {
    pub(super) fn queue(&mut self, req: &Value) -> Result<()> {
        let op = text(req, "op");
        if op == "enqueue" {
            let book = book(req)?;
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
        let job = &mut self.downloads[i];
        if job.complete() && op != "cancelDownload" {
            return Err("stale");
        }
        match op {
            "pause" => job.status = "paused".into(),
            "resume" => {
                job.status = "queued".into();
                job.error.clear();
            }
            "cancelDownload" => {
                self.downloads.remove(i);
            }
            "prioritize" => {
                let item = self.downloads.remove(i);
                self.downloads.insert(0, item);
            }
            _ => return Err("unsupported"),
        }
        Ok(())
    }
}

// Only the digest of the ordered source image list survives a restart.
// An expired or changed plan can never splice pages from different versions.
pub(super) struct Plan {
    refs: Vec<String>,
    signature: String,
}

impl SourceShelf {
    fn plan(&self, job: &Job) -> Result<Plan> {
        let data = self.background(&json!({"op":"pages","key":job.book.key,"id":job.book.id,
            "chapter":job.chapter.id,"lane":job.job}))?;
        let refs: Vec<String> =
            serde_json::from_value(data["images"].clone()).map_err(|_| "source_error")?;
        let inner = self.inner.lock().map_err(|_| "storage")?;
        let mut hashes = Vec::with_capacity(refs.len());
        for reference in &refs {
            let asset = inner.media.get(&job.book.key, reference)?;
            hashes.push(files::hash(asset.url.as_bytes()));
        }
        Ok(Plan {
            refs,
            signature: files::hash(hashes.concat().as_bytes()),
        })
    }
    fn fetch_page(&self, job: &Job, plan: &Plan) -> Result<Vec<u8>> {
        let index = if plan.signature == job.signature {
            job.pages.len()
        } else {
            0
        };
        let url = plan.refs.get(index).ok_or("source_error")?;
        let image =
            self.background(&json!({"op":"image","key":job.book.key,"url":url,"lane":job.job}))?;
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
            if job.status != "queued" || work.active.contains_key(id) {
                return Ok(());
            }
            let job = job.clone();
            work.active.insert(id.into(), generation.clone());
            (job, work.plans.remove(id))
        };
        let received = (|| {
            let mut plan = match plan {
                Some(plan) => plan,
                None => self.plan(&job)?,
            };
            let data = match self.fetch_page(&job, &plan) {
                Err("stale") => {
                    plan = self.plan(&job)?;
                    self.fetch_page(&job, &plan)?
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
        let mut added = None;
        let mut next = None;
        match received {
            Ok((plan, bytes)) => {
                if job.signature != plan.signature {
                    job.pages.clear();
                    job.total = plan.refs.len();
                    job.signature = plan.signature.clone();
                }
                match Blob::write(&self.personal, &bytes) {
                    Ok(blob) => {
                        added = Some(blob.clone());
                        job.pages.push(blob);
                        if job.pages.len() == job.total {
                            job.status = "complete".into();
                        } else {
                            next = Some(plan);
                        }
                    }
                    Err(reason) => job.fail(reason),
                }
            }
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
