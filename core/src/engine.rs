//! UniFFI surface used by the Android app.
//!
//! The [`Engine`] owns the document and all persistent state. Edits are
//! cheap synchronous calls returning a fresh [`Snapshot`]; network calls are
//! blocking and must be invoked off the UI thread (they never hold the
//! document lock while waiting on the network).

use crate::convert::{build_payload, convert_message_to_components, message_from_api};
use crate::editor::Editor;
use crate::error::{CoreError, Result};
use crate::markdown::{self, Features};
use crate::share;
use crate::history::{History, HistoryEntry, HistoryReason, Retention};
use crate::library;
use crate::storage::{BackupInfo, BackupMeta, SaveKind, Settings, Storage, StoredTarget};
use crate::theme::{self, ThemePalette};
use crate::util::{
    assign_keys, button_style as bs, component_type as ct, get_arr, get_str, get_u64, now_ms, random_key, strip_private,
    MESSAGE_FLAG_IS_COMPONENTS_V2,
};
use crate::bot::{self, BotUser, GuildData};
use crate::validate::{self, Issue};
use crate::webhook;
use base64::Engine as _;
use serde_json::{json, Value};
use std::sync::{Arc, Mutex, MutexGuard};

#[derive(Debug, Clone, uniffi::Record)]
pub struct Snapshot {
    pub revision: u64,
    pub doc_json: String,
    pub issues: Vec<Issue>,
    pub can_undo: bool,
    pub can_redo: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WebhookTarget {
    pub key: String,
    pub webhook_id: String,
    pub name: String,
    pub avatar_url: String,
    pub channel_id: Option<String>,
    pub guild_id: Option<String>,
    pub thread_id: Option<String>,
    pub application_owned: bool,
    pub enabled: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SendOutcome {
    pub message_id: String,
    pub channel_id: String,
    /// Jump link (`https://discord.com/channels/…`) usable as a reference.
    pub link: String,
    pub edited: bool,
    /// Extra result to show (thread created, or why it wasn't)
    pub note: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Limits {
    pub content: u32,
    pub username: u32,
    pub thread_name: u32,
    pub embeds: u32,
    pub embed_title: u32,
    pub embed_description: u32,
    pub fields: u32,
    pub field_name: u32,
    pub field_value: u32,
    pub footer_text: u32,
    pub author_name: u32,
    pub embed_total: u32,
    pub v1_rows: u32,
    pub row_width: u32,
    pub button_label: u32,
    pub custom_id: u32,
    pub select_options: u32,
    pub select_placeholder: u32,
    pub option_text: u32,
    pub gallery_items: u32,
    pub section_texts: u32,
    pub v2_total_components: u32,
    pub v2_total_text: u32,
    pub messages: u32,
    pub attachments: u32,
}

struct Inner {
    editor: Editor,
    settings: Settings,
    dirty: bool,
    /// Last automatic history copy (one every few minutes while editing).
    last_auto_ms: i64,
}

#[derive(uniffi::Object)]
pub struct Engine {
    inner: Mutex<Inner>,
    targets: Mutex<Vec<StoredTarget>>,
    storage: Storage,
    bot_token: Mutex<Option<String>>,
    guilds: Mutex<std::collections::HashMap<String, crate::bot::GuildData>>,
    /// Gateway connection keeping the bot online (None = offline)
    gateway: Mutex<Option<Arc<crate::gateway::Shared>>>,
    /// Modal submissions received by earlier connections
    past_submissions: Mutex<Vec<crate::gateway::ModalSubmission>>,
    history: History,
}

fn retention(s: &Settings) -> Retention {
    Retention { max_entries: s.history_max_entries.clamp(10, 1000), max_days: s.history_max_days }
}

/// Adds the messages of `doc` after the editor's (fresh editor keys: the
/// same template can be added twice).
fn append_doc(i: &mut Inner, mut doc: Value) -> Result<()> {
    assign_keys(&mut doc, true);
    i.editor.transform(|cur| {
        let incoming = get_arr(&doc, "messages").to_vec();
        let msgs = cur["messages"].as_array_mut().ok_or_else(|| CoreError::Invalid("Document corrompu".into()))?;
        if msgs.len() + incoming.len() > validate::limits::MESSAGES {
            return Err(CoreError::Invalid(format!("Maximum {} messages", validate::limits::MESSAGES)));
        }
        msgs.extend(incoming);
        Ok(())
    })
}

fn presence_config(st: &Settings) -> crate::gateway::PresenceConfig {
    crate::gateway::PresenceConfig {
        status: st.bot_presence_status.clone(),
        activity_type: st.bot_activity_type,
        text: st.bot_status_text.clone(),
    }
}

/// Modals of the editor's buttons, for the Gateway (weak: no cycle with the engine).
struct EditorModals(std::sync::Weak<Engine>);

impl EditorModals {
    fn find(&self, pred: &dyn Fn(&Value) -> Option<Value>) -> Option<Value> {
        let engine = self.0.upgrade()?;
        let doc = lock(&engine.inner).editor.doc.clone();
        fn walk(v: &Value, pred: &dyn Fn(&Value) -> Option<Value>) -> Option<Value> {
            if let Some(found) = pred(v) {
                return Some(found);
            }
            match v {
                Value::Object(m) => m.values().find_map(|c| walk(c, pred)),
                Value::Array(a) => a.iter().find_map(|c| walk(c, pred)),
                _ => None,
            }
        }
        let mut found = walk(&doc, pred)?;
        strip_private(&mut found);
        Some(found)
    }
}

impl crate::gateway::ModalSource for EditorModals {
    fn modal_for_button(&self, custom_id: &str) -> Option<Value> {
        self.find(&|v| {
            (get_u64(v, "type") == Some(ct::BUTTON) && get_str(v, "custom_id") == Some(custom_id))
                .then(|| v.get("_modal").filter(|m| m.is_object()).cloned())
                .flatten()
        })
    }
    fn modal_by_id(&self, custom_id: &str) -> Option<Value> {
        self.find(&|v| v.get("_modal").filter(|m| get_str(m, "custom_id") == Some(custom_id)).cloned())
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

fn parse_json(s: &str) -> Result<Value> {
    serde_json::from_str(s).map_err(Into::into)
}

pub fn blank_doc(settings: &Settings) -> Value {
    let mut doc = json!({"version":"d2","messages":[{"data": new_message_data(settings, false)}]});
    assign_keys(&mut doc, false);
    doc
}

fn new_message_data(settings: &Settings, v2: bool) -> Value {
    let mut data = json!({});
    if let Some(u) = settings.default_username.as_ref().filter(|s| !s.is_empty()) {
        data["username"] = json!(u);
    }
    if let Some(a) = settings.default_avatar_url.as_ref().filter(|s| !s.is_empty()) {
        data["avatar_url"] = json!(a);
    }
    if v2 {
        data["flags"] = json!(MESSAGE_FLAG_IS_COMPONENTS_V2);
        data["components"] = json!([]);
    }
    data
}

/// Default JSON for newly added parts of a message.
pub fn template(kind: &str) -> Result<Value> {
    let custom_id = || format!("dah_{}", random_key(8));
    Ok(match kind {
        "embed" => json!({"color": 0x5865F2}),
        "field" => json!({"name": "", "value": ""}),
        "action_row" => json!({"type": ct::ACTION_ROW, "components": [template("button_link")?]}),
        "button_link" => json!({"type": ct::BUTTON, "style": bs::LINK, "label": "", "url": ""}),
        "button" => json!({"type": ct::BUTTON, "style": bs::PRIMARY, "label": "", "custom_id": custom_id()}),
        "string_select" => json!({"type": ct::STRING_SELECT, "custom_id": custom_id(),
            "options": [{"label": "", "value": "option_1"}]}),
        "select_option" => json!({"label": "", "value": format!("option_{}", random_key(4).to_lowercase())}),
        "user_select" => json!({"type": ct::USER_SELECT, "custom_id": custom_id()}),
        "role_select" => json!({"type": ct::ROLE_SELECT, "custom_id": custom_id()}),
        "mentionable_select" => json!({"type": ct::MENTIONABLE_SELECT, "custom_id": custom_id()}),
        "channel_select" => json!({"type": ct::CHANNEL_SELECT, "custom_id": custom_id()}),
        "select_row" => json!({"type": ct::ACTION_ROW, "components": [template("string_select")?]}),
        "text_display" => json!({"type": ct::TEXT_DISPLAY, "content": ""}),
        "container" => json!({"type": ct::CONTAINER, "accent_color": 0x5865F2, "components": [
            {"type": ct::TEXT_DISPLAY, "content": ""}
        ]}),
        "section" => json!({"type": ct::SECTION, "components": [
            {"type": ct::TEXT_DISPLAY, "content": ""}
        ], "accessory": template("thumbnail")?}),
        "collapsible" => json!({"type": ct::COLLAPSIBLE, "items": [template("collapsible_item")?]}),
        "collapsible_item" => json!({"label": "", "expanded": false, "components": [
            {"type": ct::TEXT_DISPLAY, "content": ""}
        ]}),
        // media start empty: paste a link or import images with the file button
        "thumbnail" => json!({"type": ct::THUMBNAIL, "media": {"url": ""}}),
        "media_gallery" => json!({"type": ct::MEDIA_GALLERY, "items": []}),
        "gallery_item" => json!({"media": {"url": ""}}),
        "separator" => json!({"type": ct::SEPARATOR, "divider": true, "spacing": 1}),
        "file" => json!({"type": ct::FILE, "file": {"url": "attachment://"}}),
        // Native poll and its answers
        "poll" => json!({"question": {"text": ""}, "answers": [
            {"poll_media": {"text": ""}},
            {"poll_media": {"text": ""}}
        ], "duration": 24, "allow_multiselect": false, "layout_type": 1}),
        "poll_answer" => json!({"poll_media": {"text": ""}}),
        // Modal opened by a button (shown by the user's bot)
        "modal" => json!({"title": "", "custom_id": format!("modal_{}", random_key(6).to_lowercase()), "components": [
            template("modal_short")?
        ]}),
        "modal_short" => json!({"type": 18, "label": "", "component": {
            "type": 4, "custom_id": format!("input_{}", random_key(4).to_lowercase()), "style": 1, "required": true}}),
        "modal_paragraph" => json!({"type": 18, "label": "", "component": {
            "type": 4, "custom_id": format!("input_{}", random_key(4).to_lowercase()), "style": 2, "required": false, "max_length": 1000}}),
        "modal_select" => json!({"type": 18, "label": "", "component": {
            "type": ct::STRING_SELECT, "custom_id": format!("select_{}", random_key(4).to_lowercase()),
            "options": [{"label": "", "value": "option_1"}, {"label": "", "value": "option_2"}]}}),
        "modal_text" => json!({"type": ct::TEXT_DISPLAY, "content": ""}),
        other => return Err(CoreError::Invalid(format!("Modèle inconnu : {other}"))),
    })
}

/// Older example messages (from when the app was named DiscoAppHooks) forced
/// "DiscoAppHooks" + Discord's default avatar
/// as their profile. Without it the preview shows the webhook's profile, or
/// Wumpus when there is no webhook: drop that exact pair from saved drafts.
fn drop_example_profile(doc: &mut Value) {
    const NAME: &str = "DiscoAppHooks";
    const AVATAR: &str = "https://cdn.discordapp.com/embed/avatars/0.png";
    let Some(messages) = doc.get_mut("messages").and_then(Value::as_array_mut) else { return };
    for data in messages.iter_mut().filter_map(|m| m.get_mut("data").and_then(Value::as_object_mut)) {
        if data.get("username").and_then(Value::as_str) == Some(NAME) && data.get("avatar_url").and_then(Value::as_str) == Some(AVATAR) {
            data.remove("username");
            data.remove("avatar_url");
        }
        // the same profile in Discohook's older `author` form (it would come back on the next import)
        let author = data.get("author");
        if author.and_then(|a| a.get("name")).and_then(Value::as_str) == Some(NAME)
            && author.and_then(|a| a.get("icon_url")).and_then(Value::as_str) == Some(AVATAR)
            && !data.contains_key("username")
        {
            data.remove("author");
        }
    }
}

pub fn example_doc() -> Value {
    let mut doc = json!({"version":"d2","messages":[
        {"data": {
            "content": "Bienvenue sur **Dishooks** 👋\nLe moyen le plus simple de composer des messages Discord *magnifiques* et de les envoyer avec un webhook.\n-# Tout se passe sur ton téléphone : rien n'est envoyé ailleurs que chez Discord.",
            "embeds": [
                {
                    "title": "Qu'est-ce que c'est ?",
                    "description": "Un éditeur de messages : contenu, **embeds**, boutons, *Components V2* (conteneurs, sections, galeries), threads et posts de forum.\n\n> Astuce : glisse vers la gauche pour voir l'aperçu.",
                    "color": 0x58B9FF,
                    "fields": [
                        {"name": "Markdown", "value": "`code`, ||spoiler||, __souligné__, ~~barré~~", "inline": true},
                        {"name": "Horodatage", "value": "<t:1767225600:R>", "inline": true},
                        {"name": "Mentions", "value": "<@&123456789012345678> @everyone", "inline": true}
                    ],
                    "footer": {"text": "Dishooks"},
                    "timestamp": "2026-01-01T00:00:00.000Z"
                },
                {
                    "title": "Pour commencer",
                    "description": "1. Ajoute un webhook avec **Ajouter un webhook**\n2. Modifie le message dans l'éditeur\n3. Appuie sur **Envoyer**",
                    "color": 0x58B9FF
                }
            ],
            "components": [{"type": 1, "components": [
                {"type": 2, "style": 5, "label": "Documentation webhooks", "url": "https://support.discord.com/hc/articles/228383668"}
            ]}]
        }},
        {"data": {
            "flags": MESSAGE_FLAG_IS_COMPONENTS_V2,
            "components": [
                {"type": 17, "accent_color": 0x5865F2, "components": [
                    {"type": 9, "components": [
                        {"type": 10, "content": "## Components V2\nDes conteneurs flexibles : texte, sections avec accessoire, galeries, séparateurs, fichiers et boutons."}
                    ], "accessory": {"type": 11, "media": {"url": "https://cdn.discordapp.com/embed/avatars/1.png"}}},
                    {"type": 14, "divider": true, "spacing": 1},
                    {"type": 12, "items": [
                        {"media": {"url": "https://cdn.discordapp.com/embed/avatars/2.png"}},
                        {"media": {"url": "https://cdn.discordapp.com/embed/avatars/3.png"}},
                        {"media": {"url": "https://cdn.discordapp.com/embed/avatars/4.png"}}
                    ]},
                    {"type": 10, "content": "-# Chaque bloc se réordonne, se duplique et se replie."},
                    {"type": 1, "components": [
                        {"type": 2, "style": 5, "label": "Discord", "url": "https://discord.com"}
                    ]}
                ]}
            ]
        }}
    ]});
    assign_keys(&mut doc, false);
    doc
}

fn to_public_target(t: &StoredTarget) -> WebhookTarget {
    WebhookTarget {
        key: t.key.clone(),
        webhook_id: t.webhook_id.clone(),
        name: t.name.clone(),
        avatar_url: webhook::avatar_url(&t.webhook_id, t.avatar.as_deref()),
        channel_id: t.channel_id.clone(),
        guild_id: t.guild_id.clone(),
        thread_id: t.thread_id.clone(),
        application_owned: t.application_id.is_some(),
        enabled: t.enabled,
    }
}

fn stored_from_api(w: &Value, token: &str, thread_id: Option<String>) -> Result<StoredTarget> {
    let id = get_str(w, "id").ok_or_else(|| CoreError::Discord("Réponse de Discord inattendue".into()))?;
    Ok(StoredTarget {
        key: match &thread_id {
            Some(t) => format!("{id}:{t}"),
            None => id.to_string(),
        },
        webhook_id: id.into(),
        token: token.into(),
        thread_id,
        name: get_str(w, "name").unwrap_or("Webhook").into(),
        avatar: get_str(w, "avatar").map(Into::into),
        channel_id: get_str(w, "channel_id").map(Into::into),
        guild_id: get_str(w, "guild_id").map(Into::into),
        application_id: get_str(w, "application_id").map(Into::into),
        enabled: true,
    })
}

impl Engine {
    fn snapshot_of(&self, inner: &Inner) -> Snapshot {
        let app_owned = {
            let t = lock(&self.targets);
            let enabled: Vec<_> = t.iter().filter(|t| t.enabled).collect();
            !enabled.is_empty() && enabled.iter().all(|t| t.application_id.is_some())
        };
        let mut issues = validate::validate_document(&inner.editor.doc, app_owned);
        if !inner.settings.show_warnings {
            issues.retain(|i| i.severity == validate::Severity::Error);
        }
        Snapshot {
            revision: inner.editor.revision,
            doc_json: inner.editor.doc.to_string(),
            issues,
            can_undo: inner.editor.can_undo(),
            can_redo: inner.editor.can_redo(),
        }
    }

    fn edit(&self, f: impl FnOnce(&mut Inner) -> Result<()>) -> Result<Snapshot> {
        let mut inner = lock(&self.inner);
        f(&mut inner)?;
        inner.dirty = true;
        Ok(self.snapshot_of(&inner))
    }

    fn target(&self, key: &str) -> Result<StoredTarget> {
        lock(&self.targets)
            .iter()
            .find(|t| t.key == key)
            .cloned()
            .ok_or_else(|| CoreError::Invalid("Webhook introuvable".into()))
    }

    fn message(&self, index: u32) -> Result<Value> {
        lock(&self.inner)
            .editor
            .doc
            .get("messages")
            .and_then(|m| m.get(index as usize))
            .cloned()
            .ok_or_else(|| CoreError::Invalid(format!("Message {} introuvable", index + 1)))
    }

    fn save_targets(&self, t: &[StoredTarget]) -> Result<()> {
        self.storage.save_targets(t)
    }

    /// Only the app's own copies of imported files (`<data>/attachments/…`)
    /// are uploaded. Any other path, wherever it comes from (an imported or
    /// pasted document, a `..`, a symbolic link), could be one of the app's
    /// private files, such as its tokens: refused.
    fn check_uploads(&self, files: &[webhook::UploadFile]) -> Result<()> {
        let root = std::fs::canonicalize(self.storage.dir().join("attachments")).ok();
        for f in files {
            let real = std::fs::canonicalize(&f.path)
                .map_err(|_| CoreError::Invalid(format!("Fichier « {} » introuvable : importe-le de nouveau", f.filename)))?;
            let inside = root.as_ref().is_some_and(|r| real.starts_with(r) && real != *r);
            if !inside || !real.is_file() {
                return Err(CoreError::Invalid(format!(
                    "Fichier « {} » refusé : seuls les fichiers importés dans l'app peuvent être envoyés",
                    f.filename
                )));
            }
        }
        Ok(())
    }

    /// Keeps a copy of the editor before it gets replaced (if enabled).
    fn keep_before_replace(&self, inner: &Inner, detail: &str) {
        let s = &inner.settings;
        if s.history_enabled && s.history_before_replace {
            let _ = self.history.record(&inner.editor.doc, HistoryReason::BeforeReplace, detail, retention(s));
        }
    }

    /// A backup / template of the user's, or one shipped with the app.
    fn saved(&self, id: &str) -> Result<(BackupInfo, Value)> {
        if id.starts_with(library::BUILTIN_PREFIX) {
            library::builtin(id).ok_or_else(|| CoreError::Invalid("Modèle introuvable".into()))
        } else {
            self.storage.backup(id)
        }
    }

    /// The editor's document, or only some of its messages.
    fn doc_part(&self, message_indexes: &[u32]) -> Value {
        let doc = lock(&self.inner).editor.doc.clone();
        if message_indexes.is_empty() {
            return doc;
        }
        let messages: Vec<Value> = get_arr(&doc, "messages")
            .iter()
            .enumerate()
            .filter(|(n, _)| message_indexes.contains(&(*n as u32)))
            .map(|(_, m)| m.clone())
            .collect();
        json!({"version": "d2", "messages": messages})
    }
}

#[uniffi::export]
impl Engine {
    /// `data_dir`: the app's private files directory.
    #[uniffi::constructor]
    pub fn new(data_dir: String) -> Result<Arc<Self>> {
        let storage = Storage::new(&data_dir)?;
        let settings = storage.load_settings();
        let doc = storage
            .load_draft()
            .and_then(|d| share::normalize(d).ok())
            .map(|mut d| {
                drop_example_profile(&mut d);
                d
            })
            .unwrap_or_else(example_doc);
        let targets = storage.load_targets();
        let history = History::new(storage.dir())?;
        // imported files nothing uses any more: removed in the background
        {
            let dir = storage.dir().to_path_buf();
            let current = doc.to_string();
            std::thread::spawn(move || {
                crate::attach::clean_attachments(&dir, &current, std::time::Duration::from_secs(3600));
            });
        }
        let last_auto_ms = history.latest_ms().unwrap_or(0);
        Ok(Arc::new(Engine {
            inner: Mutex::new(Inner { editor: Editor::new(doc), settings, dirty: false, last_auto_ms }),
            targets: Mutex::new(targets),
            bot_token: Mutex::new(storage.load_bot_token()),
            guilds: Mutex::new(Default::default()),
            gateway: Mutex::new(None),
            past_submissions: Mutex::new(vec![]),
            storage,
            history,
        }))
    }

    pub fn snapshot(&self) -> Snapshot {
        self.snapshot_of(&lock(&self.inner))
    }

    // ── generic edits ────────────────────────────────────────────────────

    pub fn set_json(&self, path: String, value_json: String) -> Result<Snapshot> {
        let value = parse_json(&value_json)?;
        self.edit(|i| i.editor.set(&path, value))
    }

    pub fn set_text(&self, path: String, text: String) -> Result<Snapshot> {
        self.edit(|i| i.editor.set_text(&path, text))
    }

    pub fn remove(&self, path: String) -> Result<Snapshot> {
        self.edit(|i| i.editor.remove(&path))
    }

    /// `index < 0` appends.
    pub fn insert_json(&self, array_path: String, index: i64, value_json: String) -> Result<Snapshot> {
        let value = parse_json(&value_json)?;
        self.edit(|i| i.editor.insert(&array_path, index, value))
    }

    pub fn insert_template(&self, array_path: String, index: i64, kind: String) -> Result<Snapshot> {
        let value = template(&kind)?;
        self.edit(|i| i.editor.insert(&array_path, index, value))
    }

    pub fn move_item(&self, array_path: String, from: u32, to: u32) -> Result<Snapshot> {
        self.edit(|i| i.editor.move_item(&array_path, from as usize, to as usize))
    }

    pub fn duplicate(&self, item_path: String) -> Result<Snapshot> {
        self.edit(|i| i.editor.duplicate(&item_path))
    }

    /// Moves an element to another list (e.g. into / out of a container).
    pub fn relocate(&self, from_path: String, to_array_path: String, index: i64) -> Result<Snapshot> {
        self.edit(|i| i.editor.relocate(&from_path, &to_array_path, index))
    }

    /// Replaces the top-level component at `item_path` with a container
    /// holding it.
    pub fn wrap_in_container(&self, item_path: String) -> Result<Snapshot> {
        self.edit(|i| {
            i.editor.transform(|doc| {
                let slot = doc
                    .pointer_mut(&item_path)
                    .ok_or_else(|| CoreError::Invalid("Élément introuvable".into()))?;
                let inner = slot.take();
                if crate::util::get_u64(&inner, "type") == Some(ct::CONTAINER) {
                    *slot = inner;
                    return Err(CoreError::Invalid("C'est déjà un conteneur".into()));
                }
                *slot = json!({"type": ct::CONTAINER, "components": [inner]});
                Ok(())
            })
        })
    }

    pub fn undo(&self) -> Snapshot {
        let mut inner = lock(&self.inner);
        if inner.editor.undo() {
            inner.dirty = true;
        }
        self.snapshot_of(&inner)
    }

    pub fn redo(&self) -> Snapshot {
        let mut inner = lock(&self.inner);
        if inner.editor.redo() {
            inner.dirty = true;
        }
        self.snapshot_of(&inner)
    }

    // ── message-level operations ─────────────────────────────────────────

    pub fn add_message(&self, components_v2: bool) -> Result<Snapshot> {
        self.edit(|i| {
            let count = get_arr(&i.editor.doc, "messages").len();
            if count >= validate::limits::MESSAGES {
                return Err(CoreError::Invalid(format!("Maximum {} messages", validate::limits::MESSAGES)));
            }
            let mut data = new_message_data(&i.settings, components_v2);
            // the profile is shared by every message (Intégrations › Webhooks › Profil)
            if let Some(first) = get_arr(&i.editor.doc, "messages").first().and_then(|m| m.get("data")) {
                for key in ["username", "avatar_url"] {
                    match get_str(first, key).filter(|v| !v.is_empty()) {
                        Some(v) => data[key] = json!(v),
                        None => {
                            if let Some(o) = data.as_object_mut() {
                                o.shift_remove(key);
                            }
                        }
                    }
                }
            }
            i.editor.insert("/messages", -1, json!({"data": data}))
        })
    }

    /// Name or avatar (`username` / `avatar_url`) of every message at once:
    /// the profile the webhook posts with. Empty = the webhook's own.
    pub fn set_profile_all(&self, key: String, text: String) -> Result<Snapshot> {
        if key != "username" && key != "avatar_url" {
            return Err(CoreError::Invalid(format!("Champ de profil inconnu : {key}")));
        }
        self.edit(|i| {
            i.editor.transform_typing(&format!("/_profile/{key}"), |doc| {
                for m in doc.get_mut("messages").and_then(Value::as_array_mut).into_iter().flatten() {
                    if let Some(d) = m.get_mut("data").and_then(Value::as_object_mut) {
                        if text.is_empty() {
                            d.shift_remove(&key);
                        } else {
                            d.insert(key.clone(), json!(text));
                        }
                    }
                }
                Ok(())
            })
        })
    }

    pub fn convert_to_components(&self, message_index: u32) -> Result<Snapshot> {
        self.edit(|i| {
            i.editor.transform(|doc| {
                let data = doc
                    .pointer_mut(&format!("/messages/{message_index}/data"))
                    .ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;
                *data = convert_message_to_components(data);
                Ok(())
            })
        })
    }

    pub fn set_flag(&self, message_index: u32, flag: u64, enabled: bool) -> Result<Snapshot> {
        let path = format!("/messages/{message_index}/data/flags");
        self.edit(|i| {
            let current = i.editor.doc.pointer(&path).and_then(Value::as_u64).unwrap_or(0);
            let next = if enabled { current | flag } else { current & !flag };
            if next == 0 {
                i.editor.remove(&path).or(Ok(()))
            } else {
                i.editor.set(&path, json!(next))
            }
        })
    }

    pub fn add_file(&self, message_index: u32, path: String, filename: String, content_type: String, size: u64) -> Result<Snapshot> {
        self.add_file_at(message_index, path, filename, content_type, size, None)
    }

    /// Attaches picked images / files and uses them at `target` (image,
    /// thumbnail, icon, gallery…, see [`crate::attach::attach_media`]).
    /// One undo step.
    pub fn attach_media(&self, message_index: u32, files: Vec<crate::attach::MediaFile>, target: String) -> Result<Snapshot> {
        self.edit(|i| {
            i.editor.transform(|doc| crate::attach::attach_media(doc, message_index as usize, &files, &target).map(|_| ()))
        })
    }

    /// Adds a local file and places it where the user was writing (see
    /// [`crate::attach`]). One undo step.
    pub fn add_file_at(
        &self,
        message_index: u32,
        path: String,
        filename: String,
        content_type: String,
        size: u64,
        anchor_path: Option<String>,
    ) -> Result<Snapshot> {
        self.edit(|i| {
            i.editor.transform(|doc| {
                crate::attach::add_file_at(doc, message_index as usize, &path, &filename, &content_type, size, anchor_path.as_deref())
                    .map(|_| ())
            })
        })
    }

    /// Applies a drag & drop: reorders the list at `array_path` by keys.
    pub fn reorder(&self, array_path: String, keys: Vec<String>) -> Result<Snapshot> {
        self.edit(|i| i.editor.reorder(&array_path, &keys))
    }

    // ── colours ──────────────────────────────────────────────────────────

    /// Remembers a picked colour (most recent first, 16 max).
    pub fn push_recent_color(&self, argb: u32) -> Result<Settings> {
        let mut s = self.settings();
        s.recent_colors.retain(|c| *c != argb);
        s.recent_colors.insert(0, argb);
        s.recent_colors.truncate(16);
        self.update_settings(s)
    }

    pub fn toggle_favorite_color(&self, argb: u32) -> Result<Settings> {
        let mut s = self.settings();
        if s.favorite_colors.contains(&argb) {
            s.favorite_colors.retain(|c| *c != argb);
        } else {
            s.favorite_colors.push(argb);
        }
        self.update_settings(s)
    }

    // ── optional bot ─────────────────────────────────────────────────────

    /// Network. Validates and stores the bot token.
    pub fn connect_bot(&self, token: String) -> Result<BotUser> {
        let token = token.trim().trim_start_matches("Bot ").trim().to_string();
        if token.is_empty() {
            return Err(CoreError::Invalid("Token vide".into()));
        }
        let user = bot::fetch_bot_user(&token)?;
        self.storage.save_bot_token(Some(&token))?;
        *lock(&self.bot_token) = Some(token);
        lock(&self.guilds).clear();
        // a new token: the previous connection belongs to the old bot
        self.bot_go_offline();
        Ok(user)
    }

    /// Network. Current bot, if a token is stored and still valid.
    pub fn bot_user(&self) -> Result<Option<BotUser>> {
        let token = lock(&self.bot_token).clone();
        match token {
            Some(t) => bot::fetch_bot_user(&t).map(Some),
            None => Ok(None),
        }
    }

    // ── bot presence (Gateway) ─────────────────────────────────────────

    /// Puts the bot online: connects it to the Discord Gateway (kept alive,
    /// reconnects by itself). Its buttons then open their modals.
    pub fn bot_go_online(self: Arc<Self>) -> Result<()> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let mut gw = lock(&self.gateway);
        if let Some(g) = gw.as_ref() {
            if !g.stopped() && g.presence().state != "error" {
                return Ok(());
            }
        }
        if let Some(old) = gw.take() {
            old.stop();
            lock(&self.past_submissions).splice(0..0, old.submissions());
        }
        let status = presence_config(&lock(&self.inner).settings);
        let source = Arc::new(EditorModals(Arc::downgrade(&self)));
        *gw = Some(crate::gateway::start(token, status, source));
        Ok(())
    }

    /// Takes the bot offline (closes the Gateway connection).
    pub fn bot_go_offline(&self) {
        if let Some(g) = lock(&self.gateway).take() {
            g.stop();
            lock(&self.past_submissions).splice(0..0, g.submissions());
        }
    }

    pub fn bot_presence(&self) -> crate::gateway::BotPresence {
        match lock(&self.gateway).as_ref() {
            Some(g) => g.presence(),
            None => crate::gateway::BotPresence { state: "offline".into(), detail: None, guilds: 0 },
        }
    }

    /// Bot status dot ("online", "idle", "dnd", "invisible") and activity
    /// (type 0 plays, 2 listens, 3 watches, 4 custom status, 5 competes).
    /// Applied right away when the bot is online.
    pub fn set_bot_presence(&self, status: String, activity_type: u32, text: Option<String>) -> Result<Settings> {
        let text = text.map(|t| t.trim().to_string()).filter(|t| !t.is_empty());
        let mut settings = lock(&self.inner).settings.clone();
        settings.bot_presence_status = status;
        settings.bot_activity_type = if matches!(activity_type, 0 | 2 | 3 | 4 | 5) { activity_type } else { 4 };
        settings.bot_status_text = text;
        let s = self.update_settings(settings)?;
        if let Some(g) = lock(&self.gateway).as_ref() {
            g.set_presence(presence_config(&lock(&self.inner).settings));
        }
        Ok(s)
    }

    // ── the user's Discord account (OAuth2) ──────────────────────────

    /// Login page for "Se connecter avec Discord" (saves the client id).
    pub fn account_login_url(&self, client_id: String) -> Result<String> {
        let id = client_id.trim().to_string();
        if !crate::util::is_snowflake(&id) {
            return Err(CoreError::Invalid("ID d'application invalide (Portail développeur › ton application › Application ID)".into()));
        }
        let mut settings = lock(&self.inner).settings.clone();
        settings.account_client_id = Some(id.clone());
        self.update_settings(settings)?;
        let pkce = crate::account::new_pkce();
        self.storage.save_pending_login(Some((&id, &pkce.verifier, &pkce.state)))?;
        Ok(crate::account::authorize_url(&id, &pkce))
    }

    /// Network. Finishes the login from Discord's redirect URL.
    pub fn account_complete_login(&self, redirect_url: String) -> Result<crate::account::DiscordAccount> {
        let (code, state) = crate::account::parse_redirect(&redirect_url)?;
        let (client_id, verifier, expected) = self
            .storage
            .load_pending_login()
            .ok_or_else(|| CoreError::Invalid("Aucune connexion en cours : appuie de nouveau sur « Se connecter avec Discord »".into()))?;
        if state != expected {
            return Err(CoreError::Invalid("Réponse de Discord inattendue (état différent) : recommence la connexion".into()));
        }
        let (token, expires_in) = crate::account::exchange_code(&client_id, &code, &verifier)?;
        let _ = self.storage.save_pending_login(None);
        let account = crate::account::fetch_account(&token)?;
        let expires = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0)
            + expires_in as i64 * 1000;
        self.storage.save_account_token(Some((&token, expires)))?;
        Ok(account)
    }

    fn account_token(&self) -> Option<String> {
        let (token, expires) = self.storage.load_account_token()?;
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0);
        if expires > 0 && now > expires {
            let _ = self.storage.save_account_token(None);
            return None;
        }
        Some(token)
    }

    pub fn has_account(&self) -> bool {
        self.account_token().is_some()
    }

    /// Network. The signed-in account (None when signed out or expired).
    pub fn account(&self) -> Result<Option<crate::account::DiscordAccount>> {
        match self.account_token() {
            Some(t) => crate::account::fetch_account(&t).map(Some),
            None => Ok(None),
        }
    }

    /// Network. Servers of the signed-in account.
    pub fn account_guilds(&self) -> Result<Vec<crate::account::AccountGuild>> {
        let t = self.account_token().ok_or_else(|| CoreError::Invalid("Non connecté".into()))?;
        crate::account::fetch_guilds(&t)
    }

    /// Network (one request per server, can take a while). Discord's
    /// "Server Booster" badge, which `/users/@me` doesn't carry: found from
    /// the boost start date in each server. None = not boosting (or a login
    /// from before the `guilds.members.read` scope).
    pub fn account_boost_badge(&self, guild_ids: Vec<String>) -> Result<Option<crate::account::AccountBadge>> {
        let t = self.account_token().ok_or_else(|| CoreError::Invalid("Non connecté".into()))?;
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0);
        Ok(crate::account::fetch_boost_since(&t, &guild_ids)?.map(|since| crate::account::boost_badge(since, now)))
    }

    pub fn account_logout(&self) -> Result<()> {
        self.storage.save_account_token(None)
    }

    /// Modals filled in on Discord (newest first).
    pub fn modal_submissions(&self) -> Vec<crate::gateway::ModalSubmission> {
        let mut out = lock(&self.gateway).as_ref().map(|g| g.submissions()).unwrap_or_default();
        out.extend(lock(&self.past_submissions).iter().cloned());
        out
    }

    pub fn clear_modal_submissions(&self) {
        if let Some(g) = lock(&self.gateway).as_ref() {
            g.clear_submissions();
        }
        lock(&self.past_submissions).clear();
    }

    /// Network. Edits the bot's profile; images are local files.
    pub fn update_bot_profile(
        &self,
        username: Option<String>,
        avatar_path: Option<String>,
        avatar_mime: Option<String>,
        banner_path: Option<String>,
        banner_mime: Option<String>,
        bio: Option<String>,
    ) -> Result<BotUser> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let data_uri = |path: Option<String>, mime: Option<String>| -> Result<Option<String>> {
            match path {
                Some(p) => {
                    let bytes = std::fs::read(&p)?;
                    let mime = mime.unwrap_or_else(|| "image/png".into());
                    Ok(Some(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(bytes))))
                }
                None => Ok(None),
            }
        };
        let avatar = data_uri(avatar_path, avatar_mime)?;
        let banner = data_uri(banner_path, banner_mime)?;
        bot::update_profile(&token, username.as_deref(), avatar.as_deref(), banner.as_deref(), bio.as_deref())
    }

    /// Network. Servers the bot is in.
    pub fn bot_guilds(&self) -> Result<Vec<crate::bot::BotGuild>> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        bot::fetch_guilds(&token)
    }

    pub fn has_bot(&self) -> bool {
        lock(&self.bot_token).is_some()
    }

    pub fn disconnect_bot(&self) -> Result<()> {
        self.storage.save_bot_token(None)?;
        *lock(&self.bot_token) = None;
        lock(&self.guilds).clear();
        self.bot_go_offline();
        Ok(())
    }

    /// Network (cached). Channels, roles, members, emojis of a server.
    pub fn guild_data(&self, guild_id: String, refresh: bool) -> Result<GuildData> {
        if !refresh {
            if let Some(g) = lock(&self.guilds).get(&guild_id) {
                return Ok(g.clone());
            }
        }
        let token = lock(&self.bot_token)
            .clone()
            .ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let data = bot::fetch_guild(&token, &guild_id).map_err(|e| match e {
            CoreError::Discord(m) if m.contains("10004") || m.contains("Missing Access") || m.contains("50001") => {
                CoreError::Discord("Ton bot n'est pas membre de ce serveur : invite-le d'abord.".into())
            }
            other => other,
        })?;
        lock(&self.guilds).insert(guild_id, data.clone());
        Ok(data)
    }

    /// Network. Moves a saved webhook to another channel (needs the bot,
    /// with "Manage Webhooks" in that server).
    pub fn move_target(&self, key: String, channel_id: String) -> Result<WebhookTarget> {
        let t = self.target(&key)?;
        let token = lock(&self.bot_token)
            .clone()
            .ok_or_else(|| CoreError::Invalid("Connecte ton bot pour changer de salon".into()))?;
        bot::move_webhook(&token, &t.webhook_id, &channel_id)?;
        self.refresh_target(key)
    }

    /// Pretty JSON of one message's data (editor-only keys removed) for the
    /// JSON editor.
    pub fn message_json(&self, message_index: u32) -> Result<String> {
        let mut data = self.message(message_index)?["data"].clone();
        strip_private(&mut data);
        Ok(serde_json::to_string_pretty(&data)?)
    }

    /// Pretty JSON of any element (embed, field, component…), editor-only
    /// keys removed.
    pub fn element_json(&self, path: String) -> Result<String> {
        let inner = lock(&self.inner);
        let mut v = inner
            .editor
            .doc
            .pointer(&path)
            .cloned()
            .ok_or_else(|| CoreError::Invalid("Élément introuvable".into()))?;
        strip_private(&mut v);
        Ok(serde_json::to_string_pretty(&v)?)
    }

    /// Interaction response a bot sends to open the modal of the button at
    /// `button_path` (`{"type": 9, "data": modal}`), pretty-printed.
    pub fn modal_response_json(&self, button_path: String) -> Result<String> {
        let inner = lock(&self.inner);
        let mut modal = inner
            .editor
            .doc
            .pointer(&format!("{button_path}/_modal"))
            .cloned()
            .ok_or_else(|| CoreError::Invalid("Ce bouton n'a pas de modal".into()))?;
        strip_private(&mut modal);
        Ok(serde_json::to_string_pretty(&json!({ "type": 9, "data": modal }))?)
    }

    /// Replaces an element from JSON, keeping its editor key (so the box
    /// stays open) — one undo step.
    pub fn replace_element_json(&self, path: String, json: String) -> Result<Snapshot> {
        let mut v = parse_json(&json)?;
        if !v.is_object() {
            return Err(CoreError::Invalid("Un objet JSON est attendu".into()));
        }
        // editor-only keys come from the element, never from pasted JSON
        strip_private(&mut v);
        self.edit(|i| {
            // The JSON shown hides the editor-only keys (`_key`, `_name`,
            // `_modal`…): keep them, or applying would drop the element's
            // name, its modal…
            if let (Some(old), Some(map)) = (i.editor.doc.pointer(&path).and_then(Value::as_object), v.as_object_mut()) {
                for (k, val) in old.iter().filter(|(k, _)| k.starts_with('_')) {
                    map.entry(k.clone()).or_insert_with(|| val.clone());
                }
            }
            i.editor.set(&path, v)
        })
    }

    pub fn replace_message_json(&self, message_index: u32, json: String) -> Result<Snapshot> {
        let mut data = parse_json(&json)?;
        if !data.is_object() {
            return Err(CoreError::Invalid("Un objet JSON est attendu".into()));
        }
        // editor-only keys (files, thread…) come from the message, never from
        // pasted JSON: a pasted `_files` could point at any file
        strip_private(&mut data);
        self.edit(|i| {
            let path = format!("/messages/{message_index}/data");
            if let (Some(old), Some(map)) = (i.editor.doc.pointer(&path).and_then(Value::as_object), data.as_object_mut()) {
                for (k, val) in old.iter().filter(|(k, _)| k.starts_with('_')) {
                    map.insert(k.clone(), val.clone());
                }
            }
            i.editor.set(&path, data)
        })
    }

    pub fn reset(&self) -> Snapshot {
        let mut inner = lock(&self.inner);
        self.keep_before_replace(&inner, "Avant la réinitialisation");
        let doc = blank_doc(&inner.settings);
        inner.editor.replace(doc);
        inner.dirty = true;
        self.snapshot_of(&inner)
    }

    pub fn load_example(&self) -> Snapshot {
        let mut inner = lock(&self.inner);
        self.keep_before_replace(&inner, "Avant l'exemple");
        inner.editor.replace(example_doc());
        inner.dirty = true;
        self.snapshot_of(&inner)
    }

    // ── import / export ──────────────────────────────────────────────────

    /// Replaces the document with a share link / JSON (undoable).
    pub fn import_text(&self, text: String) -> Result<Snapshot> {
        let doc = share::import_text(&text)?;
        self.edit(|i| {
            self.keep_before_replace(i, "Avant l'import");
            i.editor.replace(doc);
            Ok(())
        })
    }

    /// Appends the messages of a share link / JSON to the document.
    pub fn append_text(&self, text: String) -> Result<Snapshot> {
        let doc = share::import_text(&text)?;
        self.edit(|i| append_doc(i, doc))
    }

    pub fn export_json(&self, pretty: bool) -> String {
        let doc = share::export_doc(&lock(&self.inner).editor.doc, false);
        if pretty { serde_json::to_string_pretty(&doc).unwrap_or_default() } else { doc.to_string() }
    }

    pub fn share_url(&self) -> String {
        share::share_url(&lock(&self.inner).editor.doc)
    }

    /// Network. A short Discohook link to the document, valid `ttl_seconds`
    /// (5 min to 4 weeks). Local files are not included.
    pub fn create_share_link(&self, ttl_seconds: u64) -> Result<share::ShortLink> {
        let doc = lock(&self.inner).editor.doc.clone();
        share::create_short_link(&doc, ttl_seconds)
    }

    /// Network. Replaces the document with a short Discohook link's
    /// messages (`…/?share=ID`), undoable.
    pub fn import_share_link(&self, link: String) -> Result<Snapshot> {
        let id = share::short_link_id(&link).ok_or_else(|| CoreError::Invalid("Ce n'est pas un lien court Discohook".into()))?;
        let doc = share::fetch_short_link(&id)?;
        self.edit(|i| {
            self.keep_before_replace(i, "Avant l'import d'un lien");
            i.editor.replace(doc);
            Ok(())
        })
    }

    /// Persists the draft if it changed since the last flush.
    pub fn flush(&self) -> Result<()> {
        let mut inner = lock(&self.inner);
        if inner.dirty {
            self.storage.save_draft(&inner.editor.doc)?;
            inner.dirty = false;
            // history: a copy every few minutes while editing
            let now = now_ms();
            let every = inner.settings.history_interval_min.max(1) as i64 * 60_000;
            if inner.settings.history_enabled && now - inner.last_auto_ms >= every {
                let keep = retention(&inner.settings);
                if let Ok(Some(_)) = self.history.record(&inner.editor.doc, HistoryReason::Auto, "", keep) {
                    inner.last_auto_ms = now;
                }
            }
        }
        Ok(())
    }

    // ── webhooks (network: call off the main thread) ─────────────────────

    pub fn targets(&self) -> Vec<WebhookTarget> {
        lock(&self.targets).iter().map(to_public_target).collect()
    }

    pub fn add_target(&self, url: String) -> Result<WebhookTarget> {
        let parsed = webhook::parse_webhook_url(&url).ok_or_else(|| {
            CoreError::Invalid("URL de webhook invalide (https://discord.com/api/webhooks/…)".into())
        })?;
        let live = webhook::get_webhook(&parsed.id, &parsed.token)?;
        let stored = stored_from_api(&live, &parsed.token, parsed.thread_id)?;
        let mut t = lock(&self.targets);
        if t.len() >= 10 && !t.iter().any(|x| x.key == stored.key) {
            return Err(CoreError::Invalid("Maximum 10 webhooks".into()));
        }
        t.retain(|x| x.key != stored.key);
        t.push(stored.clone());
        self.save_targets(&t)?;
        Ok(to_public_target(&stored))
    }

    pub fn refresh_target(&self, key: String) -> Result<WebhookTarget> {
        let old = self.target(&key)?;
        let live = webhook::get_webhook(&old.webhook_id, &old.token)?;
        let mut fresh = stored_from_api(&live, &old.token, old.thread_id.clone())?;
        fresh.enabled = old.enabled;
        let mut t = lock(&self.targets);
        if let Some(slot) = t.iter_mut().find(|x| x.key == key) {
            *slot = fresh.clone();
        }
        self.save_targets(&t)?;
        Ok(to_public_target(&fresh))
    }

    pub fn remove_target(&self, key: String) -> Result<()> {
        let mut t = lock(&self.targets);
        t.retain(|x| x.key != key);
        self.save_targets(&t)
    }

    pub fn set_target_enabled(&self, key: String, enabled: bool) -> Result<()> {
        let mut t = lock(&self.targets);
        if let Some(x) = t.iter_mut().find(|x| x.key == key) {
            x.enabled = enabled;
        }
        self.save_targets(&t)
    }

    /// Changes the webhook's own name/avatar on Discord. `avatar_path` is a
    /// local image file.
    pub fn modify_target(&self, key: String, name: Option<String>, avatar_path: Option<String>, avatar_mime: Option<String>) -> Result<WebhookTarget> {
        let t = self.target(&key)?;
        let avatar = match avatar_path {
            Some(p) => {
                let bytes = std::fs::read(&p)?;
                if bytes.len() > 8 * 1024 * 1024 {
                    return Err(CoreError::Invalid("Avatar trop lourd (8 Mo max)".into()));
                }
                let mime = avatar_mime.unwrap_or_else(|| "image/png".into());
                Some(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(bytes)))
            }
            None => None,
        };
        webhook::modify_webhook(&t.webhook_id, &t.token, name.as_deref().filter(|n| !n.trim().is_empty()), avatar.as_deref())?;
        self.refresh_target(key)
    }

    /// Sends (or edits, when the message has a reference) one message
    /// through one webhook.
    pub fn send_message(&self, message_index: u32, target_key: String) -> Result<SendOutcome> {
        let msg = self.message(message_index)?;
        let t = self.target(&target_key)?;
        let errors: Vec<Issue> = validate::validate_document(&json!({"messages":[msg.clone()]}), t.application_id.is_some())
            .into_iter()
            .filter(|i| i.severity == validate::Severity::Error)
            .collect();
        if let Some(first) = errors.first() {
            return Err(CoreError::Invalid(format!("Message {} : {}", message_index + 1, first.message)));
        }
        let mut p = build_payload(&msg, t.application_id.is_some(), t.thread_id.as_deref());
        self.check_uploads(&p.files)?;
        // known to be a regular channel: the post title starts a thread instead
        let kind = t.guild_id.as_ref().zip(t.channel_id.as_ref()).and_then(|(g, c)| {
            lock(&self.guilds).get(g).and_then(|gd| gd.channels.iter().find(|ch| &ch.id == c).map(|ch| ch.kind))
        });
        if kind.is_some_and(|k| k != 15 && k != 16) {
            crate::convert::post_title_to_thread(&mut p);
        }
        let opts = webhook::SendOptions { thread_id: p.thread_id.as_deref(), with_components: p.with_components };
        let (res, edited) = match &p.edit_message_id {
            Some(mid) => (webhook::edit_message(&t.webhook_id, &t.token, mid, &p.body, &p.files, opts)?, true),
            None => (webhook::execute(&t.webhook_id, &t.token, &p.body, &p.files, opts)?, false),
        };
        let message_id = get_str(&res, "id").unwrap_or_default().to_string();
        let channel_id = get_str(&res, "channel_id").or(t.channel_id.as_deref()).unwrap_or_default().to_string();
        let guild = t.guild_id.clone().unwrap_or_else(|| "@me".into());
        let note = if edited { None } else { start_thread(lock(&self.bot_token).clone(), &p, &channel_id, &message_id) };
        Ok(SendOutcome { link: format!("https://discord.com/channels/{guild}/{channel_id}/{message_id}"), message_id, channel_id, edited, note })
    }

    /// Network. The bot itself posts message `message_index` in a channel
    /// of a server it is in: a real bot message (its account, its tag, its
    /// interactions), created as a post in forum / media channels. A
    /// message linked to one of the bot's messages edits it instead.
    pub fn send_message_via_bot(&self, message_index: u32, guild_id: String, channel_id: String) -> Result<SendOutcome> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let msg = self.message(message_index)?;
        let errors: Vec<Issue> = validate::validate_document(&json!({"messages":[msg.clone()]}), true)
            .into_iter()
            .filter(|i| i.severity == validate::Severity::Error)
            .collect();
        if let Some(first) = errors.first() {
            return Err(CoreError::Invalid(format!("Message {} : {}", message_index + 1, first.message)));
        }
        let mut p = build_payload(&msg, true, None);
        self.check_uploads(&p.files)?;
        let mut body = p.body.clone();
        let mut thread_name = None;
        if let Some(map) = body.as_object_mut() {
            // A bot always posts under its own name and avatar.
            map.shift_remove("username");
            map.shift_remove("avatar_url");
            thread_name = map.shift_remove("thread_name").and_then(|v| v.as_str().map(String::from));
        }
        let applied_tags: Vec<String> = body
            .as_object_mut()
            .and_then(|m| m.shift_remove("applied_tags"))
            .and_then(|v| v.as_array().map(|a| a.iter().filter_map(|t| t.as_str().map(String::from)).collect()))
            .unwrap_or_default();
        let kind = lock(&self.guilds)
            .get(&guild_id)
            .and_then(|g| g.channels.iter().find(|c| c.id == channel_id).map(|c| c.kind));

        // a regular channel: the post title becomes a thread under the message
        if !matches!(kind, Some(15 | 16)) && p.edit_message_id.is_none() && p.thread_create.is_none() {
            if let Some(name) = thread_name.clone() {
                p.thread_create = Some((name, 1440));
            }
        }
        let (res, edited, posted_in) = if let Some(mid) = &p.edit_message_id {
            // Edit: the channel comes from the message link (or its thread).
            let link_channel = get_str(&msg, "reference").and_then(crate::webhook::parse_message_ref).and_then(|(c, _)| c);
            let channel = link_channel.or(p.thread_id.clone()).unwrap_or(channel_id.clone());
            (bot::edit_message(&token, &channel, mid, &body, &p.files)?, true, channel)
        } else if matches!(kind, Some(15 | 16)) {
            let name = thread_name.ok_or_else(|| {
                CoreError::Invalid("Salon forum ou média : donne un titre au post (Fil, post de forum & modification).".into())
            })?;
            let thread = bot::create_forum_post(&token, &channel_id, &name, &body, &applied_tags, &p.files)?;
            let id = get_str(&thread, "id").unwrap_or_default().to_string();
            // The first message of a post has the post's id.
            (json!({ "id": id, "channel_id": id }), false, id)
        } else {
            let target = p.thread_id.clone().unwrap_or(channel_id.clone());
            (bot::create_message(&token, &target, &body, &p.files)?, false, target)
        };
        let message_id = get_str(&res, "id").unwrap_or_default().to_string();
        let posted_in = get_str(&res, "channel_id").map(String::from).unwrap_or(posted_in);
        let note = if edited || matches!(kind, Some(15 | 16)) { None } else { start_thread(Some(token.clone()), &p, &posted_in, &message_id) };
        Ok(SendOutcome {
            link: format!("https://discord.com/channels/{guild_id}/{posted_in}/{message_id}"),
            message_id,
            channel_id: posted_in,
            edited,
            note,
        })
    }

    /// Network. Deletes a message of the bot (or any message, with "Manage Messages").
    pub fn delete_remote_message_via_bot(&self, message_link: String) -> Result<()> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let (channel, mid) = webhook::parse_message_ref(&message_link)
            .ok_or_else(|| CoreError::Invalid("Lien de message invalide".into()))?;
        let channel = channel.ok_or_else(|| CoreError::Invalid("Le lien doit contenir le salon".into()))?;
        bot::delete_message(&token, &channel, &mid)
    }

    /// Network. Loads one of the bot's messages (from its link) into
    /// message `message_index`; "send with the bot" then edits it.
    pub fn restore_message_via_bot(&self, message_index: u32, message_link: String) -> Result<Snapshot> {
        let token = lock(&self.bot_token).clone().ok_or_else(|| CoreError::Invalid("Aucun bot connecté".into()))?;
        let (channel, mid) = webhook::parse_message_ref(&message_link)
            .ok_or_else(|| CoreError::Invalid("Lien de message invalide".into()))?;
        let channel = channel.ok_or_else(|| CoreError::Invalid("Le lien doit contenir le salon (Copier le lien du message)".into()))?;
        let api = bot::get_message(&token, &channel, &mid)?;
        let data = message_from_api(&api);
        let link = message_link.trim().to_string();
        self.edit(|i| {
            i.editor.transform(|doc| {
                let m = doc
                    .pointer_mut(&format!("/messages/{message_index}"))
                    .ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;
                m["data"] = data;
                m["reference"] = json!(link);
                Ok(())
            })
        })
    }

    /// Loads an existing webhook message into message `message_index`
    /// and links it so that "Send" edits it.
    pub fn restore_message(&self, message_index: u32, target_key: String, message_link: String) -> Result<Snapshot> {
        let t = self.target(&target_key)?;
        let (_, mid) = webhook::parse_message_ref(&message_link)
            .ok_or_else(|| CoreError::Invalid("Lien de message invalide".into()))?;
        let thread = self
            .message(message_index)
            .ok()
            .and_then(|m| get_str(&m, "thread_id").map(String::from))
            .or(t.thread_id.clone());
        let api = webhook::get_message(&t.webhook_id, &t.token, &mid, thread.as_deref())?;
        let data = message_from_api(&api);
        let channel = get_str(&api, "channel_id").unwrap_or_default().to_string();
        let guild = t.guild_id.clone().unwrap_or_else(|| "@me".into());
        let link = format!("https://discord.com/channels/{guild}/{channel}/{mid}");
        // A message in a thread has a channel different from the webhook's.
        let thread_id = (Some(channel.as_str()) != t.channel_id.as_deref() && !channel.is_empty()).then_some(channel.clone());
        self.edit(|i| {
            i.editor.transform(|doc| {
                let m = doc
                    .pointer_mut(&format!("/messages/{message_index}"))
                    .ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;
                m["data"] = data;
                m["reference"] = json!(link);
                if let Some(th) = thread_id {
                    m["thread_id"] = json!(th);
                }
                Ok(())
            })
        })
    }

    pub fn delete_remote_message(&self, target_key: String, message_link: String, thread_id: Option<String>) -> Result<()> {
        let t = self.target(&target_key)?;
        let (_, mid) = webhook::parse_message_ref(&message_link)
            .ok_or_else(|| CoreError::Invalid("Lien de message invalide".into()))?;
        webhook::delete_message(&t.webhook_id, &t.token, &mid, thread_id.as_deref().or(t.thread_id.as_deref()))
    }

    // ── backups ──────────────────────────────────────────────────────────

    /// The user's backups and templates (newest first).
    pub fn list_backups(&self) -> Vec<BackupInfo> {
        self.storage.list_backups()
    }

    /// Templates shipped with the app (read-only).
    pub fn builtin_templates(&self) -> Vec<BackupInfo> {
        library::builtin_templates().into_iter().map(|(b, _)| b).collect()
    }

    /// Saves the editor, or only the messages at `message_indexes` (empty = all).
    pub fn create_backup(&self, meta: BackupMeta, message_indexes: Vec<u32>) -> Result<BackupInfo> {
        let doc = self.doc_part(&message_indexes);
        if get_arr(&doc, "messages").is_empty() {
            return Err(CoreError::Invalid("Choisis au moins un message".into()));
        }
        self.storage.create_backup(&meta, &doc)
    }

    /// Replaces its content with the editor's, keeping its name, icon, tags…
    pub fn overwrite_backup(&self, id: String) -> Result<BackupInfo> {
        let doc = lock(&self.inner).editor.doc.clone();
        self.storage.overwrite_backup(&id, &doc)
    }

    pub fn update_backup(&self, id: String, meta: BackupMeta) -> Result<BackupInfo> {
        self.storage.update_backup_meta(&id, &meta)
    }

    /// A copy ("… (copie)"); a template shipped with the app becomes the user's.
    pub fn duplicate_backup(&self, id: String) -> Result<BackupInfo> {
        let (info, doc) = self.saved(&id)?;
        let mut meta = BackupMeta::of(&info);
        if !info.builtin {
            meta.name = format!("{} (copie)", info.name);
            meta.pinned = false;
        }
        self.storage.create_backup(&meta, &doc)
    }

    /// Replaces the editor with it (undoable; the editor is kept in the history).
    pub fn load_backup(&self, id: String) -> Result<Snapshot> {
        let (info, doc) = self.saved(&id)?;
        let doc = share::normalize(doc)?;
        let snap = self.edit(|i| {
            self.keep_before_replace(i, &format!("Avant « {} »", info.name));
            i.editor.replace(doc);
            Ok(())
        })?;
        let _ = self.storage.mark_backup_used(&id);
        Ok(snap)
    }

    /// Adds its messages after the editor's.
    pub fn append_backup(&self, id: String) -> Result<Snapshot> {
        let (_, doc) = self.saved(&id)?;
        let doc = share::normalize(doc)?;
        let snap = self.edit(|i| append_doc(i, doc))?;
        let _ = self.storage.mark_backup_used(&id);
        Ok(snap)
    }

    /// Its document, to preview it.
    pub fn backup_json(&self, id: String) -> Result<String> {
        Ok(share::normalize(self.saved(&id)?.1)?.to_string())
    }

    pub fn delete_backup(&self, id: String) -> Result<()> {
        self.storage.delete_backup(&id)
    }

    /// One backup as Discohook JSON (opens in Discohook too).
    pub fn export_backup(&self, id: String) -> Result<String> {
        let doc = self.saved(&id)?.1;
        Ok(serde_json::to_string_pretty(&share::export_doc(&doc, false))?)
    }

    /// Several backups / templates in one file, with their names, icons, tags…
    pub fn export_backups(&self, ids: Vec<String>) -> Result<String> {
        let items: Vec<(BackupInfo, Value)> = ids.iter().filter_map(|id| self.saved(id).ok()).collect();
        if items.is_empty() {
            return Err(CoreError::Invalid("Rien à exporter".into()));
        }
        Ok(serde_json::to_string_pretty(&library::bundle(&items))?)
    }

    /// A file from "Exporter" (several at once), or one message / link /
    /// JSON saved as `name`. Returns how many were added.
    pub fn import_backups(&self, text: String, kind: SaveKind, name: String) -> Result<u32> {
        let items = library::unbundle(&text, kind, &name)?;
        let mut n = 0;
        for (meta, doc) in items {
            self.storage.create_backup(&meta, &doc)?;
            n += 1;
        }
        Ok(n)
    }

    // ── history ─────────────────────────────────────────────────────────

    /// Newest first.
    pub fn history(&self) -> Vec<HistoryEntry> {
        self.history.list()
    }

    /// "Créer un point maintenant", named `label` ("" = no name).
    pub fn history_now(&self, label: String) -> Result<HistoryEntry> {
        let inner = lock(&self.inner);
        let e = self
            .history
            .record(&inner.editor.doc, HistoryReason::Manual, "", retention(&inner.settings))?
            .ok_or_else(|| CoreError::Invalid("L'éditeur est vide : rien à garder".into()))?;
        drop(inner);
        if label.trim().is_empty() { Ok(e) } else { self.history.update(&e.id, &label, e.pinned) }
    }

    /// After sending: keeps what was sent (if enabled).
    pub fn record_sent(&self, detail: String) {
        let inner = lock(&self.inner);
        if inner.settings.history_enabled && inner.settings.history_on_send {
            let _ = self.history.record(&inner.editor.doc, HistoryReason::Sent, &detail, retention(&inner.settings));
        }
    }

    /// Puts that version back in the editor (undoable; the current one is kept).
    pub fn restore_history(&self, id: String) -> Result<Snapshot> {
        let doc = share::normalize(self.history.load(&id)?)?;
        self.edit(|i| {
            self.keep_before_replace(i, "Avant la restauration");
            i.editor.replace(doc);
            Ok(())
        })
    }

    /// Adds that version's messages after the editor's.
    pub fn append_history(&self, id: String) -> Result<Snapshot> {
        let doc = share::normalize(self.history.load(&id)?)?;
        self.edit(|i| append_doc(i, doc))
    }

    pub fn history_json(&self, id: String) -> Result<String> {
        Ok(share::normalize(self.history.load(&id)?)?.to_string())
    }

    pub fn export_history(&self, id: String) -> Result<String> {
        let doc = self.history.load(&id)?;
        Ok(serde_json::to_string_pretty(&share::export_doc(&doc, false))?)
    }

    pub fn update_history(&self, id: String, label: String, pinned: bool) -> Result<HistoryEntry> {
        self.history.update(&id, &label, pinned)
    }

    pub fn delete_history(&self, ids: Vec<String>) -> Result<u32> {
        self.history.delete(&ids)
    }

    pub fn clear_history(&self, keep_pinned: bool) -> Result<u32> {
        self.history.clear(keep_pinned)
    }

    /// Turns a version into a backup or a template.
    pub fn history_to_backup(&self, id: String, meta: BackupMeta) -> Result<BackupInfo> {
        let doc = self.history.load(&id)?;
        self.storage.create_backup(&meta, &doc)
    }

    // ── settings & themes ────────────────────────────────────────────────

    pub fn settings(&self) -> Settings {
        lock(&self.inner).settings.clone()
    }

    pub fn update_settings(&self, settings: Settings) -> Result<Settings> {
        let mut s = settings;
        s.font_scale = s.font_scale.clamp(0.8, 1.4);
        s.saturation = s.saturation.clamp(0.0, 1.0);
        s.custom_themes.iter_mut().for_each(|t| t.builtin = false);
        s.history_interval_min = s.history_interval_min.clamp(1, 240);
        s.history_max_entries = s.history_max_entries.clamp(10, 1000);
        self.storage.save_settings(&s)?;
        let _ = self.history.prune(retention(&s));
        lock(&self.inner).settings = s.clone();
        Ok(s)
    }

    pub fn palettes(&self) -> Vec<ThemePalette> {
        let mut all = theme::builtin_palettes();
        all.extend(lock(&self.inner).settings.custom_themes.iter().cloned());
        all
    }

    pub fn palette(&self, id: String) -> ThemePalette {
        self.palettes()
            .into_iter()
            .find(|p| p.id == id)
            .unwrap_or_else(|| theme::builtin_palettes().remove(0))
    }

    /// Creates a custom theme copied from `base_id` and selects it.
    pub fn create_custom_theme(&self, base_id: String, name: String) -> Result<Settings> {
        let base = self.palette(base_id);
        let custom = theme::derive_custom(&base, &name);
        let mut s = self.settings();
        s.theme_id = custom.id.clone();
        s.custom_themes.push(custom);
        self.update_settings(s)
    }

    /// Gradient theme built from the creator's choices, for the live preview.
    pub fn preview_gradient_theme(&self, dark: bool, colors: Vec<u32>, angle: f32, intensity: f32) -> ThemePalette {
        theme::gradient_palette("draft", "Aperçu", dark, &colors, angle, intensity, false)
    }

    /// Saves a gradient theme (new, or replacing `id`) and selects it.
    pub fn save_gradient_theme(&self, id: Option<String>, name: String, dark: bool, colors: Vec<u32>, angle: f32, intensity: f32) -> Result<Settings> {
        if colors.is_empty() {
            return Err(CoreError::Invalid("Choisis au moins une couleur".into()));
        }
        let mut s = self.settings();
        let id = id.filter(|i| s.custom_themes.iter().any(|t| &t.id == i)).unwrap_or_else(|| format!("custom-{}", random_key(8)));
        let name = if name.trim().is_empty() { "Mon thème".to_string() } else { name.trim().to_string() };
        let palette = theme::gradient_palette(&id, &name, dark, &colors, angle, intensity, false);
        match s.custom_themes.iter_mut().find(|t| t.id == id) {
            Some(slot) => *slot = palette,
            None => s.custom_themes.push(palette),
        }
        s.theme_id = id;
        s.follow_system = false;
        self.update_settings(s)
    }

    pub fn update_custom_theme(&self, palette: ThemePalette) -> Result<Settings> {
        let mut s = self.settings();
        let slot = s
            .custom_themes
            .iter_mut()
            .find(|t| t.id == palette.id)
            .ok_or_else(|| CoreError::Invalid("Seuls les thèmes personnalisés sont modifiables".into()))?;
        *slot = palette;
        self.update_settings(s)
    }

    pub fn delete_custom_theme(&self, id: String) -> Result<Settings> {
        let mut s = self.settings();
        s.custom_themes.retain(|t| t.id != id);
        if s.theme_id == id {
            s.theme_id = "dark".into();
        }
        if s.light_theme_id == id {
            s.light_theme_id = "light".into();
        }
        if s.dark_theme_id == id {
            s.dark_theme_id = "dark".into();
        }
        self.update_settings(s)
    }
}

