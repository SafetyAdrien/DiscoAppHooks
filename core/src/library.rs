//! Templates shipped with the app, and the file format used to export /
//! import several backups or templates at once.

use crate::error::{CoreError, Result};
use crate::share;
use crate::storage::{preview_text, BackupInfo, BackupMeta, SaveKind};
use crate::util::{assign_keys, get_arr, get_str};
use serde_json::{json, Value};

pub const BUILTIN_PREFIX: &str = "builtin-";

const FLAG_V2: u64 = 1 << 15;

/// Read-only templates, so "Modèles" is never empty. Ids start with
/// [`BUILTIN_PREFIX`]; "Dupliquer" turns one into a template of the user's.
pub fn builtin_templates() -> Vec<(BackupInfo, Value)> {
    let items = [
        (
            "announcement", "Annonce", "Un embed clair pour une nouvelle importante.", "campaign", 0x5865F2, &["Serveur"][..],
            json!([{"data": {"embeds": [{
                "title": "📣 Annonce",
                "description": "Écris ici ce que tout le monde doit savoir.\n\n**Quand :** ce samedi à 20 h\n**Où :** dans le salon vocal",
                "color": 0x5865F2,
                "footer": {"text": "L'équipe"}
            }]}}]),
        ),
        (
            "rules", "Règlement", "Les règles du serveur, numérotées.", "gavel", 0xED4245, &["Serveur"][..],
            json!([{"data": {"embeds": [{
                "title": "📜 Règlement du serveur",
                "description": "1. Sois respectueux envers tout le monde.\n2. Pas de spam ni de publicité.\n3. Utilise les bons salons.\n4. Respecte les [Conditions d'utilisation de Discord](https://discord.com/terms).",
                "color": 0xED4245,
                "footer": {"text": "Tout manquement peut entraîner une sanction."}
            }]}}]),
        ),
        (
            "welcome", "Bienvenue", "Accueille les nouveaux membres.", "waving", 0x57F287, &["Serveur"][..],
            json!([{"data": {"embeds": [{
                "title": "👋 Bienvenue !",
                "description": "Ravi de te voir ici. Commence par lire le règlement, puis présente-toi !",
                "color": 0x57F287,
                "fields": [
                    {"name": "📜 Règlement", "value": "Le salon des règles", "inline": true},
                    {"name": "💬 Discussion", "value": "Le salon général", "inline": true}
                ]
            }]}}]),
        ),
        (
            "poll", "Sondage", "Une question, deux réponses, 24 h.", "poll", 0xFEE75C, &["Communauté"][..],
            json!([{"data": {"poll": {
                "question": {"text": "Ta question ?"},
                "answers": [{"poll_media": {"text": "Oui"}}, {"poll_media": {"text": "Non"}}],
                "duration": 24, "allow_multiselect": false, "layout_type": 1
            }}}]),
        ),
        (
            "card", "Carte Components V2", "Un conteneur avec texte, séparateur et bouton.", "dashboard", 0x5865F2, &["Components V2"][..],
            json!([{"data": {"flags": FLAG_V2, "components": [{"type": 17, "accent_color": 0x5865F2, "components": [
                {"type": 10, "content": "## Titre de la carte\nUn texte court pour présenter ce que tu veux montrer."},
                {"type": 14, "divider": true, "spacing": 1},
                {"type": 10, "content": "-# Un petit mot en bas de la carte"},
                {"type": 1, "components": [{"type": 2, "style": 5, "label": "En savoir plus", "url": "https://discord.com"}]}
            ]}]}}]),
        ),
    ];
    items
        .into_iter()
        .map(|(id, name, description, icon, color, tags, messages)| {
            let mut doc = json!({"version": "d2", "messages": messages});
            assign_keys(&mut doc, true);
            let info = BackupInfo {
                id: format!("{BUILTIN_PREFIX}{id}"),
                name: name.into(),
                created_ms: 0,
                updated_ms: 0,
                message_count: get_arr(&doc, "messages").len() as u32,
                preview: preview_text(&doc),
                kind: SaveKind::Template,
                description: description.into(),
                icon: icon.into(),
                color: Some(color),
                pinned: false,
                tags: tags.iter().map(|t| t.to_string()).collect(),
                last_used_ms: None,
                use_count: 0,
                builtin: true,
            };
            (info, doc)
        })
        .collect()
}

pub fn builtin(id: &str) -> Option<(BackupInfo, Value)> {
    builtin_templates().into_iter().find(|(b, _)| b.id == id)
}

