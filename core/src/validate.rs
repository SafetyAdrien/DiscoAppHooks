//! Checks a document against Discord's API limits so problems are shown in
//! the editor *before* Discord rejects the request.

use crate::util::{
    button_style as bs, char_len, component_type as ct, get_arr, get_str, get_u64, is_valid_link_url,
    is_valid_media_url, MESSAGE_FLAG_IS_COMPONENTS_V2,
};
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Severity {
    Error,
    Warning,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Issue {
    /// JSON Pointer of the offending value (or of its closest container).
    pub path: String,
    pub severity: Severity,
    pub message: String,
}

pub mod limits {
    pub const MESSAGES: usize = 10;
    pub const CONTENT: usize = 2000;
    pub const USERNAME: usize = 80;
    pub const THREAD_NAME: usize = 100;
    pub const EMBEDS: usize = 10;
    pub const EMBED_TITLE: usize = 256;
    pub const EMBED_DESCRIPTION: usize = 4096;
    pub const EMBED_FIELDS: usize = 25;
    pub const FIELD_NAME: usize = 256;
    pub const FIELD_VALUE: usize = 1024;
    pub const FOOTER_TEXT: usize = 2048;
    pub const AUTHOR_NAME: usize = 256;
    pub const EMBED_TOTAL: usize = 6000;
    pub const V1_ROWS: usize = 5;
    pub const ROW_WIDTH: usize = 5;
    pub const BUTTON_LABEL: usize = 80;
    pub const CUSTOM_ID: usize = 100;
    pub const SELECT_OPTIONS: usize = 25;
    pub const SELECT_PLACEHOLDER: usize = 150;
    pub const OPTION_TEXT: usize = 100;
    pub const GALLERY_ITEMS: usize = 10;
    pub const SECTION_TEXTS: usize = 3;
    pub const V2_TOTAL_COMPONENTS: usize = 40;
    pub const V2_TOTAL_TEXT: usize = 4000;
    pub const MEDIA_DESCRIPTION: usize = 1024;
    pub const ATTACHMENTS: usize = 10;
    pub const POLL_QUESTION: usize = 300;
    pub const POLL_ANSWERS: usize = 10;
    pub const POLL_ANSWER: usize = 55;
    /// Poll duration in hours (Discord: up to 32 days)
    pub const POLL_MAX_HOURS: u64 = 768;
    pub const MODAL_TITLE: usize = 45;
    pub const MODAL_COMPONENTS: usize = 5;
    pub const MODAL_LABEL: usize = 45;
    pub const MODAL_DESCRIPTION: usize = 100;
    pub const TEXT_INPUT_MAX: u64 = 4000;
}
use limits as L;

struct Ctx<'a> {
    issues: &'a mut Vec<Issue>,
    application_owned: bool,
}

impl Ctx<'_> {
    fn err(&mut self, path: impl Into<String>, msg: impl Into<String>) {
        self.issues.push(Issue { path: path.into(), severity: Severity::Error, message: msg.into() });
    }
    fn warn(&mut self, path: impl Into<String>, msg: impl Into<String>) {
        self.issues.push(Issue { path: path.into(), severity: Severity::Warning, message: msg.into() });
    }
    fn max_len(&mut self, path: String, value: Option<&str>, max: usize, label: &str) -> usize {
        let n = value.map(char_len).unwrap_or(0);
        if n > max {
            self.err(path, format!("{label} : {n}/{max} caractères"));
        }
        n
    }
}

pub fn is_components_v2(data: &Value) -> bool {
    get_u64(data, "flags").unwrap_or(0) & MESSAGE_FLAG_IS_COMPONENTS_V2 != 0
}

/// `application_owned`: whether all selected targets are webhooks created by
/// an application (only those can send interactive components).
pub fn validate_document(doc: &Value, application_owned: bool) -> Vec<Issue> {
    let mut issues = vec![];
    let mut cx = Ctx { issues: &mut issues, application_owned };
    let messages = get_arr(doc, "messages");
    if messages.len() > L::MESSAGES {
        cx.err("/messages", format!("Maximum {} messages", L::MESSAGES));
    }
    for (i, m) in messages.iter().enumerate() {
        validate_message(&mut cx, &format!("/messages/{i}"), m);
    }
    issues
}

