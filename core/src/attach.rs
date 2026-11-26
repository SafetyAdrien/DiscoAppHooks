//! Attaching a local file from a writing field, and placing it where the
//! user was writing:
//! - message content → regular attachment (shown under the message);
//! - embed description → the embed's image, if it has none yet;
//! - Components V2 text (top level, in a container or a section) → a media
//!   gallery (images / videos, merged into a following gallery) or a file
//!   component, inserted right after that text.

use crate::editor::parse_pointer;
use crate::error::{CoreError, Result};
use crate::util::{component_type as ct, get_arr, get_str, get_u64};
use serde_json::{json, Value};

#[derive(Debug, Clone, uniffi::Record)]
pub struct UploadCheck {
    pub ok: bool,
    pub limit: u64,
    pub message: String,
}

/// Per-file Discord upload limit for a server boost tier.
pub fn check_upload(size: u64, premium_tier: u8, files_in_message: u32) -> UploadCheck {
    let limit = crate::bot::max_file_size(premium_tier);
    let mb = |b: u64| {
        if b < 1_048_576 {
            format!("{:.0} Ko", (b as f64 / 1024.0).max(1.0))
        } else {
            format!("{:.1} Mo", b as f64 / 1_048_576.0).replace(".0 Mo", " Mo")
        }
    };
    if files_in_message >= crate::validate::limits::ATTACHMENTS as u32 {
        return UploadCheck { ok: false, limit, message: format!("Maximum {} fichiers par message", crate::validate::limits::ATTACHMENTS) };
    }
    if size == 0 {
        return UploadCheck { ok: false, limit, message: "Fichier vide".into() };
    }
    if size > limit {
        let hint = match premium_tier {
            0 | 1 => " (50 Mo au niveau de boost 2, 100 Mo au niveau 3)",
            2 => " (100 Mo au niveau de boost 3)",
            _ => "",
        };
        return UploadCheck { ok: false, limit, message: format!("Trop lourd : {} pour {} maximum{hint}", mb(size), mb(limit)) };
    }
    UploadCheck { ok: true, limit, message: format!("{} sur {} autorisés", mb(size), mb(limit)) }
}

/// Makes `name` unique among the message's files (`name_2.png`…).
pub fn unique_filename(data: &Value, name: &str) -> String {
    let taken: Vec<&str> = get_arr(data, "_files")
        .iter()
        .chain(get_arr(data, "attachments"))
        .filter_map(|f| get_str(f, "filename"))
        .collect();
    if !taken.contains(&name) {
        return name.into();
    }
    let (stem, ext) = match name.rfind('.') {
        Some(i) if i > 0 => (&name[..i], &name[i..]),
        _ => (name, ""),
    };
    (2..)
        .map(|n| format!("{stem}_{n}{ext}"))
        .find(|c| !taken.contains(&c.as_str()))
        .unwrap()
}

fn is_visual(content_type: &str) -> bool {
    content_type.starts_with("image/") || content_type.starts_with("video/")
}

