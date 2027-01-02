//! Wave-5 pure units ported from Kotlin; see Wave5.kt unit for sources.
//! Each function returns Err where the Kotlin original throws, so the JNI
//! dispatch falls back to the original Kotlin body.

pub fn anilist_index_to_score(pref: &str, index: i64) -> Result<f64, String> {
    Ok(match pref {
        "POINT_10" => index as f64 * 10.0,
        "POINT_100" | "POINT_10_DECIMAL" => index as f64,
        "POINT_5" => {
            if index == 0 {
                0.0
            } else {
                index as f64 * 20.0 - 10.0
            }
        }
        "POINT_3" => {
            if index == 0 {
                0.0
            } else {
                index as f64 * 25.0 + 10.0
            }
        }
        _ => return Err("Exception: Unknown score type".to_string()),
    })
}

pub fn anilist_display_score_special(pref: &str, score: f64) -> Option<String> {
    match pref {
        "POINT_5" => Some(if score == 0.0 {
            "0 ★".to_string()
        } else {
            format!("{} ★", ((score + 10.0) / 20.0) as i64)
        }),
        "POINT_3" => Some(
            if score == 0.0 {
                "-"
            } else if score <= 35.0 {
                "😦"
            } else if score <= 60.0 {
                "😐"
            } else {
                "😊"
            }
            .to_string(),
        ),
        _ => None,
    }
}

fn kitsu_scale(system: &str) -> Result<Vec<i64>, String> {
    Ok(match system.to_lowercase().as_str() {
        "simple" => (2..=20).step_by(6).collect(),
        "regular" => (2..=20).step_by(2).collect(),
        "advanced" => (2..=20).collect(),
        other => return Err(format!("Exception: Unknown score type {other}")),
    })
}

pub fn kitsu_index_to_score(system: &str, index: i64) -> Result<f64, String> {
    let scale = kitsu_scale(system)?;
    if index == 0 {
        return Ok(0.0);
    }
    scale
        .get((index - 1) as usize)
        .map(|v| *v as f64)
        .ok_or_else(|| "IndexOutOfBoundsException: Index out of bounds".to_string())
}

fn format_half(value: f64) -> String {
    // DecimalFormat("0.#") for the half-step values used here.
    if value.fract() == 0.0 {
        format!("{}", value as i64)
    } else {
        format!("{value:.1}")
    }
}

pub fn kitsu_display_score(system: &str, score: f64) -> Result<String, String> {
    let scale = kitsu_scale(system)?;
    let score_list: Vec<String> = match system.to_lowercase().as_str() {
        "simple" => ["-", "😡", "😐", "😊", "😀"]
            .iter()
            .map(|s| s.to_string())
            .collect(),
        "regular" => (0..=10)
            .map(|i| format!("{} ★", format_half(i as f64 / 2.0)))
            .collect(),
        _ => std::iter::once("0".to_string())
            .chain((2..=20).map(|i| format_half(i as f64 / 2.0)))
            .collect(),
    };
    let pos = scale.iter().rposition(|v| (*v as f64) <= score);
    let idx = pos.map(|p| p + 1).unwrap_or(0);
    Ok(score_list[idx].clone())
}

pub fn mangabaka_index_to_score(pref: &str, index: i64) -> Result<f64, String> {
    let step = match pref {
        "STEP_1" => 1,
        "STEP_5" => 5,
        "STEP_10" => 10,
        "STEP_20" => 20,
        "STEP_25" => 25,
        _ => return Err("Exception: Unknown score type".to_string()),
    };
    let values: Vec<i64> = (0..=100).step_by(step).collect();
    values
        .get(index as usize)
        .map(|v| *v as f64)
        .ok_or_else(|| "IndexOutOfBoundsException: Index out of bounds".to_string())
}

pub fn manga_updates_index_to_score(index: i64) -> Result<f64, String> {
    if index == 0 {
        return Ok(0.0);
    }
    // SCORE_LIST: "-", "0.0".."0.9", "1.0".."9.9", "10.0" (92 entries).
    if !(1..=91).contains(&index) {
        return Err("IndexOutOfBoundsException: Index out of bounds".to_string());
    }
    if index == 91 {
        return Ok(10.0);
    }
    let decimal = (index - 1) / 10 + 1;
    let fraction = (index - 1) % 10;
    Ok(decimal as f64 + fraction as f64 / 10.0)
}

pub fn manga_updates_display_score(score: f64) -> String {
    if score == 0.0 {
        "-".to_string()
    } else {
        java_double_to_string(score)
    }
}

pub fn score_int_display(score: f64) -> String {
    // Kotlin Double.toInt() saturates to the Int range.
    format!("{}", score.clamp(i32::MIN as f64, i32::MAX as f64) as i64)
}

