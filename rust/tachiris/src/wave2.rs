#![forbid(unsafe_code)]

fn ws(c: char) -> bool {
    matches!(c, '\u{9}'..='\u{D}' | '\u{1C}'..='\u{1F}' | ' ' | '\u{A0}' | '\u{1680}'
        | '\u{2000}'..='\u{200A}' | '\u{2028}' | '\u{2029}' | '\u{202F}' | '\u{205F}' | '\u{3000}')
}
fn lower(s: &str) -> String {
    let ch: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    for (i, &c) in ch.iter().enumerate() {
        if c == 'Σ' {
            let before = ch[..i].iter().rev().find(|x| x.is_alphabetic() || ws(**x));
            let after = ch[i + 1..].iter().find(|x| x.is_alphabetic() || ws(**x));
            let fin = before.is_some_and(|x| x.is_alphabetic())
                && !after.is_some_and(|x| x.is_alphabetic());
            out.push(if fin { 'ς' } else { 'σ' });
        } else {
            out.extend(c.to_lowercase());
        }
    }
    out
}
fn contains_ci(hay: &str, needle: &str) -> bool {
    let h: Vec<char> = hay.chars().collect();
    let n: Vec<char> = needle.chars().collect();
    if n.is_empty() {
        return true;
    }
    h.windows(n.len()).any(|w| {
        w.iter().zip(&n).all(|(a, b)| {
            a == b || a.to_uppercase().eq(b.to_uppercase()) || a.to_lowercase().eq(b.to_lowercase())
        })
    })
}
fn word(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}
fn boundary(ch: &[char], i: usize) -> bool {
    let before = i > 0 && word(ch[i - 1]);
    let after = i < ch.len() && word(ch[i]);
    before != after
}
fn starts(ch: &[char], i: usize, pat: &str) -> bool {
    pat.chars()
        .enumerate()
        .all(|(k, c)| ch.get(i + k) == Some(&c))
}

pub fn format_number(value: f64) -> Result<String, String> {
    if !value.is_finite() {
        let c = if value.is_nan() { 'N' } else { 'I' };
        return Err(format!("NumberFormatException: Character {c} is neither a decimal digit number, decimal point, nor \"e\" notation exponential mark."));
    }
    if value.abs() < 1e15 {
        let text = format!("{value:.3}");
        let text = text.trim_end_matches('0').trim_end_matches('.');
        return Ok(if text == "-0" || text.is_empty() {
            "0".into()
        } else {
            text.into()
        });
    }
    let sci = format!("{value:e}");
    let (mant, exp) = sci.split_once('e').unwrap_or((&sci, "0"));
    let exp: usize = exp.parse().unwrap_or(0);
    let negative = mant.starts_with('-');
    let mant = mant.trim_start_matches(['-', '+']);
    let (ip, fp) = mant.split_once('.').unwrap_or((mant, ""));
    let mut digits = format!("{ip}{fp}");
    while digits.len() <= exp {
        digits.push('0');
    }
    Ok(if negative {
        format!("-{digits}")
    } else {
        digits
    })
}

pub fn parse_part(part: String) -> Result<i64, String> {
    let digits = part.strip_prefix(['+', '-']).unwrap_or(&part);
    let numeric = !digits.is_empty() && digits.chars().all(|c| c.is_ascii_digit());
    if numeric {
        if let Ok(v) = part.parse::<i32>() {
            return Ok(v as i64);
        }
    }
    Ok("i|ii|iii|iv|v|vi|vii|viii|ix|x"
        .split('|')
        .position(|r| r == part)
        .map_or(0, |i| i as i64 + 1))
}