/// Parses Discord markdown. Returns `{"jumbo": bool, "nodes": [...]}`.
/// Redirect URI to register for "Se connecter avec Discord".
#[uniffi::export]
pub fn account_redirect_uri() -> String {
    crate::account::REDIRECT_URI.to_string()
}

/// After a send: starts the public thread asked for on the message
/// (`data._thread`), with the bot. Never fails the send itself: the result
/// is a note for the user.
fn start_thread(token: Option<String>, p: &crate::convert::Payload, channel_id: &str, message_id: &str) -> Option<String> {
    let (name, minutes) = p.thread_create.clone()?;
    let Some(token) = token else {
        return Some("Fil non créé : connecte un bot (Intégrations › Bot Discord) pour créer des fils.".into());
    };
    if channel_id.is_empty() || message_id.is_empty() {
        return Some("Fil non créé : Discord n'a pas renvoyé le message.".into());
    }
    Some(match bot::create_thread_from_message(&token, channel_id, message_id, &name, minutes) {
        Ok(_) => format!("Fil « {name} » créé"),
        Err(e) => format!("Message envoyé, mais le fil n'a pas pu être créé : {e}"),
    })
}

/// Whether `text` is a short Discohook link (`…/?share=ID`), loaded online.
#[uniffi::export]
pub fn is_short_share_link(text: String) -> bool {
    share::short_link_id(&text).is_some()
}

