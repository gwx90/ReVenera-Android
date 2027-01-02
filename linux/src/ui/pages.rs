//! Keep at most the current page and its immediate neighbours decoded. The
//! scroll position is relative to the selected page, never to the whole book.
use crate::i18n::tr;
use crate::{
    browse::{self, Pages, Reading},
    comic::Index,
    library::Mode,
    pdf::Raster,
    sources::perform,
};
use gtk::cairo;
use revenera_core::SourceShelf;
use serde_json::json;
use std::{path::Path, sync::Arc};

impl Mode {
    pub const ALL: [Self; 8] = [
        Self::Paged,
        Self::RightToLeft,
        Self::Vertical,
        Self::Spread,
        Self::SpreadRightToLeft,
        Self::PagedVertical,
        Self::Horizontal,
        Self::HorizontalRightToLeft,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::Paged => tr("单页 · 从左到右"),
            Self::RightToLeft => tr("单页 · 从右到左"),
            Self::Vertical => tr("连续 · 从上到下"),
            Self::Spread => tr("双页 · 从左到右"),
            Self::SpreadRightToLeft => tr("双页 · 从右到左"),
            Self::PagedVertical => tr("单页 · 从上到下"),
            Self::Horizontal => tr("连续 · 从左到右"),
            Self::HorizontalRightToLeft => tr("连续 · 从右到左"),
        }
    }

    pub fn picker(self) -> adw::ComboRow {
        adw::ComboRow::builder()
            .title(tr("阅读方式"))
            .model(&gtk::StringList::new(&Self::ALL.map(Self::label)))
            .selected(self as u32)
            .build()
    }

    pub fn rtl(self) -> bool {
        matches!(
            self,
            Self::RightToLeft | Self::SpreadRightToLeft | Self::HorizontalRightToLeft
        )
    }

    pub fn spread(self) -> bool {
        matches!(self, Self::Spread | Self::SpreadRightToLeft)
    }

    pub fn continuous(self) -> bool {
        matches!(
            self,
            Self::Vertical | Self::Horizontal | Self::HorizontalRightToLeft
        )
    }
}

// Transient request for a backwards chapter turn. Only the renderer knows
// the page count after fetching the new chapter. Never save this as progress.
pub(super) const LAST_PAGE: u32 = u32::MAX;

pub struct Batch {
    pub index: Option<Arc<Index>>,
    pub current: u32,
    pub total: u32,
    pub missing: bool,
    pub spread: revenera_core::ReaderSpread,
    images: Vec<Raster>,
}

impl Batch {
    pub fn load(
        path: &Path,
        index: Option<Arc<Index>>,
        page: u32,
        key: String,
        mode: Mode,
    ) -> Result<Self, &'static str> {
        let (index, target, missing) = if let Some(index) = index {
            (index, page, false)
        } else {
            let index = Index::open(path, false, key, page)?;
            let (target, missing) = (index.resume, index.missing);
            (Arc::new(index), target, missing)
        };
        Self::render(Some(index.clone()), target, missing, mode, |page, width| {
            index.render(path, page, width)
        })
    }

    pub fn online(
        shelf: &SourceShelf,
        reading: &Reading,
        page: u32,
        mode: Mode,
        mut urls: Arc<Vec<String>>,
    ) -> Result<(Self, Arc<Vec<String>>), String> {
        let work = &reading.work;
        if urls.is_empty() {
            let ch = &reading.chapters[reading.chapter];
            let pages: Pages = perform(
                shelf,
                json!({"op":if reading.offline {"offlinePages"} else {"pages"},"key":work.key,"id":work.id,"chapter":ch.id,"group":ch.group}),
            )?;
            urls = Arc::new(pages.images);
        }
        let page = if page == LAST_PAGE {
            revenera_core::reader_page(i32::MAX, urls.len() as i32) as u32
        } else {
            page
        };
        let batch = Self::render(None, page, false, mode, |p, width| {
            let url = urls.get(p as usize).ok_or("missing_page")?;
            browse::raster(shelf, &work.key, url, width, p, urls.len() as u32)
        })?;
        Ok((batch, urls))
    }

    fn render<E>(
        index: Option<Arc<Index>>,
        target: u32,
        missing: bool,
        mode: Mode,
        render: impl Fn(u32, i32) -> Result<Raster, E>,
    ) -> Result<Self, E> {
        let width = if mode.continuous() || mode.spread() {
            1440
        } else {
            2048
        };
        let main = render(target, width)?;
        let (current, total) = (main.page, main.total);
        let spread = revenera_core::reader_spread(
            current as i32,
            total as i32,
            index
                .as_ref()
                .map_or_else(Vec::new, |idx| idx.starts.clone()),
            if mode.spread() { 2 } else { 1 },
            false,
        );
        let mut images = Vec::with_capacity(3);
        if mode.continuous() && current > 0 {
            if let Ok(prev) = render(current - 1, width) {
                images.push(prev);
            }
        }
        images.push(main);
        if (mode.continuous() && current + 1 < total) || spread.count > 1 {
            match render(current + 1, width) {
                Ok(next) => images.push(next),
                // Never skip an unreadable half of a spread.
                Err(e) if mode.spread() => return Err(e),
                Err(_) => (),
            }
        }
        if mode.rtl() {
            images.reverse();
        }
        Ok(Self {
            index,
            current,
            total,
            missing,
            spread,
            images,
        })
    }

    pub fn surfaces(self) -> Result<Vec<Sheet>, cairo::Error> {
        self.images
            .into_iter()
            .map(|r| {
                Ok(Sheet {
                    page: r.page,
                    surface: r.surface()?,
                })
            })
            .collect()
    }
}

