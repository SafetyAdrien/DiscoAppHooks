//! Discohook-compatible share links (`?data=<base64url JSON>`) and JSON
//! import/export with format auto-detection.

use crate::error::{CoreError, Result};
use crate::util::{assign_keys, get_arr, strip_private};
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use base64::Engine as _;
use serde_json::{json, Map, Value};

pub const SHARE_ORIGIN: &str = "https://discohook.app";

/// Makes any accepted input conform to `{version:"d2", messages:[{data:{}}]}`.
pub fn normalize(mut doc: Value) -> Result<Value> {
    // Accept a bare message (Discord API message or webhook payload) too.
    if doc.get("messages").is_none() {
        if looks_like_message_data(&doc) {
            let data = if doc.get("id").is_some() && doc.get("channel_id").is_some() {
                crate::convert::message_from_api(&doc)
            } else {
                doc
            };
            doc = json!({"messages":[{"data": data}]});
        } else {
            return Err(CoreError::Invalid("Format non reconnu : il faut un message ou un objet {\"messages\": [...]}".into()));
        }
    }
    let Some(messages) = doc.get_mut("messages").and_then(Value::as_array_mut) else {
        return Err(CoreError::Invalid("« messages » doit être une liste".into()));
    };
    for m in messages.iter_mut() {
        if !m.is_object() {
            *m = json!({"data":{}});
        }
        let map = m.as_object_mut().unwrap();
        if !map.get("data").map(Value::is_object).unwrap_or(false) {
            map.insert("data".into(), Value::Object(Map::new()));
        }
        let data = map.get_mut("data").unwrap().as_object_mut().unwrap();
        // Legacy Discohook (pre-2025) stored the profile under `author`.
        if let Some(author) = data.get("author").cloned() {
            if !data.contains_key("username") {
                if let Some(n) = author.get("name").and_then(Value::as_str) {
                    data.insert("username".into(), json!(n));
                }
            }
            if !data.contains_key("avatar_url") {
                if let Some(n) = author.get("icon_url").and_then(Value::as_str) {
                    data.insert("avatar_url".into(), json!(n));
                }
            }
        }
        if data.get("embeds").map(Value::is_null).unwrap_or(false) {
            data.shift_remove("embeds");
        }
        if data.get("content").map(Value::is_null).unwrap_or(false) {
            data.shift_remove("content");
        }
    }
    if let Some(obj) = doc.as_object_mut() {
        obj.insert("version".into(), json!("d2"));
    }
    assign_keys(&mut doc, false);
    Ok(doc)
}

fn looks_like_message_data(v: &Value) -> bool {
    v.is_object()
        && ["content", "embeds", "components", "username", "avatar_url", "attachments"]
            .iter()
            .any(|k| v.get(*k).is_some())
}

pub fn base64_decode_any(s: &str) -> Option<String> {
    // A '+' of standard base64 becomes ' ' once a query string is decoded.
    let cleaned: String = s
        .trim()
        .trim_end_matches('=')
        .chars()
        .filter(|c| !matches!(c, '\n' | '\r' | '\t'))
        .map(|c| if c == ' ' { '+' } else { c })
        .collect();
    let bytes = URL_SAFE_NO_PAD
        .decode(cleaned.replace('+', "-").replace('/', "_"))
        .ok()?;
    String::from_utf8(bytes).ok()
}

