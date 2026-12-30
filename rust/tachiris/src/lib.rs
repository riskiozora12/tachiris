//! JNI bridge for `rustanything.TachirisRsNative` (the Java side lives in
//! `core/common/src/main/java/rustanything/TachirisRsNative.java`).
//!
//! Every entry point follows the pattern the existing `rust-anything`
//! bridge (`rust/metadatautil`) established: typed arguments, results
//! returned directly, failures written into the caller's `String[2]` slot
//! (type and message) which the Java wrapper reads, and `catch_unwind` so a
//! Rust bug can never unwind into the JVM. The Kotlin call sites keep their
//! original implementations as fallbacks.
//!
//! Reader frames arrive as direct `java.nio.ByteBuffer`s — the decoder's
//! native memory — and are read in place; nothing pixel-sized is copied on
//! the way in.

#![forbid(unsafe_op_in_unsafe_fn)]

pub mod frame;
mod fuzzy;
pub mod imageops;
pub mod strips;

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Mutex;

use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JObjectArray, JString};
use jni::sys::{jbyteArray, jint, jintArray, jlong, jstring};
use jni::JNIEnv;

use crate::frame::{decode_jpeg, FrameView};

// Re-exported for the integration tests; the JNI entry points stay the only
// external surface of the cdylib.
pub use frame::{is_jpeg, Frame};

// SAFETY (per function): the JNI symbol of the Java native method of the same
// name on `rustanything.TachirisRsNative`; nothing else defines it.

fn run<T>(f: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|panic| {
        let text = panic
            .downcast_ref::<&str>()
            .map(ToString::to_string)
            .or_else(|| panic.downcast_ref::<String>().cloned())
            .unwrap_or_default();
        Err(format!("RuntimeException: Rust panic: {text}"))
    })
}

/// Writes `type: message` into the caller's `String[2]` slot; the Java side
/// throws it, which is far cheaper than an exception raised from native code.
/// Adapted from `rust/metadatautil/src/lib.rs` (rust-anything generated).
fn report(env: &mut JNIEnv, slot: &JObjectArray, message: &str) {
    let (kind, text) = message.split_once(": ").filter(|(k, _)| {
        !k.is_empty()
            && k.starts_with(|c: char| c.is_ascii_alphabetic())
            && k.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '$'))
    }).unwrap_or(("", message));
    let kind = match env.new_string(kind) {
        Ok(s) => s,
        Err(_) => return,
    };
    let text = match env.new_string(text) {
        Ok(s) => s,
        Err(_) => return,
    };
    if env.set_object_array_element(slot, 0, &kind).is_err() {
        return;
    }
    let _ = env.set_object_array_element(slot, 1, &text);
}

fn read_bytes(env: &mut JNIEnv, bytes: &JByteArray) -> Result<Vec<u8>, String> {
    env.convert_byte_array(bytes).map_err(|e| format!("bad byte[] argument: {e}"))
}

fn out_bytes(env: &mut JNIEnv, bytes: Vec<u8>) -> jbyteArray {
    env.byte_array_from_slice(&bytes)
        .map_or(std::ptr::null_mut(), |a| a.into_raw())
}