/// Adds the file to `/messages/{i}/data/_files` and places it according to
/// `anchor` (the JSON pointer of the field the user was writing in).
/// Returns the final filename.
pub fn add_file_at(
    doc: &mut Value,
    message_index: usize,
    path: &str,
    filename: &str,
    content_type: &str,
    size: u64,
    anchor: Option<&str>,
) -> Result<String> {
    let data = doc
        .pointer_mut(&format!("/messages/{message_index}/data"))
        .ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;
    let name = unique_filename(data, filename);
    let file = json!({"path": path, "filename": name, "content_type": content_type, "size": size});
    match data.get_mut("_files").and_then(Value::as_array_mut) {
        Some(files) => files.push(file),
        None => data["_files"] = json!([file]),
    }
    let url = format!("attachment://{name}");

    let Some(anchor) = anchor else { return Ok(name) };
    let tokens = parse_pointer(anchor)?;
    let base = ["messages".to_string(), message_index.to_string(), "data".to_string()];
    if tokens.len() < 4 || tokens[..3] != base {
        return Ok(name);
    }
    let rel = &tokens[3..];

    // embed description → embed image
    if rel.len() == 3 && rel[0] == "embeds" && rel[2] == "description" {
        if content_type.starts_with("image/") {
            if let Some(embed) = data.pointer_mut(&format!("/embeds/{}", rel[1])) {
                if embed.get("image").is_none() {
                    embed["image"] = json!({ "url": url });
                }
            }
        }
        return Ok(name);
    }

    // V2 text display: walk to the item that owns the text
    if rel.first().map(String::as_str) != Some("components") || rel.last().map(String::as_str) != Some("content") {
        return Ok(name);
    }
    let mut item_tokens: Vec<String> = rel[..rel.len() - 1].to_vec(); // …/components/N
    // A text inside a section: the anchor item is the section itself.
    if item_tokens.len() >= 4 {
        let parent_ptr = format!("/{}", item_tokens[..item_tokens.len() - 2].join("/"));
        if data.pointer(&parent_ptr).and_then(|p| get_u64(p, "type")) == Some(ct::SECTION) {
            item_tokens.truncate(item_tokens.len() - 2);
        }
    }
    let (index_token, array_tokens) = item_tokens.split_last().unwrap();
    let index: usize = index_token.parse().map_err(|_| CoreError::Invalid("Chemin invalide".into()))?;
    let array = data
        .pointer_mut(&format!("/{}", array_tokens.join("/")))
        .and_then(Value::as_array_mut)
        .ok_or_else(|| CoreError::Invalid("Composant introuvable".into()))?;
    if is_visual(content_type) {
        if let Some(next) = array.get_mut(index + 1) {
            if get_u64(next, "type") == Some(ct::MEDIA_GALLERY) && get_arr(next, "items").len() < 10 {
                next["items"].as_array_mut().unwrap().push(json!({"media": {"url": url}}));
                return Ok(name);
            }
        }
        array.insert(index + 1, json!({"type": ct::MEDIA_GALLERY, "items": [{"media": {"url": url}}]}));
    } else {
        array.insert(index + 1, json!({"type": ct::FILE, "file": {"url": url}}));
    }
    Ok(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn upload_limits() {
        assert!(check_upload(5 * 1_048_576, 0, 0).ok);
        let c = check_upload(30 * 1_048_576, 0, 0);
        assert!(!c.ok && c.message.contains("50 Mo"));
        assert!(check_upload(30 * 1_048_576, 2, 0).ok);
        assert!(!check_upload(1, 0, 10).ok);
        assert!(!check_upload(0, 0, 0).ok);
    }

    #[test]
    fn places_files_where_the_user_writes() {
        let mut doc = json!({"messages":[{"data":{"embeds":[{"description":"x"}],"_files":[{"filename":"a.png"}]}},
            {"data":{"flags":32768,"components":[
                {"type":10,"content":"top"},
                {"type":17,"components":[
                    {"type":9,"components":[{"type":10,"content":"in section"}],"accessory":{"type":11,"media":{"url":"u"}}}
                ]}
            ]}}]});
        // embed description → image, with a deduplicated name
        let n = add_file_at(&mut doc, 0, "/p", "a.png", "image/png", 3, Some("/messages/0/data/embeds/0/description")).unwrap();
        assert_eq!(n, "a_2.png");
        assert_eq!(doc["messages"][0]["data"]["embeds"][0]["image"]["url"], "attachment://a_2.png");
        // top-level text → gallery after it, second image merged
        add_file_at(&mut doc, 1, "/p", "b.png", "image/png", 3, Some("/messages/1/data/components/0/content")).unwrap();
        add_file_at(&mut doc, 1, "/p", "c.mp4", "video/mp4", 3, Some("/messages/1/data/components/0/content")).unwrap();
        let c = &doc["messages"][1]["data"]["components"];
        assert_eq!(c[1]["type"], 12);
        assert_eq!(c[1]["items"].as_array().unwrap().len(), 2);
        // text in a section inside a container → file component after the section
        add_file_at(&mut doc, 1, "/p", "d.pdf", "application/pdf", 3,
            Some("/messages/1/data/components/2/components/0/components/0/content")).unwrap();
        let inner = &doc["messages"][1]["data"]["components"][2]["components"];
        assert_eq!(inner[1]["type"], 13);
        assert_eq!(inner[1]["file"]["url"], "attachment://d.pdf");
        assert_eq!(doc["messages"][1]["data"]["_files"].as_array().unwrap().len(), 3);
    }
}
