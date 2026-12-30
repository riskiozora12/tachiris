//! Webtoon strip slicing: the Rust half of the Coil decoder's
//! `decodeStrips()` — `data/coil/ImageDecoder.kt`.
//!
//! The Kotlin code decoded the whole page natively, then copied bands into a
//! reusable bitmap, scaled every band with an Android `Matrix` and made an
//! immutable copy per strip. The port here scales and slices straight off the
//! decoder frame's native memory and hands each strip back as ready ARGB
//! pixel ints, so `Bitmap.createBitmap(int[])` is the only Java-side
//! allocation and no `Matrix` bitmap ever exists.
//!
//! The JNI layer drives this as a session ([`StripSession`]): `begin` plans
//! the strip layout, `next` produces one strip's pixels at a time and `end`
//! releases the plan. Producing strips one at a time keeps peak memory to a
//! single strip instead of the whole scaled page.
//!
//! Faithfulness notes (matching the Kotlin, quirks included):
//! - strips scale *down* only; when the strip width is at least the frame
//!   width the pixels pass through unscaled;
//! - bands are scaled independently, so the bilinear filter never blends
//!   across a band boundary;
//! - output band heights are `round(rows * scale)`, what
//!   `Bitmap.createBitmap(source, …, matrix, true)` produces.

use crate::frame::FrameView;

/// The target size of a strip: 4 MiB of ARGB_8888 pixels, `STRIP_BYTES` in
/// the Kotlin decoder.
pub const STRIP_BYTES: usize = 4 * 1024 * 1024;

/// Hard cap on one strip's pixels: 16x the strip budget. Real strips are
/// planned to the budget; only a hostile width/height pair reaches this.
const MAX_STRIP_PIXELS: usize = STRIP_BYTES / 4 * 16;

/// One sliced strip: `width * height` ARGB colour ints, ready for
/// `Bitmap.createBitmap(int[], width, height, ARGB_8888)`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Strip {
    pub width: usize,
    pub height: usize,
    /// ARGB ints in the `Color` layout (`0xAARRGGBB`), row-major.
    pub pixels: Vec<u32>,
}

/// The layout of one band of input rows and the strip it produces.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct StripSpec {
    /// First row of the band in the frame.
    src_top: usize,
    /// Rows in the band.
    src_rows: usize,
    /// Height of the produced strip.
    out_h: usize,
}

/// Where each strip's pixels come from and how tall it is.
///
/// Mirrors the band arithmetic of the Kotlin loop: `stripRows` output rows per
/// strip, `bandRows = (stripRows / scale)` input rows per band, last band
/// holding the remainder, and no scaling when the strip is already at least
/// as wide as the frame.
struct StripsPlan {
    strip_width: usize,
    scale: f32,
    specs: Vec<StripSpec>,
}

impl StripsPlan {
    fn new(w: usize, h: usize, strip_width: usize, strip_bytes: usize) -> StripsPlan {
        let strip_bytes = strip_bytes.clamp(256 * 1024, STRIP_BYTES);
        debug_assert!(w > 0 && h > 0 && strip_width > 0);
        if strip_width >= w {
            let rows_per_strip = (strip_bytes / (w.saturating_mul(4))).max(1);
            let mut specs = Vec::new();
            let _ = specs.try_reserve_exact(h / rows_per_strip + 1);
            let mut top = 0;
            while top < h {
                let rows = rows_per_strip.min(h - top);
                specs.push(StripSpec {
                    src_top: top,
                    src_rows: rows,
                    out_h: rows,
                });
                top += rows;
            }
            return StripsPlan {
                strip_width: w,
                scale: 1.0,
                specs,
            };
        }
        let scale = strip_width as f32 / w as f32;
        let strip_rows = (strip_bytes / (strip_width.saturating_mul(4))).max(1);
        let band_rows = ((strip_rows as f32 / scale) as i64).clamp(1, h as i64) as usize;
        let mut specs = Vec::new();
        let _ = specs.try_reserve_exact(h / band_rows + 1);
        let mut top = 0;
        while top < h {
            let rows = band_rows.min(h - top);
            let out_h = ((rows as f32 * scale + 0.5) as usize).max(1);
            specs.push(StripSpec {
                src_top: top,
                src_rows: rows,
                out_h,
            });
            top += rows;
        }
        StripsPlan {
            strip_width,
            scale,
            specs,
        }
    }
}

