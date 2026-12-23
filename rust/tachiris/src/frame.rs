//! JPEG decode/encode over [`Frame`]s: the one pixel representation every image
//! operation in this crate works on (RGBA, one byte per channel, row-major).
//!
//! [`FrameView`] is the borrowed form, so the JNI layer can wrap a direct
//! `java.nio.ByteBuffer`'s native memory without copying whole pages.
//!
//! The Kotlin side gates every call on the JPEG magic bytes, so decode failures
//! here mean a corrupt or truncated file and turn into an error for the Kotlin
//! fallback path, never a panic into the JVM.

use zune_jpeg::zune_core::bytestream::ZCursor;
use zune_jpeg::zune_core::colorspace::ColorSpace;
use zune_jpeg::zune_core::options::DecoderOptions;
use zune_jpeg::JpegDecoder;

/// The largest decoded RGBA frame the reader accepts, in bytes: 256 MiB
/// (67.1 megapixels).
///
/// Derivation, in place of arbitrary megapixel or per-side caps:
/// - What actually force-closes the app is an **allocation failure**, so the
///   gate is a byte budget on one decoded frame (`w * h * 4`), not a pixel
///   count. `usize` math here is checked, so the 32-bit build cannot wrap a
///   hostile header into a small allocation either.
/// - It must let through every page that legitimately arrives. JPEG sides are
///   `u16` by spec, so the tallest page any source can serve is 65535 rows;
///   the strip widths sources actually use all fit: 800x65535 = 210 MB,
///   900x50000 = 180 MB, 1080x40000 = 173 MB. All pass.
/// - The decoder's own default dimension limits (16384 per side) are raised
///   to the JPEG-spec maximum, so this byte budget is the one effective
///   bound. Under the library defaults every strip taller than 16384 rows
///   silently fell back to the slow path — the exact pages the reader is
///   fed by long-strip sources.
/// - What it rejects is only what the reader could not process end-to-end
///   anyway: at the budget boundary the transform paths transiently hold the
///   decoder output plus one or two frame-sized copies (~500-770 MB), beyond
///   what a 32-bit process (~2.5-3 GB address space, Redmi 10 2022 class)
///   allocates reliably — the old BitmapFactory path returned an OOM page
///   error there too. Above the gate we return that error before burning the
///   MCU decode, instead of aborting inside an allocator.
/// - This is a fast-fail and sanity guard, not the safety net: every large
///   allocation in the decode path is `try_reserve`-based, so even a page the
///   gate admits degrades to `Err` (Kotlin fallback) under memory pressure,
///   never to an abort.
pub const MAX_FRAME_BYTES: usize = 256 * 1024 * 1024;

/// Rejects frames whose RGBA byte size the reader cannot process, before any
/// pixel-sized allocation is attempted. `usize` overflow of a hostile header
/// maps to a rejection, never to a wrapped (small) allocation.
pub fn check_frame_size(w: usize, h: usize) -> Result<(), String> {
    let bytes = w
        .checked_mul(h)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| format!("image too large: {w}x{h}"))?;
    if bytes > MAX_FRAME_BYTES {
        return Err(format!(
            "image too large: {w}x{h} needs {bytes} bytes, budget is {MAX_FRAME_BYTES}"
        ));
    }
    Ok(())
}

/// The bytes-per-pixel of the colorspaces [`decode_jpeg`] accepts.
fn components(cs: ColorSpace) -> Result<usize, String> {
    match cs {
        ColorSpace::Luma => Ok(1),
        ColorSpace::RGB => Ok(3),
        ColorSpace::RGBA => Ok(4),
        other => Err(format!("unsupported jpeg colorspace: {other:?}")),
    }
}

/// A `Vec<u8>` of `len` bytes whose allocation failure is an `Err`, not an
/// abort. Rust turns a failed `Vec` allocation into a process abort, which is
/// the one failure class `catch_unwind` cannot turn into the Kotlin fallback;
/// every frame-sized allocation goes through this.
fn fallible_buf(len: usize, what: &str) -> Result<Vec<u8>, String> {
    let mut buf = Vec::new();
    buf.try_reserve_exact(len)
        .map_err(|_| format!("not enough memory for {what}: {len} bytes"))?;
    buf.resize(len, 0);
    Ok(buf)
}

/// A borrowed decoded image: `w * h` pixels of `r, g, b, a` bytes each.
#[derive(Debug, Clone, Copy)]
pub struct FrameView<'a> {
    pub w: usize,
    pub h: usize,
    pub px: &'a [u8],
}

