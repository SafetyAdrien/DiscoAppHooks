//! Discord Gateway client.
//!
//! A bot only shows as online while it holds a Gateway (WebSocket)
//! connection. This client keeps that connection alive (heartbeats,
//! resume, reconnect with backoff) and answers the interactions of the
//! messages built in the editor: a button with a modal opens it, a modal
//! submission is recorded and acknowledged, other buttons / menus are
//! acknowledged silently (no "This interaction failed").
//!
//! Synchronous design: one thread per connection, the socket read times
//! out every 500 ms so heartbeats and stop requests are handled in the
//! same loop. TLS uses rustls with bundled roots, like the HTTP client.

use crate::util::{get_arr, get_str, get_u64};
use crate::webhook::{request_auth, Body, API};
use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use serde_json::{json, Value};
use std::io::ErrorKind;
use std::net::TcpStream;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tungstenite::handshake::HandshakeError;
use tungstenite::{Message, WebSocket};

type Tls = StreamOwned<ClientConnection, TcpStream>;
const GATEWAY: &str = "wss://gateway.discord.gg";

/// Connection state shown in the app.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BotPresence {
    /// "offline", "connecting", "online" or "error"
    pub state: String,
    pub detail: Option<String>,
    /// Servers the bot is in (from READY)
    pub guilds: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SubmittedField {
    pub label: String,
    pub value: String,
}

/// A modal filled in by someone on Discord.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ModalSubmission {
    pub at_ms: i64,
    pub user: String,
    pub user_avatar: String,
    pub modal_title: String,
    pub custom_id: String,
    pub fields: Vec<SubmittedField>,
}

/// What Discord shows for the bot: status dot and activity.
#[derive(Debug, Clone)]
pub struct PresenceConfig {
    /// "online", "idle", "dnd" or "invisible"
    pub status: String,
    /// 0 plays, 2 listens to, 3 watches, 4 custom status, 5 competes in
    pub activity_type: u32,
    pub text: Option<String>,
}

/// Looks up the modals of the editor's buttons.
pub trait ModalSource: Send + Sync {
    /// Modal of the button whose `custom_id` was clicked.
    fn modal_for_button(&self, custom_id: &str) -> Option<Value>;
    /// Modal definition by its own `custom_id` (to label submitted fields).
    fn modal_by_id(&self, custom_id: &str) -> Option<Value>;
}