/// A streaming strip slicing session over a decoder frame's native memory.
///
/// # Safety contract
/// `frame_ptr` must point to `w * h * 4` readable bytes and stay valid until
/// [`StripSession::end`] or the last `next_strip` call. The Kotlin driver
/// holds the frame open (`Frame.use`) and ends the session in a `finally`
/// within that scope, exactly like the old code read `frame.image` there.
/// The frame's native memory pointer. `Send` by hand: the pointer is only
/// dereferenced through `StripSession`'s methods, which the driver calls
/// serially while the frame stays open.
struct FramePtr(*const u8);
// SAFETY: never dereferenced on a different thread than the calls; the map
// only carries it between calls.
unsafe impl Send for FramePtr {}

pub struct StripSession {
    frame_ptr: FramePtr,
    w: usize,
    h: usize,
    plan: StripsPlan,
    next: usize,
}

impl StripSession {
    /// SAFETY: see the type's safety contract.
    pub unsafe fn new(frame_ptr: *const u8, w: usize, h: usize, strip_width: usize, strip_bytes: usize) -> Result<Self, String> {
        if w == 0 || h == 0 || strip_width == 0 || w.checked_mul(h).and_then(|px| px.checked_mul(4)).is_none() {
            return Err(format!("bad strip session: {w}x{h} to width {strip_width}"));
        }
        let plan = StripsPlan::new(w, h, strip_width, strip_bytes);
        Ok(StripSession {
            frame_ptr: FramePtr(frame_ptr),
            w,
            h,
            plan,
            next: 0,
        })
    }

    pub fn strip_count(&self) -> usize {
        self.plan.specs.len()
    }

    pub fn strip_width(&self) -> usize {
        self.plan.strip_width
    }

    pub fn heights(&self) -> Vec<usize> {
        self.plan.specs.iter().map(|s| s.out_h).collect()
    }

    /// Produces the next strip's pixels, or `None` after the last. `None`
    /// also on allocation failure: the caller falls back to the Kotlin path
    /// instead of the process aborting inside the allocator.
    ///
    /// SAFETY: see the type's safety contract.
    pub unsafe fn next_strip(&mut self) -> Option<Vec<u32>> {
        let spec = *self.plan.specs.get(self.next)?;
        // SAFETY: this strip's rows are within the frame's open lifetime.
        let view = unsafe { self.view() };
        let pixels = spec_pixels(&view, spec, self.plan.strip_width, self.plan.scale)?;
        self.next += 1;
        Some(pixels)
    }

    /// Ends the session: the pointer is not needed anymore.
    pub fn end(&mut self) {
        self.next = self.plan.specs.len();
    }

    /// SAFETY: the pointer is valid for reads of `w * h * 4` bytes.
    unsafe fn view(&self) -> FrameView<'static> {
        // SAFETY: `w * h * 4` readable bytes at `frame_ptr` is the
        // constructor's contract; the lifetime is really "until end", which
        // the driver honors by calling within the frame's `use` scope, and
        // the pixels are only read here.
        let px = unsafe { std::slice::from_raw_parts(self.frame_ptr.0, self.w * self.h * 4) };
        FrameView {
            w: self.w,
            h: self.h,
            px,
        }
    }
}

/// Cuts `frame` into strips in one pass (tests and small frames; the JNI
/// layer streams through a [`StripSession`] instead).
pub fn slice_strips(frame: &FrameView, strip_width: usize) -> Vec<Strip> {
    if frame.w == 0 || frame.h == 0 || strip_width == 0 {
        return Vec::new();
    }
    let plan = StripsPlan::new(frame.w, frame.h, strip_width, STRIP_BYTES);
    let mut strips = Vec::new();
    if strips.try_reserve_exact(plan.specs.len()).is_err() {
        return Vec::new();
    }
    for &spec in &plan.specs {
        match spec_pixels(frame, spec, plan.strip_width, plan.scale) {
            Some(pixels) => strips.push(Strip {
                width: plan.strip_width,
                height: spec.out_h,
                pixels,
            }),
            // Allocation failure: no partial page, the caller falls back.
            None => return Vec::new(),
        }
    }
    strips
}

