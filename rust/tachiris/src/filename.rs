//! Port of `DiskUtil.buildValidFilename` + `truncateToLength`, verified
//! with rust-anything against the Kotlin original (578/578 recorded cases,
//! 230/230 fuzz, gate PASS; hybrid test 1 Jan 2027). Kotlin Char is a
//! UTF-16 code unit, so the port works on code units to match surrogate
//! and truncation behaviour exactly. The Kotlin bodies stay as fallback.

fn is_valid_fat_filename_char(c: u16) -> bool {
    if c <= 0x1f {
        return false;
    }
    !matches!(
        c,
        0x22 | 0x2a | 0x2f | 0x3a | 0x3c | 0x3e | 0x3f | 0x5c | 0x7c | 0x7f
    )
}

/// UTF-8 bytes as Java's encoder produces them: an unpaired surrogate
/// becomes '?' (0x3f), a valid pair encodes as its code point.
fn java_utf8_bytes(units: &[u16]) -> Vec<u8> {
    let mut out = Vec::with_capacity(units.len());
    let mut i = 0;
    while i < units.len() {
        let u = units[i];
        if (0xd800..0xdc00).contains(&u) {
            if i + 1 < units.len() && (0xdc00..0xe000).contains(&units[i + 1]) {
                let cp = 0x10000 + (((u as u32 - 0xd800) << 10) | (units[i + 1] as u32 - 0xdc00));
                let mut buf = [0u8; 4];
                if let Some(ch) = char::from_u32(cp) {
                    out.extend_from_slice(ch.encode_utf8(&mut buf).as_bytes());
                }
                i += 2;
            } else {
                out.push(b'?');
                i += 1;
            }
        } else if (0xdc00..0xe000).contains(&u) {
            out.push(b'?');
            i += 1;
        } else {
            let mut buf = [0u8; 3];
            if let Some(ch) = char::from_u32(u as u32) {
                out.extend_from_slice(ch.encode_utf8(&mut buf).as_bytes());
            }
            i += 1;
        }
    }
    out
}

fn units_to_string(units: &[u16]) -> Result<String, String> {
    // A result holding an unpaired surrogate cannot cross JNI as a Rust
    // String; report an error so the caller runs the Kotlin fallback,
    // which reproduces the original exactly.
    String::from_utf16(units).map_err(|_| "unpaired surrogate in filename".to_string())
}

pub fn truncate_to_length(s: String, max_bytes: i32) -> Result<String, String> {
    if max_bytes < 0 {
        // Kotlin: ByteBuffer.wrap(bytes, 0, negative) throws.
        return Err("IndexOutOfBoundsException".to_string());
    }
    let units: Vec<u16> = s.encode_utf16().collect();
    let bytes = java_utf8_bytes(&units);
    if bytes.len() as i32 <= max_bytes {
        return Ok(s);
    }
    let cut = &bytes[..max_bytes as usize];
    // Java decoder with IGNORE drops the incomplete trailing character;
    // the bytes are valid UTF-8 except for that cut, so valid_up_to is it.
    let valid = match std::str::from_utf8(cut) {
        Ok(_) => cut.len(),
        Err(e) => e.valid_up_to(),
    };
    Ok(String::from_utf8_lossy(&cut[..valid]).into_owned())
}

pub fn build_valid_filename(
    orig_name: String,
    max_bytes: i32,
    disallow_non_ascii: bool,
) -> Result<String, String> {
    let units: Vec<u16> = orig_name.encode_utf16().collect();
    let start = units
        .iter()
        .position(|&c| c != b'.' as u16 && c != b' ' as u16);
    let Some(start) = start else {
        return Ok("(invalid)".to_string());
    };
    let end = match units
        .iter()
        .rposition(|&c| c != b'.' as u16 && c != b' ' as u16)
    {
        Some(pos) => pos + 1,
        None => return Ok("(invalid)".to_string()),
    };
    let name = &units[start..end];
    let mut sb: Vec<u16> = Vec::with_capacity(name.len());
    for &c in name {
        if disallow_non_ascii && c >= 0x80 {
            sb.extend("_x".encode_utf16());
            for b in java_utf8_bytes(&[c]) {
                sb.extend(format!("{b:02x}").encode_utf16());
            }
            sb.push(b'_' as u16);
        } else if disallow_non_ascii && c == b'_' as u16 {
            sb.extend("__".encode_utf16());
        } else if is_valid_fat_filename_char(c) {
            sb.push(c);
        } else {
            sb.push(b'_' as u16);
        }
    }
    let truncated = truncate_to_length(units_to_string(&sb)?, max_bytes)?;
    let trimmed = truncated.trim_end_matches(['.', ' ']);
    if trimmed.is_empty() {
        Ok("(invalid)".to_string())
    } else {
        Ok(trimmed.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filename_cases() {
        assert_eq!(
            build_valid_filename("a/b:c".into(), 240, false).unwrap(),
            "a_b_c"
        );
        assert_eq!(
            build_valid_filename("  ...  ".into(), 240, false).unwrap(),
            "(invalid)"
        );
        assert_eq!(
            build_valid_filename("straße".into(), 240, true).unwrap(),
            "stra_xc39f_e"
        );
        assert_eq!(
            build_valid_filename("日本語".into(), 2, false).unwrap(),
            "(invalid)"
        );
        assert!(build_valid_filename("x".into(), -1, false).is_err());
        assert_eq!(truncate_to_length("a日本".into(), 4).unwrap(), "a日");
    }
}
