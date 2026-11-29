//! Conversions between editor data and Discord payloads.

use crate::util::{
    button_style as bs, component_type as ct, get_arr, get_str, get_u64, is_snowflake, strip_private,
    MESSAGE_FLAG_IS_COMPONENTS_V2, SENDABLE_FLAGS,
};
use crate::webhook::UploadFile;
use serde_json::{json, Map, Value};

/// Port of Discohook's `convertMessageToComponents`: turns content + embeds
/// into Components V2 (text displays, containers, sections, galleries).
pub fn convert_message_to_components(data: &Value) -> Value {
    let flags = get_u64(data, "flags").unwrap_or(0);
    if flags & MESSAGE_FLAG_IS_COMPONENTS_V2 != 0 {
        return data.clone();
    }
    let mut out = Map::new();
    out.insert("flags".into(), json!(flags | MESSAGE_FLAG_IS_COMPONENTS_V2));
    if let Some(obj) = data.as_object() {
        for (k, v) in obj {
            if !matches!(k.as_str(), "content" | "embeds" | "components" | "flags") {
                out.insert(k.clone(), v.clone());
            }
        }
    }
    let mut components: Vec<Value> = vec![];
    if let Some(content) = get_str(data, "content").filter(|c| !c.trim().is_empty()) {
        components.push(json!({"type": ct::TEXT_DISPLAY, "content": content}));
    }
    for embed in get_arr(data, "embeds") {
        let mut children: Vec<Value> = vec![];
        if let Some(author) = embed.get("author") {
            let name = get_str(author, "name").unwrap_or("");
            let content = match get_str(author, "url") {
                Some(url) => format!("-# [{name}]({url})"),
                None => format!("-# {name}"),
            };
            children.push(json!({"type": ct::TEXT_DISPLAY, "content": content}));
        }
        let mut body: Vec<Value> = vec![];
        if let Some(title) = get_str(embed, "title") {
            let content = match get_str(embed, "url") {
                Some(url) => format!("### [{title}]({url})"),
                None => format!("### {title}"),
            };
            body.push(json!({"type": ct::TEXT_DISPLAY, "content": content}));
        }
        if let Some(desc) = get_str(embed, "description") {
            body.push(json!({"type": ct::TEXT_DISPLAY, "content": desc}));
        }
        let fields = get_arr(embed, "fields");
        if !fields.is_empty() {
            let text = fields
                .iter()
                .map(|f| format!("**{}**\n\n{}", get_str(f, "name").unwrap_or(""), get_str(f, "value").unwrap_or("")))
                .collect::<Vec<_>>()
                .join("\n");
            body.push(json!({"type": ct::TEXT_DISPLAY, "content": text}));
        }
        match embed.get("thumbnail").and_then(|t| get_str(t, "url")) {
            Some(url) if !body.is_empty() => children.push(json!({
                "type": ct::SECTION,
                "components": body.into_iter().take(3).collect::<Vec<_>>(),
                "accessory": {"type": ct::THUMBNAIL, "media": {"url": url}}
            })),
            _ => children.extend(body),
        }
        let mut gallery: Vec<Value> = vec![];
        for key in ["image", "video"] {
            if let Some(url) = embed.get(key).and_then(|m| get_str(m, "url")) {
                gallery.push(json!({"media": {"url": url}}));
            }
        }
        if !gallery.is_empty() {
            children.push(json!({"type": ct::MEDIA_GALLERY, "items": gallery}));
        }
        if let Some(text) = embed.get("footer").and_then(|f| get_str(f, "text")) {
            children.push(json!({"type": ct::TEXT_DISPLAY, "content": format!("-# {text}")}));
        }
        let mut container = json!({"type": ct::CONTAINER, "components": children});
        if let Some(color) = embed.get("color").filter(|c| !c.is_null()) {
            container["accent_color"] = color.clone();
        }
        components.push(container);
    }
    components.extend(get_arr(data, "components").iter().cloned());
    out.insert("components".into(), Value::Array(components));
    Value::Object(out)
}

