//! Render only checked drawing commands. A VM result is untrusted even
//! though the bundled adapter normally emits valid rectangles and IDs.
use super::{Result, SourceCancellation};
use image::{imageops, DynamicImage, RgbaImage};
use serde::Deserialize;
use serde_json::Value;

const PIXELS: u64 = 16_777_216;

#[derive(Deserialize)]
struct Plan {
    commands: Vec<Command>,
    output: usize,
}

#[derive(Deserialize)]
#[serde(rename_all = "lowercase")]
enum Command {
    Empty(u32, u32),
    Copy(usize, u32, u32, u32, u32),
    Rotate(usize),
    Fill(usize, u32, u32, usize, u32, u32, u32, u32),
}

fn area(w: u32, h: u32) -> Result<u64> {
    let size = u64::from(w) * u64::from(h);
    if w > 32_768 || h > 32_768 || !(1..=PIXELS).contains(&size) {
        return Err("limit");
    }
    Ok(size)
}

fn region(image: &RgbaImage, x: u32, y: u32, w: u32, h: u32) -> Result<()> {
    if x.checked_add(w).is_none_or(|r| r > image.width())
        || y.checked_add(h).is_none_or(|b| b > image.height())
    {
        return Err("source_error");
    }
    Ok(())
}

pub(super) fn draw(
    input: DynamicImage,
    value: Value,
    token: &SourceCancellation,
) -> Result<DynamicImage> {
    let plan: Plan = serde_json::from_value(value).map_err(|_| "source_error")?;
    if plan.commands.len() > 8192 {
        return Err("limit");
    }
    // Allow one full-size result plus one input, with a separate work
    // budget for repeated blits. Check each charge before allocating.
    let mut live = 2 * PIXELS - area(input.width(), input.height())?;
    let mut blits = 4 * PIXELS;
    let mut images = vec![input.into_rgba8()];
    for command in plan.commands {
        if token.is_cancelled() {
            return Err("cancelled");
        }
        let mut reserve = |w, h| -> Result<()> {
            live = live.checked_sub(area(w, h)?).ok_or("limit")?;
            if images.len() >= 1024 {
                return Err("limit");
            }
            Ok(())
        };
        let get = |i: usize| images.get(i).ok_or("source_error");
        let output = match command {
            Command::Empty(w, h) => {
                reserve(w, h)?;
                RgbaImage::new(w, h)
            }
            Command::Copy(src, x, y, w, h) => {
                let image = get(src)?;
                region(image, x, y, w, h)?;
                reserve(w, h)?;
                imageops::crop_imm(image, x, y, w, h).to_image()
            }
            Command::Rotate(src) => {
                let image = get(src)?;
                reserve(image.width(), image.height())?;
                imageops::rotate90(image)
            }
            Command::Fill(dst, x, y, src, sx, sy, w, h) => {
                let image = get(src)?;
                region(image, sx, sy, w, h)?;
                region(get(dst)?, x, y, w, h)?;
                blits = blits.checked_sub(area(w, h)?).ok_or("limit")?;
                // Snapshot the rectangle before writing, including overlapping self-copies.
                let tile = imageops::crop_imm(image, sx, sy, w, h).to_image();
                imageops::replace(&mut images[dst], &tile, x.into(), y.into());
                continue;
            }
        };
        images.push(output);
    }
    if plan.output >= images.len() {
        return Err("source_error");
    }
    Ok(DynamicImage::ImageRgba8(images.swap_remove(plan.output)))
}
