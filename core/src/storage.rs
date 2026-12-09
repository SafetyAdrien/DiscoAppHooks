//! Local persistence in the app's private directory (atomic writes).
//!
//! ```text
//! <data_dir>/draft.json        current document (autosave)
//! <data_dir>/settings.json     Settings
//! <data_dir>/targets.json      saved webhooks (incl. tokens: private storage only)
//! <data_dir>/backups/<id>.json backups and templates (see [`SaveKind`])
//! <data_dir>/history/…         see [`crate::history`]
//! ```

use crate::error::{CoreError, Result};
use crate::theme::ThemePalette;
use crate::util::{get_arr, get_str, now_ms, random_key};
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::Value;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, Serialize, Deserialize)]
pub enum MessageDisplay {
    Cozy,
    Compact,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Theme used when `follow_system` is off.
    pub theme_id: String,
    /// "Same as device theme": use `light_theme_id` / `dark_theme_id`
    /// according to the system dark mode.
    pub follow_system: bool,
    pub light_theme_id: String,
    pub dark_theme_id: String,
    /// Accessibility: colour saturation, 0.0 (greyscale) – 1.0 (full).
    pub saturation: f32,
    pub custom_themes: Vec<ThemePalette>,
    pub message_display: MessageDisplay,
    pub compact_avatars: bool,
    /// Text scale for the preview (0.8 – 1.4).
    pub font_scale: f32,
    pub default_username: Option<String>,
    pub default_avatar_url: Option<String>,
    pub confirm_destructive: bool,
    pub show_warnings: bool,
    /// Writing tools (file, mention, emoji) on the left of text inputs
    /// (left-handed); on the right by default.
    pub input_tools_left: bool,
    /// Colour picker favourites and recently used colours (ARGB).
    pub favorite_colors: Vec<u32>,
    pub recent_colors: Vec<u32>,
    /// Check for app updates at launch.
    pub auto_update_check: bool,
    /// Update version the user dismissed the banner for.
    pub dismissed_update: Option<String>,
    /// Last app version that ran (shows "what's new" after an update).
    pub last_seen_version: Option<String>,
    /// Where "send with the bot" posts (chosen under Intégrations › Bot).
    pub bot_guild_id: Option<String>,
    pub bot_channel_id: Option<String>,
    /// Keep the bot online (Gateway) while the app runs
    pub bot_online: bool,
    /// Bot activity text (custom status, game, show…)
    pub bot_status_text: Option<String>,
    /// Bot online status: "online", "idle", "dnd" or "invisible"
    pub bot_presence_status: String,
    /// Activity type: 0 plays, 2 listens, 3 watches, 4 custom status, 5 competes
    pub bot_activity_type: u32,
    /// OAuth2 application used for "Se connecter avec Discord"
    pub account_client_id: Option<String>,
    /// Personal note on the profile page (only visible here)
    pub bot_note: Option<String>,
    /// History: copies of the editor kept on the device.
    pub history_enabled: bool,
    /// A copy at most every N minutes while editing.
    pub history_interval_min: u32,
    /// Unpinned copies kept (the oldest go first).
    pub history_max_entries: u32,
    /// Copies older than this are removed (0 = never).
    pub history_max_days: u32,
    /// Keep a copy before the editor gets replaced (import, backup, reset…).
    pub history_before_replace: bool,
    /// Keep a copy of what was sent.
    pub history_on_send: bool,
    /// Backups / templates list order: "recent", "name", "created", "used", "size".
    pub saves_sort: String,
    /// Show the templates shipped with the app.
    pub show_builtin_templates: bool,
    /// Développeur › Expériences: variant chosen per experiment id
    /// (absent: not assigned; -1: not eligible; 0: control; 1+: a version).
    pub experiments: std::collections::HashMap<String, i32>,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            theme_id: "dark".into(),
            follow_system: false,
            light_theme_id: "light".into(),
            dark_theme_id: "dark".into(),
            saturation: 1.0,
            custom_themes: vec![],
            message_display: MessageDisplay::Cozy,
            compact_avatars: false,
            font_scale: 1.0,
            default_username: None,
            default_avatar_url: None,
            confirm_destructive: true,
            show_warnings: true,
            input_tools_left: false,
            favorite_colors: vec![],
            recent_colors: vec![],
            auto_update_check: true,
            dismissed_update: None,
            last_seen_version: None,
            bot_guild_id: None,
            bot_channel_id: None,
            bot_online: true,
            bot_status_text: None,
            bot_presence_status: "online".into(),
            bot_activity_type: 4,
            account_client_id: None,
            bot_note: None,
            history_enabled: true,
            history_interval_min: 5,
            history_max_entries: 100,
            history_max_days: 30,
            history_before_replace: true,
            history_on_send: true,
            saves_sort: "recent".into(),
            show_builtin_templates: true,
            experiments: Default::default(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StoredTarget {
    pub key: String,
    pub webhook_id: String,
    pub token: String,
    pub thread_id: Option<String>,
    pub name: String,
    pub avatar: Option<String>,
    pub channel_id: Option<String>,
    pub guild_id: Option<String>,
    pub application_id: Option<String>,
    #[serde(default = "default_true")]
    pub enabled: bool,
}

fn default_true() -> bool {
    true
}

/// A saved document is a backup (a moment of the editor, to load back) or a
/// template (a starting point, usually added to the editor).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Enum, Serialize, Deserialize)]
pub enum SaveKind {
    #[default]
    Backup,
    Template,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct BackupInfo {
    pub id: String,
    pub name: String,
    pub created_ms: i64,
    pub updated_ms: i64,
    pub message_count: u32,
    /// First bit of text, for the list UI.
    pub preview: String,
    #[serde(default)]
    pub kind: SaveKind,
    #[serde(default)]
    pub description: String,
    /// Icon chosen in the app ("" = the kind's default).
    #[serde(default)]
    pub icon: String,
    /// Accent colour (RGB): the card's side strip, like an embed.
    #[serde(default)]
    pub color: Option<u32>,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub last_used_ms: Option<i64>,
    #[serde(default)]
    pub use_count: u32,
    /// Shipped with the app: read-only (duplicate it to change it).
    #[serde(default)]
    pub builtin: bool,
}

/// What the user edits about a backup / template (its content aside).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct BackupMeta {
    pub name: String,
    pub description: String,
    pub icon: String,
    pub color: Option<u32>,
    pub pinned: bool,
    pub tags: Vec<String>,
    pub kind: SaveKind,
}

impl BackupMeta {
    pub fn of(b: &BackupInfo) -> Self {
        BackupMeta {
            name: b.name.clone(),
            description: b.description.clone(),
            icon: b.icon.clone(),
            color: b.color,
            pinned: b.pinned,
            tags: b.tags.clone(),
            kind: b.kind,
        }
    }

    fn apply(&self, b: &mut BackupInfo) {
        let name = self.name.trim();
        b.name = if name.is_empty() { "Sans titre".into() } else { name.chars().take(80).collect() };
        b.description = self.description.trim().chars().take(300).collect();
        b.icon = self.icon.trim().chars().take(32).collect();
        b.color = self.color.map(|c| c & 0xFF_FFFF);
        b.pinned = self.pinned;
        b.kind = self.kind;
        // trimmed, without duplicates (case aside), 10 at most
        let mut tags: Vec<String> = vec![];
        for t in &self.tags {
            let t: String = t.trim().trim_start_matches('#').chars().take(24).collect();
            if !t.is_empty() && !tags.iter().any(|x| x.to_lowercase() == t.to_lowercase()) && tags.len() < 10 {
                tags.push(t);
            }
        }
        b.tags = tags;
    }
}

#[derive(Serialize, Deserialize)]
pub(crate) struct BackupFile {
    #[serde(flatten)]
    pub info: BackupInfo,
    pub data: Value,
}

pub struct Storage {
    dir: PathBuf,
}

pub(crate) fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let tmp = path.with_extension(format!("tmp-{}", random_key(6)));
    fs::write(&tmp, bytes)?;
    fs::rename(&tmp, path).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        CoreError::Io(e.to_string())
    })
}

