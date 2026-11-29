//! Optional bot connection.
//!
//! A webhook token only gives access to its own messages: Discord does not
//! expose a server's channels, roles or members to webhooks. With the user's
//! own bot token (stored locally) the app can list them, move a webhook to
//! another channel and know the server's upload limit.

use crate::error::{CoreError, Result};
use crate::util::{get_arr, get_str, get_u64};
use crate::webhook::{request_auth, Body, API};
use serde_json::{json, Value};

#[derive(Debug, Clone, uniffi::Record)]
pub struct BotUser {
    pub id: String,
    /// Display name (global name, else username)
    pub name: String,
    pub avatar_url: String,
    /// Unique username (handle)
    pub username: String,
    pub banner_url: Option<String>,
    /// Profile colour (RGB) used when there is no banner
    pub accent_color: Option<u32>,
    /// "About me": the application's description
    pub bio: Option<String>,
    /// Account creation (from the id), in ms since 1970
    pub created_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuildChannel {
    pub id: String,
    pub name: String,
    /// Discord channel type (0 text, 2 voice, 4 category, 5 announcement,
    /// 13 stage, 15 forum, 16 media)
    pub kind: u32,
    pub parent_id: Option<String>,
    pub position: i64,
    /// Whether a webhook can live in this channel
    pub webhook_capable: bool,
    /// Age-restricted channel
    pub nsfw: bool,
    /// Hidden from @everyone (private channel)
    pub private: bool,
    /// Tags a post can carry (forum / media channels)
    pub tags: Vec<ForumTag>,
}

/// A tag of a forum / media channel (`available_tags`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ForumTag {
    pub id: String,
    pub name: String,
    /// Server emoji, or a unicode emoji in `emoji_name`
    pub emoji_id: Option<String>,
    pub emoji_name: Option<String>,
    /// Only moderators (Manage Threads) can apply it
    pub moderated: bool,
}