#[uniffi::export]
pub fn parse_markdown(text: String, title: bool) -> String {
    let nodes = markdown::parse(&text, if title { Features::Title } else { Features::Full });
    json!({"jumbo": !title && markdown::is_jumbo(&nodes), "nodes": nodes}).to_string()
}

/// Live markdown rendering of an input: styled ranges of the source text
/// (markers kept), with the same rules as the preview.
#[uniffi::export]
pub fn highlight_markdown(text: String, title: bool) -> Vec<markdown::MdSpan> {
    markdown::highlight(&text, if title { Features::Title } else { Features::Full })
}

/// Colours of a code block (```` ```lang ````), like Discord's highlighting.
#[uniffi::export]
pub fn highlight_code(code: String, lang: String) -> Vec<crate::codehl::CodeSpan> {
    crate::codehl::highlight_code(&code, &lang)
}

/// An `ansi` code block: its text without escape codes, and its colours.
#[uniffi::export]
pub fn ansi_code(code: String) -> crate::codehl::AnsiText {
    crate::codehl::ansi(&code)
}

/// Per-file upload check for a server boost tier (0 when unknown).
#[uniffi::export]
pub fn check_upload(size: u64, premium_tier: u8, files_in_message: u32) -> crate::attach::UploadCheck {
    crate::attach::check_upload(size, premium_tier, files_in_message)
}