/// Java Double.toString for the finite values tracker scores take.
pub fn java_double_to_string(value: f64) -> String {
    if value.is_nan() {
        return "NaN".to_string();
    }
    if value.is_infinite() {
        let spelling = "Infinity"; // recorded-literal: Java Double.toString library spelling
        return if value > 0.0 {
            spelling.to_string()
        } else {
            format!("-{spelling}")
        };
    }
    if value == 0.0 {
        return if value.is_sign_negative() {
            "-0.0".to_string()
        } else {
            "0.0".to_string()
        };
    }
    let abs = value.abs();
    if abs == f64::from_bits(1) {
        let spelling = "4.9E-324"; // recorded-literal: Java Double.toString library spelling
        return if value < 0.0 {
            format!("-{spelling}")
        } else {
            spelling.to_string()
        };
    }
    if !(1e-3..1e7).contains(&abs) {
        // Scientific notation like Java: 1.0E7, 1.23E-4.
        let s = format!("{value:e}");
        let (mantissa, exp) = s.split_once('e').unwrap();
        let mantissa = if mantissa.contains('.') {
            mantissa
                .trim_end_matches('0')
                .trim_end_matches('.')
                .to_string()
        } else {
            mantissa.to_string()
        };
        let mantissa = if mantissa.contains('.') {
            mantissa
        } else {
            format!("{mantissa}.0")
        };
        return format!("{mantissa}E{exp}");
    }
    let s = format!("{value}");
    if s.contains('.') {
        s
    } else {
        format!("{s}.0")
    }
}

fn uri_illegal(s: &str) -> bool {
    // Characters java.net.URI rejects outright, plus a leading colon or a
    // scheme-like prefix with an empty/invalid scheme.
    if s.chars().any(|c| {
        c.is_control()
            || c.is_whitespace()
            || matches!(
                c,
                ' ' | '"' | '<' | '>' | '\\' | '^' | '`' | '{' | '|' | '}'
            )
    }) {
        return true;
    }
    if let Some(colon) = s.find(':') {
        let before = &s[..colon];
        let first_slash = s.find('/').unwrap_or(usize::MAX);
        if colon < first_slash {
            // Scheme must be [a-zA-Z][a-zA-Z0-9+.-]*
            let valid = !before.is_empty()
                && before
                    .chars()
                    .next()
                    .is_some_and(|c| c.is_ascii_alphabetic())
                && before
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'));
            if !valid || colon + 1 == s.len() {
                return true;
            }
        }
    }
    false
}

pub fn has_sensitive_url_parts(image_url: &str) -> bool {
    if uri_illegal(image_url) {
        return true;
    }
    if image_url.contains('?') || image_url.contains('#') {
        return true;
    }
    // Userinfo: '@' inside the authority of a hierarchical URI.
    if let Some(rest) = image_url.split("://").nth(1) {
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if authority.contains('@') {
            return true;
        }
    }
    false
}

pub fn normalize_data_saver_server(raw: &str) -> String {
    let trimmed = raw.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return String::new();
    }
    if trimmed.chars().any(|c| c.is_whitespace()) || uri_illegal(trimmed) {
        return String::new();
    }
    let Some((scheme, rest)) = trimmed.split_once("://") else {
        return String::new();
    };
    if scheme != "http" && scheme != "https" {
        return String::new();
    }
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit('@').next().unwrap_or("");
    let host = if let Some(stripped) = host_port.strip_prefix('[') {
        stripped.split(']').next().unwrap_or("")
    } else {
        host_port.split(':').next().unwrap_or("")
    };
    if host.is_empty()
        || !host
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '.' | '_' | ':'))
    {
        return String::new();
    }
    trimmed.to_string()
}

pub fn tri_state_apply(filter: &str, predicate: bool) -> Result<bool, String> {
    Ok(match filter {
        "DISABLED" => true,
        "ENABLED_IS" => predicate,
        "ENABLED_NOT" => !predicate,
        other => return Err(format!("Exception: Unknown filter: {other}")),
    })
}

pub fn default_reader_type_flag(type_name: &str) -> Option<i64> {
    if type_name == "TYPE_MANHWA" || type_name == "TYPE_WEBTOON" {
        Some(4)
    } else {
        None
    }
}

pub fn to_chapter_number(text: Option<&str>) -> f64 {
    let Some(number) = text else { return -1.0 };
    // Regex -?\d+(?:\.\d+)?[a-z]?
    let bytes = number.as_bytes();
    let mut i = 0;
    if i < bytes.len() && bytes[i] == b'-' {
        i += 1;
    }
    let int_start = i;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if i == int_start {
        return -1.0;
    }
    if i < bytes.len() && bytes[i] == b'.' {
        i += 1;
        let frac_start = i;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
        if i == frac_start {
            return -1.0;
        }
    }
    if i < bytes.len() && bytes[i].is_ascii_lowercase() {
        i += 1;
    }
    if i != bytes.len() {
        return -1.0;
    }
    // ChapterRecognition.toDouble, ported in wave 1.
    let letter = number.chars().last().filter(|c| c.is_alphabetic());
    let numeric = match letter {
        Some(l) => number.strip_suffix(l).unwrap_or(number),
        None => number,
    };
    let Ok(value) = numeric.parse::<f64>() else {
        return -1.0;
    };
    let tenths = letter.map(|l| l as i64 - 'a' as i64 + 1);
    match tenths {
        None => value,
        Some(_) if number.contains('.') => value,
        Some(t) if t < 10 => value + t as f64 / 10.0,
        Some(t) => value + 0.9 + (t - 9) as f64 / 1000.0,
    }
}