fn validate_message(cx: &mut Ctx, base: &str, msg: &Value) {
    let data = &msg["data"];
    let d = format!("{base}/data");
    let v2 = is_components_v2(data);

    if let Some(r) = get_str(msg, "reference") {
        if crate::webhook::parse_message_ref(r).is_none() {
            cx.err(format!("{base}/reference"), "Lien de message invalide");
        }
    }
    if let Some(t) = get_str(msg, "thread_id") {
        if !crate::util::is_snowflake(t) {
            cx.err(format!("{base}/thread_id"), "ID de fil invalide");
        }
    }

    let username = get_str(data, "username");
    cx.max_len(format!("{d}/username"), username, L::USERNAME, "Nom d'utilisateur");
    if let Some(name) = username {
        let lower = name.to_lowercase();
        if lower.contains("discord") || lower.contains("clyde") {
            cx.err(format!("{d}/username"), "Le nom ne peut pas contenir « discord » ni « clyde »");
        }
    }
    if let Some(url) = get_str(data, "avatar_url") {
        if !is_valid_media_url(url, false) {
            cx.err(format!("{d}/avatar_url"), "URL d'avatar invalide");
        }
    }
    if let Some(tn) = get_str(data, "thread_name") {
        cx.max_len(format!("{d}/thread_name"), Some(tn), L::THREAD_NAME, "Titre du post");
        if msg.get("reference").is_some() {
            cx.warn(format!("{d}/thread_name"), "Le titre du post est ignoré lors d'une modification");
        }
    }

    let tags = get_arr(data, "applied_tags").len();
    if tags > 5 {
        cx.err(format!("{d}/applied_tags"), "Maximum 5 tags par post");
    }
    if let Some(t) = data.get("_thread") {
        let tp = format!("{d}/_thread/name");
        let name = get_str(t, "name").unwrap_or("");
        if name.trim().is_empty() {
            cx.err(tp.clone(), "Donne un nom au fil");
        }
        cx.max_len(tp.clone(), Some(name), L::THREAD_NAME, "Nom du fil");
        if msg.get("reference").is_some() {
            cx.warn(tp, "Le fil n'est créé que pour un nouveau message, pas lors d'une modification");
        } else if get_str(data, "thread_name").is_some_and(|n| !n.trim().is_empty()) {
            cx.warn(tp, "Un post de forum est déjà un fil : ce fil ne sera pas créé");
        } else if msg.get("thread_id").is_some() {
            cx.warn(tp, "Impossible de créer un fil depuis un message qui est déjà dans un fil");
        }
    }

    let files = get_arr(data, "_files").len() + get_arr(data, "attachments").len();
    if files > L::ATTACHMENTS {
        cx.err(format!("{d}/_files"), format!("Maximum {} fichiers", L::ATTACHMENTS));
    }

    let content = get_str(data, "content").filter(|s| !s.trim().is_empty());
    let embeds = get_arr(data, "embeds");
    let components = get_arr(data, "components");
    let poll = data.get("poll").filter(|p| p.is_object());
    if let Some(poll) = poll {
        validate_poll(cx, &format!("{d}/poll"), poll);
        if v2 {
            cx.err(format!("{d}/poll"), "Un sondage n'est pas compatible avec Components V2");
        }
        if msg.get("reference").is_some() {
            cx.err(format!("{d}/poll"), "Un sondage ne peut pas être ajouté à un message existant (Discord ne permet pas de le modifier)");
        }
    }

    if v2 {
        if content.is_some() {
            cx.err(format!("{d}/content"), "Un message à composants (V2) ne peut pas avoir de contenu classique");
        }
        if !embeds.is_empty() {
            cx.err(format!("{d}/embeds"), "Un message à composants (V2) ne peut pas avoir d'embeds");
        }
        if components.is_empty() && files == 0 {
            cx.err(format!("{d}/components"), "Le message est vide : ajoute au moins un composant");
        }
        let mut total = 0usize;
        let mut text = 0usize;
        for (i, c) in components.iter().enumerate() {
            validate_component(cx, &format!("{d}/components/{i}"), c, true, None, &mut total, &mut text);
        }
        if total > L::V2_TOTAL_COMPONENTS {
            cx.err(format!("{d}/components"), format!("{total}/{} composants au total", L::V2_TOTAL_COMPONENTS));
        }
        if text > L::V2_TOTAL_TEXT {
            cx.err(format!("{d}/components"), format!("Texte total : {text}/{} caractères", L::V2_TOTAL_TEXT));
        }
    } else {
        cx.max_len(format!("{d}/content"), content, L::CONTENT, "Contenu");
        if content.is_none() && embeds.is_empty() && components.is_empty() && files == 0 && poll.is_none() {
            cx.err(format!("{d}/content"), "Le message est vide");
        }
        if embeds.len() > L::EMBEDS {
            cx.err(format!("{d}/embeds"), format!("Maximum {} embeds", L::EMBEDS));
        }
        let mut total = 0;
        for (i, e) in embeds.iter().enumerate() {
            total += validate_embed(cx, &format!("{d}/embeds/{i}"), e);
        }
        if total > L::EMBED_TOTAL {
            cx.err(format!("{d}/embeds"), format!("Total des embeds : {total}/{} caractères", L::EMBED_TOTAL));
        }
        if components.len() > L::V1_ROWS {
            cx.err(format!("{d}/components"), format!("Maximum {} rangées d'actions", L::V1_ROWS));
        }
        let (mut t, mut x) = (0, 0);
        for (i, c) in components.iter().enumerate() {
            let p = format!("{d}/components/{i}");
            if get_u64(c, "type") != Some(ct::ACTION_ROW) {
                cx.err(&p, "Sans Components V2, seules les rangées d'actions sont permises");
                continue;
            }
            validate_component(cx, &p, c, false, None, &mut t, &mut x);
        }
    }
}