pub(crate) fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    let text = fs::read_to_string(path).ok()?;
    serde_json::from_str(&text).ok()
}

pub fn preview_text(doc: &Value) -> String {
    for m in get_arr(doc, "messages") {
        let d = &m["data"];
        let candidates = [
            get_str(d, "content"),
            get_arr(d, "embeds").first().and_then(|e| get_str(e, "title").or(get_str(e, "description"))),
            get_arr(d, "components").iter().find_map(|c| {
                get_str(c, "content").or_else(|| get_arr(c, "components").iter().find_map(|x| get_str(x, "content")))
            }),
        ];
        if let Some(t) = candidates.into_iter().flatten().find(|t| !t.trim().is_empty()) {
            let one_line: String = t.split_whitespace().collect::<Vec<_>>().join(" ");
            return one_line.chars().take(120).collect();
        }
    }
    String::new()
}

fn valid_id(id: &str) -> Result<&str> {
    if !id.is_empty() && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
        Ok(id)
    } else {
        Err(CoreError::Invalid("Identifiant de sauvegarde invalide".into()))
    }
}

impl Storage {
    pub fn new(dir: impl Into<PathBuf>) -> Result<Self> {
        let dir = dir.into();
        fs::create_dir_all(dir.join("backups"))?;
        Ok(Storage { dir })
    }