fn out_ints(env: &mut JNIEnv, ints: Vec<jint>) -> jintArray {
    let Ok(arr) = env.new_int_array(ints.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_int_array_region(&arr, 0, &ints).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}

fn out_string(env: &mut JNIEnv, text: &str) -> jstring {
    env.new_string(text)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// A direct `ByteBuffer`'s contents, as a frame view over the decoder's
/// native memory.
///
/// # Safety
/// The returned view borrows memory owned by the JVM side; it stays valid
/// only for the duration of the JNI call, like the `&mut env` it came from.
unsafe fn direct_view<'a>(
    env: &mut JNIEnv<'a>,
    obj: &JObject<'a>,
    w: usize,
    h: usize,
) -> Result<FrameView<'a>, String> {
    if w == 0 || h == 0 {
        return Err("empty frame dimensions".into());
    }
    let buf: &JByteBuffer<'a> = obj.into();
    let ptr = env
        .get_direct_buffer_address(buf)
        .map_err(|_| "frame buffer is not direct".to_string())?;
    let capacity = env
        .get_direct_buffer_capacity(buf)
        .map_err(|_| "frame buffer has no capacity".to_string())?;
    let len = w
        .checked_mul(h)
        .and_then(|n| n.checked_mul(4))
        .ok_or_else(|| format!("frame dimensions {w}x{h} overflow"))?;
    if capacity != len {
        return Err(format!(
            "frame buffer holds {capacity} bytes, {w}x{h} RGBA needs {len}: not an RGBA frame"
        ));
    }
    // SAFETY: the direct buffer's native memory holds at least `capacity`
    // (>= `len`) readable bytes for the lifetime of the JVM object, which
    // outlives this JNI call.
    let px = unsafe { std::slice::from_raw_parts(ptr, len) };
    Ok(FrameView { w, h, px })
}

// The strip sessions, keyed by handle: `next` produces one strip at a time so
// peak memory stays at a single strip; `end` (or exhaustion) releases the
// plan. A lock poisoned by a panic is recovered, not propagated: one bad
// page must not disable strip decoding for the whole process.
fn with_sessions<T>(f: impl FnOnce(&mut HashMap<i64, strips::StripSession>) -> T) -> T {
    static SESSIONS: Mutex<Option<HashMap<i64, strips::StripSession>>> = Mutex::new(None);
    let mut guard = match SESSIONS.lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    let map = guard.get_or_insert_with(HashMap::new);
    f(map)
}

/// `TachirisRsNative.n_version()` for the Kotlin availability check.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1version<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    out_string(&mut env, env!("CARGO_PKG_VERSION"))
}

