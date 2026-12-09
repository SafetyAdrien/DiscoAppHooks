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
        if data.pointer(&parent_ptr).and_then(|p| get_u64(p, "type")).is_some_and(ct::is_section) {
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
                // a hand-edited gallery may lack `items` (or hold something else)
                if !next["items"].is_array() {
                    next["items"] = json!([]);
                }
                if let Some(items) = next["items"].as_array_mut() {
                    items.push(json!({"media": {"url": url}}));
                }
                return Ok(name);
            }
        }
        array.insert(index + 1, json!({"type": ct::MEDIA_GALLERY, "items": [{"media": {"url": url}}]}));
    } else {
        array.insert(index + 1, json!({"type": ct::FILE, "file": {"url": url}}));
    }
    Ok(name)
}


/// A picked file, already copied into the app.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MediaFile {
    pub path: String,
    pub filename: String,
    pub content_type: String,
    pub size: u64,
}

/// Link given to an embed that becomes a gallery without a URL of its own
/// (Discord only merges the images of embeds sharing the same `url`).
const GALLERY_URL: &str = "https://github.com/SafetyAdrien/Dishooks";
/// Images in one embed gallery (the parent and up to 3 more), as Discohook.
const GALLERY_MAX: usize = 4;

/// Attaches `files` to message `message_index` and uses them at `target`
/// (a JSON pointer inside that message's data):
/// - `…/embeds/N/image/url` → the embed image; extra images become a
///   gallery (new embeds right after, sharing the embed's URL, 4 images max);
/// - `…/items` (a media gallery's list) → one gallery item per file;
/// - any other string (thumbnail, icons, file component…) → the first file.
///
/// Returns how many files were used.
pub fn attach_media(doc: &mut Value, message_index: usize, files: &[MediaFile], target: &str) -> Result<usize> {
    if files.is_empty() {
        return Ok(0);
    }
    let base = format!("/messages/{message_index}/data");
    let rel = target
        .strip_prefix(&base)
        .filter(|r| r.starts_with('/'))
        .ok_or_else(|| CoreError::Invalid("Emplacement de média invalide".into()))?
        .to_string();
    let tokens = parse_pointer(&rel)?;

    // how many files the target can take
    let gallery_items = rel.ends_with("/items");
    let embed_image = tokens.len() == 4 && tokens[0] == "embeds" && tokens[2] == "image" && tokens[3] == "url";
    let data = doc.pointer(&base).ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;
    let room = if gallery_items {
        let used = data.pointer(&rel).and_then(Value::as_array).map_or(0, Vec::len);
        crate::validate::limits::GALLERY_ITEMS.saturating_sub(used)
    } else if embed_image {
        let n: usize = tokens[1].parse().map_err(|_| CoreError::Invalid("Embed introuvable".into()))?;
        let embeds = get_arr(data, "embeds");
        let url = embeds.get(n).and_then(|e| get_str(e, "url")).filter(|u| !u.is_empty());
        let in_gallery = url.map_or(1, |u| embeds.iter().filter(|e| get_str(e, "url") == Some(u)).count());
        let free_embeds = crate::validate::limits::EMBEDS.saturating_sub(embeds.len());
        1 + (GALLERY_MAX.saturating_sub(in_gallery.max(1))).min(free_embeds)
    } else {
        1
    };
    let files_room = crate::validate::limits::ATTACHMENTS.saturating_sub(get_arr(data, "_files").len() + get_arr(data, "attachments").len());
    let take = files.len().min(room).min(files_room);
    if take == 0 {
        return Err(CoreError::Invalid(if files_room == 0 {
            format!("Maximum {} fichiers par message", crate::validate::limits::ATTACHMENTS)
        } else {
            "Plus de place pour un média ici".into()
        }));
    }

    let mut urls = Vec::with_capacity(take);
    for f in &files[..take] {
        let name = add_file_at(doc, message_index, &f.path, &f.filename, &f.content_type, f.size, None)?;
        urls.push(format!("attachment://{name}"));
    }
    let data = doc.pointer_mut(&base).ok_or_else(|| CoreError::Invalid("Message introuvable".into()))?;

    if gallery_items {
        let list = data.pointer_mut(&rel).and_then(Value::as_array_mut).ok_or_else(|| CoreError::Invalid("Galerie introuvable".into()))?;
        list.extend(urls.iter().map(|u| json!({ "media": { "url": u } })));
        return Ok(take);
    }
    if embed_image {
        let n: usize = tokens[1].parse().unwrap_or(0);
        let embeds = data.get_mut("embeds").and_then(Value::as_array_mut).ok_or_else(|| CoreError::Invalid("Embed introuvable".into()))?;
        let embed = embeds.get_mut(n).ok_or_else(|| CoreError::Invalid("Embed introuvable".into()))?;
        embed["image"] = json!({ "url": urls[0] });
        if urls.len() > 1 {
            let url = match get_str(embed, "url").filter(|u| !u.is_empty()) {
                Some(u) => u.to_string(),
                None => {
                    let u = format!("{GALLERY_URL}#gallery-{}", crate::util::random_key(8).to_lowercase());
                    embed["url"] = json!(u);
                    u
                }
            };
            // after the embeds already in this gallery
            let mut at = n + 1;
            while at < embeds.len() && get_str(&embeds[at], "url") == Some(url.as_str()) {
                at += 1;
            }
            for (k, u) in urls[1..].iter().enumerate() {
                embeds.insert(at + k, json!({ "url": url, "image": { "url": u } }));
            }
        }
        return Ok(take);
    }
    // a single slot (created if missing, like typing in the field would)
    let (last, parent) = tokens.split_last().ok_or_else(|| CoreError::Invalid("Champ introuvable".into()))?;
    match crate::editor::walk_create(data, parent)? {
        Value::Object(map) => {
            map.insert(last.clone(), json!(urls[0]));
        }
        _ => return Err(CoreError::Invalid("Champ introuvable".into())),
    }
    Ok(take)
}

