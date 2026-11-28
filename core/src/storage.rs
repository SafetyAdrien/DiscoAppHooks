//! Local persistence in the app's private directory (atomic writes).
//!
//! ```text
//! <data_dir>/draft.json        current document (autosave)
//! <data_dir>/settings.json     Settings
//! <data_dir>/targets.json      saved webhooks (incl. tokens: private storage only)
//! <data_dir>/backups/<id>.json named backups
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

#[derive(Debug, Clone, uniffi::Record, Serialize, Deserialize)]
pub struct BackupInfo {
    pub id: String,
    pub name: String,
    pub created_ms: i64,
    pub updated_ms: i64,
    pub message_count: u32,
    /// First bit of text, for the list UI.
    pub preview: String,
}

#[derive(Serialize, Deserialize)]
struct BackupFile {
    #[serde(flatten)]
    info: BackupInfo,
    data: Value,
}

pub struct Storage {
    dir: PathBuf,
}

fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let tmp = path.with_extension(format!("tmp-{}", random_key(6)));
    fs::write(&tmp, bytes)?;
    fs::rename(&tmp, path).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        CoreError::Io(e.to_string())
    })
}

fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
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

    pub fn save_backup(&self, name: &str, doc: &Value, overwrite_id: Option<&str>) -> Result<BackupInfo> {
        let now = now_ms();
        let existing = match overwrite_id {
            Some(id) => read_json::<BackupFile>(&self.backup_path(id)?),
            None => None,
        };
        let info = BackupInfo {
            id: existing.as_ref().map(|b| b.info.id.clone()).unwrap_or_else(|| random_key(12)),
            name: if name.trim().is_empty() { "Sans titre".into() } else { name.trim().into() },
            created_ms: existing.as_ref().map(|b| b.info.created_ms).unwrap_or(now),
            updated_ms: now,
            message_count: get_arr(doc, "messages").len() as u32,
            preview: preview_text(doc),
        };
        let file = BackupFile { info: info.clone(), data: doc.clone() };
        write_atomic(&self.backup_path(&info.id)?, &serde_json::to_vec(&file)?)?;
        Ok(info)
    }

    pub fn load_backup(&self, id: &str) -> Result<Value> {
        read_json::<BackupFile>(&self.backup_path(id)?)
            .map(|b| b.data)
            .ok_or_else(|| CoreError::Io("Sauvegarde introuvable".into()))
    }

    pub fn rename_backup(&self, id: &str, name: &str) -> Result<()> {
        let path = self.backup_path(id)?;
        let mut b: BackupFile = read_json(&path).ok_or_else(|| CoreError::Io("Sauvegarde introuvable".into()))?;
        b.info.name = name.trim().into();
        write_atomic(&path, &serde_json::to_vec(&b)?)
    }

    pub fn delete_backup(&self, id: &str) -> Result<()> {
        fs::remove_file(self.backup_path(id)?).map_err(Into::into)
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
        let b = s.save_backup("  Test ", &doc, None).unwrap();
        assert_eq!(b.name, "Test");
        assert_eq!(b.preview, "Hello world");
        let b2 = s.save_backup("Renamed", &doc, Some(&b.id)).unwrap();
        assert_eq!(b.id, b2.id);
        assert_eq!(s.list_backups().len(), 1);
        assert_eq!(s.load_backup(&b.id).unwrap(), doc);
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
