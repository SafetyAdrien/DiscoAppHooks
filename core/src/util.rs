use serde_json::{Map, Value};
use std::time::{SystemTime, UNIX_EPOCH};

pub const MESSAGE_FLAG_SUPPRESS_EMBEDS: u64 = 1 << 2;
pub const MESSAGE_FLAG_SUPPRESS_NOTIFICATIONS: u64 = 1 << 12;
pub const MESSAGE_FLAG_IS_COMPONENTS_V2: u64 = 1 << 15;
/// Flags a webhook is allowed to set when executing/editing.
pub const SENDABLE_FLAGS: u64 =
    MESSAGE_FLAG_SUPPRESS_EMBEDS | MESSAGE_FLAG_SUPPRESS_NOTIFICATIONS | MESSAGE_FLAG_IS_COMPONENTS_V2;

pub mod component_type {
    pub const ACTION_ROW: u64 = 1;
    pub const BUTTON: u64 = 2;
    pub const STRING_SELECT: u64 = 3;
    pub const TEXT_INPUT: u64 = 4;
    pub const USER_SELECT: u64 = 5;
    pub const ROLE_SELECT: u64 = 6;
    pub const MENTIONABLE_SELECT: u64 = 7;
    pub const CHANNEL_SELECT: u64 = 8;
    pub const SECTION: u64 = 9;
    pub const TEXT_DISPLAY: u64 = 10;
    pub const THUMBNAIL: u64 = 11;
    pub const MEDIA_GALLERY: u64 = 12;
    pub const FILE: u64 = 13;
    pub const SEPARATOR: u64 = 14;
    pub const CONTAINER: u64 = 17;
    /// Foldable list of labelled groups of components (Bot UI Kit, 2026).
    pub const COLLAPSIBLE: u64 = 24;
    /// Section with a leading and/or trailing accessory (Bot UI Kit, 2026).
    pub const SECTION_V2: u64 = 29;

    /// Section of either generation (texts + accessories).
    pub fn is_section(t: u64) -> bool {
        t == SECTION || t == SECTION_V2
    }

    pub fn is_select(t: u64) -> bool {
        matches!(t, STRING_SELECT | USER_SELECT | ROLE_SELECT | MENTIONABLE_SELECT | CHANNEL_SELECT)
    }
}

pub mod button_style {
    pub const PRIMARY: u64 = 1;
    pub const SECONDARY: u64 = 2;
    pub const SUCCESS: u64 = 3;
    pub const DANGER: u64 = 4;
    pub const LINK: u64 = 5;
    pub const PREMIUM: u64 = 6;
}

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

pub fn random_key(len: usize) -> String {
    (0..len)
        .map(|_| ALPHABET[fastrand::usize(..ALPHABET.len())] as char)
        .collect()
}

/// Discord counts characters (Unicode scalar values), not bytes.
pub fn char_len(s: &str) -> usize {
    s.chars().count()
}

pub fn get_str<'a>(v: &'a Value, key: &str) -> Option<&'a str> {
    v.get(key).and_then(Value::as_str)
}

pub fn get_u64(v: &Value, key: &str) -> Option<u64> {
    v.get(key).and_then(Value::as_u64)
}

pub fn get_arr<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    v.get(key).and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])
}

pub fn is_snowflake(s: &str) -> bool {
    (15..=21).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit())
}

/// Recursively removes every editor-only key (prefixed with `_`), e.g.
/// `_id`, `_key`, `_files`, `_collapsed`.
pub fn strip_private(v: &mut Value) {
    match v {
        Value::Object(map) => {
            map.retain(|k, _| !k.starts_with('_'));
            for child in map.values_mut() {
                strip_private(child);
            }
        }
        Value::Array(items) => items.iter_mut().for_each(strip_private),
        _ => {}
    }
}

/// Array names whose object elements receive a stable `_key` so the UI can
/// keep per-item state (collapsed, text cursor) across reorders.
const KEYED_ARRAYS: &[&str] = &["messages", "embeds", "fields", "components", "options", "items", "_files", "answers"];

/// Ensures each element of a keyed array has a `_key` (or `_id` for messages).
/// With `regenerate`, existing keys are replaced (used when duplicating).
pub fn assign_keys(v: &mut Value, regenerate: bool) {
    assign_keys_inner(v, None, regenerate)
}

fn assign_keys_inner(v: &mut Value, array_name: Option<&str>, regenerate: bool) {
    match v {
        Value::Object(map) => {
            if let Some(name) = array_name {
                let key_name = if name == "messages" { "_id" } else { "_key" };
                if regenerate || !map.get(key_name).map(Value::is_string).unwrap_or(false) {
                    map.insert(key_name.into(), Value::String(random_key(10)));
                }
            }
            for (k, child) in map.iter_mut() {
                if let Value::Array(items) = child {
                    let keyed = KEYED_ARRAYS.contains(&k.as_str());
                    for item in items.iter_mut() {
                        assign_keys_inner(item, keyed.then_some(k.as_str()), regenerate);
                    }
                } else if child.is_object() {
                    assign_keys_inner(child, None, regenerate);
                }
            }
        }
        Value::Array(items) => {
            for item in items.iter_mut() {
                assign_keys_inner(item, None, regenerate);
            }
        }
        _ => {}
    }
}

pub fn obj() -> Value {
    Value::Object(Map::new())
}

/// `<url>` must be http(s) or (when allowed) an `attachment://` reference.
pub fn is_valid_media_url(url: &str, allow_attachment: bool) -> bool {
    if allow_attachment && url.starts_with("attachment://") && url.len() > "attachment://".len() {
        return true;
    }
    match url::Url::parse(url) {
        Ok(u) => matches!(u.scheme(), "http" | "https") && u.host().is_some(),
        Err(_) => false,
    }
}

pub fn is_valid_link_url(url: &str) -> bool {
    match url::Url::parse(url) {
        Ok(u) => matches!(u.scheme(), "http" | "https" | "discord") && (u.scheme() == "discord" || u.host().is_some()),
        Err(_) => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn keys_are_assigned_and_stripped() {
        let mut v = json!({"messages":[{"data":{"embeds":[{"title":"a","fields":[{"name":"n","value":"v"}]}]}}]});
        assign_keys(&mut v, false);
        assert!(v["messages"][0]["_id"].is_string());
        assert!(v["messages"][0]["data"]["embeds"][0]["_key"].is_string());
        assert!(v["messages"][0]["data"]["embeds"][0]["fields"][0]["_key"].is_string());
        let id = v["messages"][0]["_id"].clone();
        assign_keys(&mut v, false);
        assert_eq!(v["messages"][0]["_id"], id);
        strip_private(&mut v);
        assert!(v["messages"][0].get("_id").is_none());
        assert!(v["messages"][0]["data"]["embeds"][0].get("_key").is_none());
    }
}