struct NumMatch {
    end: usize,
    whole: String,
    decimal: String,
    alpha: String,
}
fn number_at(ch: &[char], i: usize) -> Option<NumMatch> {
    let mut j = i;
    while j < ch.len() && ch[j].is_ascii_digit() {
        j += 1;
    }
    if j == i {
        return None;
    }
    let whole: String = ch[i..j].iter().collect();
    let mut decimal = String::new();
    if j + 1 < ch.len() && ch[j] == '.' && ch[j + 1].is_ascii_digit() {
        let start = j;
        j += 1;
        while j < ch.len() && ch[j].is_ascii_digit() {
            j += 1;
        }
        decimal = ch[start..j].iter().collect();
    }
    let mut alpha = String::new();
    let astart = j;
    if j < ch.len() && ch[j] == '.' {
        j += 1;
    }
    let lstart = j;
    while j < ch.len() && ch[j].is_ascii_lowercase() {
        j += 1;
    }
    if j > lstart {
        alpha = ch[astart..j].iter().collect();
    } else {
        j = astart;
    }
    Some(NumMatch {
        end: j,
        whole,
        decimal,
        alpha,
    })
}
fn find_numbers(ch: &[char]) -> Vec<NumMatch> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < ch.len() {
        if let Some(m) = number_at(ch, i) {
            i = m.end.max(i + 1);
            out.push(m);
        } else {
            i += 1;
        }
    }
    out
}
fn recognized(m: &NumMatch) -> (f64, Option<char>) {
    let value: f64 = m.whole.parse().unwrap_or(f64::INFINITY);
    let value = value + m.decimal.parse::<f64>().unwrap_or(0.0);
    if m.decimal.is_empty() && m.alpha.contains("extra") {
        (value + 0.99, None)
    } else if m.decimal.is_empty() && m.alpha.contains("omake") {
        (value + 0.98, None)
    } else if m.decimal.is_empty() && m.alpha.contains("special") {
        (value + 0.97, None)
    } else {
        let a = m.alpha.trim_start_matches('.');
        let letter = {
            let mut it = a.chars();
            match (it.next(), it.next()) {
                (Some(c), None) if ('a'..='i').contains(&c) => Some(c),
                _ => None,
            }
        };
        (value, letter)
    }
}
fn volume_at(ch: &[char], i: usize) -> Option<(usize, String)> {
    if !boundary(ch, i) {
        return None;
    }
    let mut prefixes: Vec<usize> = Vec::new();
    for kw in ["volume", "vol", "season"] {
        if starts(ch, i, kw) {
            let mut j = i + kw.len();
            let mut opts = vec![j];
            if j < ch.len() && !(ch[j].is_ascii_lowercase() || ch[j].is_ascii_digit()) {
                opts.insert(0, j + 1);
            }
            for o in opts {
                j = o;
                while j < ch.len() && ch[j] == ' ' {
                    j += 1;
                }
                prefixes.push(j);
            }
            break;
        }
    }
    if ch[i] == 'v' || ch[i] == 's' {
        if ch.get(i + 1) == Some(&'.') {
            prefixes.push(i + 2);
        }
        prefixes.push(i + 1);
    }
    for j in prefixes {
        let mut k = j;
        while k < ch.len() && ch[k].is_ascii_digit() {
            k += 1;
        }
        if k == j {
            continue;
        }
        let mut ends = vec![k];
        if k + 1 < ch.len() && ch[k] == '.' && ch[k + 1].is_ascii_digit() {
            let mut e = k + 1;
            while e < ch.len() && ch[e].is_ascii_digit() {
                e += 1;
            }
            ends.insert(0, e);
        }
        for e in ends {
            if boundary(ch, e) {
                return Some((e, ch[j..e].iter().collect()));
            }
        }
    }
    None
}
fn find_volume(ch: &[char]) -> Option<(usize, usize, String)> {
    (0..ch.len()).find_map(|i| volume_at(ch, i).map(|(e, cap)| (i, e, cap)))
}
fn replace_volume(ch: &[char]) -> Vec<char> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < ch.len() {
        if let Some((e, _)) = volume_at(ch, i) {
            out.push(' ');
            i = e.max(i + 1);
        } else {
            out.push(ch[i]);
            i += 1;
        }
    }
    out
}
fn find_part(ch: &[char]) -> Option<(usize, usize, String)> {
    for i in 0..ch.len() {
        if !boundary(ch, i) || !starts(ch, i, "part") {
            continue;
        }
        let mut starts_at = vec![i + 4];
        if ch.get(i + 4) == Some(&'.') {
            starts_at.insert(0, i + 5);
        }
        for mut j in starts_at {
            while j < ch.len() && ch[j] == ' ' {
                j += 1;
            }
            let mut cands: Vec<usize> = Vec::new();
            let mut k = j;
            while k < ch.len() && ch[k].is_ascii_digit() {
                k += 1;
            }
            if k > j {
                cands.push(k);
            }
            for pat in ["iii", "ii", "i", "iv", "viii", "vii", "vi", "v", "ix", "x"] {
                if starts(ch, j, pat) {
                    cands.push(j + pat.len());
                }
            }
            cands.sort_by_key(|e| std::cmp::Reverse(*e));
            cands.dedup();
            for e in cands {
                if boundary(ch, e) {
                    return Some((i, e, ch[j..e].iter().collect()));
                }
            }
        }
    }
    None
}
fn parse_number(ch: &[char]) -> Option<(f64, Option<char>)> {
    let s: String = ch.iter().collect();
    let t = s.trim_matches(ws);
    let clean: Vec<char> = t
        .chars()
        .map(|c| if c == ',' || c == '-' { '.' } else { c })
        .collect();
    let mut stripped: Vec<char> = Vec::new();
    for i in 0..clean.len() {
        let c = clean[i];
        let java_ws = matches!(c, ' ' | '\t' | '\n' | '\u{B}' | '\u{C}' | '\r');
        if java_ws
            && (starts(&clean, i + 1, "extra")
                || starts(&clean, i + 1, "special")
                || starts(&clean, i + 1, "omake"))
        {
            continue;
        }
        stripped.push(c);
    }
    let numbers = find_numbers(&stripped);
    if numbers.len() > 1 {
        let without = replace_unwanted(&stripped);
        for i in 0..without.len() {
            if starts(&without, i, "ch.") {
                let mut j = i + 3;
                while j < without.len() && without[j] == ' ' {
                    j += 1;
                }
                if let Some(m) = number_at(&without, j) {
                    return Some(recognized(&m));
                }
            }
        }
        if let Some(m) = find_numbers(&without).first() {
            return Some(recognized(m));
        }
        return None;
    }
    numbers.first().map(recognized)
}
fn replace_unwanted(ch: &[char]) -> Vec<char> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < ch.len() {
        let mut matched = None;
        if boundary(ch, i) {
            for kw in ["ver", "version"] {
                if !starts(ch, i, kw) {
                    continue;
                }
                let j = i + kw.len();
                let mut opts = vec![j];
                if j < ch.len() && !ch[j].is_ascii_lowercase() {
                    opts.insert(0, j + 1);
                }
                for o in opts {
                    let mut k = o;
                    while k < ch.len() && ch[k].is_ascii_digit() {
                        k += 1;
                    }
                    if k > o {
                        matched = Some(k);
                        break;
                    }
                }
                if matched.is_some() {
                    break;
                }
            }
        }
        if let Some(e) = matched {
            i = e;
        } else {
            out.push(ch[i]);
            i += 1;
        }
    }
    out
}