#[uniffi::export]
pub fn template_json(kind: String) -> Result<String> {
    Ok(template(&kind)?.to_string())
}

#[uniffi::export]
pub fn is_webhook_url(url: String) -> bool {
    webhook::parse_webhook_url(&url).is_some()
}

#[uniffi::export]
pub fn limits() -> Limits {
    use validate::limits as l;
    Limits {
        content: l::CONTENT as u32,
        username: l::USERNAME as u32,
        thread_name: l::THREAD_NAME as u32,
        embeds: l::EMBEDS as u32,
        embed_title: l::EMBED_TITLE as u32,
        embed_description: l::EMBED_DESCRIPTION as u32,
        fields: l::EMBED_FIELDS as u32,
        field_name: l::FIELD_NAME as u32,
        field_value: l::FIELD_VALUE as u32,
        footer_text: l::FOOTER_TEXT as u32,
        author_name: l::AUTHOR_NAME as u32,
        embed_total: l::EMBED_TOTAL as u32,
        v1_rows: l::V1_ROWS as u32,
        row_width: l::ROW_WIDTH as u32,
        button_label: l::BUTTON_LABEL as u32,
        custom_id: l::CUSTOM_ID as u32,
        select_options: l::SELECT_OPTIONS as u32,
        select_placeholder: l::SELECT_PLACEHOLDER as u32,
        option_text: l::OPTION_TEXT as u32,
        gallery_items: l::GALLERY_ITEMS as u32,
        section_texts: l::SECTION_TEXTS as u32,
        v2_total_components: l::V2_TOTAL_COMPONENTS as u32,
        v2_total_text: l::V2_TOTAL_TEXT as u32,
        messages: l::MESSAGES as u32,
        attachments: l::ATTACHMENTS as u32,
    }
}