fn validate_poll(cx: &mut Ctx, p: &str, poll: &Value) {
    let question = poll.get("question").and_then(|q| get_str(q, "text")).unwrap_or("");
    if question.trim().is_empty() {
        cx.err(format!("{p}/question/text"), "Le sondage a besoin d'une question");
    }
    cx.max_len(format!("{p}/question/text"), Some(question), L::POLL_QUESTION, "Question");
    let answers = get_arr(poll, "answers");
    if answers.is_empty() {
        cx.err(format!("{p}/answers"), "Ajoute au moins une réponse");
    }
    if answers.len() > L::POLL_ANSWERS {
        cx.err(format!("{p}/answers"), format!("Maximum {} réponses", L::POLL_ANSWERS));
    }
    for (i, a) in answers.iter().enumerate() {
        let path = format!("{p}/answers/{i}/poll_media/text");
        let text = a.get("poll_media").and_then(|m| get_str(m, "text")).unwrap_or("");
        if text.trim().is_empty() {
            cx.err(&path, "Réponse vide");
        }
        cx.max_len(path, Some(text), L::POLL_ANSWER, "Réponse");
    }
    let hours = get_u64(poll, "duration").unwrap_or(24);
    if hours == 0 || hours > L::POLL_MAX_HOURS {
        cx.err(format!("{p}/duration"), "Durée : de 1 heure à 32 jours");
    }
}

/// Modal shown by a bot when the button is clicked (`_modal`, editor-only).
fn validate_modal(cx: &mut Ctx, p: &str, m: &Value) {
    let title = get_str(m, "title").unwrap_or("");
    if title.trim().is_empty() {
        cx.err(format!("{p}/title"), "Le modal a besoin d'un titre");
    }
    cx.max_len(format!("{p}/title"), Some(title), L::MODAL_TITLE, "Titre du modal");
    let items = get_arr(m, "components");
    if items.is_empty() || items.len() > L::MODAL_COMPONENTS {
        cx.err(format!("{p}/components"), format!("Un modal contient de 1 à {} éléments", L::MODAL_COMPONENTS));
    }
    for (i, it) in items.iter().enumerate() {
        let ip = format!("{p}/components/{i}");
        match get_u64(it, "type") {
            Some(ct::TEXT_DISPLAY) => {
                if get_str(it, "content").map(|c| c.trim().is_empty()).unwrap_or(true) {
                    cx.err(format!("{ip}/content"), "Texte vide");
                }
            }
            Some(18) => {
                let label = get_str(it, "label").unwrap_or("");
                if label.trim().is_empty() {
                    cx.err(format!("{ip}/label"), "Libellé requis");
                }
                cx.max_len(format!("{ip}/label"), Some(label), L::MODAL_LABEL, "Libellé");
                cx.max_len(format!("{ip}/description"), get_str(it, "description"), L::MODAL_DESCRIPTION, "Description");
                let inner = it.get("component").cloned().unwrap_or(Value::Null);
                if get_u64(&inner, "type") == Some(4) {
                    let (min, max) = (get_u64(&inner, "min_length"), get_u64(&inner, "max_length"));
                    if max.map(|m| m == 0 || m > L::TEXT_INPUT_MAX).unwrap_or(false) || min.map(|m| m > L::TEXT_INPUT_MAX).unwrap_or(false) {
                        cx.err(format!("{ip}/component/max_length"), "Longueur : de 0 à 4000 caractères");
                    }
                    if let (Some(a), Some(b)) = (min, max) {
                        if a > b {
                            cx.err(format!("{ip}/component/min_length"), "Le minimum dépasse le maximum");
                        }
                    }
                } else if get_u64(&inner, "type") == Some(ct::STRING_SELECT) {
                    if get_arr(&inner, "options").is_empty() {
                        cx.err(format!("{ip}/component/options"), "Ajoute au moins une option");
                    }
                }
            }
            _ => cx.err(&ip, "Élément de modal inconnu"),
        }
    }
}