/// `TachirisRsNative.n_splitInHalf(byte[] jpeg, boolean rightSide, int sidePadding, String[] slot)`
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1splitInHalf<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    jpeg: JByteArray<'local>,
    right_side: jni::sys::jboolean,
    side_padding: jint,
    slot: JObjectArray<'local>,
) -> jbyteArray {
    let result = run(|| {
        let data = read_bytes(&mut env, &jpeg)?;
        imageops::split_in_half(&data, right_side != 0, side_padding)
    });
    match result {
        Ok(bytes) => out_bytes(&mut env, bytes),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_rotate(byte[] jpeg, int quarterTurns, String[] slot)`
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1rotate<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    jpeg: JByteArray<'local>,
    quarter_turns: jint,
    slot: JObjectArray<'local>,
) -> jbyteArray {
    let result = run(|| {
        let data = read_bytes(&mut env, &jpeg)?;
        imageops::rotate_quarter(&data, quarter_turns)
    });
    match result {
        Ok(bytes) => out_bytes(&mut env, bytes),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_splitAndMerge(byte[] jpeg, boolean upperRight, String[] slot)`
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1splitAndMerge<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    jpeg: JByteArray<'local>,
    upper_right: jni::sys::jboolean,
    slot: JObjectArray<'local>,
) -> jbyteArray {
    let result = run(|| {
        let data = read_bytes(&mut env, &jpeg)?;
        imageops::split_and_merge(&data, upper_right != 0)
    });
    match result {
        Ok(bytes) => out_bytes(&mut env, bytes),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_addCenterMargin(byte[] jpeg, int viewHeight, boolean landscape, String[] slot)`
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1addCenterMargin<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    jpeg: JByteArray<'local>,
    view_height: jint,
    landscape: jni::sys::jboolean,
    slot: JObjectArray<'local>,
) -> jbyteArray {
    let result = run(|| {
        let data = read_bytes(&mut env, &jpeg)?;
        imageops::add_center_margin(&data, view_height, landscape != 0)
    });
    match result {
        Ok(bytes) => out_bytes(&mut env, bytes),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_chooseBackground(byte[] jpeg, boolean landscape, String[] slot)`
/// -> `int[3] {kind, colorA, colorB}`; kind 0 white, 1 solid, 2 top-dark
/// gradient, 3 bottom-dark gradient.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1chooseBackground<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    jpeg: JByteArray<'local>,
    landscape: jni::sys::jboolean,
    slot: JObjectArray<'local>,
) -> jintArray {
    let result = run(|| {
        let data = read_bytes(&mut env, &jpeg)?;
        let frame = decode_jpeg(&data)?;
        let bg = imageops::choose_background(&frame, landscape != 0);
        let (kind, a, b) = match bg {
            imageops::Background::White => (0, 0xFFFFFFFFu32, 0xFFFFFFFFu32),
            imageops::Background::Solid(c) => (1, c, c),
            imageops::Background::GradientTopDark(top, bottom) => (2, top, bottom),
            imageops::Background::GradientBottomDark(top, bottom) => (3, top, bottom),
        };
        Ok(vec![kind as jint, a as jint, b as jint])
    });
    match result {
        Ok(ints) => out_ints(&mut env, ints),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_mergeFrames(Object frame1, int w1, int h1, Object frame2, int w2, int h2, boolean isLtr, int centerMargin, int bgArgb, String[] slot)`
/// -> the merged JPEG.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1mergeFrames<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    frame1: JObject<'local>,
    w1: jint,
    h1: jint,
    frame2: JObject<'local>,
    w2: jint,
    h2: jint,
    is_ltr: jni::sys::jboolean,
    center_margin: jint,
    bg_argb: jint,
    slot: JObjectArray<'local>,
) -> jbyteArray {
    let result = run(|| {
        let w1 = usize::try_from(w1).map_err(|_| "w1 < 0")?;
        let h1 = usize::try_from(h1).map_err(|_| "h1 < 0")?;
        let w2 = usize::try_from(w2).map_err(|_| "w2 < 0")?;
        let h2 = usize::try_from(h2).map_err(|_| "h2 < 0")?;
        // SAFETY: both views are only read within this call, while the JVM
        // still holds the decoder frames open.
        let a = unsafe { direct_view(&mut env, &frame1, w1, h1)? };
        let b = unsafe { direct_view(&mut env, &frame2, w2, h2)? };
        imageops::merge_frames(&a, &b, is_ltr != 0, center_margin, bg_argb as u32)
    });
    match result {
        Ok(bytes) => out_bytes(&mut env, bytes),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_beginStrips(Object frame, int w, int h, int stripWidth, int stripBytes, String[] slot)`
/// -> a session handle, or 0 when the frame cannot be sliced.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1beginStrips<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    frame_buf: JObject<'local>,
    w: jint,
    h: jint,
    strip_width: jint,
    strip_bytes: jint,
    slot: JObjectArray<'local>,
) -> jlong {
    static NEXT_ID: AtomicI64 = AtomicI64::new(1);
    let result = run(|| {
        let w = usize::try_from(w).map_err(|_| "w < 0")?;
        let h = usize::try_from(h).map_err(|_| "h < 0")?;
        let strip_width = usize::try_from(strip_width).map_err(|_| "stripWidth < 0")?;
        if w == 0 || h == 0 || strip_width == 0 {
            return Err("empty strip geometry".into());
        }
        let buf: &JByteBuffer<'local> = (&frame_buf).into();
        let ptr = env
            .get_direct_buffer_address(buf)
            .map_err(|_| "frame buffer is not direct".to_string())? as *const u8;
        let capacity = env
            .get_direct_buffer_capacity(buf)
            .map_err(|_| "frame buffer has no capacity".to_string())?;
        let len = w
            .checked_mul(h)
            .and_then(|n| n.checked_mul(4))
            .ok_or_else(|| format!("frame dimensions {w}x{h} overflow"))?;
        if capacity != len {
            return Err(format!(
                "frame buffer holds {capacity} bytes, {w}x{h} RGBA needs {len}: not an RGBA frame"
            ));
        }
        // SAFETY: the driver (the Coil decoder) keeps the frame open and
        // ends the session inside the same scope, so `ptr` stays valid
        // across the session's calls.
        let strip_bytes = usize::try_from(strip_bytes).unwrap_or(strips::STRIP_BYTES);
        let session = unsafe { strips::StripSession::new(ptr, w, h, strip_width, strip_bytes)? };
        let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
        with_sessions(|map| map.insert(id, session));
        Ok(id)
    });
    match result {
        Ok(id) => id as jlong,
        Err(message) => {
            report(&mut env, &slot, &message);
            0
        }
    }
}

/// `TachirisRsNative.n_stripInfo(long handle)` -> `int[] {count, stripWidth, h0…h(count-1)}`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1stripInfo<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jintArray {
    let mut out: Vec<jint> = vec![0];
    with_sessions(|map| {
        if let Some(session) = map.get_mut(&handle) {
            out = vec![session.strip_count() as jint, session.strip_width() as jint];
            out.extend(session.heights().iter().map(|&h| h as jint));
        }
    });
    out_ints(&mut env, out)
}

/// `TachirisRsNative.n_nextStrip(long handle, String[] slot)` -> that strip's ARGB pixels.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1nextStrip<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    slot: JObjectArray<'local>,
) -> jintArray {
    let result = run(|| {
        with_sessions(|map| match map.get_mut(&handle) {
            // SAFETY: the session's frame pointer is valid until the driver
            // ends it (see n_beginStrips).
            Some(session) => Ok(unsafe { session.next_strip() }),
            None => Err("unknown strip session handle".into()),
        })
    });
    match result {
        Ok(Some(pixels)) => {
            let ints: Vec<jint> = pixels.iter().map(|&p| p as jint).collect();
            out_ints(&mut env, ints)
        }
        Ok(None) => out_ints(&mut env, Vec::new()),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_endStrips(long handle)`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1endStrips<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    with_sessions(|map| {
        map.remove(&handle);
    });
}

/// `TachirisRsNative.n_smartLibrarySearch(String title, String[] ogTitles, double threshold, String[] slot)`
/// -> the best index, or -1.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1smartLibrarySearch<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    title: JString<'local>,
    titles: JObjectArray<'local>,
    threshold: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jint {
    let result = run(|| {
        let title: String = env
            .get_string(&title)
            .map_err(|e| format!("bad title argument: {e}"))?
            .into();
        let len = env
            .get_array_length(&titles)
            .map_err(|e| format!("bad titles array: {e}"))?;
        let mut og_titles = Vec::with_capacity(len as usize);
        for i in 0..len {
            let elem = env
                .get_object_array_element(&titles, i)
                .map_err(|e| format!("titles[{i}]: {e}"))?;
            if elem.is_null() {
                og_titles.push(String::new());
                continue;
            }
            let s: JString = elem.into();
            let text: String = env
                .get_string(&s)
                .map_err(|e| format!("titles[{i}]: {e}"))?
                .into();
            og_titles.push(text);
        }
        let refs: Vec<&str> = og_titles.iter().map(|s| s.as_str()).collect();
        Ok(fuzzy::smart_library_search(&title, &refs, threshold))
    });
    match result {
        Ok(Some((idx, _))) => idx as jint,
        Ok(None) => -1,
        Err(message) => {
            report(&mut env, &slot, &message);
            -2
        }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn library_loads() {
        // The cdylib entry points are exercised on device; the pure logic
        // behind them carries the coverage (frame, imageops, strips, fuzzy).
        assert_eq!(env!("CARGO_PKG_NAME"), "tachiris-rs");
    }
}