#[derive(Clone)]
pub struct Sheet {
    page: u32,
    surface: cairo::ImageSurface,
}

#[derive(Clone)]
pub struct Tile {
    pub page: u32,
    pub start: f64,
    pub end: f64,
    x: f64,
    y: f64,
    scale: f64,
    surface: cairo::ImageSurface,
}

impl Tile {
    pub fn paint(&self, context: &cairo::Context) -> Result<(), cairo::Error> {
        context.save()?;
        context.translate(self.x, self.y);
        context.scale(self.scale, self.scale);
        context.set_source_surface(&self.surface, 0., 0.)?;
        context.paint()?;
        context.restore()
    }
}

pub fn arrange(
    images: &[Sheet],
    mode: Mode,
    zoom: f64,
    width: f64,
    height: f64,
    limit_width: bool,
) -> (f64, f64, Vec<Tile>) {
    let mut cursor = 0.;
    let mut tiles = Vec::new();
    let vertical = mode == Mode::Vertical;
    let slot = if mode.spread() {
        width / images.len() as f64
    } else {
        width
    };
    let w = width * zoom;
    let h = height * zoom;
    for image in images {
        let (iw, ih) = (
            f64::from(image.surface.width()),
            f64::from(image.surface.height()),
        );
        let scale = match mode {
            Mode::Vertical => w / iw,
            Mode::Horizontal | Mode::HorizontalRightToLeft => h / ih,
            _ => (slot / iw).min(height / ih) * zoom,
        };
        let scale = if limit_width {
            scale.min(1024. * zoom / iw)
        } else {
            scale
        };
        let (tw, th) = (iw * scale, ih * scale);
        // One full viewport per page minimum lets the first and last pages of
        // a book be selected even when their aspect ratio is extreme.
        let cell_width = tw.max(slot * zoom);
        let cell_height = th.max(h);
        let start = cursor;
        cursor += if vertical { cell_height } else { cell_width };
        tiles.push(Tile {
            page: image.page,
            start,
            end: cursor,
            x: (if vertical { 0. } else { start }) + (cell_width - tw) / 2.,
            y: (if vertical { start } else { 0. }) + (cell_height - th) / 2.,
            scale,
            surface: image.surface.clone(),
        });
    }
    if vertical {
        (w, cursor, tiles)
    } else {
        (cursor, h, tiles)
    }
}

#[cfg(test)]
mod online_tests {
    use super::*;
    use crate::browse::{Detail, Work};
    use crate::sources::Preview;

    #[test]
    fn online_pages_share_spread_layout_and_cannot_be_reused_after_disable() {
        let dir = tempfile::tempdir().unwrap();
        let shelf = SourceShelf::new(dir.path().to_str().unwrap().into(), true, vec![]).unwrap();
        let script = include_str!("../../../protocol/source/v1/browse.js");
        let preview: Preview = perform(&shelf, json!({"op":"prepare","script":script})).unwrap();
        let _: serde_json::Value =
            perform(&shelf, json!({"op":"commit","ticket":preview.ticket})).unwrap();
        let work = Work {
            key: preview.key,
            id: "007".into(),
        };
        let detail: Detail =
            perform(&shelf, json!({"op":"detail","key":work.key,"id":work.id})).unwrap();
        let reading = Reading {
            offline: false,
            work,
            book: Arc::new(detail.book),
            chapters: Arc::from(detail.chapters),
            chapter: 1,
            page: 0,
        };
        let (batch, urls) =
            Batch::online(&shelf, &reading, 0, Mode::SpreadRightToLeft, Arc::default()).unwrap();
        assert_eq!(batch.total, 2);
        assert_eq!(
            batch.images.iter().map(|r| r.page).collect::<Vec<_>>(),
            [1, 0]
        );
        assert_eq!(batch.surfaces().unwrap()[0].surface.width(), 144);
        let (previous, _) =
            Batch::online(&shelf, &reading, LAST_PAGE, Mode::Paged, urls.clone()).unwrap();
        assert_eq!(previous.current, 1);
        let (batch, _) = Batch::online(&shelf, &reading, 1, Mode::Vertical, urls.clone()).unwrap();
        assert_eq!(batch.images.len(), 2);
        assert!(
            matches!(Batch::online(&shelf,&reading,2,Mode::Paged,urls.clone()),Err(e) if e=="missing_page")
        );
        let _: serde_json::Value = perform(
            &shelf,
            json!({"op":"enable","key":reading.work.key,"value":false}),
        )
        .unwrap();
        assert!(
            matches!(Batch::online(&shelf,&reading,0,Mode::Paged,urls),Err(e) if e=="disabled")
        );
    }

