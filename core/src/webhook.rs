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

/// A multipart body, sent as a stream: files are read while the request
/// goes out, never loaded whole in memory (up to 10 × 100 MB with a
/// level-3 boost). Its exact length is known up front (`Content-Length`).
struct Multipart {
    content_type: String,
    pieces: Vec<Piece>,
    len: u64,
}

enum Piece {
    Bytes(Vec<u8>),
    /// A file and the number of its bytes sent (its size when planned).
    File(String, u64),
}

fn build_multipart(payload: &Value, files: &[UploadFile]) -> Result<Multipart> {
    let boundary = format!("----DiscoAppHooks{}", random_key(24));
    let mut pieces = vec![];
    let head = |headers: String| format!("--{boundary}\r\n{headers}\r\n\r\n").into_bytes();
    let mut json_part = head("Content-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json".into());
    json_part.extend_from_slice(serde_json::to_string(payload)?.as_bytes());
    json_part.extend_from_slice(b"\r\n");
    pieces.push(Piece::Bytes(json_part));
    for f in files {
        let size = std::fs::metadata(&f.path).map_err(|e| CoreError::Io(format!("Lecture de {} : {e}", f.filename)))?.len();
        let name = f.filename.replace(['"', '\r', '\n'], "_");
        pieces.push(Piece::Bytes(head(format!(
            "Content-Disposition: form-data; name=\"{}\"; filename=\"{}\"\r\nContent-Type: {}",
            f.field, name, safe_content_type(&f.content_type)
        ))));
        pieces.push(Piece::File(f.path.clone(), size));
        pieces.push(Piece::Bytes(b"\r\n".to_vec()));
    }
    pieces.push(Piece::Bytes(format!("--{boundary}--\r\n").into_bytes()));
    let len = pieces.iter().map(|p| match p { Piece::Bytes(b) => b.len() as u64, Piece::File(_, n) => *n }).sum();
    Ok(Multipart { content_type: format!("multipart/form-data; boundary={boundary}"), pieces, len })
}

impl Multipart {
    /// A fresh reader over the whole body (one per attempt).
    fn reader(&self) -> Result<ChainReader> {
        let mut parts: std::collections::VecDeque<Box<dyn Read + Send>> = Default::default();
        for p in &self.pieces {
            parts.push_back(match p {
                Piece::Bytes(b) => Box::new(std::io::Cursor::new(b.clone())),
                // exactly the planned size, even if the file changed since
                Piece::File(path, n) => Box::new(
                    std::fs::File::open(path).map_err(|e| CoreError::Io(format!("Lecture de {path} : {e}")))?.take(*n),
                ),
            });
        }
        Ok(ChainReader { parts })
    }
}

/// Reads its parts one after the other.
struct ChainReader {
    parts: std::collections::VecDeque<Box<dyn Read + Send>>,
}

impl Read for ChainReader {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        while let Some(r) = self.parts.front_mut() {
            let n = r.read(buf)?;
            if n > 0 {
                return Ok(n);
            }
            self.parts.pop_front();
        }
        Ok(0)
    }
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
            (Body::Multipart(..), Some(mp)) => req
                .set("Content-Type", &mp.content_type)
                .set("Content-Length", &mp.len.to_string())
                .send(mp.reader()?),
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
    fn multipart_is_streamed_over_the_network() {
        use std::io::{BufRead, BufReader, Write};
        // a local server that reads the request as Discord would
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            let mut r = BufReader::new(stream.try_clone().unwrap());
            let mut len = 0usize;
            let mut chunked = false;
            loop {
                let mut line = String::new();
                r.read_line(&mut line).unwrap();
                let l = line.to_ascii_lowercase();
                if let Some(v) = l.strip_prefix("content-length:") {
                    len = v.trim().parse().unwrap();
                }
                chunked |= l.starts_with("transfer-encoding:");
                if line == "\r\n" {
                    break;
                }
            }
            let mut body = vec![0u8; len];
            r.read_exact(&mut body).unwrap();
            let mut w = stream;
            w.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}").unwrap();
            (len, chunked, body)
        });
        let dir = std::env::temp_dir().join(format!("dah-net-{}", random_key(6)));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("big.bin");
        let data: Vec<u8> = (0..3_000_000u32).map(|i| (i % 251) as u8).collect();
        std::fs::write(&p, &data).unwrap();
        let files = [UploadFile { field: "files[0]".into(), filename: "big.bin".into(), content_type: "application/octet-stream".into(), path: p.to_string_lossy().into() }];
        let payload = json!({"content":"x"});
        request("POST", &format!("http://{addr}/upload"), Body::Multipart(&payload, &files)).unwrap();
        let (len, chunked, body) = server.join().unwrap();
        assert!(!chunked, "sent with a Content-Length, not chunked");
        assert_eq!(len, body.len());
        // the 3 MB file arrived intact, between its headers and the boundary
        let at = body.windows(data.len().min(64)).position(|w| w == &data[..64]).unwrap();
        assert_eq!(&body[at..at + data.len()], &data[..]);
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn multipart_layout() {
        let dir = std::env::temp_dir().join(format!("dah-test-{}", random_key(6)));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("a.txt");
        std::fs::write(&p, b"hello").unwrap();
        let files = [UploadFile { field: "files[0]".into(), filename: "a.txt".into(), content_type: "text/plain".into(), path: p.to_string_lossy().into() }];
        let mp = build_multipart(&json!({"content":"x"}), &files).unwrap();
        let mut body = vec![];
        mp.reader().unwrap().read_to_end(&mut body).unwrap();
        // the announced length is the real one
        assert_eq!(body.len() as u64, mp.len);
        let s = String::from_utf8(body).unwrap();
        assert!(s.contains("\r\n\r\nhello\r\n"));
        let boundary = mp.content_type.split("boundary=").nth(1).unwrap();
        assert!(s.contains("name=\"payload_json\""));
        assert!(s.contains("name=\"files[0]\"; filename=\"a.txt\""));
        assert!(s.ends_with(&format!("--{boundary}--\r\n")));
        std::fs::remove_dir_all(dir).ok();
    }
}