fn validate_embed(cx: &mut Ctx, p: &str, e: &Value) -> usize {
    let mut total = 0;
    total += cx.max_len(format!("{p}/title"), get_str(e, "title"), L::EMBED_TITLE, "Titre");
    total += cx.max_len(format!("{p}/description"), get_str(e, "description"), L::EMBED_DESCRIPTION, "Description");
    if let Some(author) = e.get("author") {
        let name = get_str(author, "name");
        if name.map(str::is_empty).unwrap_or(true) {
            cx.err(format!("{p}/author/name"), "L'auteur doit avoir un nom");
        }
        total += cx.max_len(format!("{p}/author/name"), name, L::AUTHOR_NAME, "Nom de l'auteur");
        check_url(cx, &format!("{p}/author/url"), get_str(author, "url"), false, true);
        check_url(cx, &format!("{p}/author/icon_url"), get_str(author, "icon_url"), true, false);
    }
    if let Some(footer) = e.get("footer") {
        let text = get_str(footer, "text");
        if text.map(str::is_empty).unwrap_or(true) {
            cx.err(format!("{p}/footer/text"), "Le pied de page doit avoir un texte");
        }
        total += cx.max_len(format!("{p}/footer/text"), text, L::FOOTER_TEXT, "Pied de page");
        check_url(cx, &format!("{p}/footer/icon_url"), get_str(footer, "icon_url"), true, false);
    }
    check_url(cx, &format!("{p}/url"), get_str(e, "url"), false, true);
    for key in ["image", "thumbnail"] {
        if let Some(m) = e.get(key) {
            match get_str(m, "url") {
                Some(u) => check_url(cx, &format!("{p}/{key}/url"), Some(u), true, false),
                None => cx.err(format!("{p}/{key}/url"), "URL requise"),
            }
        }
    }
    if let Some(c) = e.get("color") {
        if !c.is_null() && c.as_u64().map(|c| c > 0xFF_FF_FF).unwrap_or(true) {
            cx.err(format!("{p}/color"), "Couleur invalide");
        }
    }
    if let Some(ts) = get_str(e, "timestamp") {
        if !looks_like_iso8601(ts) {
            cx.err(format!("{p}/timestamp"), "Horodatage invalide (ISO 8601 attendu)");
        }
    }
    let fields = get_arr(e, "fields");
    if fields.len() > L::EMBED_FIELDS {
        cx.err(format!("{p}/fields"), format!("Maximum {} champs", L::EMBED_FIELDS));
    }
    for (i, f) in fields.iter().enumerate() {
        let fp = format!("{p}/fields/{i}");
        let name = get_str(f, "name").unwrap_or("");
        let value = get_str(f, "value").unwrap_or("");
        if name.trim().is_empty() {
            cx.err(format!("{fp}/name"), "Le nom du champ est requis");
        }
        if value.trim().is_empty() {
            cx.err(format!("{fp}/value"), "La valeur du champ est requise");
        }
        total += cx.max_len(format!("{fp}/name"), Some(name), L::FIELD_NAME, "Nom du champ");
        total += cx.max_len(format!("{fp}/value"), Some(value), L::FIELD_VALUE, "Valeur du champ");
    }
    let has_anything = ["title", "description", "author", "footer", "image", "thumbnail", "url"]
        .iter()
        .any(|k| e.get(*k).is_some())
        || !fields.is_empty();
    if !has_anything {
        cx.err(p.to_string(), "Embed vide : ajoute au moins un titre, une description, un champ ou une image");
    }
    total
}

fn looks_like_iso8601(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() >= 10 && b[4] == b'-' && b[7] == b'-' && b[..4].iter().all(u8::is_ascii_digit)
}

fn check_url(cx: &mut Ctx, path: &str, url: Option<&str>, media: bool, link: bool) {
    let Some(u) = url else { return };
    let ok = if link { is_valid_link_url(u) } else { is_valid_media_url(u, media) };
    if !ok {
        cx.err(path, "URL invalide (http:// ou https:// attendu)");
    }
}