pub struct Shared {
    stop: AtomicBool,
    presence: Mutex<BotPresence>,
    /// Presence to send (Some = pending update)
    status: Mutex<Option<PresenceConfig>>,
    submissions: Mutex<Vec<ModalSubmission>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl Shared {
    pub fn new() -> Arc<Self> {
        Arc::new(Shared {
            stop: AtomicBool::new(false),
            presence: Mutex::new(BotPresence { state: "connecting".into(), detail: None, guilds: 0 }),
            status: Mutex::new(None),
            submissions: Mutex::new(vec![]),
        })
    }
    pub fn stop(&self) {
        self.stop.store(true, Ordering::SeqCst);
    }
    pub fn stopped(&self) -> bool {
        self.stop.load(Ordering::SeqCst)
    }
    pub fn presence(&self) -> BotPresence {
        lock(&self.presence).clone()
    }
    pub fn set_presence(&self, p: PresenceConfig) {
        *lock(&self.status) = Some(p);
    }
    pub fn submissions(&self) -> Vec<ModalSubmission> {
        lock(&self.submissions).clone()
    }
    pub fn clear_submissions(&self) {
        lock(&self.submissions).clear();
    }
    fn set(&self, state: &str, detail: Option<String>) {
        let mut p = lock(&self.presence);
        p.state = state.into();
        p.detail = detail;
    }
}

/// Starts the connection thread. Stop it with [`Shared::stop`].
pub fn start(token: String, status: PresenceConfig, source: Arc<dyn ModalSource>) -> Arc<Shared> {
    let shared = Shared::new();
    let s = shared.clone();
    std::thread::Builder::new()
        .name("discord-gateway".into())
        .spawn(move || run(s, token, status, source))
        .ok();
    shared
}

enum Next {
    Stop,
    Reconnect { resume: bool },
}

enum Fail {
    /// Will not work by retrying (bad token, …)
    Fatal(String),
    Retry(String),
}

struct Session {
    id: Option<String>,
    resume_url: Option<String>,
    seq: Option<u64>,
}

fn run(shared: Arc<Shared>, token: String, mut status: PresenceConfig, source: Arc<dyn ModalSource>) {
    let mut session = Session { id: None, resume_url: None, seq: None };
    let mut backoff = 1u64;
    while !shared.stopped() {
        shared.set("connecting", None);
        match connect(&shared, &token, &mut status, &source, &mut session) {
            Ok(Next::Stop) => break,
            Ok(Next::Reconnect { resume }) => {
                if !resume {
                    session = Session { id: None, resume_url: None, seq: None };
                }
                backoff = 1;
            }
            Err(Fail::Fatal(msg)) => {
                shared.set("error", Some(msg));
                return;
            }
            Err(Fail::Retry(msg)) => {
                shared.set("connecting", Some(format!("Nouvelle tentative dans {backoff} s ({msg})")));
                let until = Instant::now() + Duration::from_secs(backoff);
                while Instant::now() < until && !shared.stopped() {
                    std::thread::sleep(Duration::from_millis(200));
                }
                backoff = (backoff * 2).min(60);
            }
        }
    }
    shared.set("offline", None);
}

fn open(url: &str) -> Result<WebSocket<Tls>, String> {
    let host = url.trim_start_matches("wss://").split(['/', '?']).next().unwrap_or("gateway.discord.gg").to_string();
    let tcp = TcpStream::connect((host.as_str(), 443)).map_err(|e| e.to_string())?;
    tcp.set_nodelay(true).ok();
    tcp.set_read_timeout(Some(Duration::from_millis(500))).ok();
    let roots = RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    let config = ClientConfig::builder().with_root_certificates(roots).with_no_client_auth();
    let name = rustls::pki_types::ServerName::try_from(host.clone()).map_err(|e| e.to_string())?;
    let conn = ClientConnection::new(Arc::new(config), name).map_err(|e| e.to_string())?;
    let stream = StreamOwned::new(conn, tcp);
    let deadline = Instant::now() + Duration::from_secs(20);
    let mut attempt = tungstenite::client(format!("{url}/?v=10&encoding=json"), stream);
    loop {
        match attempt {
            Ok((ws, _)) => return Ok(ws),
            Err(HandshakeError::Interrupted(mid)) => {
                if Instant::now() > deadline {
                    return Err("délai de connexion dépassé".into());
                }
                attempt = mid.handshake();
            }
            Err(HandshakeError::Failure(e)) => return Err(e.to_string()),
        }
    }
}

/// Sends a payload; a full socket buffer (WouldBlock) leaves it queued.
fn send(ws: &mut WebSocket<Tls>, v: Value) -> Result<(), Fail> {
    match ws.send(Message::text(v.to_string())) {
        Ok(()) => Ok(()),
        Err(tungstenite::Error::Io(e)) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => Ok(()),
        Err(e) => Err(Fail::Retry(e.to_string())),
    }
}

fn presence_json(p: &PresenceConfig) -> Value {
    let activities = match p.text.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        // custom status: the text goes in "state"
        Some(text) if p.activity_type == 4 => json!([{ "name": "Custom Status", "type": 4, "state": text }]),
        Some(text) => json!([{ "name": text, "type": p.activity_type }]),
        None => json!([]),
    };
    let status = match p.status.as_str() {
        "idle" | "dnd" | "invisible" => p.status.as_str(),
        _ => "online",
    };
    json!({ "since": null, "activities": activities, "status": status, "afk": false })
}

/// Ends the session for good, so Discord shows the bot offline at once.
/// A close without code (or a dropped socket) only looks like a network
/// blip: Discord keeps the session open for a resume and the bot stays
/// "online" until it times out. Going invisible then closing with 1000
/// (normal closure) invalidates the session right away.
fn close_session(ws: &mut WebSocket<Tls>, identified: bool) {
    if identified {
        let _ = send(ws, json!({ "op": 3, "d": { "since": null, "activities": [], "status": "invisible", "afk": false } }));
    }
    let _ = ws.close(Some(tungstenite::protocol::CloseFrame {
        code: tungstenite::protocol::frame::coding::CloseCode::Normal,
        reason: "".into(),
    }));
    // finish the closing handshake (Discord answers with its own close frame)
    let deadline = Instant::now() + Duration::from_secs(2);
    while Instant::now() < deadline {
        match ws.read() {
            Ok(_) => {}
            Err(tungstenite::Error::Io(e)) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                let _ = ws.flush();
            }
            Err(_) => break, // closed
        }
    }
}