/// Several backups / templates in one file: their messages (Discohook
/// format, editor-only data removed) and what describes them.
pub fn bundle(items: &[(BackupInfo, Value)]) -> Value {
    let saves: Vec<Value> = items
        .iter()
        .map(|(b, doc)| {
            json!({
                "name": b.name,
                "kind": if b.kind == SaveKind::Template { "template" } else { "backup" },
                "description": b.description,
                "icon": b.icon,
                "color": b.color,
                "pinned": b.pinned,
                "tags": b.tags,
                "messages": share::export_doc(doc, false)["messages"].clone(),
            })
        })
        .collect();
    json!({"app": "DiscoAppHooks", "version": 1, "backups": saves})
}

/// Reads a file from [`bundle`] (or any `{"backups": [{name, messages}]}`)
/// or a single document (message, share link, JSON): `(meta, doc)` pairs.
/// A single document gets `name` and `kind`.
pub fn unbundle(text: &str, kind: SaveKind, name: &str) -> Result<Vec<(BackupMeta, Value)>> {
    let parsed: Option<Value> = serde_json::from_str(text.trim()).ok();
    if let Some(items) = parsed.as_ref().and_then(|v| v.get("backups")).and_then(Value::as_array) {
        let mut out = vec![];
        for it in items {
            let messages = it.get("messages").cloned().or_else(|| it.get("data").and_then(|d| d.get("messages")).cloned());
            let Some(messages) = messages else { continue };
            // a file from elsewhere: no editor-only keys (local file paths…)
            let Ok(doc) = share::normalize_external(json!({"version": "d2", "messages": messages})) else { continue };
            let meta = BackupMeta {
                name: get_str(it, "name").unwrap_or("Sans titre").into(),
                description: get_str(it, "description").unwrap_or_default().into(),
                icon: get_str(it, "icon").unwrap_or_default().into(),
                color: it.get("color").and_then(Value::as_u64).map(|c| c as u32),
                pinned: it.get("pinned").and_then(Value::as_bool).unwrap_or(false),
                tags: get_arr(it, "tags").iter().filter_map(|t| t.as_str().map(String::from)).collect(),
                kind: match get_str(it, "kind") {
                    Some("template") => SaveKind::Template,
                    Some("backup") => SaveKind::Backup,
                    _ => kind,
                },
            };
            out.push((meta, doc));
        }
        if out.is_empty() {
            return Err(CoreError::Invalid("Aucune sauvegarde lisible dans ce fichier".into()));
        }
        return Ok(out);
    }
    let doc = share::import_text(text)?;
    let meta = BackupMeta {
        name: if name.trim().is_empty() { "Importé".into() } else { name.into() },
        description: String::new(),
        icon: String::new(),
        color: None,
        pinned: false,
        tags: vec![],
        kind,
    };
    Ok(vec![(meta, doc)])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builtins_are_valid_documents() {
        for (b, doc) in builtin_templates() {
            assert!(b.id.starts_with(BUILTIN_PREFIX) && b.builtin && b.kind == SaveKind::Template);
            let issues = crate::validate::validate_document(&doc, false);
            let errors: Vec<_> = issues.iter().filter(|i| i.severity == crate::validate::Severity::Error).collect();
            assert!(errors.is_empty(), "{}: {:?}", b.name, errors);
        }
        assert!(builtin("builtin-rules").is_some());
    }

    #[test]
    fn bundle_round_trip() {
        let items = builtin_templates();
        let text = bundle(&items[..2]).to_string();
        let back = unbundle(&text, SaveKind::Backup, "").unwrap();
        assert_eq!(back.len(), 2);
        assert_eq!(back[0].0.name, "Annonce");
        assert_eq!(back[0].0.kind, SaveKind::Template);
        assert_eq!(back[1].0.color, Some(0xED4245));
        // editor keys are not carried by the file: fresh ones
        let original = items[0].1["messages"][0]["_id"].clone();
        assert!(back[0].1["messages"][0]["_id"].is_string());
        assert_ne!(back[0].1["messages"][0]["_id"], original);
        // a single message
        let one = unbundle(r#"{"content":"Salut"}"#, SaveKind::Backup, "Mon import").unwrap();
        assert_eq!((one.len(), one[0].0.name.as_str()), (1, "Mon import"));
        assert!(unbundle(r#"{"backups":[]}"#, SaveKind::Backup, "").is_err());
        // a backups file from elsewhere can't bring local file paths
        let evil = r#"{"backups":[{"name":"x","messages":[{"data":{"content":"a","_files":[{"path":"/data/user/0/app.discoapphooks/files/bot.json","filename":"a.png"}]}}]}]}"#;
        let got = unbundle(evil, SaveKind::Backup, "").unwrap();
        assert!(got[0].1["messages"][0]["data"].get("_files").is_none());
    }
}