#[allow(clippy::too_many_arguments)]
fn validate_component(
    cx: &mut Ctx,
    p: &str,
    c: &Value,
    v2: bool,
    parent: Option<u64>,
    total: &mut usize,
    text: &mut usize,
) {
    *total += 1;
    let Some(t) = get_u64(c, "type") else {
        cx.err(p, "Composant sans type");
        return;
    };
    match t {
        ct::ACTION_ROW => {
            let children = get_arr(c, "components");
            if children.is_empty() {
                cx.err(p, "Rangée d'actions vide");
            }
            let selects = children.iter().filter(|x| get_u64(x, "type").map(ct::is_select).unwrap_or(false)).count();
            if selects > 0 && children.len() > 1 {
                cx.err(p, "Un menu déroulant doit être seul dans sa rangée");
            }
            if children.len() > L::ROW_WIDTH {
                cx.err(p, format!("Maximum {} boutons par rangée", L::ROW_WIDTH));
            }
            for (i, child) in children.iter().enumerate() {
                validate_component(cx, &format!("{p}/components/{i}"), child, v2, Some(t), total, text);
            }
        }
        ct::BUTTON => validate_button(cx, p, c),
        t if ct::is_select(t) => validate_select(cx, p, c, t),
        ct::TEXT_DISPLAY => {
            let content = get_str(c, "content").unwrap_or("");
            if content.trim().is_empty() {
                cx.err(format!("{p}/content"), "Texte vide");
            }
            *text += char_len(content);
            if !v2 {
                cx.err(p, "Le texte nécessite Components V2");
            }
        }
        ct::SECTION | ct::SECTION_V2 => {
            if t == ct::SECTION_V2 {
                cx.warn(p, UNRELEASED);
            }
            let texts = get_arr(c, "components");
            if texts.is_empty() || texts.len() > L::SECTION_TEXTS {
                cx.err(p, format!("Une section contient de 1 à {} textes", L::SECTION_TEXTS));
            }
            for (i, child) in texts.iter().enumerate() {
                let cp = format!("{p}/components/{i}");
                if get_u64(child, "type") != Some(ct::TEXT_DISPLAY) {
                    cx.err(&cp, "Une section ne contient que des textes");
                }
                validate_component(cx, &cp, child, v2, Some(t), total, text);
            }
            if t == ct::SECTION {
                match c.get("accessory") {
                    Some(acc) => {
                        *total += 1;
                        validate_accessory(cx, &format!("{p}/accessory"), acc, true);
                    }
                    None => cx.err(format!("{p}/accessory"), "Une section doit avoir un accessoire (bouton ou miniature)"),
                }
            } else {
                // Section V2: an image in front of the text and/or an accessory after it
                let leading = c.get("leading_accessory").filter(|a| !a.is_null());
                let trailing = c.get("trailing_accessory").filter(|a| !a.is_null());
                if leading.is_none() && trailing.is_none() {
                    cx.err(p, "Une section doit avoir au moins un accessoire");
                }
                if let Some(acc) = leading {
                    *total += 1;
                    validate_accessory(cx, &format!("{p}/leading_accessory"), acc, false);
                }
                if let Some(acc) = trailing {
                    *total += 1;
                    validate_accessory(cx, &format!("{p}/trailing_accessory"), acc, true);
                }
            }
        }
        ct::THUMBNAIL => validate_thumbnail(cx, p, c),
        ct::COLLAPSIBLE => {
            cx.warn(p, UNRELEASED);
            if !v2 {
                cx.err(p, "Le repliable nécessite Components V2");
            }
            if matches!(parent, Some(ct::COLLAPSIBLE)) {
                cx.err(p, "Un repliable ne peut pas être imbriqué");
            }
            let items = get_arr(c, "items");
            if items.is_empty() {
                cx.err(p, "Un repliable contient au moins un groupe");
            }
            for (i, item) in items.iter().enumerate() {
                let ip = format!("{p}/items/{i}");
                if get_str(item, "label").map(str::trim).unwrap_or("").is_empty() {
                    cx.err(format!("{ip}/label"), "Titre du groupe requis");
                }
                let children = get_arr(item, "components");
                if children.is_empty() {
                    cx.err(&ip, "Groupe vide");
                }
                for (j, child) in children.iter().enumerate() {
                    let cp = format!("{ip}/components/{j}");
                    if !matches!(
                        get_u64(child, "type"),
                        Some(ct::ACTION_ROW | ct::TEXT_DISPLAY | ct::SECTION | ct::SECTION_V2 | ct::MEDIA_GALLERY | ct::SEPARATOR | ct::FILE)
                    ) {
                        cx.err(&cp, "Type non autorisé dans un repliable");
                    }
                    validate_component(cx, &cp, child, v2, Some(t), total, text);
                }
            }
        }
        ct::MEDIA_GALLERY => {
            let items = get_arr(c, "items");
            if items.is_empty() || items.len() > L::GALLERY_ITEMS {
                cx.err(p, format!("Une galerie contient de 1 à {} médias", L::GALLERY_ITEMS));
            }
            for (i, item) in items.iter().enumerate() {
                let ip = format!("{p}/items/{i}");
                validate_media(cx, &format!("{ip}/media"), item.get("media"), true);
                cx.max_len(format!("{ip}/description"), get_str(item, "description"), L::MEDIA_DESCRIPTION, "Description");
            }
        }
        ct::FILE => {
            let url = c.get("file").and_then(|f| get_str(f, "url"));
            if !url.map(|u| u.starts_with("attachment://")).unwrap_or(false) {
                cx.err(format!("{p}/file/url"), "Le composant fichier n'accepte que attachment://<nom du fichier>");
            }
        }
        ct::SEPARATOR => {
            if let Some(s) = get_u64(c, "spacing") {
                if !(1..=2).contains(&s) {
                    cx.err(format!("{p}/spacing"), "Espacement invalide");
                }
            }
        }
        ct::CONTAINER => {
            if parent.is_some() {
                cx.err(p, "Un conteneur ne peut pas être imbriqué");
            }
            let children = get_arr(c, "components");
            if children.is_empty() {
                cx.err(p, "Conteneur vide");
            }
            if let Some(color) = c.get("accent_color") {
                if !color.is_null() && color.as_u64().map(|c| c > 0xFF_FF_FF).unwrap_or(true) {
                    cx.err(format!("{p}/accent_color"), "Couleur invalide");
                }
            }
            for (i, child) in children.iter().enumerate() {
                let cp = format!("{p}/components/{i}");
                if !matches!(
                    get_u64(child, "type"),
                    Some(
                        ct::ACTION_ROW
                            | ct::TEXT_DISPLAY
                            | ct::SECTION
                            | ct::SECTION_V2
                            | ct::COLLAPSIBLE
                            | ct::MEDIA_GALLERY
                            | ct::SEPARATOR
                            | ct::FILE
                    )
                ) {
                    cx.err(&cp, "Type non autorisé dans un conteneur");
                }
                validate_component(cx, &cp, child, v2, Some(t), total, text);
            }
        }
        _ => cx.warn(p, format!("Type de composant inconnu ({t})")),
    }
}