    pub fn load_draft(&self) -> Option<Value> {
        read_json(&self.dir.join("draft.json"))
    }
    pub fn save_draft(&self, doc: &Value) -> Result<()> {
        write_atomic(&self.dir.join("draft.json"), &serde_json::to_vec(doc)?)
    }

    pub fn load_settings(&self) -> Settings {
        let mut s: Settings = read_json(&self.dir.join("settings.json")).unwrap_or_default();
        for id in [&mut s.theme_id, &mut s.light_theme_id, &mut s.dark_theme_id] {
            *id = crate::theme::migrate_theme_id(id).to_string();
        }
        s
    }
    pub fn save_settings(&self, s: &Settings) -> Result<()> {
        write_atomic(&self.dir.join("settings.json"), &serde_json::to_vec_pretty(s)?)
    }

    pub fn load_targets(&self) -> Vec<StoredTarget> {
        read_json(&self.dir.join("targets.json")).unwrap_or_default()
    }
    pub fn save_targets(&self, t: &[StoredTarget]) -> Result<()> {
        write_atomic(&self.dir.join("targets.json"), &serde_json::to_vec(t)?)
    }

    /// The optional bot token lives in its own file, never in settings.
    pub fn load_bot_token(&self) -> Option<String> {
        let v: serde_json::Value = read_json(&self.dir.join("bot.json"))?;
        v.get("token").and_then(|t| t.as_str()).map(String::from)
    }
    pub fn save_bot_token(&self, token: Option<&str>) -> Result<()> {
        let path = self.dir.join("bot.json");
        match token {
            Some(t) => write_atomic(&path, serde_json::json!({ "token": t }).to_string().as_bytes()),
            None => {
                let _ = fs::remove_file(path);
                Ok(())
            }
        }
    }

    /// OAuth2 access token of the user's Discord account (expiry in ms).
    pub fn load_account_token(&self) -> Option<(String, i64)> {
        let v: serde_json::Value = read_json(&self.dir.join("account.json"))?;
        Some((v.get("token")?.as_str()?.to_string(), v.get("expires_ms").and_then(|e| e.as_i64()).unwrap_or(0)))
    }
    pub fn save_account_token(&self, token: Option<(&str, i64)>) -> Result<()> {
        let path = self.dir.join("account.json");
        match token {
            Some((t, exp)) => write_atomic(&path, serde_json::json!({ "token": t, "expires_ms": exp }).to_string().as_bytes()),
            None => {
                let _ = fs::remove_file(path);
                Ok(())
            }
        }
    }

    /// Login in progress (client id, PKCE verifier, state): survives the
    /// app being closed while the browser is open.
    pub fn load_pending_login(&self) -> Option<(String, String, String)> {
        let v: serde_json::Value = read_json(&self.dir.join("oauth_pending.json"))?;
        Some((v.get("client_id")?.as_str()?.into(), v.get("verifier")?.as_str()?.into(), v.get("state")?.as_str()?.into()))
    }
    pub fn save_pending_login(&self, pending: Option<(&str, &str, &str)>) -> Result<()> {
        let path = self.dir.join("oauth_pending.json");
        match pending {
            Some((c, v, s)) => write_atomic(&path, serde_json::json!({ "client_id": c, "verifier": v, "state": s }).to_string().as_bytes()),
            None => {
                let _ = fs::remove_file(path);
                Ok(())
            }
        }
    }

    fn backup_path(&self, id: &str) -> Result<PathBuf> {
        Ok(self.dir.join("backups").join(format!("{}.json", valid_id(id)?)))
    }

    pub fn list_backups(&self) -> Vec<BackupInfo> {
        let mut out: Vec<BackupInfo> = fs::read_dir(self.dir.join("backups"))
            .map(|rd| {
                rd.filter_map(|e| e.ok())
                    .filter(|e| e.path().extension().map(|x| x == "json").unwrap_or(false))
                    .filter_map(|e| read_json::<BackupFile>(&e.path()).map(|b| b.info))
                    .collect()
            })
            .unwrap_or_default();
        out.sort_by(|a, b| b.updated_ms.cmp(&a.updated_ms));
        out
    }

    fn read_backup(&self, id: &str) -> Result<BackupFile> {
        read_json::<BackupFile>(&self.backup_path(id)?).ok_or_else(|| CoreError::Io("Sauvegarde introuvable".into()))
    }

