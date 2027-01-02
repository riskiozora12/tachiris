//! The Rust port of `src/Wave3.kt`.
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

/// Java Character.isDigit (general category Nd), common blocks.
fn nd_digit(c: char) -> Option<u32> {
    let u = c as u32;
    const RANGES: &[(u32, u32)] = &[
        (0x30, 0x39),
        (0x660, 0x669),
        (0x6F0, 0x6F9),
        (0x7C0, 0x7C9),
        (0x966, 0x96F),
        (0x9E6, 0x9EF),
        (0xA66, 0xA6F),
        (0xAE6, 0xAEF),
        (0xB66, 0xB6F),
        (0xBE6, 0xBEF),
        (0xC66, 0xC6F),
        (0xCE6, 0xCEF),
        (0xD66, 0xD6F),
        (0xDE6, 0xDEF),
        (0xE50, 0xE59),
        (0xED0, 0xED9),
        (0xF20, 0xF29),
        (0x1040, 0x1049),
        (0x1090, 0x1099),
        (0x17E0, 0x17E9),
        (0x1810, 0x1819),
        (0x1946, 0x194F),
        (0x19D0, 0x19D9),
        (0x1A80, 0x1A89),
        (0x1A90, 0x1A99),
        (0x1B50, 0x1B59),
        (0x1BB0, 0x1BB9),
        (0x1C40, 0x1C49),
        (0x1C50, 0x1C59),
        (0xA620, 0xA629),
        (0xA8D0, 0xA8D9),
        (0xA900, 0xA909),
        (0xA9D0, 0xA9D9),
        (0xA9F0, 0xA9F9),
        (0xAA50, 0xAA59),
        (0xABF0, 0xABF9),
        (0xFF10, 0xFF19),
        (0x104A0, 0x104A9),
        (0x10D30, 0x10D39),
        (0x11066, 0x1106F),
        (0x110F0, 0x110F9),
        (0x11136, 0x1113F),
        (0x111D0, 0x111D9),
        (0x112F0, 0x112F9),
        (0x11450, 0x11459),
        (0x114D0, 0x114D9),
        (0x11650, 0x11659),
        (0x116C0, 0x116C9),
        (0x11730, 0x11739),
        (0x118E0, 0x118E9),
        (0x11950, 0x11959),
        (0x11C50, 0x11C59),
        (0x11D50, 0x11D59),
        (0x11DA0, 0x11DA9),
        (0x11F50, 0x11F59),
        (0x16A60, 0x16A69),
        (0x16AC0, 0x16AC9),
        (0x16B50, 0x16B59),
        (0x1D7CE, 0x1D7FF),
        (0x1E140, 0x1E149),
        (0x1E2F0, 0x1E2F9),
    ];
    RANGES
        .iter()
        .find(|(a, b)| u >= *a && u <= *b)
        .map(|(a, _)| (u - a) % 10)
}
fn letter_or_digit(c: char) -> bool {
    c.is_alphabetic() || nd_digit(c).is_some()
}

pub fn unescape_search_value(value: String) -> Result<String, String> {
    Ok(value
        .replace("\\\"", "\"")
        .replace("\\'", "'")
        .replace("\\,", ",")
        .replace("\\\\", "\\"))
}

pub fn is_word_at_search(input: String, i: i64, word: String) -> Result<bool, String> {
    // Kotlin indexes UTF-16 code units and Char checks see lone surrogates
    // as non-letter/digit; mirror that exactly.
    let units: Vec<u16> = input.encode_utf16().collect();
    if i < 0 || i as usize > units.len() {
        return Ok(false);
    }
    let i = i as usize;
    let w: Vec<u16> = word.encode_utf16().collect();
    if units.len() - i < w.len() || units[i..i + w.len()] != w[..] {
        return Ok(false);
    }
    let class = |u: u16| -> bool { char::from_u32(u as u32).is_some_and(letter_or_digit) };
    let before = if i == 0 { ' ' as u16 } else { units[i - 1] };
    let after = units.get(i + w.len()).copied().unwrap_or(' ' as u16);
    Ok(!class(before) && before != '_' as u16 && !class(after) && after != '_' as u16)
}

