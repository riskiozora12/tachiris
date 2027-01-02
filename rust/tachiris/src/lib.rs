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

pub mod filename;
pub mod frame;
mod fuzzy;
pub mod imageops;
pub mod strips;
pub mod wave1;
pub mod wave2;
pub mod wave3;
pub mod wave4;
pub mod wave5;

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
    let (kind, text) = message
        .split_once(": ")
        .filter(|(k, _)| {
            !k.is_empty()
                && k.starts_with(|c: char| c.is_ascii_alphabetic())
                && k.chars()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '$'))
        })
        .unwrap_or(("", message));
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
    env.convert_byte_array(bytes)
        .map_err(|e| format!("bad byte[] argument: {e}"))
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

/// `TachirisRsNative.n_buildValidFilename(String name, int maxBytes,
/// boolean disallowNonAscii, String[] slot)` -> the safe filename, or null
/// with the slot set (the Kotlin fallback then runs).
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1buildValidFilename<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    name: JString<'local>,
    max_bytes: jint,
    disallow_non_ascii: jni::sys::jboolean,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let name: String = env
            .get_string(&name)
            .map_err(|e| format!("bad name argument: {e}"))?
            .into();
        filename::build_valid_filename(name, max_bytes, disallow_non_ascii != 0)
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// `TachirisRsNative.n_wave1(int op, String a, String b, long num, double dbl,
/// String[] slot)` -> encoded result, or null with the slot set (the Kotlin
/// fallback then runs). One dispatch entry for the wave-1 pure units keeps
/// the JNI surface (and R8 keep rules) to a single native method; results
/// are encoded as strings: nullable strings get a \u{1} prefix, a lone
/// \u{0} is a legitimate null, booleans are "1"/"0", numbers decimal, and
/// chapterToDouble returns the f64 bit pattern so NaN stays unambiguous.
/// Op codes are defined in RustWave1.kt and must stay in sync.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1wave1<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    op: jint,
    a: JString<'local>,
    b: JString<'local>,
    num: jlong,
    dbl: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let a: String = env
            .get_string(&a)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let b: String = env
            .get_string(&b)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let nullable = |v: Option<String>| match v {
            Some(text) => format!("\u{1}{text}"),
            None => "\u{0}".to_string(),
        };
        match op {
            0 => wave1::byte_size(a).map(|v| v.to_string()),
            1 => wave1::take_bytes(a, num),
            2 => wave1::null_if_blank(a).map(nullable),
            3 => wave1::trim_or_null(a).map(nullable),
            4 => wave1::chapter_to_double(a).map(|v| v.to_bits().to_string()),
            5 => wave1::chapter_from_double(dbl).map(nullable),
            6 => wave1::legacy_lang_of(a),
            7 => wave1::language_of(a),
            8 => wave1::is_host_in_domain(a, b).map(|v| if v { "1" } else { "0" }.to_string()),
            9 => wave1::is_same_site_as(a, b).map(|v| if v { "1" } else { "0" }.to_string()),
            10 => wave1::manga_id_from_url(a),
            11 => wave1::chapter_id_from_url(a),
            12 => wave1::hid_to_long(a).map(|v| v.to_string()),
            13 => wave1::long_to_hid(num),
            14 => {
                let (namespace, name, kind) = wave1::parse_tag_parts(&a);
                let namespace = namespace.unwrap_or_default();
                Ok(format!(
                    "{}:{}:{}:{kind}",
                    namespace.encode_utf16().count(),
                    namespace,
                    name
                ))
            }
            15 => wave1::wrap_tag(a, b),
            16 => wave1::wrap_tag_hitomi(a, b),
            17 => wave1::wrap_tag_n_hentai(a, b),
            _ => Err(format!("unknown wave1 op {op}")),
        }
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// Wave-2 dispatch, same encoding as n_wave1; op codes in RustWave2.kt.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1wave2<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    op: jint,
    a: JString<'local>,
    b: JString<'local>,
    num: jlong,
    dbl: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let a: String = env
            .get_string(&a)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let b: String = env
            .get_string(&b)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let nullable = |v: Option<String>| match v {
            Some(text) => format!("\u{1}{text}"),
            None => "\u{0}".to_string(),
        };
        let boolean = |v: bool| if v { "1" } else { "0" }.to_string();
        match op {
            0 => wave2::format_number(dbl),
            1 => wave2::parse_part(a).map(|v| v.to_string()),
            2 => wave2::parse_chapter_name(a).map(nullable),
            3 => wave2::volume_from_name(a).map(nullable),
            4 => wave2::is_bonus_name(a).map(boolean),
            5 => wave2::is_prologue_name(a).map(boolean),
            6 => wave2::clean_chapter_name(a, b),
            7 => wave2::truncate_to_length(a, num),
            8 => wave2::build_valid_filename_legacy_hex(a, num),
            9 => wave2::md_lang_from_iso(a).map(nullable),
            10 => wave2::md_lang_from_ext(a).map(nullable),
            11 => wave2::is_non_hentai_tag(a).map(boolean),
            12 => wave2::is_hentai_tag(a).map(boolean),
            13 => wave2::is_hentai_source(a).map(boolean),
            14 => wave2::is_manga_tag(a).map(boolean),
            15 => wave2::is_manhua_tag(a).map(boolean),
            16 => wave2::is_manhwa_tag(a).map(boolean),
            17 => wave2::is_comic_tag(a).map(boolean),
            18 => wave2::is_webtoon_tag(a).map(boolean),
            19 => wave2::format_chapter_number_display(dbl),
            20 => wave2::manga_status_from_code(num),
            21 => wave2::content_rating_from_code(num).map(nullable),
            22 => wave2::preferred_reading_mode_from_code(num).map(nullable),
            23 => wave2::sha256_hex(a),
            24 => wave2::md5_hex(a),
            25 => wave2::hash_key_for_disk(a),
            _ => Err(format!("unknown wave2 op {op}")),
        }
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// Wave-3 dispatch, same encoding as n_wave1; op codes in RustWave3.kt.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1wave3<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    op: jint,
    a: JString<'local>,
    b: JString<'local>,
    num: jlong,
    _dbl: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let a: String = env
            .get_string(&a)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let b: String = env
            .get_string(&b)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let nullable = |v: Option<String>| match v {
            Some(text) => format!("\u{1}{text}"),
            None => "\u{0}".to_string(),
        };
        let boolean = |v: bool| if v { "1" } else { "0" }.to_string();
        match op {
            0 => wave3::unescape_search_value(a),
            1 => wave3::is_word_at_search(a, num, b).map(boolean),
            2 => wave3::normalize_search_query(a),
            3 => wave3::tokenize_search_encoded(a),
            4 => wave3::is_request_header_safe(a, b).map(boolean),
            5 => wave3::user_agent_for_chrome_version(num),
            6 => wave3::sanitized_default_user_agent(a, num),
            7 => wave3::is_desktop_user_agent(a).map(boolean),
            8 => wave3::web_view_user_agent(a, b),
            9 => wave3::client_hint_profile_encoded(a),
            10 => wave3::chrome_brand_versions_encoded(num, a),
            11 => wave3::parse_retry_after_seconds(a).map(nullable),
            12 => wave3::is_private_key(a).map(boolean),
            13 => wave3::private_key_of(a),
            14 => wave3::is_app_state_key(a).map(boolean),
            15 => wave3::app_state_key_of(a),
            16 => wave3::follow_status_to_dex(a),
            17 => wave3::follow_status_from_dex(a),
            18 => wave3::follow_status_from_long(num),
            19 => wave3::is_image_name(a).map(boolean),
            20 => wave3::extension_from_mime_type(a).map(nullable),
            21 => wave3::image_extension_of(a),
            22 => wave3::encode_url_form(a),
            23 => wave3::parse_galleries_encoded(a, b),
            24 => wave3::boolean_to_long(num != 0).map(|v| v.to_string()),
            _ => Err(format!("unknown wave3 op {op}")),
        }
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// Wave-4 dispatch, same encoding as n_wave1; op codes in RustWave4.kt.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1wave4<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    op: jint,
    a: JString<'local>,
    b: JString<'local>,
    num: jlong,
    dbl: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let a: String = env
            .get_string(&a)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let b: String = env
            .get_string(&b)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let nullable = |v: Option<String>| match v {
            Some(text) => format!("\u{1}{text}"),
            None => "\u{0}".to_string(),
        };
        let boolean = |v: bool| if v { "1" } else { "0" }.to_string();
        let number = |v: i64| v.to_string();
        match op {
            0 => wave4::bangumi_to_api_status(num).map(number),
            1 => wave4::bangumi_from_api_status(num).map(number),
            2 => wave4::mangabaka_to_api_status(num),
            3 => wave4::mangabaka_from_api_status(a).map(number),
            4 => wave4::mangabaka_default_status(a).map(number),
            5 => wave4::mangabaka_store_default_status(a),
            6 => wave4::mal_to_api_status(num).map(nullable),
            7 => wave4::mal_from_api_status(a).map(number),
            8 => wave4::hikka_to_api_status(num),
            9 => wave4::hikka_from_api_status(a).map(number),
            10 => wave4::kitsu_to_api_status(num),
            11 => wave4::kitsu_from_api_status(a).map(number),
            12 => wave4::shikimori_to_api_status(num),
            13 => wave4::shikimori_from_api_status(a).map(number),
            14 => wave4::anilist_to_api_status(num),
            15 => wave4::anilist_from_api_status(a).map(number),
            16 => wave4::anilist_api_score(a, dbl),
            17 => wave4::md_parse_status(a).map(number),
            18 => wave4::sync_event_message(a),
            19 => wave4::library_status_group_order(a).map(number),
            20 => wave4::encryption_strength(a).map(number),
            21 => wave4::is_encryption_downgrade(a, b).map(boolean),
            22 => wave4::floor_to_int(dbl).map(number),
            23 => wave4::null_if_zero_long(num).map(|v| nullable(v.map(|n| n.to_string()))),
            _ => Err(format!("unknown wave4 op {op}")),
        }
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}