fn validate_button(cx: &mut Ctx, p: &str, b: &Value) {
    if let Some(m) = b.get("_modal").filter(|m| m.is_object()) {
        validate_modal(cx, &format!("{p}/_modal"), m);
    }
    let style = get_u64(b, "style").unwrap_or(0);
    let label = get_str(b, "label");
    cx.max_len(format!("{p}/label"), label, L::BUTTON_LABEL, "Libellé");
    let has_emoji = b.get("emoji").map(|e| e.get("id").is_some() || e.get("name").is_some()).unwrap_or(false);
    match style {
        bs::LINK => {
            match get_str(b, "url") {
                Some(u) if is_valid_link_url(u) => {}
                Some(_) => cx.err(format!("{p}/url"), "URL du bouton invalide"),
                None => cx.err(format!("{p}/url"), "Un bouton lien doit avoir une URL"),
            }
            if label.map(str::is_empty).unwrap_or(true) && !has_emoji {
                cx.err(format!("{p}/label"), "Un bouton doit avoir un libellé ou un emoji");
            }
        }
        bs::PREMIUM => {
            if get_str(b, "sku_id").is_none() {
                cx.err(format!("{p}/sku_id"), "Un bouton premium nécessite un SKU");
            }
            interactive_warning(cx, p);
        }
        bs::PRIMARY | bs::SECONDARY | bs::SUCCESS | bs::DANGER => {
            if label.map(str::is_empty).unwrap_or(true) && !has_emoji {
                cx.err(format!("{p}/label"), "Un bouton doit avoir un libellé ou un emoji");
            }
            custom_id(cx, p, b);
            interactive_warning(cx, p);
        }
        _ => cx.err(format!("{p}/style"), "Style de bouton invalide"),
    }
}

fn custom_id(cx: &mut Ctx, p: &str, c: &Value) {
    match get_str(c, "custom_id") {
        Some(id) if !id.is_empty() => {
            cx.max_len(format!("{p}/custom_id"), Some(id), L::CUSTOM_ID, "Custom ID");
        }
        _ => cx.err(format!("{p}/custom_id"), "Custom ID requis"),
    }
}

fn interactive_warning(cx: &mut Ctx, p: &str) {
    if !cx.application_owned {
        cx.warn(
            p,
            "Composant interactif : seul un webhook créé par une application (bot) peut l'envoyer, et ton bot doit gérer l'interaction",
        );
    }
}