/// A server the bot is a member of.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BotGuild {
    pub id: String,
    pub name: String,
    pub icon_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuildRole {
    pub id: String,
    pub name: String,
    /// RGB, 0 = no colour
    pub color: u32,
    pub position: i64,
    pub managed: bool,
    pub mentionable: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuildMember {
    pub id: String,
    pub display_name: String,
    pub username: String,
    pub avatar_url: String,
    pub bot: bool,
    /// Colour of the highest coloured role, 0 if none
    pub color: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuildEmoji {
    pub id: String,
    pub name: String,
    pub animated: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GuildData {
    pub id: String,
    pub name: String,
    pub icon_url: Option<String>,
    pub premium_tier: u8,
    /// Maximum upload size per file, in bytes
    pub max_file_size: u64,
    pub channels: Vec<GuildChannel>,
    pub roles: Vec<GuildRole>,
    pub members: Vec<GuildMember>,
    /// Why members could not be listed (privileged intent disabled…)
    pub members_error: Option<String>,
    pub emojis: Vec<GuildEmoji>,
}

pub const MAX_FILE_DEFAULT: u64 = 20 * 1024 * 1024;
pub const MAX_FILE_TIER_2: u64 = 50 * 1024 * 1024;
pub const MAX_FILE_TIER_3: u64 = 100 * 1024 * 1024;

pub fn max_file_size(premium_tier: u8) -> u64 {
    match premium_tier {
        3 => MAX_FILE_TIER_3,
        2 => MAX_FILE_TIER_2,
        _ => MAX_FILE_DEFAULT,
    }
}

fn auth(token: &str) -> String {
    format!("Bot {}", token.trim().trim_start_matches("Bot ").trim())
}

fn get(token: &str, path: &str) -> Result<Value> {
    request_auth("GET", &format!("{API}{path}"), Body::None, Some(&auth(token)))
}

fn user_avatar(id: &str, hash: Option<&str>) -> String {
    match hash {
        Some(h) => format!("https://cdn.discordapp.com/avatars/{id}/{h}.{}?size=64", if h.starts_with("a_") { "gif" } else { "png" }),
        None => {
            let index = id.parse::<u64>().map(|v| (v >> 22) % 6).unwrap_or(0);
            format!("https://cdn.discordapp.com/embed/avatars/{index}.png")
        }
    }
}

pub fn fetch_bot_user(token: &str) -> Result<BotUser> {
    let me = get(token, "/users/@me").map_err(|e| match e {
        CoreError::Discord(m) if m.contains("401") || m.contains("Unauthorized") => {
            CoreError::Discord("Token de bot invalide".into())
        }
        other => other,
    })?;
    let id = get_str(&me, "id").ok_or_else(|| CoreError::Discord("Réponse inattendue".into()))?;
    if !me.get("bot").and_then(Value::as_bool).unwrap_or(false) {
        return Err(CoreError::Invalid("Ce token n'est pas celui d'un bot".into()));
    }
    // "About me" of a bot = its application's description (optional)
    let bio = get(token, "/applications/@me").ok().and_then(|a| get_str(&a, "description").map(String::from)).filter(|s| !s.trim().is_empty());
    let banner_url = get_str(&me, "banner")
        .map(|h| format!("https://cdn.discordapp.com/banners/{id}/{h}.{}?size=600", if h.starts_with("a_") { "gif" } else { "png" }));
    Ok(BotUser {
        id: id.into(),
        name: get_str(&me, "global_name").or(get_str(&me, "username")).unwrap_or("Bot").into(),
        avatar_url: user_avatar(id, get_str(&me, "avatar")),
        username: get_str(&me, "username").unwrap_or("bot").into(),
        banner_url,
        accent_color: get_u64(&me, "accent_color").map(|c| c as u32),
        bio,
        created_ms: id.parse::<u64>().map(|v| ((v >> 22) + 1_420_070_400_000) as i64).unwrap_or(0),
    })
}

/// Changes the bot's own profile. Images are data URIs.
/// Discord limits username changes (about twice an hour).
pub fn update_profile(
    token: &str,
    username: Option<&str>,
    avatar: Option<&str>,
    banner: Option<&str>,
    bio: Option<&str>,
) -> Result<BotUser> {
    let mut body = serde_json::Map::new();
    if let Some(u) = username {
        body.insert("username".into(), json!(u));
    }
    if let Some(a) = avatar {
        body.insert("avatar".into(), json!(a));
    }
    if let Some(b) = banner {
        body.insert("banner".into(), json!(b));
    }
    if !body.is_empty() {
        request_auth("PATCH", &format!("{API}/users/@me"), Body::Json(&Value::Object(body)), Some(&auth(token)))?;
    }
    if let Some(d) = bio {
        request_auth("PATCH", &format!("{API}/applications/@me"), Body::Json(&json!({ "description": d })), Some(&auth(token)))?;
    }
    fetch_bot_user(token)
}

pub fn parse_channels(v: &Value) -> Vec<GuildChannel> {
    let mut out: Vec<GuildChannel> = v
        .as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|c| {
            let kind = get_u64(c, "type")? as u32;
            // Private = @everyone (id = server id) is denied VIEW_CHANNEL.
            let guild = get_str(c, "guild_id").unwrap_or("");
            let private = get_arr(c, "permission_overwrites").iter().any(|o| {
                get_str(o, "id") == Some(guild)
                    && o.get("deny").and_then(|d| d.as_str().and_then(|x| x.parse::<u64>().ok()).or(d.as_u64())).unwrap_or(0) & (1 << 10) != 0
            });
            Some(GuildChannel {
                id: get_str(c, "id")?.into(),
                name: get_str(c, "name").unwrap_or("").into(),
                kind,
                parent_id: get_str(c, "parent_id").map(Into::into),
                position: c.get("position").and_then(Value::as_i64).unwrap_or(0),
                webhook_capable: matches!(kind, 0 | 2 | 5 | 13 | 15 | 16),
                nsfw: c.get("nsfw").and_then(Value::as_bool).unwrap_or(false),
                private,
                tags: get_arr(c, "available_tags")
                    .iter()
                    .filter_map(|t| {
                        Some(ForumTag {
                            id: get_str(t, "id")?.into(),
                            name: get_str(t, "name").unwrap_or("").into(),
                            emoji_id: get_str(t, "emoji_id").map(Into::into),
                            emoji_name: get_str(t, "emoji_name").map(Into::into),
                            moderated: t.get("moderated").and_then(Value::as_bool).unwrap_or(false),
                        })
                    })
                    .collect(),
            })
        })
        .collect();
    out.sort_by_key(|c| (c.kind == 4, c.position));
    out
}

pub fn parse_roles(v: &Value) -> Vec<GuildRole> {
    let mut out: Vec<GuildRole> = v
        .as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|r| {
            Some(GuildRole {
                id: get_str(r, "id")?.into(),
                name: get_str(r, "name").unwrap_or("").into(),
                color: get_u64(r, "color").unwrap_or(0) as u32,
                position: r.get("position").and_then(Value::as_i64).unwrap_or(0),
                managed: r.get("managed").and_then(Value::as_bool).unwrap_or(false),
                mentionable: r.get("mentionable").and_then(Value::as_bool).unwrap_or(false),
            })
        })
        // @everyone shares the guild id and is offered separately
        .filter(|r| r.name != "@everyone")
        .collect();
    out.sort_by(|a, b| b.position.cmp(&a.position));
    out
}

pub fn parse_members(v: &Value, roles: &[GuildRole]) -> Vec<GuildMember> {
    let mut out: Vec<GuildMember> = v
        .as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|m| {
            let user = m.get("user")?;
            let id = get_str(user, "id")?;
            let username = get_str(user, "username").unwrap_or("").to_string();
            let display = get_str(m, "nick")
                .or(get_str(user, "global_name"))
                .unwrap_or(&username)
                .to_string();
            let color = get_arr(m, "roles")
                .iter()
                .filter_map(Value::as_str)
                .filter_map(|rid| roles.iter().find(|r| r.id == rid))
                .filter(|r| r.color != 0)
                .max_by_key(|r| r.position)
                .map(|r| r.color)
                .unwrap_or(0);
            Some(GuildMember {
                id: id.into(),
                avatar_url: user_avatar(id, get_str(user, "avatar")),
                display_name: display,
                username,
                bot: user.get("bot").and_then(Value::as_bool).unwrap_or(false),
                color,
            })
        })
        .collect();
    out.sort_by_key(|m| (m.bot, m.display_name.to_lowercase()));
    out
}

