//! Wave-4 pure units ported from Kotlin (tracker status mappings, AniList
//! score formatting, MangaDex status, sync label, library group order,
//! encryption strength, math helpers), verified with rust-anything against
//! the original bodies. Every function returns `Err` exactly where the
//! Kotlin original throws, so the call site falls back to its original body
//! and the original exception surfaces unchanged.

fn unknown_status<T>(status: impl std::fmt::Display) -> Result<T, String> {
    Err(format!(
        "kotlin.NotImplementedError: Unknown status: {status}"
    ))
}

pub fn bangumi_to_api_status(status: i64) -> Result<i64, String> {
    match status {
        1..=5 => Ok(status),
        _ => unknown_status(status),
    }
}

pub fn bangumi_from_api_status(r#type: i64) -> Result<i64, String> {
    match r#type {
        1..=5 => Ok(r#type),
        _ => unknown_status(r#type),
    }
}

pub fn mangabaka_to_api_status(status: i64) -> Result<String, String> {
    Ok(match status {
        7 => "considering",
        2 => "completed",
        4 => "dropped",
        3 => "paused",
        5 => "plan_to_read",
        1 => "reading",
        6 => "rereading",
        _ => return unknown_status(status),
    }
    .to_string())
}

pub fn mangabaka_from_api_status(state: String) -> Result<i64, String> {
    match state.as_str() {
        "considering" => Ok(7),
        "completed" => Ok(2),
        "dropped" => Ok(4),
        "paused" => Ok(3),
        "plan_to_read" => Ok(5),
        "reading" => Ok(1),
        "rereading" => Ok(6),
        _ => unknown_status(state),
    }
}

pub fn mangabaka_default_status(pref: String) -> Result<i64, String> {
    Ok(match pref.as_str() {
        "considering" => 7,
        _ => 5,
    })
}

pub fn mangabaka_store_default_status(default_status: String) -> Result<String, String> {
    let lower: String = default_status
        .chars()
        .flat_map(|c| c.to_lowercase())
        .collect();
    Ok(match lower.as_str() {
        "considering" => "considering",
        _ => "plan_to_read",
    }
    .to_string())
}

pub fn mal_to_api_status(status: i64) -> Result<Option<String>, String> {
    Ok(match status {
        1 | 7 => Some("reading"),
        2 => Some("completed"),
        3 => Some("on_hold"),
        4 => Some("dropped"),
        6 => Some("plan_to_read"),
        _ => None,
    }
    .map(str::to_string))
}

pub fn mal_from_api_status(status: String) -> Result<i64, String> {
    Ok(match status.as_str() {
        "completed" => 2,
        "on_hold" => 3,
        "dropped" => 4,
        "plan_to_read" => 6,
        _ => 1,
    })
}

pub fn hikka_to_api_status(status: i64) -> Result<String, String> {
    Ok(match status {
        0 | 5 => "reading",
        1 => "completed",
        2 => "on_hold",
        3 => "dropped",
        4 => "planned",
        _ => {
            return Err(format!(
                "kotlin.NotImplementedError: Hikka: Unknown status: {status}"
            ));
        }
    }
    .to_string())
}

pub fn hikka_from_api_status(status: String) -> Result<i64, String> {
    match status.as_str() {
        "reading" => Ok(0),
        "completed" => Ok(1),
        "on_hold" => Ok(2),
        "dropped" => Ok(3),
        "planned" => Ok(4),
        _ => Err(format!(
            "kotlin.NotImplementedError: Hikka: Unknown status: {status}"
        )),
    }
}

pub fn kitsu_to_api_status(status: i64) -> Result<String, String> {
    Ok(match status {
        1 => "CURRENT",
        5 => "PLANNED",
        2 => "COMPLETED",
        3 => "ON_HOLD",
        4 => "DROPPED",
        _ => return Err(format!("Exception: Unknown status: {status}")),
    }
    .to_string())
}

pub fn kitsu_from_api_status(status: String) -> Result<i64, String> {
    match status.as_str() {
        "CURRENT" => Ok(1),
        "PLANNED" => Ok(5),
        "COMPLETED" => Ok(2),
        "ON_HOLD" => Ok(3),
        "DROPPED" => Ok(4),
        _ => Err(format!("Exception: Unknown status: {status}")),
    }
}

pub fn shikimori_to_api_status(status: i64) -> Result<String, String> {
    Ok(match status {
        1 => "watching",
        2 => "completed",
        3 => "on_hold",
        4 => "dropped",
        5 => "planned",
        6 => "rewatching",
        _ => return unknown_status(status),
    }
    .to_string())
}

pub fn shikimori_from_api_status(status: String) -> Result<i64, String> {
    match status.as_str() {
        "planned" => Ok(5),
        "watching" => Ok(1),
        "rewatching" => Ok(6),
        "completed" => Ok(2),
        "on_hold" => Ok(3),
        "dropped" => Ok(4),
        _ => unknown_status(status),
    }
}

pub fn anilist_to_api_status(status: i64) -> Result<String, String> {
    Ok(match status {
        1 => "CURRENT",
        2 => "COMPLETED",
        3 => "PAUSED",
        4 => "DROPPED",
        5 => "PLANNING",
        6 => "REPEATING",
        _ => return unknown_status(status),
    }
    .to_string())
}

pub fn anilist_from_api_status(status: String) -> Result<i64, String> {
    match status.as_str() {
        "CURRENT" => Ok(1),
        "COMPLETED" => Ok(2),
        "PAUSED" => Ok(3),
        "DROPPED" => Ok(4),
        "PLANNING" => Ok(5),
        "REPEATING" => Ok(6),
        _ => unknown_status(status),
    }
}

/// Java `Double.toString`: shortest round-trip digits, plain notation for
/// 1e-3 <= |v| < 1e7 with a trailing `.0` for integral values, scientific
/// `d.dddE<exp>` outside that range.
fn java_double_to_string(value: f64) -> String {
    if value.is_nan() {
        return "NaN".to_string();
    }
    if value.is_infinite() {
        return if value > 0.0 { "Infinity" } else { "-Infinity" }.to_string();
    }
    if value == 0.0 {
        return if value.is_sign_negative() {
            "-0.0"
        } else {
            "0.0"
        }
        .to_string();
    }
    let sign = if value < 0.0 { "-" } else { "" };
    let abs = value.abs();
    if (1e-3..1e7).contains(&abs) {
        let text = format!("{abs}");
        if text.contains('.') || text.contains('e') {
            format!("{sign}{text}")
        } else {
            format!("{sign}{text}.0")
        }
    } else {
        let sci = format!("{abs:e}");
        let (mantissa, exp) = sci.split_once('e').unwrap_or((&sci, "0"));
        let mantissa = if mantissa.contains('.') {
            mantissa.to_string()
        } else {
            format!("{mantissa}.0")
        };
        format!("{sign}{mantissa}E{exp}")
    }
}

pub fn anilist_api_score(score_type: String, score: f64) -> Result<String, String> {
    Ok(match score_type.as_str() {
        // Kotlin Double.toInt() saturates and maps NaN to 0, like `as i32`.
        "POINT_10" => ((score as i32) / 10).to_string(),
        "POINT_100" => (score as i32).to_string(),
        "POINT_5" => if score == 0.0 {
            "0"
        } else if score < 30.0 {
            "1"
        } else if score < 50.0 {
            "2"
        } else if score < 70.0 {
            "3"
        } else if score < 90.0 {
            "4"
        } else {
            "5"
        }
        .to_string(),
        "POINT_3" => if score == 0.0 {
            "0"
        } else if score <= 35.0 {
            ":("
        } else if score <= 60.0 {
            ":|"
        } else {
            ":)"
        }
        .to_string(),
        "POINT_10_DECIMAL" => java_double_to_string(score / 10.0),
        _ => return Err("kotlin.NotImplementedError: Unknown score type".to_string()),
    })
}

pub fn md_parse_status(status: String) -> Result<i64, String> {
    Ok(match status.as_str() {
        "ongoing" => 1,
        "completed" => 4,
        "cancelled" => 5,
        "hiatus" => 6,
        _ => 0,
    })
}

pub fn sync_event_message(message: String) -> Result<String, String> {
    if message == "Failed to push sync data" || message == "OutOfMemoryError" {
        return Ok(message);
    }
    if let Some(rest) = message.strip_prefix("Server answered ") {
        // Kotlin take(24) counts UTF-16 code units; the prefix is 16 units.
        // Splitting a surrogate pair cannot cross back over JNI, so refuse
        // and let the Kotlin fallback produce its exact string.
        let mut units = 16usize;
        let mut end = 16usize;
        for (index, ch) in rest.char_indices() {
            let width = ch.len_utf16();
            if units + width > 24 {
                if units < 24 {
                    return Err("sync label would split a surrogate pair".to_string());
                }
                break;
            }
            units += width;
            end = 16 + index + ch.len_utf8();
            if units == 24 {
                break;
            }
        }
        return Ok(message[..end].to_string());
    }
    Ok("Sync failed".to_string())
}

pub fn library_status_group_order(status: String) -> Result<i64, String> {
    match status.as_str() {
        "Ongoing" => Ok(1),
        "Licensed" => Ok(2),
        "Cancelled" => Ok(3),
        "OnHiatus" => Ok(4),
        "PublishingFinished" => Ok(5),
        "Completed" => Ok(6),
        "Upcoming" => Ok(7),
        "Dropped" => Ok(8),
        "Unknown" => Ok(9),
        _ => unknown_status(status),
    }
}

pub fn encryption_strength(r#type: String) -> Result<i64, String> {
    match r#type.as_str() {
        "AES_256" => Ok(3),
        "AES_128" => Ok(2),
        "ZIP_STANDARD" => Ok(1),
        _ => Err(format!("kotlin.NotImplementedError: Unknown type: {type}")),
    }
}

pub fn is_encryption_downgrade(current: String, new_type: String) -> Result<bool, String> {
    Ok(encryption_strength(new_type)? < encryption_strength(current)?)
}

pub fn floor_to_int(value: f64) -> Result<i64, String> {
    Ok(value.floor() as i32 as i64)
}

pub fn null_if_zero_long(value: i64) -> Result<Option<i64>, String> {
    Ok(if value == 0 { None } else { Some(value) })
}
