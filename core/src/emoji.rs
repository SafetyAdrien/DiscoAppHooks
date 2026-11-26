//! Unicode emoji catalogue (Discord ordering and shortcodes, from
//! Discohook's dataset), grouped by category, with shortcode search.

use serde_json::Value;
use std::sync::LazyLock;

const DATA: &str = include_str!("../data/emoji.json");

#[derive(Debug, Clone, uniffi::Record)]
pub struct EmojiEntry {
    pub emoji: String,
    /// Shortcodes without colons, the first one is the main name
    pub names: Vec<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EmojiCategory {
    pub id: String,
    pub name: String,
    pub emojis: Vec<EmojiEntry>,
}

static CATALOG: LazyLock<Vec<EmojiCategory>> = LazyLock::new(|| {
    let v: Value = serde_json::from_str(DATA).unwrap_or(Value::Null);
    crate::util::get_arr(&v, "categories")
        .iter()
        .map(|c| EmojiCategory {
            id: crate::util::get_str(c, "id").unwrap_or("").into(),
            name: crate::util::get_str(c, "name").unwrap_or("").into(),
            emojis: crate::util::get_arr(c, "emojis")
                .iter()
                .filter_map(|e| {
                    let arr = e.as_array()?;
                    Some(EmojiEntry {
                        emoji: arr.first()?.as_str()?.into(),
                        names: arr[1..].iter().filter_map(|n| n.as_str().map(String::from)).collect(),
                    })
                })
                .collect(),
        })
        .collect()
});

#[uniffi::export]
pub fn emoji_catalog() -> Vec<EmojiCategory> {
    CATALOG.clone()
}

/// Shortcode search: names starting with the query first, then containing it.
#[uniffi::export]
pub fn search_emojis(query: String, limit: u32) -> Vec<EmojiEntry> {
    let q = query.trim().trim_matches(':').to_lowercase().replace(' ', "_");
    if q.is_empty() {
        return vec![];
    }
    let mut exact = vec![];
    let mut starts = vec![];
    let mut contains = vec![];
    for e in CATALOG.iter().flat_map(|c| c.emojis.iter()) {
        if e.names.iter().any(|n| *n == q) {
            exact.push(e.clone());
        } else if e.names.iter().any(|n| n.starts_with(&q)) {
            starts.push(e.clone());
        } else if e.names.iter().any(|n| n.contains(&q)) {
            contains.push(e.clone());
        }
    }
    exact.extend(starts);
    exact.extend(contains);
    exact.truncate(limit as usize);
    exact
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catalog_and_search() {
        let c = emoji_catalog();
        assert_eq!(c.len(), 8);
        assert_eq!(c[0].emojis[0].emoji, "😀");
        let r = search_emojis(":smile".into(), 10);
        assert_eq!(r[0].names[0], "smile");
        assert!(search_emojis("".into(), 10).is_empty());
        assert!(!search_emojis("flag_fr".into(), 5).is_empty());
    }
}
