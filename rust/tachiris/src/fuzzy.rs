//! Smart search ranking: the Rust port of `exh/smartsearch/SmartLibrarySearchEngine`
//! over `mihon/feature/migration/list/search/BaseSmartSearchEngine`.
//!
//! A migration or merge "smart search" cleans the title, derives query
//! variants, filters the library by containment and ranks what survived by
//! normalized Levenshtein distance against cleaned titles. On big libraries
//! that is a full-library string-distance pass, exactly the kind of work a
//! low-end phone hates doing in Kotlin with a regex per candidate.
//!
//! Faithfulness notes: lengths are measured in UTF-16 code units (what
//! `String.length` counts) and the case-insensitive containment follows the
//! Java `regionMatches(ignoreCase)` single-character upper/lower fold, so
//! results match the Kotlin engine on real titles.

/// Lowercases like `String.toLowerCase()`: Unicode-aware, expanding
/// characters that lower to more than one character (e.g. `İ`).
fn to_lowercase(s: &str) -> String {
    s.chars().flat_map(|c| c.to_lowercase()).collect()
}

fn utf16_len(s: &str) -> usize {
    s.chars().map(|c| c.len_utf16()).sum()
}

/// Case-insensitive containment in the Java `regionMatches(ignoreCase)`
/// sense: characters match if equal, or if their single-character upper or
/// lower case forms match.
fn contains_ignore_case(haystack: &str, needle: &str) -> bool {
    if needle.is_empty() {
        return true;
    }
    let h: Vec<char> = haystack.chars().collect();
    let n: Vec<char> = needle.chars().collect();
    if n.len() > h.len() {
        return false;
    }
    let eq_ignore = |a: char, b: char| -> bool {
        if a == b {
            return true;
        }
        let (au, bu) = (
            a.to_uppercase().next().unwrap_or(a),
            b.to_uppercase().next().unwrap_or(b),
        );
        if au == bu {
            return true;
        }
        let (al, bl) = (
            a.to_lowercase().next().unwrap_or(a),
            b.to_lowercase().next().unwrap_or(b),
        );
        al == bl
    };
    'outer: for start in 0..=(h.len() - n.len()) {
        for k in 0..n.len() {
            if !eq_ignore(h[start + k], n[k]) {
                continue 'outer;
            }
        }
        return true;
    }
    false
}

/// `removeTextInBrackets`: drops everything inside (and the brackets
/// themselves); `forward` reads the string backwards, which recovers content
/// from titles whose brackets are mismatched at one end.
fn remove_text_in_brackets(text: &str, forward: bool) -> String {
    let chars: Vec<char> = if forward {
        text.chars().collect()
    } else {
        text.chars().rev().collect()
    };
    let (opening, closing): (&str, &str) = if forward {
        ("([{", ")]}>")
    } else {
        (")]}>", "([{")
    };
    let mut depth = 0i32;
    let mut out: Vec<char> = Vec::new();
    for &c in &chars {
        if opening.contains(c) {
            depth += 1;
        } else if closing.contains(c) {
            // Avoid depth going negative on mismatched closing.
            if depth > 0 {
                depth -= 1;
            }
        } else if depth == 0 {
            // The Kotlin version prepends when reading backward, which is
            // the reverse of this processing order.
            out.push(c);
        }
    }
    if forward {
        out.into_iter().collect()
    } else {
        out.into_iter().rev().collect()
    }
}

/// Strips `- часть` / `- глава` chapter references (the Cyrillic regex,
/// `- часть digits` or `- глава digits`), replacing each match with a space.
fn strip_chapter_references(text: &str) -> String {
    let words = ["- часть ", "- глава "];
    let mut out: Vec<char> = Vec::with_capacity(text.len());
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0usize;
    'outer: while i < chars.len() {
        for w in words {
            let wc: Vec<char> = w.chars().collect();
            if chars[i..].starts_with(&wc) {
                // Consume the bracket, the space and the following ASCII digits.
                let mut j = i + wc.len();
                while j < chars.len() && chars[j].is_ascii_digit() {
                    j += 1;
                }
                out.push(' ');
                i = j;
                continue 'outer;
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out.into_iter().collect()
}

/// `cleanDeepSearchTitle`: lowercase, unbracket, strip chapter refs and
/// non-title characters, collapse whitespace.
pub fn clean_title(title: &str) -> String {
    let pre = to_lowercase(title);

    let mut cleaned = remove_text_in_brackets(&pre, true);
    if utf16_len(&cleaned) <= 5 {
        cleaned = remove_text_in_brackets(&pre, false);
    }

    cleaned = strip_chapter_references(&cleaned)
        .trim()
        .to_string();

    // `titleRegex` = [^a-zA-Z0-9- ]: keep ASCII letters, digits, dash, space.
    let cleaned_eng: String = cleaned
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == ' ' {
                c
            } else {
                ' '
            }
        })
        .collect();

    // `titleCyrillicRegex` = [^\p{L}0-9- ]: keep Unicode letters instead.
    cleaned = if utf16_len(&cleaned_eng) <= 5 {
        cleaned
            .chars()
            .map(|c| {
                if c.is_alphabetic() || c.is_ascii_digit() || c == '-' || c == ' ' {
                    c
                } else {
                    ' '
                }
            })
            .collect()
    } else {
        cleaned_eng
    };

    cleaned
        .trim()
        .replace(" - ", " ")
        .replace_multi_space()
}