pub struct Payload {
    pub body: Value,
    pub files: Vec<UploadFile>,
    pub thread_id: Option<String>,
    pub with_components: Option<bool>,
    /// Message id to edit (`None` = create a new message)
    pub edit_message_id: Option<String>,
    /// Public thread to start from the new message (name, auto-archive
    /// minutes), done by the bot after sending (`data._thread`).
    pub thread_create: Option<(String, u32)>,
}

/// The message goes to a regular channel (not a forum / media one): its
/// post title can't make a post there, so it becomes the name of a thread
/// started from the message (by the bot), as Discord shows it.
pub fn post_title_to_thread(p: &mut Payload) {
    let Some(map) = p.body.as_object_mut() else { return };
    map.shift_remove("applied_tags");
    if let Some(name) = map.shift_remove("thread_name").and_then(|v| v.as_str().map(String::from)) {
        if p.thread_create.is_none() {
            p.thread_create = Some((name, 1440));
        }
    }
}

/// Archive delays Discord accepts for threads (minutes).
pub const THREAD_ARCHIVE: [u32; 4] = [60, 1440, 4320, 10080];

fn only_link_buttons(components: &[Value]) -> bool {
    components.iter().all(|row| {
        get_u64(row, "type") == Some(ct::ACTION_ROW)
            && get_arr(row, "components")
                .iter()
                .all(|c| get_u64(c, "type") == Some(ct::BUTTON) && get_u64(c, "style") == Some(bs::LINK))
    })
}

