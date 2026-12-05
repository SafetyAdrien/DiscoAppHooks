//! Persistent history of the editor: copies of the document taken while
//! editing (every few minutes), before it gets replaced (import, backup,
//! reset…), when messages are sent, or on demand. Kept on the device only.
//!
//! ```text
//! <data_dir>/history/index.json   entries, newest first (small)
//! <data_dir>/history/<id>.json    the document of each entry
//! ```

use crate::error::{CoreError, Result};
use crate::storage::{preview_text, read_json, write_atomic};
use crate::util::{get_arr, get_str, now_ms, random_key};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// Why a copy was kept.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Enum, Serialize, Deserialize)]
pub enum HistoryReason {
    /// Taken while editing, every few minutes.
    #[default]
    Auto,
    /// "Créer un point maintenant".
    Manual,
    /// The editor was about to be replaced (import, backup, reset…).
    BeforeReplace,
    /// The messages were sent.
    Sent,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct HistoryEntry {
    pub id: String,
    pub created_ms: i64,
    pub reason: HistoryReason,
    /// Name given by the user ("" = none).
    #[serde(default)]
    pub label: String,
    /// What happened: "Avant l'import", "Envoyé à Annonces"…
    #[serde(default)]
    pub detail: String,
    /// Pinned entries are never cleaned up automatically.
    #[serde(default)]
    pub pinned: bool,
    pub message_count: u32,
    /// First bit of text, for the list.
    pub preview: String,
}

#[derive(Clone, Serialize, Deserialize)]
struct Indexed {
    #[serde(flatten)]
    entry: HistoryEntry,
    /// Content fingerprint: the same document is not kept twice in a row.
    #[serde(default)]
    hash: u64,
}

/// How much history is kept (pinned entries come on top).
#[derive(Debug, Clone, Copy)]
pub struct Retention {
    pub max_entries: u32,
    /// 0 = no age limit.
    pub max_days: u32,
}

pub struct History {
    dir: PathBuf,
    /// Index read-modify-write (the autosave runs on another thread).
    lock: Mutex<()>,
}

/// FNV-1a: stable across Rust versions (the hash is stored on disk).
fn fnv1a(bytes: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in bytes {
        h ^= *b as u64;
        h = h.wrapping_mul(0x0100_0000_01b3);
    }
    h
}

/// Fingerprint of what the document says, editor keys (`_key`, `_id`) aside.
pub fn content_hash(doc: &Value) -> u64 {
    fn strip_keys(v: &mut Value) {
        match v {
            Value::Object(m) => {
                m.remove("_key");
                m.remove("_id");
                m.values_mut().for_each(strip_keys);
            }
            Value::Array(a) => a.iter_mut().for_each(strip_keys),
            _ => {}
        }
    }
    let mut v = doc.clone();
    strip_keys(&mut v);
    fnv1a(v.to_string().as_bytes())
}

/// Nothing worth keeping: no text, embed, component, poll or file anywhere.
pub fn is_blank(doc: &Value) -> bool {
    get_arr(doc, "messages").iter().all(|m| {
        let d = &m["data"];
        get_str(d, "content").map(|c| c.trim().is_empty()).unwrap_or(true)
            && get_arr(d, "embeds").is_empty()
            && get_arr(d, "components").is_empty()
            && get_arr(d, "_files").is_empty()
            && d.get("poll").map(Value::is_null).unwrap_or(true)
    })
}

fn valid_id(id: &str) -> Result<&str> {
    if !id.is_empty() && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
        Ok(id)
    } else {
        Err(CoreError::Invalid("Entrée d'historique invalide".into()))
    }
}

impl History {
    pub fn new(data_dir: &Path) -> Result<Self> {
        let dir = data_dir.join("history");
        fs::create_dir_all(&dir)?;
        Ok(History { dir, lock: Mutex::new(()) })
    }

    fn guard(&self) -> std::sync::MutexGuard<'_, ()> {
        self.lock.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn index(&self) -> Vec<Indexed> {
        let mut idx: Vec<Indexed> = read_json(&self.dir.join("index.json")).unwrap_or_default();
        idx.sort_by(|a, b| b.entry.created_ms.cmp(&a.entry.created_ms));
        idx
    }

    fn save_index(&self, idx: &[Indexed]) -> Result<()> {
        write_atomic(&self.dir.join("index.json"), &serde_json::to_vec(idx)?)
    }

    fn data_path(&self, id: &str) -> Result<PathBuf> {
        Ok(self.dir.join(format!("{}.json", valid_id(id)?)))
    }

    /// Newest first.
    pub fn list(&self) -> Vec<HistoryEntry> {
        self.index().into_iter().map(|i| i.entry).collect()
    }

    pub fn latest_ms(&self) -> Option<i64> {
        self.index().first().map(|i| i.entry.created_ms)
    }

    /// Keeps a copy of `doc`. Nothing is kept for a blank document, nor for
    /// the same content as the newest entry (a send just marks that entry
    /// as sent).
    pub fn record(&self, doc: &Value, reason: HistoryReason, detail: &str, keep: Retention) -> Result<Option<HistoryEntry>> {
        if is_blank(doc) {
            return Ok(None);
        }
        let _g = self.guard();
        let mut idx = self.index();
        let hash = content_hash(doc);
        if let Some(first) = idx.first_mut().filter(|f| f.hash == hash) {
            return Ok(match reason {
                HistoryReason::Sent if first.entry.reason != HistoryReason::Sent => {
                    first.entry.reason = HistoryReason::Sent;
                    first.entry.detail = detail.into();
                    first.entry.created_ms = now_ms();
                    let e = first.entry.clone();
                    self.save_index(&idx)?;
                    Some(e)
                }
                HistoryReason::Manual => Some(first.entry.clone()),
                _ => None,
            });
        }
        let entry = HistoryEntry {
            id: random_key(12),
            created_ms: now_ms(),
            reason,
            label: String::new(),
            detail: detail.into(),
            pinned: false,
            message_count: get_arr(doc, "messages").len() as u32,
            preview: preview_text(doc),
        };
        write_atomic(&self.data_path(&entry.id)?, &serde_json::to_vec(doc)?)?;
        idx.insert(0, Indexed { entry: entry.clone(), hash });
        self.prune_index(&mut idx, keep);
        self.save_index(&idx)?;
        Ok(Some(entry))
    }