fn namespace_colon(s: &str) -> bool {
    let b = s.as_bytes();
    let mut i = usize::from(b.first() == Some(&b'-'));
    if i >= b.len() || !(b[i].is_ascii_alphabetic() || b[i] == b'_') {
        return false;
    }
    i += 1;
    while i < b.len() && (b[i].is_ascii_alphanumeric() || b[i] == b'_') {
        i += 1;
    }
    i + 1 == b.len() && b[i] == b':'
}

pub fn normalize_search_query(input: String) -> Result<String, String> {
    let ch: Vec<char> = input.chars().collect();
    let mut out: Vec<char> = Vec::new();
    let mut quote: Option<char> = None;
    let mut i = 0;
    let starts = |i: usize, pat: &str| -> bool {
        let p: Vec<char> = pat.chars().collect();
        i + p.len() <= ch.len() && ch[i..i + p.len()] == p[..]
    };
    while i < ch.len() {
        let c = ch[i];
        if let Some(q) = quote {
            out.push(c);
            if c == '\\' && i + 1 < ch.len() {
                i += 1;
                out.push(ch[i]);
            } else if c == q {
                quote = None;
            }
            i += 1;
            continue;
        }
        if c == '"' || c == '\'' {
            quote = Some(c);
            out.push(c);
            i += 1;
        } else if c == '\\' && i + 1 < ch.len() {
            out.push(c);
            out.push(ch[i + 1]);
            i += 2;
        } else if starts(i, "||") || starts(i, "&&") {
            out.push(' ');
            out.push(ch[i]);
            out.push(ch[i + 1]);
            out.push(' ');
            i += 2;
        } else if (c == 'O' || c == 'A' || c == 'N')
            && is_word_at_search(input.clone(), i as i64, "OR".into())?
        {
            out.extend(" || ".chars());
            i += 2;
        } else if c == 'A' && is_word_at_search(input.clone(), i as i64, "AND".into())? {
            out.extend(" && ".chars());
            i += 3;
        } else if c == 'N' && is_word_at_search(input.clone(), i as i64, "NOT".into())? {
            out.extend(" -".chars());
            i += 3;
        } else if c == '-'
            && (out.is_empty() || matches!(out.last(), Some(' ' | '\t' | '(' | ',')))
            && i + 1 < ch.len()
            && ch[i + 1] == ' '
        {
            out.push('-');
            i += 2;
        } else if c == ':'
            && i + 1 < ch.len()
            && ch[i + 1] == ' '
            && out.last().is_some_and(|l| letter_or_digit(*l) || *l == '_')
            && !namespace_colon(
                ch[i + 1..]
                    .iter()
                    .collect::<String>()
                    .trim_start_matches(ws)
                    .split(' ')
                    .next()
                    .unwrap_or(""),
            )
        {
            out.push(':');
            i += 1;
            while i < ch.len() && ch[i] == ' ' {
                i += 1;
            }
        } else if c == '>' || c == '<' || c == '=' {
            out.push(c);
            i += 1;
            if i < ch.len() && ch[i] == '=' {
                out.push('=');
                i += 1;
            }
            let mut j = i;
            while j < ch.len() && ch[j] == ' ' {
                j += 1;
            }
            if j > i && j < ch.len() && (nd_digit(ch[j]).is_some() || ch[j] == '"' || ch[j] == '\'')
            {
                i = j;
            }
        } else {
            out.push(c);
            i += 1;
        }
    }
    Ok(out.into_iter().collect())
}

fn regex_ws(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\u{B}' | '\u{C}' | '\r')
}
fn field_start(c: char) -> bool {
    c.is_ascii_alphabetic() || c == '_'
}
fn field_char(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}

fn quoted(ch: &[char], i: usize) -> Option<(String, usize)> {
    let q = ch[i];
    let mut j = i + 1;
    while j < ch.len() {
        let c = ch[j];
        if c == '\\' {
            let n = *ch.get(j + 1)?;
            if matches!(n, '\n' | '\r' | '\u{85}' | '\u{2028}' | '\u{2029}') {
                return None;
            }
            j += 2;
        } else if c == q {
            return Some((ch[i + 1..j].iter().collect(), j + 1));
        } else {
            j += 1;
        }
    }
    None
}
fn unquoted(ch: &[char], i: usize) -> Option<(String, usize)> {
    let mut j = i;
    while j < ch.len() && !regex_ws(ch[j]) && !matches!(ch[j], ',' | '(' | ')') {
        j += 1;
    }
    (j > i).then(|| (ch[i..j].iter().collect(), j))
}
fn value_at(ch: &[char], i: usize) -> Option<(String, usize)> {
    if i < ch.len() && (ch[i] == '"' || ch[i] == '\'') {
        if let Some(v) = quoted(ch, i) {
            return Some(v);
        }
    }
    unquoted(ch, i)
}

