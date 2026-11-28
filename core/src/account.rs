//! The user's own Discord account, read through OAuth2 ("Se connecter avec
//! Discord", scopes `identify` and `guilds`).
//!
//! Only what Discord shares with applications is available: name, avatar,
//! decoration, banner, accent colour, badges, Nitro and the servers. Bio,
//! pronouns and online status are not exposed to OAuth2 applications, and
//! the account is never automated (no user token).

use crate::error::{CoreError, Result};
use crate::util::{get_str, get_u64};
use crate::webhook::{request_auth, Body, API};
use serde_json::Value;

/// Redirect URI to register in the Discord developer portal (OAuth2 ›
/// Redirects): after "Authorize", the browser hands it (with the token in
/// its fragment) back to the app.
pub const REDIRECT_URI: &str = "discoapphooks://oauth";

#[derive(Debug, Clone, uniffi::Record)]
pub struct AccountBadge {
    pub id: String,
    pub label: String,
    pub icon_url: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DiscordAccount {
    pub id: String,
    /// Display name (global name, else username)
    pub name: String,
    pub username: String,
    pub avatar_url: String,
    pub decoration_url: Option<String>,
    pub banner_url: Option<String>,
    pub accent_color: Option<u32>,
    /// "Nitro", "Nitro Basic", "Nitro Classic" or None
    pub nitro: Option<String>,
    pub badges: Vec<AccountBadge>,
    pub created_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AccountGuild {
    pub id: String,
    pub name: String,
    pub icon_url: Option<String>,
    pub owner: bool,
}

/// PKCE pair (RFC 7636) and an anti-forgery state, for one login.
pub struct Pkce {
    pub verifier: String,
    pub challenge: String,
    pub state: String,
}

const PKCE_CHARS: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";

fn random_string(len: usize) -> String {
    (0..len).map(|_| PKCE_CHARS[fastrand::usize(..PKCE_CHARS.len())] as char).collect()
}

/// S256 challenge of a verifier: base64url(sha256(verifier)), no padding.
pub fn challenge_of(verifier: &str) -> String {
    use base64::Engine;
    let digest = ring::digest::digest(&ring::digest::SHA256, verifier.as_bytes());
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(digest.as_ref())
}

pub fn new_pkce() -> Pkce {
    let verifier = random_string(64);
    Pkce { challenge: challenge_of(&verifier), verifier, state: random_string(24) }
}

fn enc(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

/// Authorization page: authorization code grant with PKCE, which Discord
/// requires for apps that come back through a link like discoapphooks://.
pub fn authorize_url(client_id: &str, pkce: &Pkce) -> String {
    format!(
        "https://discord.com/oauth2/authorize?client_id={client_id}&response_type=code&redirect_uri={}&scope=identify%20guilds&code_challenge={}&code_challenge_method=S256&state={}&prompt=consent",
        enc(REDIRECT_URI),
        pkce.challenge,
        pkce.state,
    )
}

/// Reads `code` and `state` from the redirect URL (query or fragment).
pub fn parse_redirect(redirect: &str) -> Result<(String, String)> {
    let query = redirect.split_once('?').map(|(_, q)| q.split('#').next().unwrap_or("")).unwrap_or("");
    let fragment = redirect.split_once('#').map(|(_, f)| f).unwrap_or("");
    let (mut code, mut state, mut error) = (None, String::new(), None);
    for (k, v) in url::form_urlencoded::parse(query.as_bytes()).chain(url::form_urlencoded::parse(fragment.as_bytes())) {
        match k.as_ref() {
            "code" => code = Some(v.to_string()),
            "state" => state = v.to_string(),
            "error_description" => error = Some(v.to_string()),
            "error" if error.is_none() => error = Some(v.to_string()),
            _ => {}
        }
    }
    match (code, error) {
        (Some(c), _) => Ok((c, state)),
        (None, Some(e)) => Err(CoreError::Discord(format!("Connexion refusée : {e}"))),
        (None, None) => Err(CoreError::Invalid("Discord n'a pas renvoyé de code d'autorisation".into())),
    }
}

/// Exchanges the code for an access token (no client secret: PKCE verifier).
/// Returns (access token, lifetime in seconds).
pub fn exchange_code(client_id: &str, code: &str, verifier: &str) -> Result<(String, u64)> {
    let form = format!(
        "grant_type=authorization_code&code={}&redirect_uri={}&client_id={}&code_verifier={}",
        enc(code),
        enc(REDIRECT_URI),
        enc(client_id),
        enc(verifier)
    );
    let v = request_auth("POST", &format!("{API}/oauth2/token"), Body::Form(&form), None).map_err(|e| match e {
        CoreError::Discord(m) if m.contains("\"code\"") || m.contains("invalid_grant") => CoreError::Discord(
            "Le code de connexion Discord est invalide ou a expiré : réessaie « Se connecter avec Discord ».".into(),
        ),
        CoreError::Discord(m) if m.contains("invalid_client") || m.contains("redirect_uri") => CoreError::Discord(format!(
            "Discord refuse l'application de connexion ({m}). Vérifie la redirection {REDIRECT_URI} dans le portail développeur."
        )),
        other => other,
    })?;
    let token = get_str(&v, "access_token").ok_or_else(|| CoreError::Discord("Discord n'a pas renvoyé de jeton".into()))?;
    Ok((token.to_string(), get_u64(&v, "expires_in").unwrap_or(604_800)))
}

fn get(token: &str, path: &str) -> Result<Value> {
    request_auth("GET", &format!("{API}{path}"), Body::None, Some(&format!("Bearer {token}"))).map_err(|e| match e {
        CoreError::Discord(m) if m.contains("401") || m.contains("Unauthorized") => {
            CoreError::Discord("Session Discord expirée : reconnecte-toi.".into())
        }
        other => other,
    })
}

/// Badges from `public_flags` (+ Nitro), with Discord's own badge icons.
fn badges(flags: u64, nitro: bool) -> Vec<AccountBadge> {
    const KNOWN: &[(u64, &str, &str, &str)] = &[
        (1 << 0, "staff", "Équipe Discord", "5e74e9b61934fc1f67c65515d1f7e60d"),
        (1 << 1, "partner", "Serveur partenaire", "3f9748e53446a137a052f3454e2de41e"),
        (1 << 2, "hypesquad", "Événements HypeSquad", "bf01d1073931f921909045f3a39fd264"),
        (1 << 3, "bug_hunter", "Chasseur de bugs", "2717692c7dca7289b35297368a940dd0"),
        (1 << 6, "bravery", "HypeSquad Bravery", "8a88d63823d8a71cd5e390baa45efa02"),
        (1 << 7, "brilliance", "HypeSquad Brilliance", "011940fd013da3f7fb926e4a1cd2e618"),
        (1 << 8, "balance", "HypeSquad Balance", "3aa41de486fa12454c3761e8e223442e"),
        (1 << 9, "early_supporter", "Soutien de la première heure", "7060786766c9c840eb3019e725d2b358"),
        (1 << 14, "bug_hunter_gold", "Chasseur de bugs (or)", "848f79194d4be5ff5f81505cbd0ce1e6"),
        (1 << 17, "verified_developer", "Développeur de bot vérifié", "6df5892e0f35b051f8b61eace34f4967"),
        (1 << 18, "moderator", "Ancien des programmes de modération", "fee1624003e2fee35cb398e125dc479b"),
        (1 << 22, "active_developer", "Développeur actif", "6bdc42827a38498929a4920da12695d9"),
    ];
    let mut out: Vec<AccountBadge> = KNOWN
        .iter()
        .filter(|(bit, ..)| flags & bit != 0)
        .map(|(_, id, label, icon)| AccountBadge {
            id: (*id).into(),
            label: (*label).into(),
            icon_url: format!("https://cdn.discordapp.com/badge-icons/{icon}.png"),
        })
        .collect();
    if nitro {
        out.push(AccountBadge {
            id: "nitro".into(),
            label: "Abonné Nitro".into(),
            icon_url: "https://cdn.discordapp.com/badge-icons/2ba85e8026a8614b640c2837bcdfe21b.png".into(),
        });
    }
    out
}

pub fn parse_account(me: &Value) -> Result<DiscordAccount> {
    let id = get_str(me, "id").ok_or_else(|| CoreError::Discord("Réponse inattendue".into()))?;
    let avatar = match get_str(me, "avatar") {
        Some(h) => format!("https://cdn.discordapp.com/avatars/{id}/{h}.{}?size=256", if h.starts_with("a_") { "gif" } else { "png" }),
        None => format!("https://cdn.discordapp.com/embed/avatars/{}.png", id.parse::<u64>().map(|v| (v >> 22) % 6).unwrap_or(0)),
    };
    let nitro = match get_u64(me, "premium_type") {
        Some(1) => Some("Nitro Classic"),
        Some(2) => Some("Nitro"),
        Some(3) => Some("Nitro Basic"),
        _ => None,
    };
    Ok(DiscordAccount {
        id: id.into(),
        name: get_str(me, "global_name").or(get_str(me, "username")).unwrap_or("Toi").into(),
        username: get_str(me, "username").unwrap_or("").into(),
        avatar_url: avatar,
        decoration_url: me
            .get("avatar_decoration_data")
            .and_then(|d| get_str(d, "asset"))
            .map(|a| format!("https://cdn.discordapp.com/avatar-decoration-presets/{a}.png?size=240&passthrough=true")),
        banner_url: get_str(me, "banner")
            .map(|h| format!("https://cdn.discordapp.com/banners/{id}/{h}.{}?size=600", if h.starts_with("a_") { "gif" } else { "png" })),
        accent_color: get_u64(me, "accent_color").map(|c| c as u32),
        nitro: nitro.map(String::from),
        badges: badges(get_u64(me, "public_flags").unwrap_or(0), nitro.is_some()),
        created_ms: id.parse::<u64>().map(|v| ((v >> 22) + 1_420_070_400_000) as i64).unwrap_or(0),
    })
}

pub fn fetch_account(token: &str) -> Result<DiscordAccount> {
    parse_account(&get(token, "/users/@me")?)
}

pub fn fetch_guilds(token: &str) -> Result<Vec<AccountGuild>> {
    let v = get(token, "/users/@me/guilds")?;
    Ok(v.as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|g| {
            let id = get_str(g, "id")?;
            Some(AccountGuild {
                id: id.into(),
                name: get_str(g, "name").unwrap_or("Serveur").into(),
                icon_url: get_str(g, "icon").map(|h| format!("https://cdn.discordapp.com/icons/{id}/{h}.png?size=96")),
                owner: g.get("owner").and_then(Value::as_bool).unwrap_or(false),
            })
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn pkce_and_redirect() {
        // RFC 7636, appendix B
        assert_eq!(challenge_of("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
        let p = new_pkce();
        assert_eq!(p.verifier.len(), 64);
        let url = authorize_url("42", &p);
        assert!(url.contains("response_type=code"));
        assert!(url.contains("code_challenge_method=S256"));
        assert!(url.contains("redirect_uri=discoapphooks%3A%2F%2Foauth"));
        let (code, state) = parse_redirect("discoapphooks://oauth?code=XyZ&state=abc").unwrap();
        assert_eq!((code.as_str(), state.as_str()), ("XyZ", "abc"));
        assert!(parse_redirect("discoapphooks://oauth?error=access_denied&error_description=The+resource+owner+denied").is_err());
    }

    #[test]
    fn parses_profile_and_badges() {
        let a = parse_account(&json!({"id":"80351110224678912","username":"nelly","global_name":"Nelly","avatar":"a_abc",
            "banner":null,"accent_color":16711680,"premium_type":2,"public_flags":(1u64<<6)|(1u64<<22),
            "avatar_decoration_data":{"asset":"a_deco"}})).unwrap();
        assert_eq!(a.name, "Nelly");
        assert!(a.avatar_url.ends_with(".gif?size=256"));
        assert_eq!(a.nitro.as_deref(), Some("Nitro"));
        let ids: Vec<_> = a.badges.iter().map(|b| b.id.as_str()).collect();
        assert_eq!(ids, ["bravery", "active_developer", "nitro"]);
        assert!(a.decoration_url.unwrap().contains("a_deco"));
        assert!(a.created_ms > 1_420_070_400_000);
    }
}