/// Imported files nothing uses any more: the copies in
/// `<data>/attachments/<folder>/` that neither the editor (`current_doc`),
/// nor a backup / template, nor a history version refers to. Folders made
/// less than `min_age` ago are left alone (an import in progress). Returns
/// how many folders were removed. Run at startup (the undo history is empty
/// then, so nothing can bring a removed file back).
pub fn clean_attachments(data_dir: &std::path::Path, current_doc: &str, min_age: std::time::Duration) -> u32 {
    let root = data_dir.join("attachments");
    let Ok(entries) = std::fs::read_dir(&root) else { return 0 };
    // folders named in a document ("…/attachments/<folder>/<file>")
    let mut used = std::collections::HashSet::new();
    let mut scan = |text: &str| {
        for (at, m) in text.match_indices("/attachments/") {
            let folder: String = text[at + m.len()..].chars().take_while(|c| !matches!(c, '/' | '"' | '\\')).collect();
            if !folder.is_empty() {
                used.insert(folder);
            }
        }
    };
    scan(current_doc);
    for kept in ["backups", "history"] {
        if let Ok(files) = std::fs::read_dir(data_dir.join(kept)) {
            for f in files.flatten() {
                if let Ok(text) = std::fs::read_to_string(f.path()) {
                    scan(&text);
                }
            }
        }
    }
    let now = std::time::SystemTime::now();
    let mut removed = 0;
    for e in entries.flatten() {
        let name = e.file_name().to_string_lossy().into_owned();
        if used.contains(&name) {
            continue;
        }
        let young = e
            .metadata()
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| now.duration_since(t).ok())
            .map_or(true, |age| age < min_age);
        if young {
            continue;
        }
        let path = e.path();
        if std::fs::remove_dir_all(&path).or_else(|_| std::fs::remove_file(&path)).is_ok() {
            removed += 1;
        }
    }
    removed
}

#[cfg(test)]
mod tests {

    fn mf(name: &str) -> MediaFile {
        MediaFile { path: format!("/tmp/{name}"), filename: name.into(), content_type: "image/png".into(), size: 10 }
    }