/// Renders one strip: a bilinearly scaled band of the frame, or a plain row
/// copy when there is no scaling.
fn spec_pixels(frame: &FrameView, spec: StripSpec, strip_width: usize, scale: f32) -> Option<Vec<u32>> {
    let StripSpec {
        src_top,
        src_rows,
        out_h,
    } = spec;
    let w = frame.w;
    // A failed Vec allocation aborts the whole app process, which
    // catch_unwind cannot turn into the Kotlin fallback. Reserve fallibly,
    // with checked arithmetic, and cap a strip at a sane multiple of the
    // strip budget so a hostile geometry cannot ask for gigabytes.
    let count = strip_width.checked_mul(out_h)?;
    if count > MAX_STRIP_PIXELS {
        return None;
    }
    let mut pixels = Vec::new();
    pixels.try_reserve_exact(count).ok()?;

    if scale >= 1.0 {
        // No scaling: straight row copy.
        for y in src_top..src_top + src_rows {
            for x in 0..w {
                let p = frame.pixel(x, y);
                pixels.push((p[3] as u32) << 24 | (p[0] as u32) << 16 | (p[1] as u32) << 8 | p[2] as u32);
            }
        }
        return Some(pixels);
    }

    for dy in 0..out_h {
        let sy = (dy as f32 + 0.5) / scale - 0.5;
        for dx in 0..strip_width {
            let sx = (dx as f32 + 0.5) / scale - 0.5;
            pixels.push(sample_band(frame, src_top, src_rows, sx, sy));
        }
    }
    Some(pixels)
}