fn esc_field(s: &str) -> String {
    s.replace('\\', "\\\\")
        .replace('\n', "\\n")
        .replace('\u{1}', "\\u0001")
}

pub fn tokenize_search_encoded(input: String) -> Result<String, String> {
    let normalized = normalize_search_query(input)?;
    let ch: Vec<char> = normalized.chars().collect();
    let mut tokens: Vec<String> = Vec::new();
    let mut i = 0;
    while i < ch.len() {
        let c = ch[i];
        if regex_ws(c) || c == ',' {
            while i < ch.len() && (regex_ws(ch[i]) || ch[i] == ',') {
                i += 1;
            }
            continue;
        }
        match c {
            '(' => {
                tokens.push("LParen".into());
                i += 1;
                continue;
            }
            ')' => {
                tokens.push("RParen".into());
                i += 1;
                continue;
            }
            '-' if !ch.get(i + 1).is_some_and(|n| regex_ws(*n) || *n == ',') => {
                tokens.push("Not".into());
                i += 1;
                continue;
            }
            '|' if ch.get(i + 1) == Some(&'|') => {
                tokens.push("Or".into());
                i += 2;
                continue;
            }
            '&' if ch.get(i + 1) == Some(&'&') => {
                tokens.push("And".into());
                i += 2;
                continue;
            }
            _ => {}
        }
        if field_start(c) {
            let mut j = i + 1;
            while j < ch.len() && field_char(ch[j]) {
                j += 1;
            }
            let field: String = ch[i..j].iter().collect();
            let comp: Option<(&str, usize)> =
                if ch.get(j) == Some(&'>') && ch.get(j + 1) == Some(&'=') {
                    Some((">=", j + 2))
                } else if ch.get(j) == Some(&'<') && ch.get(j + 1) == Some(&'=') {
                    Some(("<=", j + 2))
                } else if ch.get(j) == Some(&'>') {
                    Some((">", j + 1))
                } else if ch.get(j) == Some(&'<') {
                    Some(("<", j + 1))
                } else if ch.get(j) == Some(&'=') {
                    Some(("=", j + 1))
                } else {
                    None
                };
            if let Some((comparator, vstart)) = comp {
                if let Some((value, end)) = value_at(&ch, vstart) {
                    tokens.push(format!(
                        "CompField\u{1}{}\u{1}{}\u{1}{}",
                        esc_field(&field),
                        esc_field(comparator),
                        esc_field(&unescape_search_value(value)?)
                    ));
                    i = end;
                    continue;
                }
            }
            if ch.get(j) == Some(&':') {
                if let Some((value, end)) = value_at(&ch, j + 1) {
                    tokens.push(format!(
                        "Field\u{1}{}\u{1}{}",
                        esc_field(&field),
                        esc_field(&unescape_search_value(value)?)
                    ));
                    i = end;
                    continue;
                }
            }
        }
        let (value, end) = value_at(&ch, i).expect("general token always matches");
        tokens.push(format!(
            "General\u{1}{}",
            esc_field(&unescape_search_value(value)?)
        ));
        i = end;
    }
    Ok(tokens.join("\n"))
}

const UNSAFE_HEADERS: &[&str] = &[
    "content-length",
    "host",
    "trailer",
    "te",
    "upgrade",
    "cookie2",
    "keep-alive",
    "transfer-encoding",
    "set-cookie",
    "available-dictionary",
    "dictionary-id",
    "use-as-dictionary",
    "http2-settings",
    "origin",
];

pub fn is_request_header_safe(name: String, value: String) -> Result<bool, String> {
    let n = lower(&name);
    let v = lower(&value);
    if UNSAFE_HEADERS.contains(&n.as_str()) || n.starts_with("proxy-") || n.starts_with("sec-") {
        return Ok(false);
    }
    if n == "connection" {
        return Ok(false);
    }
    if n == "accept-encoding" && (v.contains("shared-") || v.contains("dictionary")) {
        return Ok(false);
    }
    Ok(true)
}