trait ReplaceMultiSpace {
    fn replace_multi_space(self) -> String;
}

impl ReplaceMultiSpace for String {
    /// `Regex(" +")` replace with " ": collapse runs of spaces.
    fn replace_multi_space(self) -> String {
        let mut out = String::with_capacity(self.len());
        let mut in_space = false;
        for c in self.chars() {
            if c == ' ' {
                if !in_space {
                    out.push(' ');
                    in_space = true;
                }
            } else {
                out.push(c);
                in_space = false;
            }
        }
        out
    }
}

/// `getDeepSearchQueries`: the whole cleaned title, its two longest words,
/// the longest word, the first two words and the first word, deduplicated.
fn deep_queries(cleaned: &str) -> Vec<String> {
    let split: Vec<&str> = cleaned.split(' ').filter(|s| !s.is_empty()).collect();
    if split.is_empty() {
        return Vec::new();
    }
    let mut sorted_by_largest: Vec<&str> = split.clone();
    sorted_by_largest.sort_by(|a, b| b.len().cmp(&a.len()));

    let mut queries: Vec<String> = Vec::new();
    let variants: Vec<Vec<String>> = vec![
        vec![cleaned.to_string()],
        sorted_by_largest.iter().take(2).map(|s| s.to_string()).collect(),
        sorted_by_largest.iter().take(1).map(|s| s.to_string()).collect(),
        split.iter().take(2).map(|s| s.to_string()).collect(),
        split.iter().take(1).map(|s| s.to_string()).collect(),
    ];
    for v in variants {
        let q = v.join(" ").trim().to_string();
        if !queries.contains(&q) {
            queries.push(q);
        }
    }
    queries
}