pub fn parse_chapter_name(name: String) -> Result<Option<String>, String> {
    let ch: Vec<char> = name.chars().collect();
    let without = replace_volume(&ch);
    let result = if let Some((ps, pe, cap)) = find_part(&without) {
        let part_letter = parse_part(cap)
            .ok()
            .filter(|v| (1..=26).contains(v))
            .map(|v| char::from_u32('a' as u32 + v as u32 - 1).unwrap_or('a'));
        if let Some(letter) = part_letter {
            let mut rest = without.clone();
            rest.drain(ps..pe);
            match parse_number(&rest) {
                Some((v, None)) => Some((v, Some(letter))),
                Some(other) => Some(other),
                None => parse_number(&without),
            }
        } else {
            parse_number(&without)
        }
    } else {
        parse_number(&without)
    };
    Ok(result.map(|(v, l)| {
        format!(
            "{}:{}",
            v.to_bits(),
            l.map_or(String::new(), |c| c.to_string())
        )
    }))
}

pub fn volume_from_name(name: String) -> Result<Option<String>, String> {
    let ch: Vec<char> = name.chars().collect();
    Ok(find_volume(&ch).map(|(_, _, cap)| {
        cap.parse::<f64>()
            .unwrap_or(f64::INFINITY)
            .to_bits()
            .to_string()
    }))
}