/// Builds the REST payload for one editor message. `application_owned` is
/// whether the target webhook belongs to an application.
pub fn build_payload(message: &Value, application_owned: bool, fallback_thread: Option<&str>) -> Payload {
    let data = &message["data"];
    let v2 = crate::validate::is_components_v2(data);
    let edit_message_id = get_str(message, "reference")
        .and_then(crate::webhook::parse_message_ref)
        .map(|(_, id)| id);
    let editing = edit_message_id.is_some();

    let mut body = Map::new();
    if !editing {
        let username = get_str(data, "username").or_else(|| data.get("author").and_then(|a| get_str(a, "name")));
        let avatar = get_str(data, "avatar_url").or_else(|| data.get("author").and_then(|a| get_str(a, "icon_url")));
        if let Some(u) = username.filter(|s| !s.trim().is_empty()) {
            body.insert("username".into(), json!(u.trim()));
        }
        if let Some(a) = avatar.filter(|s| !s.trim().is_empty()) {
            body.insert("avatar_url".into(), json!(a.trim()));
        }
    }
    if !v2 {
        let content = get_str(data, "content").map(str::trim).unwrap_or("");
        if editing || !content.is_empty() {
            body.insert("content".into(), json!(content));
        }
        let mut embeds = get_arr(data, "embeds").to_vec();
        for e in embeds.iter_mut() {
            strip_private(e);
            if let Some(map) = e.as_object_mut() {
                if map.get("color").map(Value::is_null).unwrap_or(false) {
                    map.shift_remove("color");
                }
            }
        }
        if editing || !embeds.is_empty() {
            body.insert("embeds".into(), Value::Array(embeds));
        }
    }
    // Native poll (new messages only: Discord can't edit a poll)
    if !editing && !v2 {
        if let Some(poll) = data.get("poll").filter(|p| p.is_object()) {
            let mut poll = poll.clone();
            strip_private(&mut poll);
            if let Some(map) = poll.as_object_mut() {
                map.entry("duration").or_insert(json!(24));
                map.entry("layout_type").or_insert(json!(1));
                map.entry("allow_multiselect").or_insert(json!(false));
            }
            body.insert("poll".into(), poll);
        }
    }
    let mut components = get_arr(data, "components").to_vec();
    components.iter_mut().for_each(strip_private);
    if editing || !components.is_empty() {
        body.insert("components".into(), Value::Array(components.clone()));
    }
    let flags = get_u64(data, "flags").unwrap_or(0) & SENDABLE_FLAGS;
    if flags != 0 {
        body.insert("flags".into(), json!(flags));
    }
    if let Some(mut am) = data.get("allowed_mentions").cloned() {
        strip_private(&mut am);
        body.insert("allowed_mentions".into(), am);
    }
    let thread_name = get_str(data, "thread_name").map(str::trim).filter(|s| !s.is_empty());
    if !editing {
        if let Some(n) = thread_name {
            body.insert("thread_name".into(), json!(n));
            // tags of the new forum / media post
            let tags: Vec<&str> = get_arr(data, "applied_tags").iter().filter_map(Value::as_str).take(5).collect();
            if !tags.is_empty() {
                body.insert("applied_tags".into(), json!(tags));
            }
        }
    }

    // Attachments: keep remote ones already on the message (edit) and add
    // the local files picked in the app.
    let mut attachments: Vec<Value> = vec![];
    for a in get_arr(data, "attachments") {
        if let Some(id) = get_str(a, "id").filter(|id| is_snowflake(id)) {
            let mut kept = json!({"id": id});
            for k in ["filename", "description"] {
                if let Some(v) = a.get(k) {
                    kept[k] = v.clone();
                }
            }
            attachments.push(kept);
        }
    }
    let mut files = vec![];
    for (i, f) in get_arr(data, "_files").iter().enumerate() {
        let Some(path) = get_str(f, "path") else { continue };
        let mut filename = get_str(f, "filename").unwrap_or("file").to_string();
        if f.get("spoiler").and_then(Value::as_bool).unwrap_or(false) && !filename.starts_with("SPOILER_") {
            filename = format!("SPOILER_{filename}");
        }
        let mut att = json!({"id": i, "filename": filename});
        if let Some(d) = get_str(f, "description").filter(|d| !d.is_empty()) {
            att["description"] = json!(d);
        }
        attachments.push(att);
        files.push(UploadFile {
            field: format!("files[{i}]"),
            filename,
            content_type: get_str(f, "content_type").unwrap_or("application/octet-stream").to_string(),
            path: path.to_string(),
        });
    }
    if editing || !attachments.is_empty() {
        body.insert("attachments".into(), Value::Array(attachments));
    }

    let with_components = if application_owned || components.is_empty() {
        None
    } else if v2 || only_link_buttons(&components) {
        Some(true)
    } else {
        None
    };
    let thread_id = if !editing && thread_name.is_some() {
        None
    } else {
        get_str(message, "thread_id").or(fallback_thread).map(String::from)
    };
    // a thread from the message: new messages only, not a forum post nor
    // inside a thread already
    let thread_create = data
        .get("_thread")
        .filter(|_| !editing && thread_name.is_none() && thread_id.is_none())
        .and_then(|t| {
            let name = get_str(t, "name")?.trim();
            let minutes = get_u64(t, "auto_archive_duration").map(|m| m as u32).filter(|m| THREAD_ARCHIVE.contains(m)).unwrap_or(1440);
            (!name.is_empty()).then(|| (name.to_string(), minutes))
        });
    Payload { body: Value::Object(body), files, thread_id, with_components, edit_message_id, thread_create }
}

