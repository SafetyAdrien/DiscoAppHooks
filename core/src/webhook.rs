//! Discord webhook REST client (blocking; the UI calls it off the main thread).

use crate::error::{CoreError, Result};
use crate::util::{get_str, random_key};
use fancy_regex::Regex;
use serde_json::{json, Value};
use std::io::Read;
use std::sync::LazyLock;
use std::time::Duration;

pub const API: &str = "https://discord.com/api/v10";
const USER_AGENT: &str = concat!("DiscoAppHooks/", env!("CARGO_PKG_VERSION"), " (Android)");
const MAX_RESPONSE: u64 = 8 * 1024 * 1024;

static WEBHOOK_URL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^https?://(?:www\.|ptb\.|canary\.)?discord(?:app)?\.com/api(?:/v\d+)?/webhooks/(\d+)/([\w-]+)/?(?:\?thread_id=(\d+))?$").unwrap()
});
static MESSAGE_REF: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(?:https://(?:www\.|ptb\.|canary\.)?discord(?:app)?\.com/channels/(\d+|@me)/(\d+)/)?(\d+)$").unwrap()
});

#[derive(Debug, Clone, PartialEq)]
pub struct WebhookUrl {
    pub id: String,
    pub token: String,
    pub thread_id: Option<String>,
}

pub fn parse_webhook_url(url: &str) -> Option<WebhookUrl> {
    let c = WEBHOOK_URL.captures(url.trim()).ok().flatten()?;
    Some(WebhookUrl {
        id: c.get(1)?.as_str().into(),
        token: c.get(2)?.as_str().into(),
        thread_id: c.get(3).map(|m| m.as_str().into()),
    })
}

/// Returns `(channel_id, message_id)` for a message link or a bare message id.
pub fn parse_message_ref(r: &str) -> Option<(Option<String>, String)> {
    let c = MESSAGE_REF.captures(r.trim()).ok().flatten()?;
    Some((c.get(2).map(|m| m.as_str().into()), c.get(3)?.as_str().into()))
}

pub struct UploadFile {
    pub field: String,
    pub filename: String,
    pub content_type: String,
    pub path: String,
}

pub(crate) fn agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(15))
        .timeout(Duration::from_secs(120))
        .user_agent(USER_AGENT)
        .build()
}

/// Flattens Discord's nested `errors` object into readable lines.
fn flatten_errors(v: &Value, path: &str, out: &mut Vec<String>) {
    if let Some(errs) = v.get("_errors").and_then(Value::as_array) {
        for e in errs {
            out.push(format!("{}: {}", if path.is_empty() { "message" } else { path }, get_str(e, "message").unwrap_or("?")));
        }
    }
    if let Some(map) = v.as_object() {
        for (k, child) in map {
            if k == "_errors" {
                continue;
            }
            let p = if path.is_empty() { k.clone() } else if k.parse::<usize>().is_ok() { format!("{path}[{k}]") } else { format!("{path}.{k}") };
            flatten_errors(child, &p, out);
        }
    }
}

pub fn describe_discord_error(status: u16, body: &str) -> String {
    let Ok(v) = serde_json::from_str::<Value>(body) else {
        return match status {
            401 | 403 => "Accès refusé par Discord (webhook invalide ou supprimé ?)".into(),
            404 => "Introuvable (webhook ou message supprimé ?)".into(),
            413 => "Fichiers trop volumineux".into(),
            _ => format!("Erreur HTTP {status}"),
        };
    };
    let code = v.get("code").and_then(Value::as_u64).unwrap_or(status as u64);
    // Common errors, in plain French
    let known = match code {
        10015 => Some("Webhook introuvable : il a été supprimé ou l'URL est incorrecte"),
        50027 => Some("Token du webhook invalide : recopie l'URL complète depuis Discord"),
        10008 => Some("Message introuvable (supprimé ?)"),
        10003 => Some("Salon introuvable"),
        50013 => Some("Permissions manquantes"),
        _ => None,
    };
    let mut msg = match known {
        Some(k) => format!("{k} (code {code})"),
        // OAuth2 errors carry error / error_description instead of message
        None => format!(
            "{} (code {code})",
            get_str(&v, "message").or(get_str(&v, "error_description")).or(get_str(&v, "error")).unwrap_or("Erreur Discord")
        ),
    };
    let mut details = vec![];
    if let Some(e) = v.get("errors") {
        flatten_errors(e, "", &mut details);
    }
    if !details.is_empty() {
        msg.push('\n');
        msg.push_str(&details.join("\n"));
    }
    msg
}