fn validate_select(cx: &mut Ctx, p: &str, s: &Value, t: u64) {
    custom_id(cx, p, s);
    cx.max_len(format!("{p}/placeholder"), get_str(s, "placeholder"), L::SELECT_PLACEHOLDER, "Texte indicatif");
    let min = get_u64(s, "min_values").unwrap_or(1);
    let max = get_u64(s, "max_values").unwrap_or(1);
    if min > 25 || max == 0 || max > 25 || min > max {
        cx.err(format!("{p}/min_values"), "Valeurs min/max invalides (0–25, min ≤ max)");
    }
    if t == ct::STRING_SELECT {
        let options = get_arr(s, "options");
        if options.is_empty() || options.len() > L::SELECT_OPTIONS {
            cx.err(format!("{p}/options"), format!("Un menu contient de 1 à {} options", L::SELECT_OPTIONS));
        }
        if (max as usize) > options.len().max(1) {
            cx.err(format!("{p}/max_values"), "max_values dépasse le nombre d'options");
        }
        let mut seen = std::collections::HashSet::new();
        for (i, o) in options.iter().enumerate() {
            let op = format!("{p}/options/{i}");
            let label = get_str(o, "label").unwrap_or("");
            let value = get_str(o, "value").unwrap_or("");
            if label.is_empty() {
                cx.err(format!("{op}/label"), "Libellé requis");
            }
            if value.is_empty() {
                cx.err(format!("{op}/value"), "Valeur requise");
            } else if !seen.insert(value) {
                cx.err(format!("{op}/value"), "Valeur en double");
            }
            cx.max_len(format!("{op}/label"), Some(label), L::OPTION_TEXT, "Libellé");
            cx.max_len(format!("{op}/value"), Some(value), L::OPTION_TEXT, "Valeur");
            cx.max_len(format!("{op}/description"), get_str(o, "description"), L::OPTION_TEXT, "Description");
        }
    }
    interactive_warning(cx, p);
}

/// Warning on the components of Développeur › Expériences.
const UNRELEASED: &str = "Expérience : Discord n'a pas encore sorti cette fonctionnalité et peut refuser le message";

/// Accessory of a section: a thumbnail, or (after the text only) a button.
fn validate_accessory(cx: &mut Ctx, p: &str, acc: &Value, allow_button: bool) {
    match get_u64(acc, "type") {
        Some(ct::BUTTON) if allow_button => validate_button(cx, p, acc),
        Some(ct::THUMBNAIL) => validate_thumbnail(cx, p, acc),
        _ if allow_button => cx.err(p, "Accessoire invalide (bouton ou miniature)"),
        _ => cx.err(p, "Accessoire invalide (miniature)"),
    }
}

/// Thumbnail sizes: 0 large responsive, 1 large, 2 medium responsive, 3 medium, 4 small.
pub const THUMBNAIL_SIZES: std::ops::RangeInclusive<u64> = 0..=4;

fn validate_thumbnail(cx: &mut Ctx, p: &str, t: &Value) {
    validate_media(cx, &format!("{p}/media"), t.get("media"), true);
    cx.max_len(format!("{p}/description"), get_str(t, "description"), L::MEDIA_DESCRIPTION, "Description");
    if let Some(size) = t.get("size").filter(|s| !s.is_null()) {
        cx.warn(format!("{p}/size"), UNRELEASED);
        if !size.as_u64().is_some_and(|s| THUMBNAIL_SIZES.contains(&s)) {
            cx.err(format!("{p}/size"), "Taille de miniature invalide");
        }
    }
}

