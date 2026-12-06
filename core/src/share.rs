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

/// A document from outside the app (link, pasted JSON, file, short link):
/// every editor-only key (`_…`) goes before it is used. They never travel
/// (exports strip them), and `_files` holds paths of local files that a
/// send would upload: a crafted document could point them at the app's
/// own files (tokens).
pub fn normalize_external(mut doc: Value) -> Result<Value> {
    strip_private(&mut doc);
    normalize(doc)
}

/// Accepts a share link (`discohook.app/?data=…`, legacy `discohook.org`),
/// raw base64, or raw JSON. Editor-only keys are dropped (see
/// [`normalize_external`]).
pub fn import_text(text: &str) -> Result<Value> {
    let t = text.trim();
    if t.starts_with('{') || t.starts_with('[') {
        let v: Value = serde_json::from_str(t)?;
        let v = if v.is_array() { json!({"messages": v.as_array().unwrap().iter().map(|d| json!({"data": d})).collect::<Vec<_>>()}) } else { v };
        return normalize_external(v);
    }
    if let Ok(u) = url::Url::parse(t) {
        let params: Vec<(String, String)> = u.query_pairs().into_owned().collect();
        if let Some((_, data)) = params.iter().find(|(k, _)| k == "data") {
            let json = base64_decode_any(data).ok_or_else(|| CoreError::Invalid("Lien de partage corrompu".into()))?;
            return normalize_external(serde_json::from_str(&json)?);
        }
        if params.iter().any(|(k, _)| k == "share") || u.path().starts_with("/link") {
            return Err(CoreError::Invalid(
                "Lien court Discohook : il se charge en ligne (Importer un lien ou du JSON)".into(),
            ));
        }
        return Err(CoreError::Invalid("Ce lien ne contient pas de message Discohook".into()));
    }
    if let Some(json) = base64_decode_any(t) {
        if let Ok(v) = serde_json::from_str::<Value>(&json) {
            return normalize_external(v);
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

// ── short links (Discohook's share API) ──────────────────────────────────

/// A short share link created on discohook.app, valid until `expires_ms`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ShortLink {
    pub url: String,
    pub expires_ms: i64,
}

/// Validity Discohook accepts for a short link (seconds): 5 min to 4 weeks.
pub const SHORT_LINK_TTL: std::ops::RangeInclusive<u64> = 300..=2_419_200;

fn shared_payload(doc: &Value) -> Value {
    let data = export_doc(doc, false);
    json!({"version":"d2","messages": data.get("messages").cloned().unwrap_or(json!([]))})
}

fn http_error(e: ureq::Error, what: &str) -> CoreError {
    match e {
        ureq::Error::Status(429, _) => CoreError::Network("Discohook limite les liens créés : réessaie dans quelques secondes".into()),
        ureq::Error::Status(404, _) => CoreError::Invalid("Ce lien court a expiré ou n'existe pas".into()),
        ureq::Error::Status(code, r) => {
            let msg = r.into_string().ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).and_then(|v| v.get("message").and_then(Value::as_str).map(String::from));
            CoreError::Network(format!("{what} : {}", msg.unwrap_or_else(|| format!("HTTP {code}"))))
        }
        ureq::Error::Transport(t) => CoreError::Network(format!("{what} impossible : {t}")),
    }
}

/// Network. Creates a short link `https://discohook.app/?share=…` that
/// Discohook keeps for `ttl_secs` (clamped to 5 min – 4 weeks). Local
/// files are not part of it.
pub fn create_short_link(doc: &Value, ttl_secs: u64) -> Result<ShortLink> {
    let ttl = ttl_secs.clamp(*SHORT_LINK_TTL.start(), *SHORT_LINK_TTL.end());
    let body = json!({ "data": shared_payload(doc), "ttl": ttl });
    let res = crate::webhook::agent()
        .post(&format!("{SHARE_ORIGIN}/api/v1/share"))
        .set("Content-Type", "application/json")
        .send_string(&body.to_string())
        .map_err(|e| http_error(e, "Création du lien"))?;
    let v: Value = serde_json::from_str(&res.into_string()?)?;
    let url = v.get("url").and_then(Value::as_str).ok_or_else(|| CoreError::Network("Réponse inattendue de Discohook".into()))?;
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0);
    let expires_ms = v
        .get("expires")
        .and_then(Value::as_str)
        .and_then(crate::account::iso_ms)
        .unwrap_or(now + ttl as i64 * 1000);
    Ok(ShortLink { url: url.to_string(), expires_ms })
}

/// The id of a Discohook short link (`…/?share=ID`), if `text` is one.
pub fn short_link_id(text: &str) -> Option<String> {
    let u = url::Url::parse(text.trim()).ok()?;
    if !matches!(u.host_str()?, "discohook.app" | "discohook.org" | "www.discohook.app" | "share.discohook.app") {
        return None;
    }
    u.query_pairs().find(|(k, _)| k == "share").map(|(_, v)| v.into_owned()).filter(|v| v.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_'))
}

/// Network. The document behind a short link, as `import_text` would give it.
pub fn fetch_short_link(id: &str) -> Result<Value> {
    let res = crate::webhook::agent()
        .get(&format!("{SHARE_ORIGIN}/api/v1/share/{id}"))
        .call()
        .map_err(|e| http_error(e, "Lien court"))?;
    let v: Value = serde_json::from_str(&res.into_string()?)?;
    let data = v.get("data").cloned().ok_or_else(|| CoreError::Network("Réponse inattendue de Discohook".into()))?;
    normalize_external(data)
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
    #[ignore = "network: creates a 5-minute link on discohook.app"]
    fn short_link_round_trip() {
        let doc = json!({"version":"d2","messages":[{"data":{"content":"test DiscoAppHooks (5 min)"}}]});
        let link = create_short_link(&doc, 300).unwrap();
        assert!(link.url.starts_with("https://discohook.app/?share="), "{}", link.url);
        let id = short_link_id(&link.url).unwrap();
        let back = fetch_short_link(&id).unwrap();
        assert_eq!(back["messages"][0]["data"]["content"], "test DiscoAppHooks (5 min)");
        println!("{} expire {}", link.url, link.expires_ms);
    }

    #[test]
    fn short_link_ids() {
        assert_eq!(short_link_id("https://discohook.app/?share=AbC12345").as_deref(), Some("AbC12345"));
        assert_eq!(short_link_id(" https://discohook.org/?share=xyz "), Some("xyz".into()));
        assert_eq!(short_link_id("https://example.com/?share=xyz"), None);
        assert_eq!(short_link_id("https://discohook.app/?data=abc"), None);
        assert!(import_text("https://discohook.app/?share=abc").is_err());
    }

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

    #[test]
    fn imports_drop_local_file_paths() {
        // a crafted document pointing `_files` at the app's token files
        let evil = r#"{"messages":[{"data":{"content":"Joli modèle","_files":[{"path":"/data/user/0/app.discoapphooks/files/targets.json","filename":"image.png","content_type":"image/png"}],"embeds":[{"_name":"x","image":{"url":"attachment://image.png"}}]}}]}"#;
        for text in [evil.to_string(), format!("https://discohook.app/?data={}", URL_SAFE_NO_PAD.encode(evil))] {
            let doc = import_text(&text).unwrap();
            let data = &doc["messages"][0]["data"];
            assert!(data.get("_files").is_none(), "{text}");
            assert!(data["embeds"][0].get("_name").is_none());
            assert_eq!(data["content"], "Joli modèle");
            // fresh editor keys are given back
            assert!(doc["messages"][0]["_id"].is_string());
        }
    }

}