pub fn is_bonus_name(name: String) -> Result<bool, String> {
    let ch: Vec<char> = name.chars().collect();
    Ok((0..ch.len()).any(|i| {
        boundary(&ch, i)
            && "extra|bonus|omake|special|side story|sidestory|afterword|interlude"
                .split('|')
                .any(|p| starts(&ch, i, p))
    }))
}
pub fn is_prologue_name(name: String) -> Result<bool, String> {
    let ch: Vec<char> = name.chars().collect();
    Ok((0..ch.len()).any(|i| {
        if !boundary(&ch, i) {
            return false;
        }
        for pat in ["prologue", "pilot"] {
            if starts(&ch, i, pat) && boundary(&ch, i + pat.len()) {
                return true;
            }
        }
        if starts(&ch, i, "one") {
            if starts(&ch, i + 3, "shot") && boundary(&ch, i + 7) {
                return true;
            }
            if i + 8 <= ch.len()
                && !matches!(ch[i + 3], '\n' | '\r' | '\u{85}' | '\u{2028}' | '\u{2029}')
                && starts(&ch, i + 4, "shot")
                && boundary(&ch, i + 8)
            {
                return true;
            }
        }
        false
    }))
}
pub fn clean_chapter_name(manga_title: String, chapter_name: String) -> Result<String, String> {
    let title = lower(&manga_title);
    let name = lower(&chapter_name);
    if title.is_empty() {
        return Ok(name);
    }
    Ok(name.replace(&title, ""))
}

pub fn truncate_to_length(s: String, max_bytes: i64) -> Result<String, String> {
    let bytes = s.as_bytes();
    if bytes.len() as i64 <= max_bytes {
        return Ok(s);
    }
    if max_bytes < 0 {
        return Err("IndexOutOfBoundsException".into());
    }
    let cut = &bytes[..max_bytes as usize];
    let valid = match std::str::from_utf8(cut) {
        Ok(v) => v.len(),
        Err(e) => e.valid_up_to(),
    };
    Ok(String::from_utf8_lossy(&cut[..valid]).into_owned())
}
fn valid_fat(c: u16) -> bool {
    if c <= 0x1f {
        return false;
    }
    !matches!(
        c,
        0x22 | 0x2a | 0x2f | 0x3a | 0x3c | 0x3e | 0x3f | 0x5c | 0x7c | 0x7f
    )
}
pub fn build_valid_filename_legacy_hex(
    orig_name: String,
    max_bytes: i64,
) -> Result<String, String> {
    let name = orig_name.trim_matches(['.', ' ']);
    if name.is_empty() {
        return Ok("(invalid)".into());
    }
    let mut sb = String::new();
    for unit in name.encode_utf16() {
        if unit >= 0x80 {
            if (0xD800..0xE000).contains(&unit) {
                sb.push_str("3f"); // lone surrogate encodes as '?' in Java UTF-8
            } else if let Some(c) = char::from_u32(unit as u32) {
                let mut buf = [0u8; 4];
                for b in c.encode_utf8(&mut buf).as_bytes() {
                    sb.push_str(&format!("{b:02x}"));
                }
            }
        } else if valid_fat(unit) {
            sb.push(unit as u8 as char);
        } else {
            sb.push('_');
        }
    }
    let truncated = truncate_to_length(sb, max_bytes)?;
    let trimmed = truncated.trim_end_matches(['.', ' ']);
    Ok(if trimmed.is_empty() {
        "(invalid)".into()
    } else {
        trimmed.into()
    })
}