    fn write_backup(&self, b: &BackupFile) -> Result<()> {
        write_atomic(&self.backup_path(&b.info.id)?, &serde_json::to_vec(b)?)
    }

    pub fn create_backup(&self, meta: &BackupMeta, doc: &Value) -> Result<BackupInfo> {
        let now = now_ms();
        let mut info = BackupInfo {
            id: random_key(12),
            name: String::new(),
            created_ms: now,
            updated_ms: now,
            message_count: get_arr(doc, "messages").len() as u32,
            preview: preview_text(doc),
            kind: SaveKind::Backup,
            description: String::new(),
            icon: String::new(),
            color: None,
            pinned: false,
            tags: vec![],
            last_used_ms: None,
            use_count: 0,
            builtin: false,
        };
        meta.apply(&mut info);
        self.write_backup(&BackupFile { info: info.clone(), data: doc.clone() })?;
        Ok(info)
    }

    /// New content, same name, icon, tags…
    pub fn overwrite_backup(&self, id: &str, doc: &Value) -> Result<BackupInfo> {
        let mut b = self.read_backup(id)?;
        b.info.updated_ms = now_ms();
        b.info.message_count = get_arr(doc, "messages").len() as u32;
        b.info.preview = preview_text(doc);
        b.data = doc.clone();
        self.write_backup(&b)?;
        Ok(b.info)
    }

    pub fn update_backup_meta(&self, id: &str, meta: &BackupMeta) -> Result<BackupInfo> {
        let mut b = self.read_backup(id)?;
        meta.apply(&mut b.info);
        self.write_backup(&b)?;
        Ok(b.info)
    }

    /// Loaded or added to the editor: for "Dernière utilisation" / "Plus utilisés".
    pub fn mark_backup_used(&self, id: &str) -> Result<()> {
        let mut b = self.read_backup(id)?;
        b.info.last_used_ms = Some(now_ms());
        b.info.use_count += 1;
        self.write_backup(&b)
    }

    pub fn load_backup(&self, id: &str) -> Result<Value> {
        self.read_backup(id).map(|b| b.data)
    }

    pub fn backup(&self, id: &str) -> Result<(BackupInfo, Value)> {
        self.read_backup(id).map(|b| (b.info, b.data))
    }

    pub fn delete_backup(&self, id: &str) -> Result<()> {
        fs::remove_file(self.backup_path(id)?).map_err(Into::into)
    }

    pub(crate) fn dir(&self) -> &Path {
        &self.dir
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn backups_roundtrip() {
        let dir = std::env::temp_dir().join(format!("dah-store-{}", random_key(6)));
        let s = Storage::new(&dir).unwrap();
        let doc = json!({"messages":[{"data":{"content":"Hello\nworld"}}]});
        let meta = BackupMeta {
            name: "  Test ".into(),
            description: String::new(),
            icon: "campaign".into(),
            color: Some(0xFF5865F2),
            pinned: false,
            tags: vec![" #Annonce".into(), "annonce".into(), "".into(), "Serveur".into()],
            kind: SaveKind::Template,
        };
        let b = s.create_backup(&meta, &doc).unwrap();
        assert_eq!(b.name, "Test");
        assert_eq!(b.preview, "Hello world");
        assert_eq!(b.color, Some(0x5865F2));
        assert_eq!(b.tags, vec!["Annonce", "Serveur"]);
        assert_eq!(b.kind, SaveKind::Template);
        let doc2 = json!({"messages":[{"data":{"content":"Bye"}},{"data":{}}]});
        let b2 = s.overwrite_backup(&b.id, &doc2).unwrap();
        assert_eq!((b2.id.as_str(), b2.name.as_str(), b2.message_count), (b.id.as_str(), "Test", 2));
        let b3 = s.update_backup_meta(&b.id, &BackupMeta { name: "".into(), pinned: true, ..meta }).unwrap();
        assert_eq!((b3.name.as_str(), b3.pinned), ("Sans titre", true));
        s.mark_backup_used(&b.id).unwrap();
        assert_eq!(s.list_backups()[0].use_count, 1);
        assert_eq!(s.list_backups().len(), 1);
        assert_eq!(s.load_backup(&b.id).unwrap(), doc2);
        assert!(s.load_backup("../etc").is_err());
        s.delete_backup(&b.id).unwrap();
        assert!(s.list_backups().is_empty());
        let mut st = s.load_settings();
        st.theme_id = "amoled".into();
        s.save_settings(&st).unwrap();
        // the old AMOLED theme became Discord's Onyx
        assert_eq!(s.load_settings().theme_id, "onyx");
        assert_eq!(s.load_settings().dark_theme_id, "dark");
        fs::remove_dir_all(dir).ok();
    }
}
