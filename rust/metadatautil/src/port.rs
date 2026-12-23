//! The Rust port of `src/main/kotlin/exh/metadata/MetadataUtil.kt`.
//!
//! Ported from TachiyomiSY `source-api/src/main/kotlin/exh/metadata/MetadataUtil.kt`
//! (the copy bridged here differs only by two `@JvmStatic` annotations, which
//! rust-anything requires to see the exports; behavior is unchanged).

#![forbid(unsafe_code)]

/// Port of `humanReadableByteCount` (`src/main/kotlin/exh/metadata/MetadataUtil.kt:13`).
pub fn human_readable_byte_count(bytes: i64, si: bool) -> Result<String, String> {
    let unit: i64 = if si { 1000 } else { 1024 };
    if bytes < unit {
        return Ok(format!("{bytes} B"));
    }
    // Kotlin: (ln(bytes.toDouble()) / ln(unit.toDouble())).toInt()  (truncation)
    let exp = ((bytes as f64).ln() / (unit as f64).ln()) as i32;
    // Kotlin: (if (si) "kMGTPE" else "KMGTPE")[exp - 1] + if (si) "" else "i"
    // Indexing past the end throws StringIndexOutOfBoundsException there.
    let prefixes: &[u8] = if si { b"kMGTPE" } else { b"KMGTPE" };
    let idx = exp - 1;
    if idx < 0 || idx as usize >= prefixes.len() {
        return Err(format!(
            "StringIndexOutOfBoundsException: String index out of range: {idx}"
        ));
    }
    let pre = prefixes[idx as usize] as char;
    let suffix = if si { "" } else { "i" };
    // Kotlin: String.format("%.1f %sB", bytes / unit.toDouble().pow(exp.toDouble()), pre)
    // Java's Formatter rounds HALF_UP; Rust's {:.1} rounds half-to-even, so
    // format with spare digits and round the decimal text half-up instead.
    let value = bytes as f64 / (unit as f64).powf(exp as f64);
    Ok(format!(
        "{} {pre}{suffix}B",
        format_one_decimal_half_up(value)
    ))
}

/// `%.1f` with Java Formatter semantics (HALF_UP) for the non-negative,
/// finite values `human_readable_byte_count` produces.
fn format_one_decimal_half_up(value: f64) -> String {
    let text = format!("{value:.10}");
    let (int_part, frac_part) = text.split_once('.').unwrap_or((text.as_str(), ""));
    let mut int_digits: Vec<u8> = int_part.bytes().collect();
    let frac: Vec<u8> = frac_part.bytes().collect();
    let mut first = frac.first().copied().unwrap_or(b'0');
    // Round up when the dropped tail is at least half of the last kept digit.
    if frac.get(1).is_some_and(|d| *d >= b'5') {
        if first == b'9' {
            first = b'0';
            let mut i = int_digits.len();
            loop {
                if i == 0 {
                    int_digits.insert(0, b'1');
                    break;
                }
                i -= 1;
                if int_digits[i] == b'9' {
                    int_digits[i] = b'0';
                } else {
                    int_digits[i] += 1;
                    break;
                }
            }
        } else {
            first += 1;
        }
    }
    format!("{}.{}", String::from_utf8_lossy(&int_digits), first as char)
}

/// Port of `parseHumanReadableByteCount` (`src/main/kotlin/exh/metadata/MetadataUtil.kt:29`).
pub fn parse_human_readable_byte_count(bytes: String) -> Result<Option<f64>, String> {
    // Kotlin: bytes.substringBefore(' ').toDouble()
    let head = bytes.split(' ').next().unwrap_or("");
    let ret = parse_kotlin_double(head)?;
    // Kotlin: when (bytes.substringAfter(' ')) — with no ' ', substringAfter
    // returns the whole string, which matches no unit and yields null.
    let tail = match bytes.split_once(' ') {
        Some((_, rest)) => rest,
        None => bytes.as_str(),
    };
    const KB: f64 = 1000.0;
    const KIB: f64 = 1024.0;
    let factor = match tail {
        "GB" => KB * KB * 1000.0,
        "GiB" => KIB * KIB * 1024.0,
        "MB" => KB * 1000.0,
        "MiB" => KIB * 1024.0,
        "KB" => KB,
        "KiB" => KIB,
        _ => return Ok(None),
    };
    Ok(Some(ret * factor))
}

/// Kotlin `String.toDouble()` is `Double.parseDouble`: it trims, accepts a
/// trailing `f`/`F`/`d`/`D`, `NaN` and `Infinity`, and throws
/// NumberFormatException otherwise.
fn parse_kotlin_double(text: &str) -> Result<f64, String> {
    let trimmed = text.trim();
    let body = trimmed
        .strip_suffix(['f', 'F', 'd', 'D'])
        .unwrap_or(trimmed);
    let parsed = match body {
        "NaN" | "+NaN" | "-NaN" => Some(f64::NAN),
        "Infinity" | "+Infinity" => Some(f64::INFINITY),
        "-Infinity" => Some(f64::NEG_INFINITY),
        _ => body
            .parse::<f64>()
            .ok()
            .filter(|_| is_decimal_literal(body)),
    };
    parsed.ok_or_else(|| {
        if trimmed.is_empty() {
            "NumberFormatException: empty String".to_string()
        } else {
            format!("NumberFormatException: For input string: \"{text}\"")
        }
    })
}

/// `Double.parseDouble` rejects things Rust's parser accepts (`inf`, hex
/// without the Java form, underscores in some positions); keep to the
/// decimal grammar both share: sign, digits, '.', exponent.
fn is_decimal_literal(text: &str) -> bool {
    let bytes = text.as_bytes();
    let mut i = 0;
    if i < bytes.len() && (bytes[i] == b'+' || bytes[i] == b'-') {
        i += 1;
    }
    let mut digits = 0;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
        digits += 1;
    }
    if i < bytes.len() && bytes[i] == b'.' {
        i += 1;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
            digits += 1;
        }
    }
    if digits == 0 {
        return false;
    }
    if i < bytes.len() && (bytes[i] == b'e' || bytes[i] == b'E') {
        i += 1;
        if i < bytes.len() && (bytes[i] == b'+' || bytes[i] == b'-') {
            i += 1;
        }
        let mut exp_digits = 0;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
            exp_digits += 1;
        }
        if exp_digits == 0 {
            return false;
        }
    }
    i == bytes.len()
}