    #[test]
    fn queue_resumes_and_rendering_ignores_unpublished_or_missing_pages() {
        use crate::collection::{Collection, Status};
        use serde_json::Value;
        let dir = tempfile::tempdir().unwrap();
        let open = || SourceShelf::new(dir.path().to_str().unwrap().into(), true, vec![]).unwrap();
        let shelf = open();
        let script = include_str!("../../../protocol/source/v1/browse.js");
        let preview: Preview = perform(&shelf, json!({"op":"prepare","script":script})).unwrap();
        let key = preview.key;
        perform::<Value>(&shelf, json!({"op":"commit","ticket":preview.ticket})).unwrap();
        let detail: Detail = perform(&shelf, json!({"op":"detail","key":key,"id":"007"})).unwrap();
        let queued: Collection = perform(
            &shelf,
            json!({"op":"enqueue","book":detail.book,"chapters":detail.chapters}),
        )
        .unwrap();
        let first = queued.pending().unwrap();
        let job = &queued.downloads[1].job;
        let ordered: Collection = perform(&shelf, json!({"op":"prioritize","job":job})).unwrap();
        assert_eq!(ordered.pending().as_ref(), Some(job));
        let step = json!({"op":"step","job":job});
        let partial: Collection = perform(&shelf, step.clone()).unwrap();
        assert_eq!(partial.downloads[0].done, 1);
        assert!(!partial.downloads[0].readable());
        let offline = json!({"op":"offlineDetail","key":key,"id":"007"});
        assert!(perform::<Detail>(&shelf, offline.clone()).is_err());
        let paused: Collection = perform(&shelf, json!({"op":"pause","job":job})).unwrap();
        assert_eq!(paused.pending().as_ref(), Some(&first));
        drop(shelf);
        let shelf = open();
        let removed: Collection =
            perform(&shelf, json!({"op":"cancelDownload","job":first})).unwrap();
        assert!(removed.pending().is_none());
        assert_eq!(removed.downloads[0].status, Status::Paused);
        perform::<Value>(&shelf, json!({"op":"enable","key":key,"value":false})).unwrap();
        let retry = json!({"op":"resume","job":job});
        perform::<Collection>(&shelf, retry.clone()).unwrap();
        let failed: Collection = perform(&shelf, step.clone()).unwrap();
        assert_eq!(failed.downloads[0].status, Status::Failed);
        assert_eq!(failed.downloads[0].done, 1);
        assert!(failed.pending().is_none());
        perform::<Value>(&shelf, json!({"op":"enable","key":key,"value":true})).unwrap();
        perform::<Collection>(&shelf, retry).unwrap();
        let complete: Collection = perform(&shelf, step).unwrap();
        assert!(complete.downloads[0].readable());
        perform::<Value>(&shelf, json!({"op":"remove","key":key})).unwrap();
        perform::<Collection>(&shelf, json!({"op":"clearCache"})).unwrap();
        drop(shelf);
        let shelf = open();
        let offline: Detail = perform(&shelf, offline).unwrap();
        assert_eq!(offline.chapters.len(), 1);
        let reading =
            Reading::resolve(offline, None, Some((&detail.chapters[1], Some(1))), true).unwrap();
        let (batch, _) =
            Batch::online(&shelf, &reading, reading.page, Mode::Paged, Arc::default()).unwrap();
        assert_eq!((batch.current, batch.total), (1, 2));
        assert_eq!(batch.surfaces().unwrap()[0].surface.width(), 144);
    }

    #[test]
    fn tall_images_fit_the_page_and_thumbnail_raster_budgets() {
        use gtk::gdk_pixbuf::{Colorspace, Pixbuf};
        let pixbuf = Pixbuf::new(Colorspace::Rgb, false, 8, 640, 8192).unwrap();
        pixbuf.fill(0x1f2345ff);
        let png = pixbuf.save_to_bufferv("png", &[]).unwrap();
        for bound in [400, 1440, 2048] {
            let surface = crate::comic::decode(&png, bound, 0, 1)
                .unwrap()
                .surface()
                .unwrap();
            assert_eq!(surface.height(), bound * 2);
            assert!(surface.width() <= bound);
        }
    }
}