    /// Drops what the retention no longer allows (pinned entries stay).
    fn prune_index(&self, idx: &mut Vec<Indexed>, keep: Retention) {
        let min_ms = if keep.max_days > 0 { now_ms() - keep.max_days as i64 * 86_400_000 } else { i64::MIN };
        let mut kept = 0u32;
        idx.retain(|i| {
            if i.entry.pinned {
                return true;
            }
            let ok = i.entry.created_ms >= min_ms && kept < keep.max_entries.max(1);
            if ok {
                kept += 1;
            } else if let Ok(p) = self.data_path(&i.entry.id) {
                let _ = fs::remove_file(p);
            }
            ok
        });
    }

    /// Applies a new retention right away (settings changed).
    pub fn prune(&self, keep: Retention) -> Result<()> {
        let _g = self.guard();
        let mut idx = self.index();
        let before = idx.len();
        self.prune_index(&mut idx, keep);
        if idx.len() != before {
            self.save_index(&idx)?;
        }
        Ok(())
    }

    pub fn load(&self, id: &str) -> Result<Value> {
        read_json(&self.data_path(id)?).ok_or_else(|| CoreError::Io("Cette version n'existe plus".into()))
    }

    pub fn get(&self, id: &str) -> Option<HistoryEntry> {
        self.index().into_iter().find(|i| i.entry.id == id).map(|i| i.entry)
    }

    pub fn update(&self, id: &str, label: &str, pinned: bool) -> Result<HistoryEntry> {
        let _g = self.guard();
        let mut idx = self.index();
        let item = idx.iter_mut().find(|i| i.entry.id == id).ok_or_else(|| CoreError::Io("Cette version n'existe plus".into()))?;
        item.entry.label = label.trim().chars().take(80).collect();
        item.entry.pinned = pinned;
        let e = item.entry.clone();
        self.save_index(&idx)?;
        Ok(e)
    }

    pub fn delete(&self, ids: &[String]) -> Result<u32> {
        let _g = self.guard();
        let mut idx = self.index();
        let before = idx.len();
        idx.retain(|i| {
            let drop = ids.contains(&i.entry.id);
            if drop {
                if let Ok(p) = self.data_path(&i.entry.id) {
                    let _ = fs::remove_file(p);
                }
            }
            !drop
        });
        self.save_index(&idx)?;
        Ok((before - idx.len()) as u32)
    }

    /// Everything, or everything but the pinned entries.
    pub fn clear(&self, keep_pinned: bool) -> Result<u32> {
        let ids: Vec<String> = self.index().into_iter().filter(|i| !(keep_pinned && i.entry.pinned)).map(|i| i.entry.id).collect();
        self.delete(&ids)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn hist() -> (History, PathBuf) {
        let dir = std::env::temp_dir().join(format!("dah-hist-{}", random_key(6)));
        (History::new(&dir).unwrap(), dir)
    }
    const KEEP: Retention = Retention { max_entries: 3, max_days: 0 };

    #[test]
    fn records_dedups_and_prunes() {
        let (h, dir) = hist();
        let blank = json!({"messages":[{"data":{"content":"  "}}]});
        assert!(h.record(&blank, HistoryReason::Auto, "", KEEP).unwrap().is_none());

        let a = json!({"messages":[{"_id":"x","data":{"content":"A"}}]});
        let e = h.record(&a, HistoryReason::Auto, "", KEEP).unwrap().unwrap();
        assert_eq!(e.preview, "A");
        // same content (other editor keys): not kept twice…
        let a2 = json!({"messages":[{"_id":"y","data":{"content":"A"}}]});
        assert!(h.record(&a2, HistoryReason::Auto, "", KEEP).unwrap().is_none());
        // …but a send marks it as sent
        let s = h.record(&a2, HistoryReason::Sent, "Envoyé à Test", KEEP).unwrap().unwrap();
        assert_eq!((s.id.as_str(), s.reason), (e.id.as_str(), HistoryReason::Sent));
        assert_eq!(h.list().len(), 1);

        h.update(&e.id, " Lancement ", true).unwrap();
        for t in ["B", "C", "D", "E"] {
            h.record(&json!({"messages":[{"data":{"content":t}}]}), HistoryReason::Auto, "", KEEP).unwrap();
        }
        let list = h.list();
        // 3 unpinned max + the pinned one
        assert_eq!(list.len(), 4);
        assert_eq!(list.iter().find(|x| x.pinned).unwrap().label, "Lancement");
        assert_eq!(h.load(&e.id).unwrap(), a);
        assert_eq!(fs::read_dir(&h.dir).unwrap().count(), 5); // 4 documents + index

        assert_eq!(h.clear(true).unwrap(), 3);
        assert_eq!(h.list().len(), 1);
        assert_eq!(h.clear(false).unwrap(), 1);
        assert!(h.list().is_empty());
        assert!(h.load("../x").is_err());
        fs::remove_dir_all(dir).ok();
    }
}