/// Accepts a share link (`discohook.app/?data=…`, legacy `discohook.org`),
/// raw base64, or raw JSON.
pub fn import_text(text: &str) -> Result<Value> {
    let t = text.trim();
    if t.starts_with('{') || t.starts_with('[') {
        let v: Value = serde_json::from_str(t)?;
        let v = if v.is_array() { json!({"messages": v.as_array().unwrap().iter().map(|d| json!({"data": d})).collect::<Vec<_>>()}) } else { v };
        return normalize(v);
    }
    if let Ok(u) = url::Url::parse(t) {
        let params: Vec<(String, String)> = u.query_pairs().into_owned().collect();
        if let Some((_, data)) = params.iter().find(|(k, _)| k == "data") {
            let json = base64_decode_any(data).ok_or_else(|| CoreError::Invalid("Lien de partage corrompu".into()))?;
            return normalize(serde_json::from_str(&json)?);
        }
        if params.iter().any(|(k, _)| k == "share") || u.path().starts_with("/link") {
            return Err(CoreError::Invalid(
                "Les liens courts Discohook (?share=…) passent par le serveur Discohook : ouvre-le dans un navigateur puis copie le JSON (Options → JSON)".into(),
            ));
        }
        return Err(CoreError::Invalid("Ce lien ne contient pas de message Discohook".into()));
    }
    if let Some(json) = base64_decode_any(t) {
        if let Ok(v) = serde_json::from_str::<Value>(&json) {
            return normalize(v);
        }
    }
    Err(CoreError::Invalid("Rien d'importable : colle un lien Discohook ou du JSON".into()))
}

/// Document without editor-only state, ready for export or sharing.
/// Local files cannot be shared, so `_files` disappear with the other
/// private keys.
pub fn export_doc(doc: &Value, keep_message_ids: bool) -> Value {
    let mut out = doc.clone();
    if let Some(msgs) = out.get_mut("messages").and_then(Value::as_array_mut) {
        for m in msgs.iter_mut() {
            let id = m.get("_id").cloned();
            strip_private(m);
            if keep_message_ids {
                if let (Some(id), Some(map)) = (id, m.as_object_mut()) {
                    map.insert("_id".into(), id);
                }
            }
        }
    }
    if let Some(map) = out.as_object_mut() {
        map.retain(|k, _| !k.starts_with('_'));
        map.shift_remove("targets");
        map.shift_remove("backup_id");
    }
    out
}

pub fn share_url(doc: &Value) -> String {
    let data = export_doc(doc, false);
    let payload = json!({"version":"d2","messages": data.get("messages").cloned().unwrap_or(json!([]))});
    format!("{SHARE_ORIGIN}/?data={}", URL_SAFE_NO_PAD.encode(payload.to_string()))
}

/// Discohook's own `base64Encode` uses standard base64; kept for tests and
/// for completeness when producing legacy links.
pub fn base64_standard(s: &str) -> String {
    STANDARD.encode(s)
}

pub fn message_count(doc: &Value) -> usize {
    get_arr(doc, "messages").len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn share_roundtrip() {
        let doc = normalize(json!({"messages":[{"data":{"content":"Salut é 👋","embeds":[{"title":"T"}],"_files":[{"path":"/x"}]}}]})).unwrap();
        let url = share_url(&doc);
        assert!(url.starts_with("https://discohook.app/?data="));
        let back = import_text(&url).unwrap();
        assert_eq!(back["messages"][0]["data"]["content"], "Salut é 👋");
        assert!(back["messages"][0]["data"].get("_files").is_none());
        assert!(back["messages"][0]["_id"].is_string());
    }

    #[test]
    fn imports_padded_standard_base64_from_legacy_links() {
        let json = r#"{"messages":[{"data":{"content":"a?b>c"}}]}"#;
        let url = format!("https://discohook.org/?data={}", base64_standard(json));
        let back = import_text(&url).unwrap();
        assert_eq!(back["messages"][0]["data"]["content"], "a?b>c");
    }

    #[test]
    fn imports_bare_payloads_and_legacy_author() {
        let v = import_text(r#"{"content":"x","embeds":null}"#).unwrap();
        assert_eq!(v["messages"][0]["data"]["content"], "x");
        assert!(v["messages"][0]["data"].get("embeds").is_none());
        let v = import_text(r#"{"messages":[{"data":{"author":{"name":"Old","icon_url":"https://a/b.png"}}}]}"#).unwrap();
        assert_eq!(v["messages"][0]["data"]["username"], "Old");
        assert!(import_text("https://discohook.app/?share=abc").is_err());
        assert!(import_text("hello").is_err());
    }
}