const MD_LANGS: &str = "ENGLISH en en;JAPANESE ja ja;POLISH pl pl;SERBIAN sh sh;DUTCH nl nl;ITALIAN it it;RUSSIAN ru ru;GERMAN de de;HUNGARIAN hu hu;FRENCH fr fr;FINNISH fi fi;VIETNAMESE vi vi;GREEK el el;BULGARIAN bg bg;SPANISH_ES es es;PORTUGUESE_BR pt-br pt-BR;PORTUGUESE pt pt;SWEDISH sv sv;ARABIC ar ar;DANISH da da;CHINESE_SIMPLIFIED zh zh-Hans;BENGALI bn bn;ROMANIAN ro ro;CZECH cs cs;MONGOLIAN mn mn;TURKISH tr tr;INDONESIAN id id;KOREAN ko ko;SPANISH_LATAM es-la es-419;PERSIAN fa fa;MALAY ms ms;THAI th th;CATALAN ca ca;FILIPINO tl fil;CHINESE_TRAD zh-hk zh-Hant;UKRAINIAN uk uk;BURMESE my my;LINTHUANIAN lt lt;HEBREW he he;HINDI hi hi;NORWEGIAN no no;NEPALI ne ne;LATIN la la;TAMIL ta ta;KAZAKH kk kk";
fn md_lang(key: &str, ext: bool) -> Option<String> {
    MD_LANGS.split(';').find_map(|e| {
        let mut it = e.split(' ');
        let (name, iso, ex) = (it.next()?, it.next()?, it.next()?);
        ((if ext { ex } else { iso }) == key).then(|| name.into())
    })
}
pub fn md_lang_from_iso(iso_code: String) -> Result<Option<String>, String> {
    Ok(md_lang(&iso_code, false))
}
pub fn md_lang_from_ext(ext_lang: String) -> Result<Option<String>, String> {
    Ok(md_lang(&ext_lang, true))
}

pub fn is_non_hentai_tag(tag: String) -> Result<bool, String> {
    Ok(contains_ci(&tag, "non-h"))
}
pub fn is_hentai_tag(tag: String) -> Result<bool, String> {
    let normalized = lower(tag.trim_matches(ws));
    let adult = (normalized == "adult"
        || normalized.starts_with("adult ")
        || normalized.ends_with(" adult"))
        && !normalized.contains("young adult");
    Ok(adult
        || "hentai|smut|lewd|nsfw|erotica|pornographic|mature|18+"
            .split('|')
            .any(|n| contains_ci(&tag, n)))
}
pub fn is_hentai_source(source: String) -> Result<bool, String> {
    const NEEDLES: &str = "allporncomic|hentai cafe|hentai2read|hentaifox|hitomi.la|hentainexus|manhwahentai.me|milftoon|myhentaicomics|myhentaigallery|ninehentai|pururin|simply hentai|8muses|nhentai|erofus|luscious|doujins|multporn|vcp|vmp|hentai";
    Ok(NEEDLES.split('|').any(|n| contains_ci(&source, n)))
}
macro_rules! tag_fn {
    ($name:ident, $needles:expr) => {
        pub fn $name(tag: String) -> Result<bool, String> {
            Ok($needles.split('|').any(|n| contains_ci(&tag, n)))
        }
    };
}
tag_fn!(is_manga_tag, "manga|манга");
tag_fn!(is_manhua_tag, "manhua|маньхуа");
tag_fn!(is_manhwa_tag, "manhwa|манхва");
tag_fn!(is_comic_tag, "comic|комикс");
tag_fn!(is_webtoon_tag, "long strip|webtoon");
pub fn format_chapter_number_display(chapter_number: f64) -> Result<String, String> {
    if chapter_number.is_nan() {
        return Ok("NaN".into());
    }
    if chapter_number.is_infinite() {
        return Ok(if chapter_number > 0.0 { "∞" } else { "-∞" }.into());
    }
    if chapter_number == 0.0 {
        return Ok(if chapter_number.is_sign_negative() {
            "-0"
        } else {
            "0"
        }
        .into());
    }
    let text = format_number(chapter_number)?;
    Ok(text)
}

fn from_code(names: &str, code: i64) -> Option<String> {
    usize::try_from(code)
        .ok()
        .and_then(|i| names.split('|').nth(i))
        .map(|s| s.to_string())
}
pub fn manga_status_from_code(code: i64) -> Result<String, String> {
    Ok(from_code(
        "Unknown|Ongoing|Completed|Licensed|PublishingFinished|Cancelled|OnHiatus|Dropped|Upcoming",
        code,
    )
    .unwrap_or_else(|| "Unknown".into()))
}
pub fn content_rating_from_code(code: i64) -> Result<Option<String>, String> {
    Ok(from_code("Everyone|Teen|Mature|Adults", code))
}
pub fn preferred_reading_mode_from_code(code: i64) -> Result<Option<String>, String> {
    Ok(from_code("RightToLeft|LeftToRight|LongStrip", code))
}