/// Bilinear sample of the band starting at `top` with `rows` rows, at
/// fractional source coordinates (band-relative). Clamped at the band's
/// edges, like sampling with `Paint FILTER_BITMAP_FLAG` over the band.
fn sample_band(frame: &FrameView, top: usize, rows: usize, sx: f32, sy: f32) -> u32 {
    let w = frame.w as i32;
    let h = rows as i32;
    let clamp_x = |v: i32| -> i32 { v.clamp(0, w - 1) };
    let clamp_y = |v: i32| -> i32 { v.clamp(0, h - 1) };
    let x0 = sx.floor() as i32;
    let y0 = sy.floor() as i32;
    let fx = sx - x0 as f32;
    let fy = sy - y0 as f32;
    let x1 = clamp_x(x0 + 1);
    let y1 = clamp_y(y0 + 1);
    let x0 = clamp_x(x0);
    let y0 = clamp_y(y0);

    let p00 = frame.pixel(x0 as usize, top + y0 as usize);
    let p10 = frame.pixel(x1 as usize, top + y0 as usize);
    let p01 = frame.pixel(x0 as usize, top + y1 as usize);
    let p11 = frame.pixel(x1 as usize, top + y1 as usize);

    let mut out = [0f32; 4];
    for c in 0..4 {
        let top_row = p00[c] as f32 * (1.0 - fx) + p10[c] as f32 * fx;
        let bot_row = p01[c] as f32 * (1.0 - fx) + p11[c] as f32 * fx;
        out[c] = top_row * (1.0 - fy) + bot_row * fy;
    }
    let r = out[0].round() as u32;
    let g = out[1].round() as u32;
    let b = out[2].round() as u32;
    let a = out[3].round() as u32;
    (a << 24) | (r << 16) | (g << 8) | b
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::frame::Frame;

    fn frame(w: usize, h: usize) -> Frame {
        let mut f = Frame::new(w, h);
        for y in 0..h {
            for x in 0..w {
                f.set_pixel(x, y, [x as u8, y as u8, 128, 255]);
            }
        }
        f
    }

    #[test]
    fn unscaled_strips_copy_rows() {
        let f = frame(100, 50);
        let strips = slice_strips(&f.view(), 100);
        // 100*50*4 = 20KB < STRIP_BYTES: one strip.
        assert_eq!(strips.len(), 1);
        assert_eq!(strips[0].width, 100);
        assert_eq!(strips[0].height, 50);
        // pixel (0,0): a=255,r=0,g=0,b=128 -> 0xFF000080
        assert_eq!(strips[0].pixels[0], 0xFF000080);
        // pixel (99,49): r=0x63,g=0x31,b=0x80 -> 0xFF633180
        assert_eq!(strips[0].pixels[49 * 100 + 99], 0xFF633180);
    }

    #[test]
    fn scaled_strips_cover_the_page() {
        let f = frame(200, 400);
        let strips = slice_strips(&f.view(), 100);
        assert_eq!(strips.len(), 1);
        assert!(strips.iter().all(|s| s.width == 100));
        let total: usize = strips.iter().map(|s| s.height).sum();
        assert_eq!(total, 200); // scale 0.5 of 400 rows
        assert!(strips.iter().all(|s| s.height > 0));
    }

    #[test]
    fn uniform_image_survives_scaling() {
        let mut f = Frame::new(64, 64);
        for y in 0..64 {
            for x in 0..64 {
                f.set_pixel(x, y, [200, 100, 50, 255]);
            }
        }
        let strips = slice_strips(&f.view(), 32);
        for s in &strips {
            for &p in &s.pixels {
                assert_eq!(p, 0xFFC86432); // a=255,r=200,g=100,b=50
            }
        }
    }

    #[test]
    fn tall_page_splits_into_budgeted_strips() {
        // A 1080-wide, very tall webtoon page at its native width.
        let f = frame(1080, 20000);
        let strips = slice_strips(&f.view(), 1080);
        // rows per strip = 4MiB / (1080*4) = 970 -> ceil(20000/970) = 21 strips
        assert_eq!(strips.len(), 21);
        assert_eq!(strips[0].height, 970);
        assert_eq!(strips[20].height, 20000 - 20 * 970);
    }

    #[test]
    fn band_edges_stay_sharp() {
        // Half black, half white vertically: downscaling keeps the step at
        // the boundary without blending across the whole page.
        let mut f = Frame::new(10, 8);
        for y in 0..8 {
            for x in 0..10 {
                f.set_pixel(x, y, if y < 4 { [0, 0, 0, 255] } else { [255, 255, 255, 255] });
            }
        }
        let strips = slice_strips(&f.view(), 5);
        let s = &strips[0];
        assert_eq!(s.width, 5);
        assert_eq!(s.height, 4);
        assert_eq!(s.pixels[0], 0xFF000000);
        assert_eq!(s.pixels[5 * 3], 0xFFFFFFFF);
    }

    #[test]
    fn narrow_strip_downscale_matches_expected_height() {
        // scale = 0.25, band covers the whole page, out height = 400*0.25.
        let f = frame(400, 400);
        let strips = slice_strips(&f.view(), 100);
        assert_eq!(strips[0].height, 100);
        assert_eq!(strips[0].width, 100);
        assert_eq!(strips[0].pixels.len(), 100 * 100);
    }

    #[test]
    fn session_streams_the_same_strips() {
        let f = frame(200, 400);
        let strips = slice_strips(&f.view(), 100);
        // SAFETY: `f.px` is valid for the whole test.
        let mut session = unsafe { StripSession::new(f.px.as_ptr(), 200, 400, 100, STRIP_BYTES).unwrap() };
        assert_eq!(session.strip_count(), strips.len());
        assert_eq!(session.strip_width(), 100);
        assert_eq!(session.heights(), strips.iter().map(|s| s.height).collect::<Vec<_>>());
        // SAFETY: same validity window.
        let streamed: Vec<Strip> = (0..session.strip_count())
            .map(|_| {
                // SAFETY: as above.
                unsafe { session.next_strip().unwrap() }
            })
            .map(|pixels| Strip {
                width: 100,
                height: 400 / 2, // scale 0.5
                pixels,
            })
            .collect();
        assert_eq!(streamed, strips);
        // SAFETY: exhausted.
        assert!(unsafe { session.next_strip().is_none() });
        session.end();
    }

    #[test]
    fn oversized_strip_is_rejected_not_allocated() {
        // Width far beyond the strip cap: spec_pixels must refuse instead
        // of attempting a multi-gigabyte allocation that would abort.
        let f = frame(10, 10);
        let spec = StripSpec {
            src_top: 0,
            src_rows: 10,
            out_h: usize::MAX / 2,
        };
        assert!(spec_pixels(&f.view(), spec, 10, 0.5).is_none());
        let spec = StripSpec {
            src_top: 0,
            src_rows: 10,
            out_h: MAX_STRIP_PIXELS,
        };
        assert!(spec_pixels(&f.view(), spec, 2, 0.5).is_none());
    }

    #[test]
    fn session_rejects_bad_geometry() {
        // SAFETY: never dereferenced (rejected on w == 0).
        let session = unsafe { StripSession::new(std::ptr::null(), 0, 400, 100, STRIP_BYTES) };
        assert!(session.is_err());
    }
}