pub fn user_agent_for_chrome_version(chrome_version: i64) -> Result<String, String> {
    let version = if chrome_version > 0 {
        chrome_version
    } else {
        118
    };
    Ok(format!(
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{version}.0.0.0 Mobile Safari/537.36"
    ))
}

fn generated_ua_version(s: &str) -> Option<i64> {
    let rest = s.strip_prefix(
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/",
    )?;
    let digits: String = rest.chars().take_while(|c| c.is_ascii_digit()).collect();
    if digits.is_empty() {
        return None;
    }
    if &rest[digits.len()..] != ".0.0.0 Mobile Safari/537.36" {
        return None;
    }
    digits.parse::<i32>().ok().map(i64::from)
}

pub fn sanitized_default_user_agent(
    stored: String,
    engine_chrome_version: i64,
) -> Result<String, String> {
    let engine = (engine_chrome_version != -1).then_some(engine_chrome_version);
    let trimmed = trim(&stored);
    if trimmed.is_empty() {
        return user_agent_for_chrome_version(engine.unwrap_or(0));
    }
    let generated = generated_ua_version(trimmed);
    if let (Some(g), Some(e)) = (generated, engine) {
        if g != e {
            return user_agent_for_chrome_version(e);
        }
    }
    Ok(trimmed.to_string())
}

pub fn is_desktop_user_agent(user_agent: String) -> Result<bool, String> {
    if blank(&user_agent) {
        return Ok(false);
    }
    let ua = lower(&user_agent);
    if ua.contains("mobile") || ua.contains("iphone") || ua.contains("ipod") {
        return Ok(false);
    }
    if ua.contains("android") || ua.contains("ipad") {
        return Ok(true);
    }
    Ok([
        "windows",
        "macintosh",
        "mac os x",
        "x11",
        "linux x86_64",
        "linux aarch64",
        "linux arm",
        "cros",
    ]
    .iter()
    .any(|p| ua.contains(p)))
}

fn chrome_major(s: &str) -> Option<String> {
    let mut from = 0;
    while let Some(pos) = s[from..].find("Chrome/") {
        let start = from + pos + 7;
        let digits: String = s[start..]
            .chars()
            .take_while(|c| c.is_ascii_digit())
            .collect();
        if !digits.is_empty() {
            return Some(digits);
        }
        from = start;
    }
    None
}

pub fn web_view_user_agent(
    source_user_agent: String,
    default_user_agent: String,
) -> Result<String, String> {
    let effective_default = if is_desktop_user_agent(default_user_agent.clone())? {
        let major = chrome_major(&default_user_agent)
            .and_then(|d| d.parse::<i32>().ok())
            .unwrap_or(0);
        user_agent_for_chrome_version(i64::from(major))?
    } else {
        default_user_agent
    };
    if blank(&source_user_agent) || is_desktop_user_agent(source_user_agent.clone())? {
        return Ok(effective_default);
    }
    if [
        "Firefox/",
        "FxiOS/",
        "SamsungBrowser/",
        "iPhone",
        "iPad",
        "CriOS/",
    ]
    .iter()
    .any(|p| source_user_agent.contains(p))
    {
        return Ok(effective_default);
    }
    let engine_major = chrome_major(&effective_default);
    let claimed_major = chrome_major(&source_user_agent);
    if let (Some(e), Some(c)) = (&engine_major, &claimed_major) {
        if e != c {
            return Ok(source_user_agent.replace(&format!("Chrome/{c}."), &format!("Chrome/{e}.")));
        }
    }
    Ok(source_user_agent)
}

pub fn client_hint_profile_encoded(user_agent: String) -> Result<String, String> {
    if user_agent.contains("iPhone") || user_agent.contains("iPad") {
        Ok("iOS\u{1}\u{1}iPhone\u{1}1".into())
    } else if !is_desktop_user_agent(user_agent.clone())?
        && (user_agent.contains("Android") || user_agent.contains("Mobile"))
    {
        let mut version = "10".to_string();
        let mut from = 0;
        while let Some(pos) = user_agent[from..].find("Android ") {
            let start = from + pos + 8;
            let digits: String = user_agent[start..]
                .chars()
                .take_while(|c| c.is_ascii_digit())
                .collect();
            if !digits.is_empty() {
                version = digits;
                break;
            }
            from = start;
        }
        let model = if user_agent.contains("; K)") { "K" } else { "" };
        Ok(format!("Android\u{1}{version}.0.0\u{1}{model}\u{1}1"))
    } else if user_agent.contains("Windows") {
        Ok("Windows\u{1}10.0.0\u{1}\u{1}0".into())
    } else if user_agent.contains("Macintosh") {
        Ok("macOS\u{1}\u{1}\u{1}0".into())
    } else {
        Ok("Linux\u{1}\u{1}\u{1}0".into())
    }
}