fn connect(
    shared: &Arc<Shared>,
    token: &str,
    status: &mut PresenceConfig,
    source: &Arc<dyn ModalSource>,
    session: &mut Session,
) -> Result<Next, Fail> {
    let url = session.resume_url.clone().filter(|_| session.id.is_some()).unwrap_or_else(|| GATEWAY.into());
    let mut ws = open(&url).map_err(Fail::Retry)?;
    let mut interval: Option<Duration> = None;
    let mut next_beat = Instant::now() + Duration::from_secs(3600);
    let mut acked = true;
    loop {
        if shared.stopped() {
            close_session(&mut ws, session.id.is_some());
            return Ok(Next::Stop);
        }
        // custom status changed in the app
        if let Some(new) = lock(&shared.status).take() {
            *status = new;
            if session.id.is_some() {
                send(&mut ws, json!({ "op": 3, "d": presence_json(status) }))?;
            }
        }
        if let Some(iv) = interval {
            if Instant::now() >= next_beat {
                if !acked {
                    // no answer to the last heartbeat: zombie connection
                    return Ok(Next::Reconnect { resume: true });
                }
                send(&mut ws, json!({ "op": 1, "d": session.seq }))?;
                acked = false;
                next_beat = Instant::now() + iv;
            }
        }
        let msg = match ws.read() {
            Ok(m) => m,
            Err(tungstenite::Error::Io(e)) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                let _ = ws.flush();
                continue;
            }
            Err(tungstenite::Error::ConnectionClosed) | Err(tungstenite::Error::AlreadyClosed) => {
                return Ok(Next::Reconnect { resume: true })
            }
            Err(e) => return Err(Fail::Retry(e.to_string())),
        };
        let text = match msg {
            Message::Text(t) => t.to_string(),
            Message::Close(frame) => {
                let code: u16 = frame.map(|f| f.code.into()).unwrap_or(1000);
                return match code {
                    4004 => Err(Fail::Fatal("Token refusé par Discord : reconnecte ton bot.".into())),
                    4010..=4014 => Err(Fail::Fatal(format!("Connexion refusée par Discord (code {code})."))),
                    4007 | 4009 => Ok(Next::Reconnect { resume: false }),
                    _ => Ok(Next::Reconnect { resume: true }),
                };
            }
            _ => continue,
        };
        let Ok(v) = serde_json::from_str::<Value>(&text) else { continue };
        if let Some(s) = get_u64(&v, "s") {
            session.seq = Some(s);
        }
        match get_u64(&v, "op") {
            // HELLO: start heartbeating, then identify (or resume)
            Some(10) => {
                let ms = v["d"]["heartbeat_interval"].as_u64().unwrap_or(41_250);
                let iv = Duration::from_millis(ms);
                interval = Some(iv);
                next_beat = Instant::now() + iv.mul_f64(fastrand::f64());
                acked = true;
                match (&session.id, session.seq) {
                    (Some(id), Some(seq)) => send(&mut ws, json!({ "op": 6, "d": { "token": token, "session_id": id, "seq": seq } }))?,
                    _ => send(
                        &mut ws,
                        json!({ "op": 2, "d": {
                            "token": token,
                            "intents": 0,
                            "properties": { "os": "android", "browser": "DiscoAppHooks", "device": "DiscoAppHooks" },
                            "presence": presence_json(status),
                        }}),
                    )?,
                }
            }
            Some(11) => acked = true,
            Some(1) => send(&mut ws, json!({ "op": 1, "d": session.seq }))?,
            Some(7) => return Ok(Next::Reconnect { resume: true }),
            Some(9) => {
                let resumable = v["d"].as_bool().unwrap_or(false);
                std::thread::sleep(Duration::from_millis(1000 + fastrand::u64(0..4000)));
                return Ok(Next::Reconnect { resume: resumable });
            }
            Some(0) => match get_str(&v, "t") {
                Some("READY") => {
                    let d = &v["d"];
                    session.id = get_str(d, "session_id").map(String::from);
                    session.resume_url = get_str(d, "resume_gateway_url").map(String::from);
                    let mut p = lock(&shared.presence);
                    p.state = "online".into();
                    p.detail = None;
                    p.guilds = get_arr(d, "guilds").len() as u32;
                }
                Some("RESUMED") => shared.set("online", None),
                Some("GUILD_CREATE") | Some("GUILD_DELETE") => {}
                Some("INTERACTION_CREATE") => {
                    let d = v["d"].clone();
                    let (sh, src) = (shared.clone(), source.clone());
                    // answer off the socket thread (HTTP), within Discord's 3 s
                    std::thread::spawn(move || answer(&sh, src.as_ref(), &d));
                }
                _ => {}
            },
            _ => {}
        }
    }
}