impl FrameView<'_> {
    pub fn pixel(&self, x: usize, y: usize) -> [u8; 4] {
        debug_assert!(x < self.w && y < self.h, "pixel ({x}, {y}) outside {}x{}", self.w, self.h);
        let i = (y * self.w + x) * 4;
        [self.px[i], self.px[i + 1], self.px[i + 2], self.px[i + 3]]
    }

    /// The pixel as the Android `Color` int layout (`0xAARRGGBB`) used by
    /// `Bitmap.getPixel` and `Bitmap.createBitmap(int[])`.
    pub fn argb(&self, x: usize, y: usize) -> u32 {
        let p = self.pixel(x, y);
        (p[3] as u32) << 24 | (p[0] as u32) << 16 | (p[1] as u32) << 8 | p[2] as u32
    }

    /// Bounds-checked pixel read; callers that mirror Kotlin `image[x, y]`
    /// behavior map an out-of-bounds read to an error.
    pub fn try_pixel(&self, x: usize, y: usize) -> Option<[u8; 4]> {
        if x >= self.w || y >= self.h {
            return None;
        }
        Some(self.pixel(x, y))
    }
}

/// A decoded image: `w * h` pixels of `r, g, b, a` bytes each.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Frame {
    pub w: usize,
    pub h: usize,
    pub px: Vec<u8>,
}

impl Frame {
    pub fn new(w: usize, h: usize) -> Self {
        Frame {
            w,
            h,
            px: vec![0u8; w * h * 4],
        }
    }

    /// Like [`Frame::new`], but allocation failure is an `Err` (the caller
    /// falls back) instead of a process abort. Used by every transform that
    /// builds a page-sized output frame.
    pub fn try_new(w: usize, h: usize) -> Result<Self, String> {
        let bytes = w
            .checked_mul(h)
            .and_then(|px| px.checked_mul(4))
            .ok_or_else(|| format!("frame too large: {w}x{h}"))?;
        let px = fallible_buf(bytes, "output frame")?;
        Ok(Frame { w, h, px })
    }

    /// An owned copy of a borrowed view, allocation-fallible like
    /// [`Frame::try_new`] (the 0-degree rotate path needs this).
    pub fn try_from_view(view: &FrameView) -> Result<Self, String> {
        let mut frame = Frame::try_new(view.w, view.h)?;
        frame.px.copy_from_slice(view.px);
        Ok(frame)
    }

    pub fn view(&self) -> FrameView<'_> {
        FrameView {
            w: self.w,
            h: self.h,
            px: &self.px,
        }
    }

    pub fn pixel(&self, x: usize, y: usize) -> [u8; 4] {
        self.view().pixel(x, y)
    }

    pub fn set_pixel(&mut self, x: usize, y: usize, p: [u8; 4]) {
        let i = (y * self.w + x) * 4;
        self.px[i..i + 4].copy_from_slice(&p);
    }
}

/// True for data starting with the JPEG magic (`0xFF 0xD8 0xFF`), the same
/// check the Kotlin gate performs before calling into the native library.
pub fn is_jpeg(data: &[u8]) -> bool {
    data.len() >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF
}

