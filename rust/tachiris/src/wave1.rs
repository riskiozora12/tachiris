//! Wave-1 pure units ported from Kotlin (StringExtensions, StringUtil,
//! ChapterRecognition numbers, SourceLanguage, CredentialHeaders host
//! checks, MdUtil ids, ComickUtil HID, SourceTagsUtil tags), verified with
//! rust-anything: 3949/3949 recorded cases, 2441/2441 fuzz, gate PASS.
//! Kotlin bodies stay as fallbacks at every call site.
#![forbid(unsafe_code)]

/// Kotlin Char.isWhitespace (Character.isWhitespace or isSpaceChar).
fn ws(c: char) -> bool {
    matches!(c, '\u{9}'..='\u{D}' | '\u{1C}'..='\u{1F}' | ' ' | '\u{A0}' | '\u{1680}'
        | '\u{2000}'..='\u{200A}' | '\u{2028}' | '\u{2029}' | '\u{202F}' | '\u{205F}' | '\u{3000}')
}
fn trim(s: &str) -> &str {
    s.trim_matches(ws)
}
fn blank(s: &str) -> bool {
    s.chars().all(ws)
}

/// Java String.toLowerCase (locale-invariant), including final sigma.
fn lower(s: &str) -> String {
    let ch: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    for (i, &c) in ch.iter().enumerate() {
        if c == 'Σ' {
            // Java final-sigma: cased letter before, none after, skipping
            // only case-ignorable chars (combining marks, apostrophes).
            let ignorable = |x: char| {
                matches!(x, '\'' | '\u{2019}' | '\u{300}'..='\u{36F}' | '\u{483}'..='\u{489}'
                    | '\u{591}'..='\u{5BD}' | '\u{610}'..='\u{61A}' | '\u{64B}'..='\u{65F}'
                    | '\u{20D0}'..='\u{20F0}' | '\u{FE20}'..='\u{FE2F}' | '\u{AD}' | '\u{600}'..='\u{605}'
                    | '\u{61C}' | '\u{6DD}' | '\u{70F}' | '\u{180E}' | '\u{200B}'..='\u{200F}'
                    | '\u{202A}'..='\u{202E}' | '\u{2060}'..='\u{2064}' | '\u{2066}'..='\u{206F}'
                    | '\u{FEFF}' | '\u{FFF9}'..='\u{FFFB}')
            };
            let cased = |x: char| x.is_lowercase() || x.is_uppercase();
            let before = ch[..i].iter().rev().find(|x| !ignorable(**x));
            let after = ch[i + 1..].iter().find(|x| !ignorable(**x));
            let fin = before.is_some_and(|x| cased(*x)) && !after.is_some_and(|x| cased(*x));
            out.push(if fin { 'ς' } else { 'σ' });
        } else {
            out.extend(c.to_lowercase());
        }
    }
    out
}

pub fn byte_size(s: String) -> Result<i64, String> {
    Ok(s.len() as i64)
}

pub fn take_bytes(s: String, n: i64) -> Result<String, String> {
    let b = s.as_bytes();
    if b.len() as i64 <= n {
        Ok(s)
    } else if n < 0 {
        Err(format!(
            "IllegalArgumentException: startIndex: 0 > endIndex: {n}"
        ))
    } else {
        Ok(String::from_utf8_lossy(&b[..n as usize]).replace('\u{FFFD}', ""))
    }
}

pub fn null_if_blank(s: String) -> Result<Option<String>, String> {
    Ok(if blank(&s) { None } else { Some(s) })
}

pub fn trim_or_null(s: String) -> Result<Option<String>, String> {
    let t = trim(&s);
    Ok(if blank(t) { None } else { Some(t.into()) })
}