/// Number of components counted toward the V2 limit of 40.
#[uniffi::export]
pub fn count_components(components_json: String) -> u32 {
    fn count(v: &Value) -> u32 {
        get_arr(v, "components")
            .iter()
            .map(|c| {
                let accessories = ["accessory", "leading_accessory", "trailing_accessory"]
                    .iter()
                    .filter(|k| c.get(**k).is_some_and(Value::is_object))
                    .count() as u32;
                // a collapsible's groups hold components of their own
                1 + count(c) + accessories + get_arr(c, "items").iter().map(count).sum::<u32>()
            })
            .sum()
    }
    serde_json::from_str::<Value>(&components_json)
        .map(|v| match v {
            Value::Array(items) => count(&json!({"components": items})),
            other => count(&other),
        })
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> Arc<Engine> {
        let dir = std::env::temp_dir().join(format!("dah-engine-{}", random_key(6)));
        Engine::new(dir.to_string_lossy().into()).unwrap()
    }

    #[test]
    fn example_doc_is_valid() {
        let doc = example_doc();
        let errors: Vec<_> = validate::validate_document(&doc, false)
            .into_iter()
            .filter(|i| i.severity == validate::Severity::Error)
            .collect();
        assert!(errors.is_empty(), "{errors:?}");
    }

    #[test]
    fn all_templates_parse() {
        for k in [
            "embed", "field", "action_row", "button_link", "button", "string_select", "select_option", "user_select",
            "role_select", "mentionable_select", "channel_select", "select_row", "text_display", "container",
            "section", "thumbnail", "media_gallery", "gallery_item", "separator", "file",
        ] {
            template(k).unwrap();
        }
        assert!(template("nope").is_err());
    }

    #[test]
    fn engine_edit_flow_and_persistence() {
        let e = engine();
        let s = e.reset();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert_eq!(doc["messages"].as_array().unwrap().len(), 1);
        e.set_text("/messages/0/data/content".into(), "Bonjour".into()).unwrap();
        e.insert_template("/messages/0/data/embeds".into(), -1, "embed".into()).unwrap();
        let s = e.add_message(true).unwrap();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert_eq!(doc["messages"][1]["data"]["flags"], MESSAGE_FLAG_IS_COMPONENTS_V2);
        let s = e.convert_to_components(0).unwrap();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert_eq!(doc["messages"][0]["data"]["components"][0]["content"], "Bonjour");
        let s = e.undo();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert_eq!(doc["messages"][0]["data"]["content"], "Bonjour");
        e.set_flag(0, 4, true).unwrap();
        let s = e.set_flag(0, 4, false).unwrap();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert!(doc["messages"][0]["data"].get("flags").is_none());
        e.flush().unwrap();

        let b = e.create_backup(meta("Mon message", SaveKind::Backup), vec![]).unwrap();
        e.reset();
        let s = e.load_backup(b.id.clone()).unwrap();
        assert!(s.doc_json.contains("Bonjour"));

        let url = e.share_url();
        let s = e.append_text(url).unwrap();
        let doc: Value = serde_json::from_str(&s.doc_json).unwrap();
        assert_eq!(doc["messages"].as_array().unwrap().len(), 4);

        let json = e.message_json(0).unwrap();
        assert!(!json.contains("_key"));
        e.replace_message_json(0, r#"{"content":"remplacé"}"#.into()).unwrap();
        assert!(e.snapshot().doc_json.contains("remplacé"));
    }

    #[test]
    fn markdown_export() {
        let out: Value = serde_json::from_str(&parse_markdown("**a** 👋".into(), false)).unwrap();
        assert_eq!(out["nodes"][0]["t"], "b");
        assert_eq!(out["jumbo"], false);
        let out: Value = serde_json::from_str(&parse_markdown("🎉".into(), false)).unwrap();
        assert_eq!(out["jumbo"], true);
    }

    fn meta(name: &str, kind: SaveKind) -> BackupMeta {
        BackupMeta { name: name.into(), description: String::new(), icon: String::new(), color: None, pinned: false, tags: vec![], kind }
    }

    #[test]
    fn library_and_history_flows() {
        let e = engine();
        // the example is in the editor: a manual point keeps it
        let p = e.history_now("Départ".into()).unwrap();
        assert_eq!((p.label.as_str(), p.reason, p.message_count), ("Départ", HistoryReason::Manual, 2));

        // a backup of message 2 only, then a template shipped with the app added twice
        let b = e.create_backup(meta("Carte", SaveKind::Backup), vec![1]).unwrap();
        assert_eq!(b.message_count, 1);
        assert!(e.create_backup(meta("Rien", SaveKind::Backup), vec![9]).is_err());
        e.append_backup("builtin-rules".into()).unwrap();
        e.append_backup("builtin-rules".into()).unwrap();
        let doc = lock(&e.inner).editor.doc.clone();
        let ids: std::collections::HashSet<_> = get_arr(&doc, "messages").iter().map(|m| m["_id"].to_string()).collect();
        assert_eq!(ids.len(), 4, "added messages get their own keys");

        // loading the backup keeps the editor in the history first
        e.load_backup(b.id.clone()).unwrap();
        assert_eq!(get_arr(&lock(&e.inner).editor.doc, "messages").len(), 1);
        let h = e.history();
        assert_eq!(h[0].reason, HistoryReason::BeforeReplace);
        assert_eq!(h[0].detail, "Avant « Carte »");
        assert_eq!(h[0].message_count, 4);
        assert_eq!(e.list_backups()[0].use_count, 1);

        // and restoring it brings the 4 messages back
        e.restore_history(h[0].id.clone()).unwrap();
        assert_eq!(get_arr(&lock(&e.inner).editor.doc, "messages").len(), 4);

        // a template of the app becomes the user's when duplicated; export / import
        let t = e.duplicate_backup("builtin-poll".into()).unwrap();
        assert!(!t.builtin && t.kind == SaveKind::Template && t.name == "Sondage");
        let file = e.export_backups(vec![b.id.clone(), t.id.clone()]).unwrap();
        assert_eq!(e.import_backups(file, SaveKind::Backup, String::new()).unwrap(), 2);
        assert_eq!(e.list_backups().len(), 4);

        // sending marks the newest copy as sent
        e.record_sent("Envoyé à Test".into());
        assert_eq!(e.history()[0].reason, HistoryReason::Sent);
        assert!(e.clear_history(false).unwrap() >= 3);
    }

    #[test]
    fn example_profile_dropped_only_as_a_pair() {
        let avatar = "https://cdn.discordapp.com/embed/avatars/0.png";
        let mut doc = json!({"messages": [
            {"data": {"username": "DiscoAppHooks", "avatar_url": avatar, "author": {"name": "DiscoAppHooks", "icon_url": avatar}}},
            {"data": {"username": "DiscoAppHooks", "avatar_url": "https://x/a.png"}},
            {"data": {"username": "Moi", "avatar_url": avatar}},
        ]});
        drop_example_profile(&mut doc);
        assert!(doc["messages"][0]["data"].get("username").is_none());
        assert!(doc["messages"][0]["data"].get("avatar_url").is_none());
        assert!(doc["messages"][0]["data"].get("author").is_none());
        assert_eq!(doc["messages"][1]["data"]["username"], "DiscoAppHooks");
        assert_eq!(doc["messages"][2]["data"]["avatar_url"], avatar);
        assert!(example_doc()["messages"][0]["data"].get("username").is_none());
    }

    #[test]
    fn only_imported_files_are_uploaded() {
        let dir = std::env::temp_dir().join(format!("dah-up-{}", random_key(6)));
        let e = Engine::new(dir.to_string_lossy().into()).unwrap();
        let up = |path: &std::path::Path| webhook::UploadFile {
            field: "files[0]".into(), filename: "a.png".into(), content_type: "image/png".into(), path: path.to_string_lossy().into(),
        };
        // the app's copy of an imported file: allowed
        let ok = dir.join("attachments/123/a.png");
        std::fs::create_dir_all(ok.parent().unwrap()).unwrap();
        std::fs::write(&ok, b"png").unwrap();
        assert!(e.check_uploads(&[up(&ok)]).is_ok());
        // the app's private files (tokens): refused
        std::fs::write(dir.join("bot.json"), br#"{"token":"secret"}"#).unwrap();
        assert!(e.check_uploads(&[up(&dir.join("bot.json"))]).is_err());
        // escaping with `..`: refused
        assert!(e.check_uploads(&[up(&dir.join("attachments/123/../../bot.json"))]).is_err());
        // a symbolic link inside attachments/ pointing outside: refused
        #[cfg(unix)]
        {
            let link = dir.join("attachments/123/lien.png");
            std::os::unix::fs::symlink(dir.join("bot.json"), &link).unwrap();
            assert!(e.check_uploads(&[up(&link)]).is_err());
        }
        // the attachments folder itself, a missing file: refused
        assert!(e.check_uploads(&[up(&dir.join("attachments"))]).is_err());
        assert!(e.check_uploads(&[up(&dir.join("attachments/123/absent.png"))]).is_err());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn pasted_json_cannot_add_local_files() {
        let e = engine();
        e.set_json("/messages/0/data/_files".into(), r#"[{"path":"/ok/a.png","filename":"a.png"}]"#.into()).unwrap();
        // the message's JSON editor: a pasted `_files` is ignored, the message's own stay
        e.replace_message_json(0, r#"{"content":"x","_files":[{"path":"/data/user/0/app.discoapphooks/files/bot.json"}]}"#.into()).unwrap();
        let doc = lock(&e.inner).editor.doc.clone();
        assert_eq!(doc["messages"][0]["data"]["_files"][0]["path"], "/ok/a.png");
        assert_eq!(doc["messages"][0]["data"]["_files"].as_array().unwrap().len(), 1);
        // an element's JSON editor: no new editor-only keys either
        e.set_json("/messages/0/data/embeds".into(), r#"[{"title":"t"}]"#.into()).unwrap();
        e.replace_element_json("/messages/0/data/embeds/0".into(), r#"{"title":"u","_files":[{"path":"/etc/passwd"}]}"#.into()).unwrap();
        let doc = lock(&e.inner).editor.doc.clone();
        assert!(doc["messages"][0]["data"]["embeds"][0].get("_files").is_none());
    }

    #[test]
    fn element_json_keeps_editor_keys() {
        let e = engine();
        e.set_json("/messages/0/data/embeds".into(), r#"[{"title":"a","_name":"Promo","_key":"k1"}]"#.into()).unwrap();
        let shown = e.element_json("/messages/0/data/embeds/0".into()).unwrap();
        assert!(!shown.contains("_name"));
        e.replace_element_json("/messages/0/data/embeds/0".into(), r#"{"title":"b"}"#.into()).unwrap();
        let doc = lock(&e.inner).editor.doc.clone();
        let embed = &doc["messages"][0]["data"]["embeds"][0];
        assert_eq!(embed["title"], "b");
        assert_eq!(embed["_name"], "Promo");
        assert_eq!(embed["_key"], "k1");
    }

    #[test]
    fn component_count() {
        assert_eq!(count_components(r#"[{"type":17,"components":[{"type":9,"components":[{"type":10}],"accessory":{"type":11}}]}]"#.into()), 4);
        // section V2 with both accessories (4) + collapsible with two groups (1 + 1 + 2)
        assert_eq!(count_components(r#"[{"type":29,"components":[{"type":10}],"leading_accessory":{"type":11},"trailing_accessory":{"type":2}},
            {"type":24,"items":[{"components":[{"type":10}]},{"components":[{"type":10},{"type":14}]}]}]"#.into()), 8);
    }
}
