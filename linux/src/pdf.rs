use gtk::{cairo, gdk, gio, glib};
use poppler::Document;
use std::{path::Path, sync::Mutex};

// Keep creation, rendering and finalization together. On Debian 13, simultaneous
// cover jobs could enter cmsCloseProfile and cmsCreateXYZProfileTHR in Poppler
// at the same time and crash before the first window had finished mapping.
// Only the blocking workers enter this section, never the GTK main thread.
fn with_document<T>(
    path: &Path,
    run: impl FnOnce(&Document) -> Result<T, &'static str>,
) -> Result<T, &'static str> {
    static POPPLER: Mutex<()> = Mutex::new(());
    let _guard = POPPLER
        .lock()
        .map_err(|_| "PDF 服务不可用，请重新启动应用。")?;
    if !path.is_file() || path.is_symlink() {
        return Err("无法访问书库副本，请检查权限。");
    }
    let pdf = Document::from_gfile(&gio::File::for_path(path), None, gio::Cancellable::NONE)
        .map_err(|_| "无法打开 PDF，请检查文件是否损坏或加密。")?;
    run(&pdf)
}

pub fn page_count(path: &Path) -> Result<i32, &'static str> {
    with_document(path, |pdf| Ok(pdf.n_pages()))
}

pub fn validate(path: &Path) -> Result<(), &'static str> {
    with_document(path, |pdf| {
        if pdf.n_pages() < 1 || pdf.page(0).is_none() {
            return Err("PDF 中没有可读页面。");
        }
        Ok(())
    })
}

// Only bytes and numbers cross the worker boundary. Neither Poppler handles
// nor GTK widgets are shared between threads.
pub struct Raster {
    pub page: u32,
    pub total: u32,
    width: i32,
    height: i32,
    stride: usize,
    pixels: Vec<u8>,
}

impl Raster {
    pub fn surface(self) -> Result<cairo::ImageSurface, cairo::Error> {
        cairo::ImageSurface::create_for_data(
            self.pixels,
            cairo::Format::ARgb32,
            self.width,
            self.height,
            self.stride as i32,
        )
    }
    pub fn texture(self) -> gdk::MemoryTexture {
        gdk::MemoryTexture::new(
            self.width,
            self.height,
            gdk::MemoryFormat::B8g8r8a8Premultiplied,
            &glib::Bytes::from_owned(self.pixels),
            self.stride,
        )
    }
}

pub fn render(path: &Path, requested: u32, max_width: i32) -> Result<Raster, &'static str> {
    with_document(path, |pdf| rasterize(pdf, requested, max_width))
}

fn rasterize(pdf: &Document, requested: u32, max_width: i32) -> Result<Raster, &'static str> {
    const ERROR: &str = "无法绘制此页，请重试或选择其他文件。";
    let total = pdf.n_pages().max(0) as u32;
    if total == 0 {
        return Err(ERROR);
    }
    let page = requested.min(total - 1);
    let sheet = pdf.page(page as i32).ok_or(ERROR)?;
    let (w, h) = sheet.size();
    if !(w.is_finite() && h.is_finite() && w > 0. && h > 0.) {
        return Err(ERROR);
    }
    let scale = (f64::from(max_width) / w).min(4096. / h);
    let (width, height) = ((w * scale).round() as i32, (h * scale).round() as i32);
    if !(1..=4096).contains(&width) || !(1..=4096).contains(&height) {
        return Err(ERROR);
    }
    let surface =
        cairo::ImageSurface::create(cairo::Format::ARgb32, width, height).map_err(|_| ERROR)?;
    {
        let cr = cairo::Context::new(&surface).map_err(|_| ERROR)?;
        cr.set_source_rgb(1., 1., 1.);
        cr.paint().map_err(|_| ERROR)?;
        cr.scale(scale, scale);
        sheet.render(&cr);
        cr.status().map_err(|_| ERROR)?;
    }
    Raster::from_surface(surface, page, total)
}

impl Raster {
    pub fn from_surface(
        mut surface: cairo::ImageSurface,
        page: u32,
        total: u32,
    ) -> Result<Self, &'static str> {
        let width = surface.width();
        let height = surface.height();
        let stride = surface.stride() as usize;
        let pixels = surface.data().map_err(|_| "无法绘制此页。")?.to_vec();
        Ok(Raster {
            width,
            height,
            stride,
            pixels,
            page,
            total,
        })
    }
}