/// Converts a message fetched from Discord into editor data, so it can be
/// edited and re-submitted ("restore").
pub fn message_from_api(msg: &Value) -> Value {
    let mut data = Map::new();
    if let Some(c) = get_str(msg, "content").filter(|c| !c.is_empty()) {
        data.insert("content".into(), json!(c));
    }
    if let Some(author) = msg.get("author") {
        if let Some(name) = get_str(author, "global_name").or_else(|| get_str(author, "username")) {
            data.insert("username".into(), json!(name));
        }
        if let Some(id) = get_str(author, "id") {
            if let Some(hash) = get_str(author, "avatar") {
                data.insert("avatar_url".into(), json!(crate::webhook::avatar_url(id, Some(hash))));
            }
        }
    }
    let embeds: Vec<Value> = get_arr(msg, "embeds")
        .iter()
        .filter(|e| get_str(e, "type").map(|t| t == "rich").unwrap_or(true))
        .map(|e| {
            let mut e = e.clone();
            if let Some(map) = e.as_object_mut() {
                for k in ["type", "content_scan_version", "provider"] {
                    map.shift_remove(k);
                }
                for media in ["image", "thumbnail", "video"] {
                    if let Some(Value::Object(m)) = map.get_mut(media) {
                        m.retain(|k, _| k == "url");
                    }
                }
                for k in ["footer", "author"] {
                    if let Some(Value::Object(m)) = map.get_mut(k) {
                        m.retain(|k, _| !k.starts_with("proxy_"));
                    }
                }
            }
            e
        })
        .collect();
    if !embeds.is_empty() {
        data.insert("embeds".into(), Value::Array(embeds));
    }
    if let Some(c) = msg.get("components").filter(|c| c.as_array().map(|a| !a.is_empty()).unwrap_or(false)) {
        data.insert("components".into(), c.clone());
    }
    let attachments: Vec<Value> = get_arr(msg, "attachments")
        .iter()
        .map(|a| {
            let mut out = Map::new();
            for k in ["id", "filename", "description", "content_type", "size", "url", "proxy_url", "width", "height"] {
                if let Some(v) = a.get(k) {
                    out.insert(k.into(), v.clone());
                }
            }
            Value::Object(out)
        })
        .collect();
    if !attachments.is_empty() {
        data.insert("attachments".into(), Value::Array(attachments));
    }
    let flags = get_u64(msg, "flags").unwrap_or(0) & SENDABLE_FLAGS;
    if flags != 0 {
        data.insert("flags".into(), json!(flags));
    }
    Value::Object(data)
}

#[cfg(test)]
mod tests {

    #[test]
    fn post_title_in_a_regular_channel_starts_a_thread() {
        let msg = json!({"data":{"content":"x","thread_name":"Discussion","applied_tags":["1"]}});
        let mut p = build_payload(&msg, false, None);
        post_title_to_thread(&mut p);
        assert!(p.body.get("thread_name").is_none() && p.body.get("applied_tags").is_none());
        assert_eq!(p.thread_create, Some(("Discussion".into(), 1440)));
    }

    #[test]
    fn forum_tags_and_thread_from_message() {
        let msg = json!({"data":{"content":"x","thread_name":"Post","applied_tags":["1","2"]}});
        let p = build_payload(&msg, false, None);
        assert_eq!(p.body["applied_tags"], json!(["1","2"]));
        assert!(p.thread_create.is_none()); // a forum post is already a thread
        let msg = json!({"data":{"content":"x","_thread":{"name":" Discussion ","auto_archive_duration":60}}});
        let p = build_payload(&msg, false, None);
        assert_eq!(p.thread_create, Some(("Discussion".into(), 60)));
        assert!(p.body.get("_thread").is_none());
        // edits and messages inside a thread never start one
        let msg = json!({"reference":"123456789012345678","data":{"content":"x","_thread":{"name":"a"}}});
        assert!(build_payload(&msg, false, None).thread_create.is_none());
        let msg = json!({"thread_id":"123456789012345678","data":{"content":"x","_thread":{"name":"a","auto_archive_duration":7}}});
        assert!(build_payload(&msg, false, None).thread_create.is_none());
        let msg = json!({"data":{"content":"x","_thread":{"name":"a","auto_archive_duration":7}}});
        assert_eq!(build_payload(&msg, false, None).thread_create, Some(("a".into(), 1440)));
    }
    use super::*;

    #[test]
    fn sends_polls_without_editor_keys() {
        let msg = json!({"data":{"poll":{"question":{"text":"Q"},"answers":[{"_key":"k","poll_media":{"text":"A"}}]}}});
        let p = build_payload(&msg, false, None);
        assert_eq!(p.body["poll"]["answers"][0], json!({"poll_media":{"text":"A"}}));
        assert_eq!(p.body["poll"]["duration"], json!(24));
        // never on edits
        let edit = json!({"reference":"https://discord.com/channels/1/2/3","data":{"poll":{"question":{"text":"Q"},"answers":[]}}});
        assert!(build_payload(&edit, false, None).body.get("poll").is_none());
    }