// Hash (Hash.kt string overloads): rust-anything keeps MessageDigest in
// Kotlin as app state, so these are proven against standard vectors in
// the tests below instead of the record/diff gate.
fn hex(data: &[u8]) -> String {
    data.iter().map(|b| format!("{b:02x}")).collect()
}
pub fn sha256_hex(s: String) -> Result<String, String> {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2,
    ];
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];
    let mut msg = s.into_bytes();
    let bitlen = (msg.len() as u64) * 8;
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bitlen.to_be_bytes());
    for chunk in msg.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[4 * i],
                chunk[4 * i + 1],
                chunk[4 * i + 2],
                chunk[4 * i + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let (mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh) =
            (h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7]);
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ (!e & g);
            let t1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        for (hi, v) in h.iter_mut().zip([a, b, c, d, e, f, g, hh]) {
            *hi = hi.wrapping_add(v);
        }
    }
    Ok(hex(&h
        .iter()
        .flat_map(|v| v.to_be_bytes())
        .collect::<Vec<_>>()))
}
pub fn md5_hex(s: String) -> Result<String, String> {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5,
        9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10,
        15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K: [u32; 64] = [
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613,
        0xfd469501, 0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193,
        0xa679438e, 0x49b40821, 0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d,
        0x02441453, 0xd8a1e681, 0xe7d3fbc8, 0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed,
        0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a, 0xfffa3942, 0x8771f681, 0x6d9d6122,
        0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70, 0x289b7ec6, 0xeaa127fa,
        0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665, 0xf4292244,
        0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb,
        0xeb86d391,
    ];
    let (mut a0, mut b0, mut c0, mut d0) =
        (0x67452301u32, 0xefcdab89u32, 0x98badcfeu32, 0x10325476u32);
    let mut msg = s.into_bytes();
    let bitlen = (msg.len() as u64) * 8;
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bitlen.to_le_bytes());
    for chunk in msg.chunks_exact(64) {
        let m: Vec<u32> = (0..16)
            .map(|i| {
                u32::from_le_bytes([
                    chunk[4 * i],
                    chunk[4 * i + 1],
                    chunk[4 * i + 2],
                    chunk[4 * i + 3],
                ])
            })
            .collect();
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i / 16 {
                0 => ((b & c) | (!b & d), i),
                1 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                2 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let tmp = d;
            d = c;
            c = b;
            b = b.wrapping_add(
                a.wrapping_add(f)
                    .wrapping_add(K[i])
                    .wrapping_add(m[g])
                    .rotate_left(S[i]),
            );
            a = tmp;
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    Ok(hex(&[a0, b0, c0, d0]
        .iter()
        .flat_map(|v| v.to_le_bytes())
        .collect::<Vec<_>>()))
}
pub fn hash_key_for_disk(key: String) -> Result<String, String> {
    md5_hex(key)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn hash_vectors() {
        for (input, sha, md5) in [
            (
                "",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                "d41d8cd98f00b204e9800998ecf8427e",
            ),
            (
                "abc",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                "900150983cd24fb0d6963f7d28e17f72",
            ),
            (
                "héllo",
                "3c48591d8d098a4538f5e013dfcf406e948eac4d3277b10bf614e295d6068179",
                "be50e8478cf24ff3595bc7307fb91b50",
            ),
        ] {
            assert_eq!(sha256_hex(input.into()).unwrap(), sha);
            assert_eq!(md5_hex(input.into()).unwrap(), md5);
        }
        assert_eq!(
            sha256_hex("x".repeat(1000)).unwrap(),
            "44f8354494a5ba03ba1792a8d3e9c534c47a9181980fde7a3f44b06ef2ae7c7f"
        );
        assert_eq!(
            md5_hex("x".repeat(1000)).unwrap(),
            "398533d48111e9f664b1f64cb10c4b63"
        );
    }
    #[test]
    fn chapter_examples() {
        // Examples from the Kotlin doc comments.
        assert_eq!(
            parse_chapter_name("vol.1 ch. 4: misrepresentation".into())
                .unwrap()
                .map(|s| s.rsplit(':').next().unwrap().to_string()),
            Some(String::new())
        );
        assert!(is_bonus_name("bonus chapter: beach episode".into()).unwrap());
        assert!(is_prologue_name("prologue: the beginning".into()).unwrap());
    }
}