/// Decodes a JPEG to an RGBA [`Frame`]. Grayscale files are converted;
/// unsupported colorspaces surface as errors.
///
/// Every failure here — a hostile or corrupt header, an oversized frame, or
/// memory pressure — is an `Err` the Kotlin call sites answer with their
/// original implementations. Nothing in this function can abort the process:
/// the decoder's own `decode()` would `vec![0; len]` the pixel buffer and
/// abort on allocation failure, so headers are parsed first, the gate and a
/// `try_reserve`d buffer run before any pixel work, and decoding writes into
/// that buffer via `decode_into`.
pub fn decode_jpeg(data: &[u8]) -> Result<Frame, String> {
    // Accept the full JPEG-spec dimension range (u16 per side); the byte
    // budget below is the effective gate. The library's 16384-per-side
    // defaults would otherwise silently push every long-strip page to the
    // Kotlin fallback.
    let options = DecoderOptions::default()
        .set_max_width(u16::MAX as usize)
        .set_max_height(u16::MAX as usize);
    let mut decoder = JpegDecoder::new_with_options(ZCursor::new(data), options);
    decoder
        .decode_headers()
        .map_err(|e| format!("jpeg decode failed: {e:?}"))?;
    let info = decoder.info().ok_or("jpeg decode produced no image info")?;
    let (w, h) = (info.width as usize, info.height as usize);
    if w == 0 || h == 0 {
        return Err("jpeg decode produced zero dimensions".into());
    }
    check_frame_size(w, h)?;
    let cs = decoder
        .output_colorspace()
        .ok_or("jpeg decode produced no colorspace")?;
    let comps = components(cs)?;

    let in_len = w
        .checked_mul(h)
        .and_then(|px| px.checked_mul(comps))
        .ok_or_else(|| format!("image too large: {w}x{h}"))?;
    let mut pixels = fallible_buf(in_len, "decoder output")?;
    decoder
        .decode_into(&mut pixels)
        .map_err(|e| format!("jpeg decode failed: {e:?}"))?;

    let mut out = fallible_buf(w * h * 4, "decoded frame")?;
    match cs {
        ColorSpace::RGB => {
            for i in (0..pixels.len()).step_by(3) {
                out[i / 3 * 4..i / 3 * 4 + 4]
                    .copy_from_slice(&[pixels[i], pixels[i + 1], pixels[i + 2], 255]);
            }
        }
        ColorSpace::Luma => {
            for (i, &g) in pixels.iter().enumerate() {
                out[i * 4..i * 4 + 4].copy_from_slice(&[g, g, g, 255]);
            }
        }
        ColorSpace::RGBA => {
            out.copy_from_slice(&pixels);
        }
        _ => unreachable!("components() rejected other colorspaces"),
    }
    Ok(Frame {
        w,
        h,
        px: out,
    })
}

/// Encodes an RGBA frame as a baseline JPEG, the way the reader used to do
/// with `Bitmap.compress(JPEG, 100)`: transient re-encoded pages, never
/// archival copies, so quality 95 keeps the files smaller and the next decode
/// faster with no visible loss over the original quality-100 round trip.
pub fn encode_jpeg(frame: &Frame) -> Result<Vec<u8>, String> {
    if frame.w == 0 || frame.h == 0 || frame.w > u16::MAX as usize || frame.h > u16::MAX as usize {
        return Err(format!("jpeg encode size out of range: {}x{}", frame.w, frame.h));
    }
    let mut out = Vec::new();
    out.try_reserve_exact(frame.px.len() / 12 + 1024)
        .map_err(|_| "not enough memory to encode page")?;
    let encoder = jpeg_encoder::Encoder::new(&mut out, 95);
    encoder
        .encode(&frame.px, frame.w as u16, frame.h as u16, jpeg_encoder::ColorType::Rgba)
        .map_err(|e| format!("jpeg encode failed: {e:?}"))?;
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn magic_bytes() {
        assert!(is_jpeg(&[0xFF, 0xD8, 0xFF, 0xE0]));
        assert!(!is_jpeg(&[0x89, 0x50, 0x4E, 0x47]));
        assert!(!is_jpeg(&[0xFF, 0xD8]));
    }

    #[test]
    fn decode_rejects_garbage() {
        assert!(decode_jpeg(&[1, 2, 3, 4]).is_err());
    }

    #[test]
    fn view_shares_pixels() {
        let mut f = Frame::new(4, 4);
        f.set_pixel(3, 2, [1, 2, 3, 4]);
        let v = f.view();
        assert_eq!(v.pixel(3, 2), [1, 2, 3, 4]);
        assert_eq!(v.argb(3, 2), (4u32) << 24 | 1 << 16 | 2 << 8 | 3);
        assert_eq!(v.try_pixel(9, 9), None);
    }

    #[test]
    fn round_trip_solid_color() {
        let mut frame = Frame::new(64, 48);
        for y in 0..48 {
            for x in 0..64 {
                frame.set_pixel(x, y, [200, 10, 10, 255]);
            }
        }
        let jpeg = encode_jpeg(&frame).unwrap();
        assert!(is_jpeg(&jpeg));
        let back = decode_jpeg(&jpeg).unwrap();
        let p = back.pixel(32, 24);
        assert_eq!(p[3], 255);
        assert!((p[0] as i32 - 200).abs() < 12, "r {}", p[0]);
        assert!((p[1] as i32 - 10).abs() < 12, "g {}", p[1]);
        assert!((p[2] as i32 - 10).abs() < 12, "b {}", p[2]);
        assert_eq!((back.w, back.h), (64, 48));
    }
}