/// Wave-5 dispatch, same encoding as n_wave1; op codes in RustWave5.kt.
#[unsafe(no_mangle)]
pub extern "system" fn Java_rustanything_TachirisRsNative_n_1wave5<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    op: jint,
    a: JString<'local>,
    b: JString<'local>,
    num: jlong,
    dbl: jni::sys::jdouble,
    slot: JObjectArray<'local>,
) -> jstring {
    let result = run(|| {
        let a: String = env
            .get_string(&a)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let _b: String = env
            .get_string(&b)
            .map_err(|e| format!("bad argument: {e}"))?
            .into();
        let nullable = |v: Option<String>| match v {
            Some(text) => format!("\u{1}{text}"),
            None => "\u{0}".to_string(),
        };
        let boolean = |v: bool| if v { "1" } else { "0" }.to_string();
        let number = |v: i64| v.to_string();
        let double = |v: f64| wave5::java_double_to_string(v);
        match op {
            0 => wave5::anilist_index_to_score(&a, num).map(double),
            1 => Ok(nullable(wave5::anilist_display_score_special(&a, dbl))),
            2 => wave5::kitsu_index_to_score(&a, num).map(double),
            3 => wave5::kitsu_display_score(&a, dbl),
            4 => wave5::mangabaka_index_to_score(&a, num).map(double),
            5 => wave5::manga_updates_index_to_score(num).map(double),
            6 => Ok(wave5::manga_updates_display_score(dbl)),
            7 => Ok(wave5::score_int_display(dbl)),
            8 => Ok(boolean(wave5::has_sensitive_url_parts(&a))),
            9 => Ok(wave5::normalize_data_saver_server(&a)),
            10 => wave5::tri_state_apply(&a, num != 0).map(boolean),
            11 => Ok(nullable(
                wave5::default_reader_type_flag(&a).map(|v| v.to_string()),
            )),
            12 => Ok(double(wave5::to_chapter_number(Some(&a)))),
            13 => Ok(nullable(wave5::to_scanlator_joined(&a))),
            14 => wave5::content_access_code(&a).map(number),
            15 => Ok(wave5::content_access_of(num, dbl != 0.0)),
            16 => Ok(number(wave5::library_sort_type_flag(num))),
            17 => Ok(number(wave5::library_sort_direction_flag(num))),
            18 => Ok(nullable(wave5::manga_tracker_name_from_key(&a))),
            19 => wave5::chapter_dedup_keep_ids(&a, num),
            20 => Ok(number(wave5::next_unread_index(
                &a,
                num & 2 != 0,
                num & 1 != 0,
            ))),
            _ => Err(format!("unknown wave5 op {op}")),
        }
    });
    match result {
        Ok(text) => out_string(&mut env, &text),
        Err(message) => {
            report(&mut env, &slot, &message);
            std::ptr::null_mut()
        }
    }
}