fn validate_media(cx: &mut Ctx, p: &str, media: Option<&Value>, allow_attachment: bool) {
    match media.and_then(|m| get_str(m, "url")) {
        Some(u) if is_valid_media_url(u, allow_attachment) => {}
        Some(_) => cx.err(format!("{p}/url"), "URL du média invalide"),
        None => cx.err(format!("{p}/url"), "URL du média requise"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn issues(doc: Value) -> Vec<Issue> {
        validate_document(&doc, false)
    }

    #[test]
    fn polls_count_as_content_and_are_checked() {
        let ok = issues(json!({"messages":[{"data":{"poll":{"question":{"text":"Q ?"},"answers":[{"poll_media":{"text":"A"}}],"duration":24}}}]}));
        assert!(ok.iter().all(|i| i.severity != Severity::Error), "{ok:?}");
        let bad = issues(json!({"messages":[{"data":{"poll":{"question":{"text":""},"answers":[{"poll_media":{"text":""}}],"duration":999}}}]}));
        let paths: Vec<_> = bad.iter().map(|i| i.path.as_str()).collect();
        assert!(paths.contains(&"/messages/0/data/poll/question/text"));
        assert!(paths.contains(&"/messages/0/data/poll/answers/0/poll_media/text"));
        assert!(paths.contains(&"/messages/0/data/poll/duration"));
    }

    #[test]
    fn checks_button_modals() {
        let doc = json!({"messages":[{"data":{"components":[{"type":1,"components":[{"type":2,"style":1,"label":"Go","custom_id":"go",
            "_modal":{"title":"","components":[{"type":18,"label":"Nom","component":{"type":4,"custom_id":"n","style":1,"min_length":10,"max_length":5}}]}}]}]}}]});
        let paths: Vec<_> = issues(doc).into_iter().map(|i| i.path).collect();
        let base = "/messages/0/data/components/0/components/0/_modal";
        assert!(paths.contains(&format!("{base}/title")));
        assert!(paths.contains(&format!("{base}/components/0/component/min_length")));
    }

    #[test]
    fn empty_message_is_an_error() {
        let i = issues(json!({"messages":[{"data":{}}]}));
        assert!(i.iter().any(|i| i.severity == Severity::Error && i.path == "/messages/0/data/content"));
    }

    #[test]
    fn embed_limits() {
        let long = "x".repeat(300);
        let i = issues(json!({"messages":[{"data":{"embeds":[{"title":long,"fields":[{"name":"","value":"v"}]}]}}]}));
        assert!(i.iter().any(|i| i.path == "/messages/0/data/embeds/0/title"));
        assert!(i.iter().any(|i| i.path == "/messages/0/data/embeds/0/fields/0/name"));
    }

    #[test]
    fn v2_rules() {
        let doc = json!({"messages":[{"data":{"flags":32768,"content":"no","components":[
            {"type":17,"components":[{"type":10,"content":"hello"},{"type":17,"components":[]}]},
            {"type":12,"items":[]}
        ]}}]});
        let i = issues(doc);
        assert!(i.iter().any(|i| i.path == "/messages/0/data/content"));
        assert!(i.iter().any(|i| i.message.contains("imbriqué")));
        assert!(i.iter().any(|i| i.path == "/messages/0/data/components/1"));
    }

    #[test]
    fn section_v2_thumbnail_sizes_and_collapsibles() {
        let thumb = |size: u64| json!({"type":11,"media":{"url":"https://x/a.png"},"size":size});
        let link = json!({"type":2,"style":5,"label":"Voir","url":"https://x"});
        let ok = json!({"messages":[{"data":{"flags":32768,"components":[
            {"type":29,"components":[{"type":10,"content":"t"}],"leading_accessory":thumb(4),"trailing_accessory":link},
            {"type":9,"components":[{"type":10,"content":"t"}],"accessory":thumb(2)},
            {"type":17,"components":[{"type":24,"items":[
                {"label":"Groupe","description":"d","expanded":true,"components":[{"type":10,"content":"dedans"}]}
            ]}]}
        ]}}]});
        let i = issues(ok);
        assert!(i.iter().all(|i| i.severity != Severity::Error), "{i:?}");

        let bad = json!({"messages":[{"data":{"flags":32768,"components":[
            {"type":29,"components":[{"type":10,"content":"t"}],"leading_accessory":link},
            {"type":29,"components":[{"type":10,"content":"t"}]},
            {"type":9,"components":[{"type":10,"content":"t"}],"accessory":thumb(7)},
            {"type":24,"items":[{"label":"","components":[{"type":17,"components":[{"type":10,"content":"x"}]}]}]}
        ]}}]});
        let paths: Vec<_> = issues(bad).into_iter().filter(|i| i.severity == Severity::Error).map(|i| i.path).collect();
        let c = "/messages/0/data/components";
        for p in [
            format!("{c}/0/leading_accessory"), // no button in front of the text
            format!("{c}/1"),                   // no accessory at all
            format!("{c}/2/accessory/size"),
            format!("{c}/3/items/0/label"),
            format!("{c}/3/items/0/components/0"), // no container in a collapsible
        ] {
            assert!(paths.contains(&p), "{p} missing in {paths:?}");
        }
    }

    #[test]
    fn link_button_ok_interactive_warns() {
        let doc = json!({"messages":[{"data":{"content":"x","components":[{"type":1,"components":[
            {"type":2,"style":5,"label":"Site","url":"https://example.com"},
            {"type":2,"style":1,"label":"Go","custom_id":"go"}
        ]}]}}]});
        let i = issues(doc.clone());
        assert!(i.iter().all(|i| i.severity == Severity::Warning));
        assert_eq!(i.len(), 1);
        assert!(validate_document(&doc, true).is_empty());
    }

    #[test]
    fn valid_message_has_no_issues() {
        let doc = json!({"messages":[{"data":{"content":"Hello","embeds":[{"title":"T","color":5793266,"footer":{"text":"f"},"timestamp":"2026-01-01T00:00:00.000Z"}]}}]});
        assert!(issues(doc).is_empty());
    }
}