    #[test]
    fn converts_embed_to_container() {
        let data = json!({"content":"hi","username":"Bot","embeds":[{"title":"T","url":"https://a.b","description":"D","color":255,
            "thumbnail":{"url":"https://img/x.png"},"image":{"url":"https://img/y.png"},"footer":{"text":"F"}}]});
        let out = convert_message_to_components(&data);
        assert_eq!(out["flags"], MESSAGE_FLAG_IS_COMPONENTS_V2);
        assert_eq!(out["username"], "Bot");
        assert!(out.get("embeds").is_none());
        let c = &out["components"];
        assert_eq!(c[0]["type"], ct::TEXT_DISPLAY);
        assert_eq!(c[1]["type"], ct::CONTAINER);
        assert_eq!(c[1]["accent_color"], 255);
        assert_eq!(c[1]["components"][0]["type"], ct::SECTION);
        assert_eq!(c[1]["components"][0]["components"][0]["content"], "### [T](https://a.b)");
        assert_eq!(c[1]["components"][1]["type"], ct::MEDIA_GALLERY);
        assert_eq!(c[1]["components"][2]["content"], "-# F");
    }

    #[test]
    fn payload_for_new_message() {
        let msg = json!({"_id":"x","thread_id":"111111111111111111","data":{"content":" hello ","username":"Name","embeds":[{"_key":"k","title":"T","color":null}],
            "components":[{"type":1,"_key":"r","components":[{"type":2,"style":5,"label":"L","url":"https://a.b"}]}],
            "flags":4100, "_files":[{"path":"/tmp/a.png","filename":"a.png","content_type":"image/png","spoiler":true}]}});
        let p = build_payload(&msg, false, None);
        assert_eq!(p.body["content"], "hello");
        assert_eq!(p.body["username"], "Name");
        assert!(p.body["embeds"][0].get("_key").is_none());
        assert!(p.body["embeds"][0].get("color").is_none());
        assert!(p.body["components"][0].get("_key").is_none());
        assert_eq!(p.body["flags"], 4100);
        assert_eq!(p.with_components, Some(true));
        assert_eq!(p.thread_id.as_deref(), Some("111111111111111111"));
        assert_eq!(p.files[0].filename, "SPOILER_a.png");
        assert_eq!(p.body["attachments"][0]["id"], 0);
        assert!(p.edit_message_id.is_none());
    }

    #[test]
    fn payload_for_forum_post_and_edit() {
        let msg = json!({"thread_id":"111111111111111111","data":{"content":"x","thread_name":"Post"}});
        let p = build_payload(&msg, true, None);
        assert_eq!(p.body["thread_name"], "Post");
        assert!(p.thread_id.is_none());

        let msg = json!({"reference":"https://discord.com/channels/1/2/333","data":{"content":"x","username":"ignored","thread_name":"ignored"}});
        let p = build_payload(&msg, true, None);
        assert_eq!(p.edit_message_id.as_deref(), Some("333"));
        assert!(p.body.get("username").is_none());
        assert!(p.body.get("thread_name").is_none());
        assert_eq!(p.body["embeds"], json!([]));
    }

    #[test]
    fn restore_from_api() {
        let api = json!({"id":"1","content":"c","flags":32768,"author":{"id":"222222222222222222","username":"Hook","avatar":"abc"},
            "embeds":[{"type":"rich","title":"t","image":{"url":"u","proxy_url":"p","width":1}}],
            "components":[{"type":10,"id":1,"content":"x"}]});
        let d = message_from_api(&api);
        assert_eq!(d["username"], "Hook");
        assert_eq!(d["embeds"][0]["image"], json!({"url":"u"}));
        assert!(d["embeds"][0].get("type").is_none());
        assert_eq!(d["flags"], 32768);
    }
}