/// Java Double.parseDouble acceptance.
fn parse_double(text: &str) -> Result<f64, String> {
    let t = text.trim_matches(|c: char| c <= ' ');
    let err = || format!("NumberFormatException: For input string: \"{text}\"");
    let (sign, body) = match t.strip_prefix('-') {
        Some(b) => (-1.0, b),
        None => (1.0, t.strip_prefix('+').unwrap_or(t)),
    };
    match body {
        "NaN" => return Ok(f64::NAN),
        "Infinity" => return Ok(sign * f64::INFINITY),
        _ => {}
    }
    let body = body.strip_suffix(['f', 'F', 'd', 'D']).unwrap_or(body);
    if let Some(hex) = body.strip_prefix("0x").or_else(|| body.strip_prefix("0X")) {
        let (mant, exp) = hex.split_once(['p', 'P']).ok_or_else(err)?;
        let exp: i32 = exp.parse().map_err(|_| err())?;
        let (ip, fp) = mant.split_once('.').unwrap_or((mant, ""));
        if ip.is_empty() && fp.is_empty() {
            return Err(err());
        }
        let mut v = 0.0;
        for c in ip.chars() {
            v = v * 16.0 + c.to_digit(16).ok_or_else(err)? as f64;
        }
        let mut scale = 1.0 / 16.0;
        for c in fp.chars() {
            v += c.to_digit(16).ok_or_else(err)? as f64 * scale;
            scale /= 16.0;
        }
        return Ok(sign * v * 2f64.powi(exp));
    }
    // Decimal grammar check, then Rust's correctly-rounded parser.
    let b = body.as_bytes();
    let mut i = 0;
    let mut digits = 0;
    while i < b.len() && b[i].is_ascii_digit() {
        i += 1;
        digits += 1;
    }
    if i < b.len() && b[i] == b'.' {
        i += 1;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
            digits += 1;
        }
    }
    if digits == 0 {
        return Err(err());
    }
    if i < b.len() && (b[i] == b'e' || b[i] == b'E') {
        i += 1;
        if i < b.len() && (b[i] == b'+' || b[i] == b'-') {
            i += 1;
        }
        let start = i;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
        if i == start {
            return Err(err());
        }
    }
    if i != b.len() {
        return Err(err());
    }
    body.parse::<f64>().map(|v| sign * v).map_err(|_| err())
}

pub fn chapter_to_double(number: String) -> Result<f64, String> {
    let last = number
        .chars()
        .last()
        .ok_or_else(|| "NoSuchElementException: Char sequence is empty.".to_string())?;
    let letter = last.is_alphabetic().then_some(last);
    let stripped = letter.map_or(&*number, |l| number.strip_suffix(l).unwrap_or(&number));
    let value = parse_double(stripped)?;
    Ok(match letter.map(|l| l as i64 - 'a' as i64 + 1) {
        None => value,
        Some(_) if number.contains('.') => value,
        Some(t) if t < 10 => value + t as f64 / 10.0,
        Some(t) => value + 0.9 + (t - 9) as f64 / 1000.0,
    })
}

pub fn chapter_from_double(v: f64) -> Result<Option<String>, String> {
    if !v.is_finite() || !(v == -2.0 || v > -1.0) {
        return Ok(None);
    }
    // Kotlin toBigDecimal() = BigDecimal(toString()): shortest round-trip
    // decimal, setScale(6, HALF_EVEN). Below 1e15 the exact-binary fixed
    // formatting rounds the same way (diff+fuzz prove it on the cases);
    // above it the value is an integer, so expand the shortest mantissa.
    if v.abs() < 1e15 {
        let text = format!("{v:.6}");
        let text = text.trim_end_matches('0').trim_end_matches('.');
        return Ok(Some(if text == "-0" || text.is_empty() {
            "0".into()
        } else {
            text.into()
        }));
    }
    let sci = format!("{v:e}");
    let (mant, exp) = sci.split_once('e').unwrap_or((&sci, "0"));
    let exp: usize = exp.parse().unwrap_or(0);
    let negative = mant.starts_with('-');
    let mant = mant.trim_start_matches(['-', '+']);
    let (ip, fp) = mant.split_once('.').unwrap_or((mant, ""));
    let mut digits = format!("{ip}{fp}");
    while digits.len() <= exp {
        digits.push('0');
    }
    Ok(Some(if negative {
        format!("-{digits}")
    } else {
        digits
    }))
}

pub fn legacy_lang_of(language: String) -> Result<String, String> {
    Ok(match language.as_str() {
        "mul" => "all".into(),
        "und" => "other".into(),
        _ => language,
    })
}
pub fn language_of(lang: String) -> Result<String, String> {
    Ok(match lang.as_str() {
        "all" => "mul".into(),
        "other" => "und".into(),
        _ => lang,
    })
}

pub fn is_host_in_domain(host: String, domain: String) -> Result<bool, String> {
    let norm = |s: &str| {
        let l = lower(trim(s));
        l.strip_suffix('.').unwrap_or(&l).to_string()
    };
    let (h, p) = (norm(&host), norm(&domain));
    Ok(!h.is_empty() && !p.is_empty() && (h == p || h.ends_with(&format!(".{p}"))))
}

pub fn is_same_site_as(host: String, other_host: String) -> Result<bool, String> {
    Ok(
        is_host_in_domain(host.clone(), other_host.clone())?
            || is_host_in_domain(other_host, host)?,
    )
}

pub fn manga_id_from_url(url: String) -> Result<String, String> {
    let t = url.trim_end_matches('/');
    Ok(t.rsplit('/').next().unwrap_or(t).into())
}
pub fn chapter_id_from_url(url: String) -> Result<String, String> {
    Ok(url.rsplit('/').next().unwrap_or(&url).into())
}

