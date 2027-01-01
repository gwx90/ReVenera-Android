//! Keep at most the current page and its immediate neighbours decoded. The
//! scroll position is relative to the selected page, never to the whole book.
use crate::{comic::Index, library::Mode, pdf::Raster};
use gtk::cairo;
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
            Self::Paged => "单页 · 从左到右",
            Self::RightToLeft => "单页 · 从右到左",
            Self::Vertical => "连续 · 从上到下",
            Self::Spread => "双页 · 从左到右",
            Self::SpreadRightToLeft => "双页 · 从右到左",
            Self::PagedVertical => "单页 · 从上到下",
            Self::Horizontal => "连续 · 从左到右",
            Self::HorizontalRightToLeft => "连续 · 从右到左",
        }
    }

    pub fn picker(self) -> adw::ComboRow {
        adw::ComboRow::builder()
            .title("阅读方式")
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

pub struct Batch {
    pub index: Arc<Index>,
    pub current: u32,
    pub total: u32,
    pub missing: bool,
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
        let width = if mode.continuous() || mode.spread() {
            1440
        } else {
            2048
        };
        let main = index.render(path, target, width)?;
        let (current, total) = (main.page, main.total);
        let mut images = Vec::with_capacity(3);
        if mode.continuous() && current > 0 {
            if let Ok(prev) = index.render(path, current - 1, width) {
                images.push(prev);
            }
        }
        images.push(main);
        if (mode.continuous() || mode.spread()) && current + 1 < total {
            match index.render(path, current + 1, width) {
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