pub(crate) enum Body<'a> {
    None,
    Json(&'a Value),
    Multipart(&'a Value, &'a [UploadFile]),
    /// application/x-www-form-urlencoded (OAuth2 token endpoint)
    Form(&'a str),
}

/// A MIME type fit for a header (`type/subtype`, RFC 6838 characters),
/// else `application/octet-stream`: it may come from an imported document,
/// and a line break in it would add headers to the request.
pub(crate) fn safe_content_type(ct: &str) -> &str {
    let ok_char = |c: char| c.is_ascii_alphanumeric() || "!#$&^_.+-".contains(c);
    match ct.split_once('/') {
        Some((t, s)) if !t.is_empty() && !s.is_empty() && ct.len() <= 127 && t.chars().all(ok_char) && s.chars().all(ok_char) => ct,
        _ => "application/octet-stream",
    }
}

fn build_multipart(payload: &Value, files: &[UploadFile]) -> Result<(String, Vec<u8>)> {
    let boundary = format!("----DiscoAppHooks{}", random_key(24));
    let mut body = Vec::new();
    let mut part = |headers: String, data: &[u8]| {
        body.extend_from_slice(format!("--{boundary}\r\n{headers}\r\n\r\n").as_bytes());
        body.extend_from_slice(data);
        body.extend_from_slice(b"\r\n");
    };
    part(
        "Content-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json".into(),
        serde_json::to_string(payload)?.as_bytes(),
    );
    for f in files {
        let data = std::fs::read(&f.path).map_err(|e| CoreError::Io(format!("Lecture de {} : {e}", f.filename)))?;
        let name = f.filename.replace(['"', '\r', '\n'], "_");
        part(
            format!(
                "Content-Disposition: form-data; name=\"{}\"; filename=\"{}\"\r\nContent-Type: {}",
                f.field, name, safe_content_type(&f.content_type)
            ),
            &data,
        );
    }
    body.extend_from_slice(format!("--{boundary}--\r\n").as_bytes());
    Ok((format!("multipart/form-data; boundary={boundary}"), body))
}

fn request(method: &str, url: &str, body: Body) -> Result<Value> {
    request_auth(method, url, body, None)
}

/// Same as [`request`] with an `Authorization` header (bot token).
pub(crate) fn request_auth(method: &str, url: &str, body: Body, auth: Option<&str>) -> Result<Value> {
    let agent = agent();
    let multipart = match &body {
        Body::Multipart(p, f) => Some(build_multipart(p, f)?),
        _ => None,
    };
    for attempt in 0..4 {
        let mut req = agent.request(method, url);
        if let Some(a) = auth {
            req = req.set("Authorization", a);
        }
        let res = match (&body, &multipart) {
            (Body::None, _) => req.call(),
            (Body::Json(v), _) => req.set("Content-Type", "application/json").send_string(&serde_json::to_string(v)?),
            (Body::Multipart(..), Some((ct, bytes))) => req.set("Content-Type", ct).send_bytes(bytes),
            (Body::Multipart(..), None) => unreachable!(),
            (Body::Form(f), _) => req.set("Content-Type", "application/x-www-form-urlencoded").send_string(f),
        };
        match res {
            Ok(r) => {
                if r.status() == 204 {
                    return Ok(Value::Null);
                }
                let mut text = String::new();
                r.into_reader().take(MAX_RESPONSE).read_to_string(&mut text)?;
                return Ok(serde_json::from_str(&text).unwrap_or(Value::Null));
            }
            Err(ureq::Error::Status(429, r)) if attempt < 3 => {
                let header_wait = r.header("retry-after").and_then(|s| s.parse::<f64>().ok());
                let body: Value = r
                    .into_string()
                    .ok()
                    .and_then(|s| serde_json::from_str(&s).ok())
                    .unwrap_or(Value::Null);
                let wait = body.get("retry_after").and_then(Value::as_f64).or(header_wait).unwrap_or(1.0);
                std::thread::sleep(Duration::from_secs_f64(wait.clamp(0.1, 15.0)));
            }
            Err(ureq::Error::Status(code, r)) => {
                let text = r.into_string().unwrap_or_default();
                return Err(CoreError::Discord(describe_discord_error(code, &text)));
            }
            Err(ureq::Error::Transport(t)) => {
                return Err(CoreError::Network(format!("Connexion à Discord impossible : {t}")));
            }
        }
    }
    Err(CoreError::Discord("Trop de requêtes (rate limit), réessaie dans un instant".into()))
}

fn query(pairs: &[(&str, Option<String>)]) -> String {
    let parts: Vec<String> = pairs
        .iter()
        .filter_map(|(k, v)| v.as_ref().map(|v| format!("{k}={}", url_encode(v))))
        .collect();
    if parts.is_empty() { String::new() } else { format!("?{}", parts.join("&")) }
}

fn url_encode(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

pub fn get_webhook(id: &str, token: &str) -> Result<Value> {
    request("GET", &format!("{API}/webhooks/{id}/{token}"), Body::None)
}

pub fn get_message(id: &str, token: &str, message_id: &str, thread_id: Option<&str>) -> Result<Value> {
    let q = query(&[("thread_id", thread_id.map(Into::into))]);
    request("GET", &format!("{API}/webhooks/{id}/{token}/messages/{message_id}{q}"), Body::None)
}

pub fn delete_message(id: &str, token: &str, message_id: &str, thread_id: Option<&str>) -> Result<()> {
    let q = query(&[("thread_id", thread_id.map(Into::into))]);
    request("DELETE", &format!("{API}/webhooks/{id}/{token}/messages/{message_id}{q}"), Body::None).map(|_| ())
}

pub struct SendOptions<'a> {
    pub thread_id: Option<&'a str>,
    pub with_components: Option<bool>,
}

fn body_for<'a>(payload: &'a Value, files: &'a [UploadFile]) -> Body<'a> {
    if files.is_empty() { Body::Json(payload) } else { Body::Multipart(payload, files) }
}

pub fn execute(id: &str, token: &str, payload: &Value, files: &[UploadFile], o: SendOptions) -> Result<Value> {
    let q = query(&[
        ("wait", Some("true".into())),
        ("thread_id", o.thread_id.map(Into::into)),
        ("with_components", o.with_components.map(|b| b.to_string())),
    ]);
    request("POST", &format!("{API}/webhooks/{id}/{token}{q}"), body_for(payload, files))
}

pub fn edit_message(id: &str, token: &str, message_id: &str, payload: &Value, files: &[UploadFile], o: SendOptions) -> Result<Value> {
    let q = query(&[
        ("thread_id", o.thread_id.map(Into::into)),
        ("with_components", o.with_components.map(|b| b.to_string())),
    ]);
    request("PATCH", &format!("{API}/webhooks/{id}/{token}/messages/{message_id}{q}"), body_for(payload, files))
}

/// Changes the webhook's default name and/or avatar (`avatar` = data URI).
pub fn modify_webhook(id: &str, token: &str, name: Option<&str>, avatar: Option<&str>) -> Result<Value> {
    let mut body = json!({});
    if let Some(n) = name {
        body["name"] = json!(n);
    }
    if let Some(a) = avatar {
        body["avatar"] = json!(a);
    }
    request("PATCH", &format!("{API}/webhooks/{id}/{token}"), Body::Json(&body))
}

pub fn avatar_url(user_or_webhook_id: &str, avatar_hash: Option<&str>) -> String {
    match avatar_hash {
        Some(h) => {
            let ext = if h.starts_with("a_") { "gif" } else { "png" };
            format!("https://cdn.discordapp.com/avatars/{user_or_webhook_id}/{h}.{ext}?size=128")
        }
        None => {
            let index = user_or_webhook_id.parse::<u64>().map(|id| (id >> 22) % 6).unwrap_or(0);
            format!("https://cdn.discordapp.com/embed/avatars/{index}.png")
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_type_cannot_add_headers() {
        assert_eq!(safe_content_type("image/png"), "image/png");
        assert_eq!(safe_content_type("application/vnd.ms-excel"), "application/vnd.ms-excel");
        assert_eq!(safe_content_type("image/png\r\nX-Evil: 1"), "application/octet-stream");
        assert_eq!(safe_content_type("text/plain; charset=utf-8"), "application/octet-stream");
        assert_eq!(safe_content_type(""), "application/octet-stream");
        assert_eq!(safe_content_type("noslash"), "application/octet-stream");
    }

    #[test]
    fn webhook_urls() {
        let w = parse_webhook_url("https://discord.com/api/webhooks/123456789012345678/abc-DEF_123").unwrap();
        assert_eq!(w.id, "123456789012345678");
        assert_eq!(w.token, "abc-DEF_123");
        assert_eq!(w.thread_id, None);
        let w = parse_webhook_url("https://canary.discordapp.com/api/v10/webhooks/1/t?thread_id=99").unwrap();
        assert_eq!(w.thread_id.as_deref(), Some("99"));
        assert!(parse_webhook_url("https://evil.com/api/webhooks/1/t").is_none());
    }

    #[test]
    fn message_refs() {
        assert_eq!(
            parse_message_ref("https://discord.com/channels/1/2/3"),
            Some((Some("2".into()), "3".into()))
        );
        assert_eq!(parse_message_ref("123"), Some((None, "123".into())));
        assert!(parse_message_ref("nope").is_none());
    }

    #[test]
    fn discord_errors_are_readable() {
        let body = r#"{"message":"Invalid Form Body","code":50035,"errors":{"embeds":{"0":{"title":{"_errors":[{"code":"BASE_TYPE_MAX_LENGTH","message":"Must be 256 or fewer in length."}]}}}}}"#;
        let msg = describe_discord_error(400, body);
        assert!(msg.contains("Invalid Form Body (code 50035)"));
        assert!(msg.contains("embeds[0].title: Must be 256 or fewer in length."));
    }

    #[test]
    fn multipart_layout() {
        let dir = std::env::temp_dir().join(format!("dah-test-{}", random_key(6)));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("a.txt");
        std::fs::write(&p, b"hello").unwrap();
        let files = [UploadFile { field: "files[0]".into(), filename: "a.txt".into(), content_type: "text/plain".into(), path: p.to_string_lossy().into() }];
        let (ct, body) = build_multipart(&json!({"content":"x"}), &files).unwrap();
        let s = String::from_utf8(body).unwrap();
        let boundary = ct.split("boundary=").nth(1).unwrap();
        assert!(s.contains("name=\"payload_json\""));
        assert!(s.contains("name=\"files[0]\"; filename=\"a.txt\""));
        assert!(s.ends_with(&format!("--{boundary}--\r\n")));
        std::fs::remove_dir_all(dir).ok();
    }
}