pub fn hid_to_long(s: String) -> Result<i64, String> {
    if s.encode_utf16().count() != 8 {
        return Err(format!(
            "IllegalArgumentException: HID must be 8 characters for decoding, got {}: {s}",
            s.encode_utf16().count()
        ));
    }
    let bytes = s.as_bytes();
    let pad = bytes.iter().rev().take_while(|&&b| b == b'=').count();
    if pad > 2 {
        return Err("IllegalArgumentException: Illegal base64 ending sequence".into());
    }
    let (mut acc, mut buffer, mut bits) = (0i64, 0u32, 0);
    for &b in &bytes[..bytes.len() - pad] {
        let v = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'-' => 62,
            b'_' => 63,
            _ => {
                return Err(format!(
                    "IllegalArgumentException: Illegal base64 character {:x}",
                    b as i8
                ));
            }
        };
        buffer = (buffer << 6) | v as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            acc = (acc << 8) | ((buffer >> bits) & 0xFF) as i64;
        }
    }
    Ok(acc)
}

pub fn long_to_hid(value: i64) -> Result<String, String> {
    if !(0..(1i64 << 48)).contains(&value) {
        return Err(format!(
            "IllegalArgumentException: Long not in 48-bit range for HID conversion: {value}"
        ));
    }
    const A: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let bytes: Vec<u8> = (0..6).map(|i| (value >> (8 * (5 - i))) as u8).collect();
    let mut out = String::with_capacity(8);
    for c in bytes.chunks(3) {
        let n = ((c[0] as u32) << 16) | ((c[1] as u32) << 8) | c[2] as u32;
        for shift in [18, 12, 6, 0] {
            out.push(A[((n >> shift) & 63) as usize] as char);
        }
    }
    Ok(out)
}

pub fn parse_tag_joined(tag: String) -> Result<String, String> {
    let no_dash = tag.strip_prefix('-').unwrap_or(&tag);
    let ns = match no_dash.split_once(':') {
        Some((a, _)) => trim(a),
        None => "",
    };
    let ns = if blank(ns) { "" } else { ns };
    let name = trim(match tag.split_once(':') {
        Some((_, r)) => r,
        None => &tag,
    });
    Ok(format!(
        "{ns}|{name}|{}",
        if tag.starts_with('-') { 69 } else { 1 }
    ))
}

fn regex_space(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\u{B}' | '\u{C}' | '\r')
}

pub fn wrap_tag(namespace: String, tag: String) -> Result<String, String> {
    Ok(if tag.chars().any(regex_space) {
        format!("{namespace}:\"{tag}$\"")
    } else {
        format!("{namespace}:{tag}$")
    })
}
pub fn wrap_tag_hitomi(namespace: String, tag: String) -> Result<String, String> {
    Ok(if tag.chars().any(regex_space) {
        format!("{namespace}:{tag}")
            .chars()
            .map(|c| if regex_space(c) { '_' } else { c })
            .collect()
    } else {
        format!("{namespace}:{tag}")
    })
}
pub fn wrap_tag_n_hentai(namespace: String, tag: String) -> Result<String, String> {
    Ok(if tag.chars().any(regex_space) {
        if namespace == "tag" {
            format!("\"{tag}\"")
        } else {
            format!("{namespace}:\"{tag}\"")
        }
    } else {
        format!("{namespace}:{tag}")
    })
}

/// parseTag without the joined encoding: (namespace, name, type).
pub fn parse_tag_parts(tag: &str) -> (Option<String>, String, i32) {
    let no_dash = tag.strip_prefix('-').unwrap_or(tag);
    let ns = match no_dash.split_once(':') {
        Some((a, _)) => trim(a),
        None => "",
    };
    let namespace = if blank(ns) {
        None
    } else {
        Some(ns.to_string())
    };
    let name = trim(match tag.split_once(':') {
        Some((_, r)) => r,
        None => tag,
    })
    .to_string();
    (namespace, name, if tag.starts_with('-') { 69 } else { 1 })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wave1_spot_checks() {
        assert_eq!(chapter_to_double("19a".into()).unwrap(), 19.1);
        assert_eq!(chapter_from_double(19.1).unwrap().as_deref(), Some("19.1"));
        assert_eq!(chapter_from_double(-1.0).unwrap(), None);
        assert_eq!(long_to_hid(0).unwrap(), "AAAAAAAA");
        assert_eq!(hid_to_long("AAAAAAAA".into()).unwrap(), 0);
        assert!(is_host_in_domain("cdn.example.com".into(), "example.com".into()).unwrap());
        assert!(!is_host_in_domain("badexample.com".into(), "example.com".into()).unwrap());
        assert_eq!(
            take_bytes("a\u{65e5}\u{672c}".into(), 4).unwrap(),
            "a\u{65e5}"
        );
        assert_eq!(
            parse_tag_parts("-artist:some one"),
            (Some("artist".into()), "some one".into(), 69)
        );
    }
}