pub fn to_scanlator_joined(joined: &str) -> Option<String> {
    let parts: Vec<&str> = joined.split(',').filter(|s| !s.is_empty()).collect();
    let result = parts.join(", ");
    if result.is_empty() {
        None
    } else {
        Some(result)
    }
}

pub fn content_access_code(name: &str) -> Result<i64, String> {
    Ok(match name {
        "Open" => 0,
        "Unlocked" => 1,
        "Locked" => 2,
        "Scheduled" => 3,
        other => return Err(format!("Exception: Unknown access: {other}")),
    })
}

pub fn content_access_of(code: i64, has_unlock_at: bool) -> String {
    match code {
        0 => "Open",
        1 => "Unlocked",
        3 if has_unlock_at => "Scheduled",
        _ => "Locked",
    }
    .to_string()
}

pub fn library_sort_type_flag(flag: i64) -> i64 {
    const TYPES: [i64; 11] = [
        0b00000000, 0b00000100, 0b00001000, 0b00001100, 0b00010000, 0b00010100, 0b00011000,
        0b00011100, 0b00100000, 0b00111100, 0b00100100,
    ];
    TYPES
        .iter()
        .copied()
        .find(|t| *t == flag & 0b00111100)
        .unwrap_or(0)
}

pub fn library_sort_direction_flag(flag: i64) -> i64 {
    const DIRECTIONS: [i64; 2] = [0b01000000, 0b00000000];
    DIRECTIONS
        .iter()
        .copied()
        .find(|d| *d == flag & 0b01000000)
        .unwrap_or(0b01000000)
}

pub fn manga_tracker_name_from_key(key: &str) -> Option<String> {
    const TRACKERS: [(&str, &str); 11] = [
        ("AniList", "anilist"),
        ("Bangumi", "bangumi"),
        ("Comick", "comick"),
        ("Hikka", "hikka"),
        ("Kitsu", "kitsu"),
        ("MangaBaka", "mangabaka"),
        ("MangaUpdates", "mangaupdates"),
        ("MyAnimeList", "myanimelist"),
        ("Shikimori", "shikimori"),
        ("AnimePlanet", "animeplanet"),
        ("NovelUpdates", "novelupdates"),
    ];
    TRACKERS
        .iter()
        .find(|(_, k)| *k == key)
        .map(|(name, _)| name.to_string())
}

pub fn chapter_dedup_keep_ids(encoded: &str, current_id: i64) -> Result<String, String> {
    if encoded.is_empty() {
        return Ok(String::new());
    }
    let mut chapters: Vec<(i64, f64)> = Vec::new();
    for part in encoded.split(',') {
        let (id, number) = part
            .split_once(':')
            .ok_or_else(|| "NumberFormatException".to_string())?;
        let id: i64 = id
            .parse()
            .map_err(|_| "NumberFormatException".to_string())?;
        let number: f64 = number
            .parse()
            .map_err(|_| "NumberFormatException".to_string())?;
        chapters.push((id, number));
    }
    let mut seen: Vec<f64> = Vec::new();
    let kept: Vec<(i64, f64)> = chapters
        .into_iter()
        .filter(|(id, number)| {
            if *number < 0.0 {
                true
            } else if !seen.contains(number) {
                seen.push(*number);
                true
            } else {
                *id == current_id
            }
        })
        .collect();
    let current = kept
        .iter()
        .find(|(id, number)| *id == current_id && *number >= 0.0)
        .copied();
    let kept = match current {
        None => kept,
        Some(current) => kept
            .into_iter()
            .filter(|entry| *entry == current || entry.1 != current.1 || entry.1 < 0.0)
            .collect(),
    };
    Ok(kept
        .iter()
        .map(|(id, _)| id.to_string())
        .collect::<Vec<_>>()
        .join(","))
}

pub fn next_unread_index(read_flags: &str, sort_descending: bool, eh_based: bool) -> i64 {
    // Kotlin iterates UTF-16 code units, so astral characters count twice.
    let read: Vec<bool> = read_flags.encode_utf16().map(|c| c == '1' as u16).collect();
    if read.is_empty() {
        return -1;
    }
    if eh_based {
        if sort_descending {
            if !read[0] {
                0
            } else {
                -1
            }
        } else if !read[read.len() - 1] {
            (read.len() - 1) as i64
        } else {
            -1
        }
    } else if sort_descending {
        read.iter()
            .rposition(|r| !r)
            .map(|i| i as i64)
            .unwrap_or(-1)
    } else {
        read.iter().position(|r| !r).map(|i| i as i64).unwrap_or(-1)
    }
}