pub fn fetch_guild(token: &str, guild_id: &str) -> Result<GuildData> {
    let guild = get(token, &format!("/guilds/{guild_id}"))?;
    let tier = get_u64(&guild, "premium_tier").unwrap_or(0) as u8;
    let channels = parse_channels(&get(token, &format!("/guilds/{guild_id}/channels"))?);
    let roles = parse_roles(&get(token, &format!("/guilds/{guild_id}/roles"))?);
    let (members, members_error) = match get(token, &format!("/guilds/{guild_id}/members?limit=1000")) {
        Ok(v) => (parse_members(&v, &roles), None),
        Err(e) => (
            vec![],
            Some(format!(
                "Membres indisponibles : active « Server Members Intent » pour ton bot dans le portail développeur Discord. ({e})"
            )),
        ),
    };
    let emojis = get(token, &format!("/guilds/{guild_id}/emojis"))
        .map(|v| {
            v.as_array()
                .map(|a| a.as_slice())
                .unwrap_or(&[])
                .iter()
                .filter_map(|e| {
                    Some(GuildEmoji {
                        id: get_str(e, "id")?.into(),
                        name: get_str(e, "name").unwrap_or("emoji").into(),
                        animated: e.get("animated").and_then(Value::as_bool).unwrap_or(false),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(GuildData {
        id: guild_id.into(),
        name: get_str(&guild, "name").unwrap_or("Serveur").into(),
        icon_url: get_str(&guild, "icon").map(|h| format!("https://cdn.discordapp.com/icons/{guild_id}/{h}.png?size=64")),
        premium_tier: tier,
        max_file_size: max_file_size(tier),
        channels,
        roles,
        members,
        members_error,
        emojis,
    })
}

/// Servers the bot is a member of.
pub fn fetch_guilds(token: &str) -> Result<Vec<BotGuild>> {
    let v = get(token, "/users/@me/guilds?limit=200")?;
    Ok(v.as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|g| {
            let id = get_str(g, "id")?;
            Some(BotGuild {
                id: id.into(),
                name: get_str(g, "name").unwrap_or("Serveur").into(),
                icon_url: get_str(g, "icon").map(|h| format!("https://cdn.discordapp.com/icons/{id}/{h}.png?size=64")),
            })
        })
        .collect())
}

/// Request with the bot token; permission errors explained in French.
fn bot_request(token: &str, method: &str, path: &str, body: Body) -> Result<Value> {
    request_auth(method, &format!("{API}{path}"), body, Some(&auth(token))).map_err(|e| match e {
        CoreError::Discord(m) if m.contains("50013") => CoreError::Discord(
            "Permissions manquantes pour le bot dans ce salon : « Voir le salon », « Envoyer des messages », « Intégrer des liens », « Joindre des fichiers » (et « Créer des posts » pour un forum).".into(),
        ),
        CoreError::Discord(m) if m.contains("50001") => {
            CoreError::Discord("Le bot n'a pas accès à ce salon (Missing Access).".into())
        }
        CoreError::Discord(m) if m.contains("50005") => {
            CoreError::Discord("Ce message n'a pas été envoyé par le bot : il ne peut pas le modifier.".into())
        }
        other => other,
    })
}

fn json_or_files<'a>(payload: &'a Value, files: &'a [crate::webhook::UploadFile]) -> Body<'a> {
    if files.is_empty() { Body::Json(payload) } else { Body::Multipart(payload, files) }
}

/// Posts a message as the bot itself (a real bot message, not a webhook).
pub fn create_message(token: &str, channel_id: &str, payload: &Value, files: &[crate::webhook::UploadFile]) -> Result<Value> {
    bot_request(token, "POST", &format!("/channels/{channel_id}/messages"), json_or_files(payload, files))
}

/// Edits one of the bot's own messages.
pub fn edit_message(token: &str, channel_id: &str, message_id: &str, payload: &Value, files: &[crate::webhook::UploadFile]) -> Result<Value> {
    bot_request(token, "PATCH", &format!("/channels/{channel_id}/messages/{message_id}"), json_or_files(payload, files))
}

/// Creates a post in a forum / media channel, the message as its first post.
/// Returns the new thread (its id is also the first message's id).
pub fn create_forum_post(
    token: &str,
    channel_id: &str,
    name: &str,
    message: &Value,
    applied_tags: &[String],
    files: &[crate::webhook::UploadFile],
) -> Result<Value> {
    let mut body = json!({ "name": name, "message": message });
    if !applied_tags.is_empty() {
        body["applied_tags"] = json!(applied_tags);
    }
    bot_request(token, "POST", &format!("/channels/{channel_id}/threads"), json_or_files(&body, files))
}

/// Starts a public thread from a message (any message of the channel, the
/// bot needs "Create Public Threads"). `auto_archive` in minutes.
pub fn create_thread_from_message(token: &str, channel_id: &str, message_id: &str, name: &str, auto_archive: u32) -> Result<Value> {
    let body = json!({ "name": name, "auto_archive_duration": auto_archive });
    bot_request(token, "POST", &format!("/channels/{channel_id}/messages/{message_id}/threads"), Body::Json(&body))
}

pub fn delete_message(token: &str, channel_id: &str, message_id: &str) -> Result<()> {
    bot_request(token, "DELETE", &format!("/channels/{channel_id}/messages/{message_id}"), Body::None).map(|_| ())
}

pub fn get_message(token: &str, channel_id: &str, message_id: &str) -> Result<Value> {
    bot_request(token, "GET", &format!("/channels/{channel_id}/messages/{message_id}"), Body::None)
}

/// Moves a webhook to another channel of the same server.
pub fn move_webhook(token: &str, webhook_id: &str, channel_id: &str) -> Result<Value> {
    request_auth(
        "PATCH",
        &format!("{API}/webhooks/{webhook_id}"),
        Body::Json(&json!({ "channel_id": channel_id })),
        Some(&auth(token)),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_private_and_nsfw_channels() {
        let ch = parse_channels(&json!([
            {"id":"1","guild_id":"9","name":"public","type":0},
            {"id":"2","guild_id":"9","name":"staff","type":0,"permission_overwrites":[{"id":"9","type":0,"allow":"0","deny":"1024"}]},
            {"id":"3","guild_id":"9","name":"adult","type":15,"nsfw":true},
            {"id":"4","guild_id":"9","name":"role-only","type":2,"permission_overwrites":[{"id":"5","type":0,"allow":"0","deny":"1024"}]}
        ]));
        let get = |id: &str| ch.iter().find(|c| c.id == id).unwrap().clone();
        assert!(!get("1").private && !get("1").nsfw);
        assert!(get("2").private);
        assert!(get("3").nsfw && !get("3").private);
        assert!(!get("4").private, "a deny on another role does not hide the channel from @everyone");
    }

    #[test]
    fn parses_guild_lists() {
        let roles = parse_roles(&json!([
            {"id":"1","name":"@everyone","position":0,"color":0},
            {"id":"2","name":"Modo","position":2,"color":0xff0000,"mentionable":true},
            {"id":"3","name":"Membre","position":1,"color":0x00ff00}
        ]));
        assert_eq!(roles.iter().map(|r| r.name.as_str()).collect::<Vec<_>>(), ["Modo", "Membre"]);
        let members = parse_members(&json!([
            {"user":{"id":"10","username":"zed"},"roles":["3"]},
            {"user":{"id":"11","username":"amy","global_name":"Amy"},"nick":"Amélie","roles":["2","3"]},
            {"user":{"id":"12","username":"botty","bot":true},"roles":[]}
        ]), &roles);
        assert_eq!(members[0].display_name, "Amélie");
        assert_eq!(members[0].color, 0xff0000);
        assert_eq!(members[1].display_name, "zed");
        assert!(members[2].bot);
        let channels = parse_channels(&json!([
            {"id":"c","name":"Infos","type":4,"position":0},
            {"id":"a","name":"général","type":0,"position":1,"parent_id":"c"},
            {"id":"b","name":"forum","type":15,"position":0}
        ]));
        assert_eq!(channels[0].name, "forum");
        assert!(channels.iter().find(|c| c.id == "c").map(|c| !c.webhook_capable).unwrap());
        assert_eq!(max_file_size(2), 50 * 1024 * 1024);
        assert_eq!(auth("Bot abc"), "Bot abc");
        assert_eq!(auth("abc"), "Bot abc");
    }
}