    #[test]
    fn media_into_embed_gallery_and_slots() {
        let mut doc = json!({"messages":[{"data":{"embeds":[{"title":"A","image":{"url":""}},{"title":"B"}]}}]});
        let n = attach_media(&mut doc, 0, &[mf("a.png"), mf("b.png"), mf("c.png"), mf("d.png"), mf("e.png")], "/messages/0/data/embeds/0/image/url").unwrap();
        assert_eq!(n, 4); // a 4-image gallery
        let e = doc["messages"][0]["data"]["embeds"].as_array().unwrap();
        assert_eq!(e.len(), 5);
        let url = e[0]["url"].as_str().unwrap();
        assert!(url.contains("#gallery-"));
        assert_eq!(e[0]["image"]["url"], "attachment://a.png");
        assert_eq!(e[1]["url"], url);
        assert_eq!(e[3]["image"]["url"], "attachment://d.png");
        assert_eq!(e[4]["title"], "B"); // the next embed stays after the gallery
        assert_eq!(doc["messages"][0]["data"]["_files"].as_array().unwrap().len(), 4);

        // a single slot (created if missing) takes the first file, renamed if needed
        attach_media(&mut doc, 0, &[mf("a.png")], "/messages/0/data/embeds/4/thumbnail/url").unwrap();
        assert_eq!(doc["messages"][0]["data"]["embeds"][4]["thumbnail"]["url"], "attachment://a_2.png");
    }

    #[test]
    fn media_into_v2_gallery() {
        let mut doc = json!({"messages":[{"data":{"flags":32768,"components":[{"type":12,"items":[]}]}}]});
        let n = attach_media(&mut doc, 0, &[mf("a.png"), mf("b.png")], "/messages/0/data/components/0/items").unwrap();
        assert_eq!(n, 2);
        assert_eq!(doc["messages"][0]["data"]["components"][0]["items"][1]["media"]["url"], "attachment://b.png");
    }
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

    #[test]
    fn hand_edited_gallery_without_items_does_not_crash() {
        let mut doc = json!({"messages":[{"data":{"flags":32768,"components":[
            {"type":10,"content":"x"}, {"type":12}
        ]}}]});
        add_file_at(&mut doc, 0, "/p", "a.png", "image/png", 3, Some("/messages/0/data/components/0/content")).unwrap();
        assert_eq!(doc["messages"][0]["data"]["components"][1]["items"][0]["media"]["url"], "attachment://a.png");
    }

    #[test]
    fn unused_imports_are_cleaned() {
        let dir = std::env::temp_dir().join(format!("dah-clean-{}", crate::util::random_key(6)));
        let att = dir.join("attachments");
        for f in ["111", "222", "333", "444"] {
            std::fs::create_dir_all(att.join(f)).unwrap();
            std::fs::write(att.join(f).join("a.png"), b"x").unwrap();
        }
        let p = |f: &str| att.join(f).join("a.png").to_string_lossy().into_owned();
        // 111 in the editor, 222 in a backup, 333 in a history version, 444 nowhere
        let doc = json!({"messages":[{"data":{"_files":[{"path": p("111")}]}}]}).to_string();
        std::fs::create_dir_all(dir.join("backups")).unwrap();
        std::fs::write(dir.join("backups/b.json"), json!({"data":{"messages":[{"data":{"_files":[{"path": p("222")}]}}]}}).to_string()).unwrap();
        std::fs::create_dir_all(dir.join("history")).unwrap();
        std::fs::write(dir.join("history/h.json"), json!({"messages":[{"data":{"_files":[{"path": p("333")}]}}]}).to_string()).unwrap();
        // too young: nothing goes
        assert_eq!(clean_attachments(&dir, &doc, std::time::Duration::from_secs(3600)), 0);
        assert_eq!(clean_attachments(&dir, &doc, std::time::Duration::ZERO), 1);
        for (f, kept) in [("111", true), ("222", true), ("333", true), ("444", false)] {
            assert_eq!(att.join(f).exists(), kept, "{f}");
        }
        std::fs::remove_dir_all(dir).ok();
    }
}