pub fn chrome_brand_versions_encoded(major: i64, full_version: String) -> Result<String, String> {
    const GREASY: &[&str] = &[" ", "(", ":", "-", ".", "/", ")", ";", "=", "?", "_"];
    const GREASED: &[&str] = &["8", "99", "24"];
    const ORDERS: &[[usize; 3]] = &[
        [0, 1, 2],
        [0, 2, 1],
        [1, 0, 2],
        [1, 2, 0],
        [2, 0, 1],
        [2, 1, 0],
    ];
    fn at<'a>(list: &[&'a str], idx: i64) -> Result<&'a str, String> {
        if idx < 0 || idx as usize >= list.len() {
            return Err(format!(
                "ArrayIndexOutOfBoundsException: Index {idx} out of bounds for length {}",
                list.len()
            ));
        }
        Ok(list[idx as usize])
    }
    let grease_version = at(GREASED, major % 3)?;
    let first = at(GREASY, major % 11)?;
    let second = at(GREASY, i64::from((major as i32).wrapping_add(1)) % 11)?;
    let grease = format!("Not{first}A{second}Brand");
    let order_idx = major % 6;
    if order_idx < 0 {
        return Err(format!(
            "ArrayIndexOutOfBoundsException: Index {order_idx} out of bounds for length 6"
        ));
    }
    let order = ORDERS[order_idx as usize];
    let mut brands: [Option<(String, String, String)>; 3] = [None, None, None];
    brands[order[0]] = Some((
        grease,
        grease_version.to_string(),
        format!("{grease_version}.0.0.0"),
    ));
    brands[order[1]] = Some(("Chromium".into(), major.to_string(), full_version.clone()));
    brands[order[2]] = Some(("Google Chrome".into(), major.to_string(), full_version));
    Ok(brands
        .into_iter()
        .map(|b| {
            let (a, b2, c) = b.expect("all three brand slots filled above"); // INFALLIBLE: order is a permutation of 0,1,2
            format!("{a}\u{1}{b2}\u{1}{c}")
        })
        .collect::<Vec<_>>()
        .join("\n"))
}

pub fn parse_retry_after_seconds(value: String) -> Result<Option<String>, String> {
    let t = trim(&value);
    let (sign, digits) = match t.strip_prefix('-') {
        Some(d) => (-1i128, d),
        None => (1i128, t.strip_prefix('+').unwrap_or(t)),
    };
    if digits.is_empty() {
        return Ok(None);
    }
    let mut acc: i128 = 0;
    for c in digits.chars() {
        let d = match nd_digit(c) {
            Some(d) => d as i128,
            None => return Ok(None),
        };
        acc = acc * 10 + d;
        if acc > i64::MAX as i128 + 1 {
            return Ok(None);
        }
    }
    let seconds = sign * acc;
    if seconds < i64::MIN as i128 || seconds > i64::MAX as i128 || seconds < 0 {
        return Ok(None);
    }
    Ok(Some(seconds.min(86_400).to_string()))
}

pub fn is_private_key(key: String) -> Result<bool, String> {
    Ok(key.starts_with("__PRIVATE_"))
}
pub fn private_key_of(key: String) -> Result<String, String> {
    Ok(format!("__PRIVATE_{key}"))
}
pub fn is_app_state_key(key: String) -> Result<bool, String> {
    Ok(key.starts_with("__APP_STATE_"))
}
pub fn app_state_key_of(key: String) -> Result<String, String> {
    Ok(format!("__APP_STATE_{key}"))
}

const FOLLOW_NAMES: &[&str] = &[
    "UNFOLLOWED",
    "READING",
    "COMPLETED",
    "ON_HOLD",
    "PLAN_TO_READ",
    "DROPPED",
    "RE_READING",
];