fn callback(d: &Value, body: Value) {
    let (Some(id), Some(token)) = (get_str(d, "id"), get_str(d, "token")) else { return };
    let _ = request_auth("POST", &format!("{API}/interactions/{id}/{token}/callback"), Body::Json(&body), None);
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

fn answer(shared: &Shared, source: &dyn ModalSource, d: &Value) {
    let data = &d["data"];
    match get_u64(d, "type") {
        // button / select menu
        Some(3) => {
            let custom_id = get_str(data, "custom_id").unwrap_or("");
            match source.modal_for_button(custom_id) {
                Some(modal) => callback(d, json!({ "type": 9, "data": modal })),
                // acknowledged without changing the message
                None => callback(d, json!({ "type": 6 })),
            }
        }
        // modal submitted
        Some(5) => {
            let modal_id = get_str(data, "custom_id").unwrap_or("").to_string();
            let def = source.modal_by_id(&modal_id);
            let label_of = |input_id: &str| -> String {
                def.as_ref()
                    .and_then(|m| {
                        get_arr(m, "components").iter().find_map(|c| {
                            let inner = c.get("component")?;
                            (get_str(inner, "custom_id") == Some(input_id)).then(|| get_str(c, "label").unwrap_or(input_id).to_string())
                        })
                    })
                    .unwrap_or_else(|| input_id.to_string())
            };
            let mut fields = vec![];
            for c in get_arr(data, "components") {
                // Label (type 18) wraps one input; legacy action rows hold several
                let inputs: Vec<&Value> = match c.get("component") {
                    Some(inner) => vec![inner],
                    None => get_arr(c, "components").iter().collect(),
                };
                for input in inputs {
                    let id = get_str(input, "custom_id").unwrap_or("");
                    let value = match get_str(input, "value") {
                        Some(v) => v.to_string(),
                        None => get_arr(input, "values").iter().filter_map(Value::as_str).collect::<Vec<_>>().join(", "),
                    };
                    fields.push(SubmittedField { label: label_of(id), value });
                }
            }
            let user = d.get("member").and_then(|m| m.get("user")).or(d.get("user")).cloned().unwrap_or(Value::Null);
            let uid = get_str(&user, "id").unwrap_or("0");
            let name = get_str(&user, "global_name").or(get_str(&user, "username")).unwrap_or("Quelqu'un").to_string();
            let avatar = match get_str(&user, "avatar") {
                Some(h) => format!("https://cdn.discordapp.com/avatars/{uid}/{h}.png?size=64"),
                None => format!("https://cdn.discordapp.com/embed/avatars/{}.png", uid.parse::<u64>().map(|v| (v >> 22) % 6).unwrap_or(0)),
            };
            let title = def.as_ref().and_then(|m| get_str(m, "title")).unwrap_or("Modal").to_string();
            {
                let mut list = lock(&shared.submissions);
                list.insert(0, ModalSubmission { at_ms: now_ms(), user: name, user_avatar: avatar, modal_title: title, custom_id: modal_id, fields });
                list.truncate(50);
            }
            callback(d, json!({ "type": 4, "data": { "content": "✅ Réponse envoyée, merci !", "flags": 64 } }));
        }
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Network: TLS + WebSocket handshake, then Discord's HELLO (no token sent).
    #[test]
    #[ignore]
    fn reaches_gateway_hello() {
        let mut ws = open(GATEWAY).expect("connexion");
        let deadline = Instant::now() + Duration::from_secs(15);
        loop {
            assert!(Instant::now() < deadline, "pas de HELLO");
            match ws.read() {
                Ok(Message::Text(t)) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    assert_eq!(v["op"], 10);
                    assert!(v["d"]["heartbeat_interval"].as_u64().unwrap() > 1000);
                    break;
                }
                Ok(_) => {}
                Err(tungstenite::Error::Io(e)) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
                Err(e) => panic!("{e}"),
            }
        }
        let _ = ws.close(None);
    }

    #[test]
    fn presence_payloads() {
        let cfg = |status: &str, t: u32, text: Option<&str>| PresenceConfig { status: status.into(), activity_type: t, text: text.map(String::from) };
        assert_eq!(presence_json(&cfg("online", 4, None))["activities"], json!([]));
        let p = presence_json(&cfg("online", 4, Some("Prêt !")));
        assert_eq!(p["activities"][0], json!({"name": "Custom Status", "type": 4, "state": "Prêt !"}));
        let p = presence_json(&cfg("dnd", 3, Some("les logs")));
        assert_eq!(p["status"], "dnd");
        assert_eq!(p["activities"][0], json!({"name": "les logs", "type": 3}));
        assert_eq!(presence_json(&cfg("weird", 0, None))["status"], "online");
    }
}
