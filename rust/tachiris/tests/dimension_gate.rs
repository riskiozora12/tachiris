//! The dimension gate: a JPEG whose header declares dimensions the reader
//! cannot process must come back as an `Err` (the Kotlin side falls back),
//! never abort the process, and legitimate tall pages must still decode on
//! the Rust path — including pages above the arbitrary 8192-per-side and
//! 40-megapixel caps this byte-budget gate replaced.

use tachiris_rs::frame::{check_frame_size, decode_jpeg, encode_jpeg, Frame, MAX_FRAME_BYTES};

fn solid(w: usize, h: usize) -> Frame {
    let mut f = Frame::new(w, h);
    for y in 0..h {
        for x in 0..w {
            f.set_pixel(x, y, [(x % 256) as u8, (y % 256) as u8, 32, 255]);
        }
    }
    f
}

/// Overwrites the SOF0 dimensions of a baseline JPEG with new `u16` values.
/// JPEG has no checksum, so parsers accept the patch; the entropy stream
/// then covers fewer blocks than the patched header promises. This is
/// exactly the corrupt/hostile header shape the gate has to survive on
/// device, where the old decoder would have attempted the allocation and
/// aborted the process on failure.
fn patch_sof_dimensions(jpeg: &[u8], w: u16, h: u16) -> Vec<u8> {
    let mut out = jpeg.to_vec();
    let mut i = 2usize; // skip SOI
    while i + 4 <= out.len() {
        if out[i] != 0xFF {
            panic!("marker walk lost sync at byte {i}");
        }
        let marker = out[i + 1];
        if marker == 0xC0 || marker == 0xC2 {
            let seg = i + 2; // start of the segment-length bytes
            // SOF0 layout: len(2) precision(1) height(2) width(2) ...
            out[seg + 3..seg + 5].copy_from_slice(&h.to_be_bytes());
            out[seg + 5..seg + 7].copy_from_slice(&w.to_be_bytes());
            return out;
        }
        let len = u16::from_be_bytes([out[i + 2], out[i + 3]]) as usize;
        i += 2 + len;
    }
    panic!("no SOF marker found");
}

#[test]
fn gate_boundary_exact_budget_passes_one_pixel_over_fails() {
    let budget_pixels = MAX_FRAME_BYTES / 4;
    check_frame_size(budget_pixels, 1).expect("exact budget must pass");
    check_frame_size(1, budget_pixels).expect("exact budget must pass, transposed");
    let err = check_frame_size(budget_pixels + 1, 1).expect_err("one pixel over must fail");
    assert!(err.contains("too large"), "{err}");
    // A header whose pixel count cannot even be represented (usize overflow
    // on the 32-bit build) is a rejection, never a wrapped small allocation.
    assert!(check_frame_size(usize::MAX, 4).is_err());
}

#[test]
fn header_with_insane_dimensions_is_an_error_not_an_abort() {
    // 64x48 is cheap to encode; the patched headers declare pages the reader
    // cannot process. Each one must return Err — if any aborted instead of
    // erroring, this test process would die right here.
    let jpeg = encode_jpeg(&solid(64, 48)).unwrap();
    for (w, h) in [(65535u16, 65535u16), (20000, 20000), (1080, 65535), (32768, 32768)] {
        let patched = patch_sof_dimensions(&jpeg, w, h);
        let err = decode_jpeg(&patched)
            .err()
            .unwrap_or_else(|| panic!("{w}x{h}: decoded, should have been gated"));
        assert!(
            err.contains("too large") || err.contains("memory") || err.contains("decode failed"),
            "{w}x{h}: unexpected error: {err}"
        );
    }
}

#[test]
fn moderate_header_inflation_never_aborts() {
    // Passes the byte gate (64x300 is 76 KB), so this exercises the decoder
    // itself on a header that promises more blocks than the entropy stream
    // covers. zune pads the missing rows gray — the same rendering a
    // truncated JPEG gets from BitmapFactory — and either way the outcome
    // must be a clean return, not a process abort.
    let jpeg = encode_jpeg(&solid(64, 48)).unwrap();
    let patched = patch_sof_dimensions(&jpeg, 64, 300);
    match decode_jpeg(&patched) {
        Ok(f) => {
            assert_eq!((f.w, f.h), (64, 300), "padded decode must match the header");
            // Padding is gray, not garbage bytes from past the buffer.
            assert!(f.pixel(0, 299)[3] == 255, "padded pixel must be opaque");
        }
        Err(err) => {
            assert!(err.contains("decode failed") || err.contains("too large"), "{err}")
        }
    }
}

#[test]
fn tall_webtoon_pages_still_take_the_rust_path() {
    // Real long-strip sizes, all beyond the 8192-per-side cap and, for the
    // last two, beyond 40 MP: these must decode and transform on the Rust
    // path, not silently drop to the slow fallback.
    for (w, h) in [(800usize, 65535usize), (900, 50000), (1080, 40000)] {
        let jpeg = encode_jpeg(&solid(w, h)).unwrap();
        let f = decode_jpeg(&jpeg).unwrap_or_else(|e| panic!("{w}x{h}: {e}"));
        assert_eq!((f.w, f.h), (w, h), "{w}x{h}: wrong size");
        assert_eq!(f.px.len(), w * h * 4, "{w}x{h}: wrong buffer");

        // A transform also runs end to end on the tall page.
        let split = tachiris_rs::imageops::split_in_half(&jpeg, false, 0)
            .unwrap_or_else(|e| panic!("{w}x{h}: split: {e}"));
        let half = decode_jpeg(&split).unwrap_or_else(|e| panic!("{w}x{h}: split decode: {e}"));
        assert_eq!(half.w, w / 2, "{w}x{h}: split width");
        assert_eq!(half.h, h, "{w}x{h}: split height");
    }
}