pub fn follow_status_to_dex(name: String) -> Result<String, String> {
    Ok(lower(&name))
}
pub fn follow_status_from_dex(value: String) -> Result<String, String> {
    Ok(FOLLOW_NAMES
        .iter()
        .find(|n| lower(n) == value)
        .unwrap_or(&"UNFOLLOWED")
        .to_string())
}
pub fn follow_status_from_long(value: i64) -> Result<String, String> {
    Ok(if (0..=6).contains(&value) {
        FOLLOW_NAMES[value as usize].to_string()
    } else {
        "UNFOLLOWED".into()
    })
}

pub fn is_image_name(name: String) -> Result<bool, String> {
    let file_name = name.trim_end_matches('/').rsplit('/').next().unwrap_or("");
    let file_ext = file_name.rsplit_once('.').map_or("", |(_, e)| e);
    if lower(file_ext) == "cbi" {
        return Ok(true);
    }
    let extension = lower(name.rsplit_once('.').map_or(&name, |(_, e)| e));
    Ok(extension == "jpeg"
        || [
            "avif", "gif", "heif", "jpg", "jxl", "png", "webp", "jp2", "jpx",
        ]
        .contains(&extension.as_str()))
}

pub fn extension_from_mime_type(mime: String) -> Result<Option<String>, String> {
    Ok(match mime.as_str() {
        "image/avif" => Some("avif".into()),
        "image/gif" => Some("gif".into()),
        "image/heif" => Some("heif".into()),
        "image/jpeg" => Some("jpg".into()),
        "image/jxl" => Some("jxl".into()),
        "image/png" => Some("png".into()),
        "image/webp" => Some("webp".into()),
        "image/jp2" => Some("jp2".into()),
        "image/jpx" => Some("jpx".into()),
        _ => None,
    })
}

pub fn image_extension_of(url: String) -> Result<String, String> {
    let no_query = url.split('?').next().unwrap_or("");
    let no_frag = no_query.split('#').next().unwrap_or("");
    let last = no_frag.rsplit('/').next().unwrap_or("");
    Ok(lower(last.rsplit_once('.').map_or("", |(_, e)| e)))
}

pub fn encode_url_form(image_url: String) -> Result<String, String> {
    let mut out = String::new();
    for &b in image_url.as_bytes() {
        match b {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'.' | b'-' | b'*' | b'_' => {
                out.push(b as char)
            }
            b' ' => out.push_str("%20"),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    Ok(out)
}

pub fn parse_galleries_encoded(galleries: String, base_url: String) -> Result<String, String> {
    let ch: Vec<char> = galleries.chars().collect();
    let word = |c: char| c.is_ascii_alphanumeric() || c == '_';
    let mut matches: Vec<String> = Vec::new();
    let mut i = 0;
    while i < ch.len() {
        let boundary = (i == 0 || !word(ch[i - 1])) && word(ch[i]);
        let mut matched = None;
        if boundary && ch[i].is_ascii_digit() {
            let mut run = 0;
            while i + run < ch.len() && ch[i + run].is_ascii_digit() {
                run += 1;
            }
            for k in (1..=run.min(12)).rev() {
                if ch.get(i + k) != Some(&'.') {
                    continue;
                }
                let s = i + k + 1;
                let mut run2 = 0;
                while s + run2 < ch.len()
                    && (ch[s + run2].is_ascii_lowercase() || ch[s + run2].is_ascii_digit())
                {
                    run2 += 1;
                }
                for m in (1..=run2.min(64)).rev() {
                    if ch.get(s + m) == Some(&':') {
                        let first: String = ch[i..i + k].iter().collect();
                        let second: String = ch[s..s + m].iter().collect();
                        matched = Some((format!("{base_url}{first}/{second}"), s + m + 1));
                        break;
                    }
                }
                if matched.is_some() {
                    break;
                }
            }
        }
        match matched {
            Some((link, end)) => {
                matches.push(link);
                i = end;
            }
            None => i += 1,
        }
    }
    if !matches.is_empty() {
        return Ok(matches.join("\n"));
    }
    let entries: Vec<String> = galleries
        .split('\n')
        .filter_map(|line| {
            let t = trim(line);
            (!blank(t)).then(|| t.to_string())
        })
        .collect();
    Ok(entries.join("\n"))
}

pub fn boolean_to_long(value: bool) -> Result<i64, String> {
    Ok(if value { 1 } else { 0 })
}