/// Normalized Levenshtein similarity, UTF-16 code units as the alphabet:
/// `1 - distance / max(len(a), len(b))`, and 1.0 for two empty strings.
fn normalized_similarity(a: &str, b: &str) -> f64 {
    let a: Vec<u16> = a.encode_utf16().collect();
    let b: Vec<u16> = b.encode_utf16().collect();
    let max = a.len().max(b.len());
    if max == 0 {
        return 1.0;
    }
    // Two rolling rows; u16 distances cannot overflow a u32 row type.
    let mut prev: Vec<u32> = (0..=b.len() as u32).collect();
    let mut cur: Vec<u32> = vec![0; b.len() + 1];
    for (i, ca) in a.iter().enumerate() {
        cur[0] = i as u32 + 1;
        for (j, cb) in b.iter().enumerate() {
            let cost = if ca == cb { 0 } else { 1 };
            cur[j + 1] = (cur[j] + 1).min(prev[j + 1] + 1).min(prev[j] + cost);
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    let dist = prev[b.len()] as f64;
    1.0 - dist / max as f64
}

/// `SmartLibrarySearchEngine.smartSearch`: the best library entry for
/// `title`, or `None` when nothing clears `threshold`.
///
/// Mirrors `BaseSmartSearchEngine.deepSearch` with the library filter action:
/// candidates are the entries whose `ogTitle` contains the query
/// case-insensitively; distances compare the cleaned query title against the
/// cleaned candidate title; a single query with a single candidate is
/// distance 1.0 (always eligible). Ties keep the first, like
/// `maxByOrNull`.
pub fn smart_library_search(title: &str, og_titles: &[&str], threshold: f64) -> Option<(usize, f64)> {
    let cleaned = clean_title(title);
    let queries = deep_queries(&cleaned);
    let cleaned_titles: Vec<String> = og_titles.iter().map(|t| clean_title(t)).collect();

    let mut best: Option<(usize, f64)> = None;
    for query in &queries {
        let candidates: Vec<usize> = og_titles
            .iter()
            .enumerate()
            .filter(|(_, t)| contains_ignore_case(t, query))
            .map(|(i, _)| i)
            .collect();
        let compute_distance = queries.len() > 1 || candidates.len() > 1;
        for idx in candidates {
            let distance = if compute_distance {
                normalized_similarity(&cleaned, &cleaned_titles[idx])
            } else {
                1.0
            };
            if distance >= threshold {
                let better = match best {
                    None => true,
                    Some((_, d)) => distance > d,
                };
                if better {
                    best = Some((idx, distance));
                }
            }
        }
    }
    best
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_strips_brackets_and_casing() {
        // Bracketed text is dropped entirely, like the Kotlin engine.
        assert_eq!(clean_title("Solo Leveling (Novel)"), "solo leveling");
        assert_eq!(clean_title("[Tower of God] Vol. 3"), "vol 3");
    }

    #[test]
    fn clean_keeps_dash_and_digits() {
        assert_eq!(clean_title("Re-Monster 2"), "re-monster 2");
    }

    #[test]
    fn clean_strips_chapter_refs() {
        // "- часть 42" is dropped, then the ASCII-only regex blanks the
        // Cyrillic remainder (length > 5): the Kotlin engine does the same.
        assert_eq!(clean_title("Врата Стали - часть 42"), "");
        assert_eq!(clean_title("Врата Стали - глава 7"), "");
    }

    #[test]
    fn clean_collapses_spaces() {
        assert_eq!(clean_title("  one   two  "), "one two");
    }

    #[test]
    fn clean_short_title_uses_letter_regex() {
        // Cyrillic title is all letters; the ASCII regex would blank it, the
        // short-title branch keeps it.
        assert_eq!(clean_title("Врата"), "врата");
    }

    #[test]
    fn bracket_removal_unmatched() {
        // An unclosed bracket swallows the rest forward; an unmatched close
        // is ignored and the text survives, as in Kotlin.
        assert_eq!(remove_text_in_brackets("(one", true), "");
        assert_eq!(remove_text_in_brackets("one)", true), "one");
    }

    #[test]
    fn contains_case_insensitive() {
        assert!(contains_ignore_case("One Piece", "piece"));
        assert!(contains_ignore_case("One Piece", "ONE"));
        assert!(!contains_ignore_case("One Piece", "piecez"));
        assert!(contains_ignore_case("Врата Стали", "СТАЛИ"));
        assert!(contains_ignore_case("whatever", ""));
    }

    #[test]
    fn similarity_identical() {
        assert!((normalized_similarity("solo leveling", "solo leveling") - 1.0).abs() < 1e-9);
    }

    #[test]
    fn similarity_known_distance() {
        // "abc" vs "abd": distance 1, max 3 -> 1 - 1/3.
        assert!((normalized_similarity("abc", "abd") - (1.0 - 1.0 / 3.0)).abs() < 1e-9);
        // Empty vs empty is a perfect match.
        assert!((normalized_similarity("", "") - 1.0).abs() < 1e-9);
        // "ab" vs "": distance 2, max 2 -> 0.
        assert!((normalized_similarity("ab", "") - 0.0).abs() < 1e-9);
    }

    #[test]
    fn smart_search_exact_title() {
        let titles = ["Solo Leveling", "One Piece", "Berserk"];
        let (idx, dist) = smart_library_search("Solo Leveling", &titles, 0.7).unwrap();
        assert_eq!(idx, 0);
        assert!(dist >= 0.99);
    }

    #[test]
    fn smart_search_fuzzy_match() {
        let titles = ["Solo Leveling (Novel)", "One Piece", "Berserk"];
        let (idx, _) = smart_library_search("[Solo Leveling] Novel", &titles, 0.7).unwrap();
        assert_eq!(idx, 0);
    }

    #[test]
    fn smart_search_no_match() {
        let titles = ["One Piece", "Berserk"];
        assert!(smart_library_search("zzzz qqqq", &titles, 0.7).is_none());
    }

    #[test]
    fn smart_search_single_candidate_is_perfect() {
        // A query equal to the title: similarity 1.0.
        let titles = ["Only Manga Here"];
        let (idx, dist) = smart_library_search("only manga here", &titles, 0.7).unwrap();
        assert_eq!(idx, 0);
        assert!((dist - 1.0).abs() < 1e-9);
    }

    #[test]
    fn deep_queries_variants() {
        let qs = deep_queries("one two three");
        assert_eq!(
            qs,
            vec![
                "one two three".to_string(),
                "three one".to_string(), // two longest, sorted by length desc
                "three".to_string(),     // longest
                "one two".to_string(),   // first two
                "one".to_string(),       // first
            ]
        );
    }
}

#[cfg(test)]
#[allow(dead_code)]
mod debug_shims {
    use super::*;
    #[test]
    fn debug_clean() {
        println!("clean('[Solo Leveling] Novel') = {:?}", clean_title("[Solo Leveling] Novel"));
        println!("clean('Solo Leveling (Novel)') = {:?}", clean_title("Solo Leveling (Novel)"));
        println!("clean('One Piece') = {:?}", clean_title("One Piece"));
        println!("clean('Berserk') = {:?}", clean_title("Berserk"));
        println!("queries(novel) = {:?}", deep_queries("novel"));
    }
}
