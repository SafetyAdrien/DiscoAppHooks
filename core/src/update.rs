//! App updates and changelog.
//!
//! The full changelog ships inside the app (`data/changelog.json`, also the
//! single source of the version number: Gradle reads it). New versions are
//! discovered from a feed that can be either:
//! - a GitHub repository, `owner/repo` (latest release, `.apk` asset), or
//! - the URL of a GitHub "latest release" API response, or
//! - the URL of a simple manifest:
//!   `{"version":"0.3.0","date":"…","title":"…","notes":"markdown",
//!     "apk_url":"https://…/app.apk","size":123,"page_url":"https://…"}`

use crate::error::{CoreError, Result};
use crate::util::get_str;
use serde_json::Value;
use std::io::{Read, Write};

const CHANGELOG: &str = include_str!("../data/changelog.json");
const MAX_APK: u64 = 300 * 1024 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChangeKind {
    Feature,
    Visual,
    Change,
    Fix,
    Technical,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ChangeItem {
    pub kind: ChangeKind,
    pub text: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ChangelogEntry {
    pub version: String,
    pub date: String,
    pub title: String,
    /// GitHub usernames credited for this version
    pub authors: Vec<String>,
    pub changes: Vec<ChangeItem>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct UpdateInfo {
    pub version: String,
    pub title: String,
    pub date: String,
    /// Release notes (markdown)
    pub notes: String,
    pub apk_url: Option<String>,
    pub apk_size: u64,
    pub page_url: Option<String>,
    pub prerelease: bool,
}

fn kind_of(s: &str) -> ChangeKind {
    match s {
        "feature" => ChangeKind::Feature,
        "visual" => ChangeKind::Visual,
        "fix" => ChangeKind::Fix,
        "technical" => ChangeKind::Technical,
        _ => ChangeKind::Change,
    }
}

pub fn parse_changelog(text: &str) -> Vec<ChangelogEntry> {
    let v: Value = serde_json::from_str(text).unwrap_or(Value::Null);
    crate::util::get_arr(&v, "versions")
        .iter()
        .map(|e| ChangelogEntry {
            version: get_str(e, "version").unwrap_or("?").into(),
            date: get_str(e, "date").unwrap_or("").into(),
            title: get_str(e, "title").unwrap_or("").into(),
            authors: crate::util::get_arr(e, "authors").iter().filter_map(|a| a.as_str().map(String::from)).collect(),
            changes: crate::util::get_arr(e, "changes")
                .iter()
                .map(|c| ChangeItem {
                    kind: kind_of(get_str(c, "kind").unwrap_or("change")),
                    text: get_str(c, "text").unwrap_or("").into(),
                })
                .collect(),
        })
        .collect()
}

/// Release stage: a pre-release sorts before the release with the same
/// numbers (`beta-0.1` < `0.1`).
fn stage(label: &str) -> u64 {
    let l = label.to_lowercase();
    if l.contains("alpha") {
        0
    } else if l.contains("beta") || l.contains("bêta") {
        1
    } else if l.contains("rc") || l.contains("pre") {
        2
    } else {
        3
    }
}

/// Parses `v1.2.3`, `1.2`, `1.2.3-beta`, `beta-0.1` into
/// `[numbers…, stage]`-comparable parts.
pub fn version_tuple(v: &str) -> (Vec<u64>, u64) {
    let v = v.trim();
    let numbers: Vec<u64> = v
        .split(|c: char| !c.is_ascii_digit())
        .filter(|p| !p.is_empty())
        .take(4)
        .map(|p| p.parse().unwrap_or(0))
        .collect();
    let label: String = v.chars().filter(|c| c.is_alphabetic()).collect();
    let label = label.trim_start_matches(['v', 'V']);
    (numbers, if label.is_empty() { 3 } else { stage(label) })
}

pub fn is_newer(candidate: &str, current: &str) -> bool {
    let ((mut a, sa), (mut b, sb)) = (version_tuple(candidate), version_tuple(current));
    let n = a.len().max(b.len());
    a.resize(n, 0);
    b.resize(n, 0);
    (a, sa) > (b, sb)
}

/// Android `versionCode` for a version name (mirrors the Gradle script).
pub fn version_code(v: &str) -> u64 {
    let (mut n, st) = version_tuple(v);
    n.resize(3, 0);
    (n[0] * 10_000 + n[1] * 100 + n[2]) * 10 + st
}

fn feed_url(source: &str) -> Option<String> {
    let s = source.trim();
    if s.is_empty() {
        return None;
    }
    if s.starts_with("http://") || s.starts_with("https://") {
        return Some(s.into());
    }
    let mut parts = s.split('/');
    match (parts.next(), parts.next(), parts.next()) {
        (Some(o), Some(r), None) if !o.is_empty() && !r.is_empty() => {
            // the list (not /latest, which skips pre-releases such as betas)
            Some(format!("https://api.github.com/repos/{o}/{r}/releases?per_page=10"))
        }
        _ => None,
    }
}

/// Reads a GitHub release, a list of GitHub releases (newest published
/// one wins) or a manifest.
pub fn parse_feed(v: &Value) -> Option<UpdateInfo> {
    if let Some(list) = v.as_array() {
        return list
            .iter()
            .filter(|r| !r.get("draft").and_then(Value::as_bool).unwrap_or(false))
            .filter_map(parse_feed)
            .reduce(|best, u| if is_newer(&u.version, &best.version) { u } else { best });
    }
    if let Some(tag) = get_str(v, "tag_name") {
        let apk = crate::util::get_arr(v, "assets")
            .iter()
            .find(|a| get_str(a, "name").map(|n| n.to_lowercase().ends_with(".apk")).unwrap_or(false));
        return Some(UpdateInfo {
            version: tag.strip_prefix(['v', 'V']).filter(|t| t.starts_with(|c: char| c.is_ascii_digit())).unwrap_or(tag).into(),
            title: get_str(v, "name").unwrap_or(tag).into(),
            date: get_str(v, "published_at").unwrap_or("").chars().take(10).collect(),
            notes: strip_html(get_str(v, "body").unwrap_or("")),
            apk_url: apk.and_then(|a| get_str(a, "browser_download_url")).map(Into::into),
            apk_size: apk.and_then(|a| a.get("size")).and_then(Value::as_u64).unwrap_or(0),
            page_url: get_str(v, "html_url").map(Into::into),
            prerelease: v.get("prerelease").and_then(Value::as_bool).unwrap_or(false),
        });
    }
    let version = get_str(v, "version")?;
    Some(UpdateInfo {
        version: version.strip_prefix(['v', 'V']).filter(|t| t.starts_with(|c: char| c.is_ascii_digit())).unwrap_or(version).into(),
        title: get_str(v, "title").unwrap_or("").into(),
        date: get_str(v, "date").unwrap_or("").into(),
        notes: get_str(v, "notes").unwrap_or("").into(),
        apk_url: get_str(v, "apk_url").map(Into::into),
        apk_size: v.get("size").and_then(Value::as_u64).unwrap_or(0),
        page_url: get_str(v, "page_url").map(Into::into),
        prerelease: v.get("prerelease").and_then(Value::as_bool).unwrap_or(false),
    })
}

pub fn check(source: &str, current: &str) -> Result<Option<UpdateInfo>> {
    let url = feed_url(source).ok_or_else(|| CoreError::Invalid("Source de mises à jour non configurée".into()))?;
    let res = crate::webhook::agent()
        .get(&url)
        .set("Accept", "application/vnd.github+json, application/json")
        .call();
    let text = match res {
        Ok(r) => r.into_string()?,
        Err(ureq::Error::Status(404, _)) => return Ok(None), // no release published yet
        Err(ureq::Error::Status(code, _)) => return Err(CoreError::Network(format!("Serveur de mises à jour : HTTP {code}"))),
        Err(ureq::Error::Transport(t)) => return Err(CoreError::Network(format!("Vérification impossible : {t}"))),
    };
    let v: Value = serde_json::from_str(&text)?;
    Ok(parse_feed(&v).filter(|u| is_newer(&u.version, current)))
}

/// Releases feed of an `owner/repo` source: github.com's Atom feed is never
/// cached and has no API rate limit, so it can be polled every few seconds.
fn atom_url(source: &str) -> Option<String> {
    let s = source.trim();
    if s.contains("://") {
        return None;
    }
    let (o, r) = s.split_once('/')?;
    (!o.is_empty() && !r.is_empty() && !r.contains('/')).then(|| format!("https://github.com/{o}/{r}/releases.atom"))
}

/// Tag of the newest release in a GitHub releases Atom feed.
pub fn parse_atom_latest(xml: &str) -> Option<String> {
    let entry = &xml[xml.find("<entry")?..];
    let id = &entry[entry.find("<id>")? + 4..];
    let id = &id[..id.find("</id>")?];
    // tag:github.com,2008:Repository/123456/<tag>
    let rest = id.split_once("Repository/")?.1;
    let tag = rest.split_once('/')?.1.trim();
    (!tag.is_empty()).then(|| tag.to_string())
}

/// Cheap probe: the newest release tag, or `None` when the source isn't a
/// GitHub repository (the caller then falls back to [`check`]).
pub fn latest_tag(source: &str) -> Result<Option<String>> {
    let Some(url) = atom_url(source) else { return Ok(None) };
    let res = crate::webhook::agent().get(&url).set("Accept", "application/atom+xml").call();
    match res {
        Ok(r) => Ok(parse_atom_latest(&r.into_string()?)),
        Err(ureq::Error::Status(code, _)) => Err(CoreError::Network(format!("Flux des versions : HTTP {code}"))),
        Err(ureq::Error::Transport(t)) => Err(CoreError::Network(format!("Flux des versions : {t}"))),
    }
}

/// Downloads `url` to `dest` through `dest.part` (readable while in
/// progress, so the UI can show progress), then renames it.
pub fn download(url: &str, dest: &str) -> Result<u64> {
    let part = format!("{dest}.part");
    let res = crate::webhook::agent().get(url).call().map_err(|e| match e {
        ureq::Error::Status(code, _) => CoreError::Network(format!("Téléchargement : HTTP {code}")),
        ureq::Error::Transport(t) => CoreError::Network(format!("Téléchargement impossible : {t}")),
    })?;
    if let Some(parent) = std::path::Path::new(dest).parent() {
        std::fs::create_dir_all(parent)?;
    }
    let mut reader = res.into_reader().take(MAX_APK + 1);
    let mut file = std::fs::File::create(&part)?;
    let mut buf = [0u8; 64 * 1024];
    let mut total = 0u64;
    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        total += n as u64;
        if total > MAX_APK {
            drop(file);
            let _ = std::fs::remove_file(&part);
            return Err(CoreError::Invalid("Fichier de mise à jour trop volumineux".into()));
        }
        file.write_all(&buf[..n])?;
    }
    file.flush()?;
    drop(file);
    std::fs::rename(&part, dest)?;
    Ok(total)
}

#[uniffi::export]
pub fn changelog() -> Vec<ChangelogEntry> {
    parse_changelog(CHANGELOG)
}

#[uniffi::export]
pub fn app_version_code(version: String) -> u64 {
    version_code(&version)
}

#[uniffi::export]
pub fn version_is_newer(candidate: String, current: String) -> bool {
    is_newer(&candidate, &current)
}

/// Network: call off the main thread. `None` = up to date.
#[uniffi::export]
pub fn check_for_update(source: String, current_version: String) -> Result<Option<UpdateInfo>> {
    check(&source, &current_version)
}

/// Network: call off the main thread. Newest published tag (GitHub sources
/// only, `None` otherwise) — cheap enough to poll while the app is open.
#[uniffi::export]
pub fn latest_release_tag(source: String) -> Result<Option<String>> {
    latest_tag(&source)
}

/// Network: call off the main thread. Returns the downloaded size.
#[uniffi::export]
pub fn download_update(url: String, dest_path: String) -> Result<u64> {
    download(&url, &dest_path)
}

/// GitHub release notes may hold HTML (contributors' avatars:
/// `<a href…><img…></a> Name`) that the app's markdown would show raw:
/// those tags go, their text stays.
fn strip_html(body: &str) -> String {
    const TAGS: [&str; 16] = ["a", "img", "br", "p", "div", "span", "details", "summary", "sub", "sup", "b", "i", "strong", "em", "picture", "source"];
    let mut out = String::with_capacity(body.len());
    let mut rest = body;
    while let Some(start) = rest.find('<') {
        out.push_str(&rest[..start]);
        let tail = &rest[start + 1..];
        let name: String = tail.trim_start_matches('/').chars().take_while(|c| c.is_ascii_alphanumeric()).collect();
        let end = tail.find('>');
        match end {
            Some(e) if TAGS.contains(&name.to_ascii_lowercase().as_str()) => rest = &tail[e + 1..],
            _ => {
                out.push('<');
                rest = tail;
            }
        }
    }
    out.push_str(rest);
    // "-  Name" left by a removed avatar
    out.lines().map(|l| {
        let t = l.trim_end();
        match t.trim_start().strip_prefix("- ").or_else(|| t.trim_start().strip_prefix("* ")) {
            Some(item) => format!("{}- {}", &t[..t.len() - t.trim_start().len()], item.trim_start()),
            None => t.to_string(),
        }
    }).collect::<Vec<_>>().join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn atom_feed_gives_newest_tag() {
        let xml = r#"<?xml version="1.0"?><feed><id>tag:github.com,2008:https://github.com/o/r/releases</id>
            <entry><id>tag:github.com,2008:Repository/1473469874/beta-0.10</id><title>x</title></entry>
            <entry><id>tag:github.com,2008:Repository/1473469874/beta-0.9</id></entry></feed>"#;
        assert_eq!(parse_atom_latest(xml).as_deref(), Some("beta-0.10"));
        assert_eq!(parse_atom_latest("<feed></feed>"), None);
        assert_eq!(atom_url("SafetyAdrien/DiscoAppHooks").as_deref(), Some("https://github.com/SafetyAdrien/DiscoAppHooks/releases.atom"));
        assert_eq!(atom_url("https://example.com/manifest.json"), None);
    }

    #[test]
    #[ignore = "network"]
    fn reads_live_atom_feed() {
        let tag = latest_tag("SafetyAdrien/DiscoAppHooks").unwrap().unwrap();
        assert!(tag.starts_with("beta-"), "{tag}");
    }

    #[test]
    fn bundled_changelog_is_valid_and_sorted() {
        let c = changelog();
        assert!(!c.is_empty());
        assert!(c.iter().all(|e| !e.changes.is_empty()));
        for w in c.windows(2) {
            assert!(is_newer(&w[0].version, &w[1].version), "{} must be newer than {}", w[0].version, w[1].version);
        }
    }

    #[test]
    fn versions() {
        assert!(is_newer("v0.2.0", "0.1.9"));
        assert!(is_newer("1.0", "0.9.9"));
        assert!(!is_newer("0.2.0", "0.2"));
        assert!(!is_newer("0.2.0-beta", "0.2.0"));
        assert!(is_newer("0.10.0", "0.9.0"));
        assert!(is_newer("beta-0.2", "beta-0.1"));
        assert!(is_newer("0.1", "beta-0.1"));
        assert!(is_newer("beta-0.1.1", "beta-0.1"));
        assert!(!is_newer("beta-0.1", "beta-0.1"));
        assert!(is_newer("rc-0.1", "beta-0.1"));
        assert_eq!(version_code("beta-0.1"), 1001);
        assert_eq!(version_code("0.1.0"), 1003);
        assert!(version_code("beta-0.2") > version_code("0.1.0"));
    }

    #[test]
    fn feeds() {
        assert_eq!(feed_url("me/app").as_deref(), Some("https://api.github.com/repos/me/app/releases?per_page=10"));
        let list = json!([
            {"tag_name":"beta-0.2","draft":true},
            {"tag_name":"beta-0.1","prerelease":true},
            {"tag_name":"beta-0.1.1","prerelease":true,"name":"x"}
        ]);
        let best = parse_feed(&list).unwrap();
        assert_eq!(best.version, "beta-0.1.1");
        assert!(best.prerelease);
        assert_eq!(feed_url("https://x.y/u.json").as_deref(), Some("https://x.y/u.json"));
        assert!(feed_url("").is_none());
        assert_eq!(parse_feed(&json!({"tag_name":"beta-0.2"})).unwrap().version, "beta-0.2");
        let gh = json!({"tag_name":"v0.3.0","name":"Big","body":"- new","html_url":"https://gh/r",
            "published_at":"2026-12-01T10:00:00Z",
            "assets":[{"name":"notes.txt"},{"name":"DiscoAppHooks.apk","browser_download_url":"https://gh/a.apk","size":42}]});
        let u = parse_feed(&gh).unwrap();
        assert_eq!(u.version, "0.3.0");
        assert_eq!(u.apk_url.as_deref(), Some("https://gh/a.apk"));
        assert_eq!(u.apk_size, 42);
        assert_eq!(u.date, "2026-12-01");
        let m = parse_feed(&json!({"version":"0.3.1","apk_url":"https://h/x.apk","size":7})).unwrap();
        assert_eq!(m.version, "0.3.1");
        assert!(parse_feed(&json!({"nope":1})).is_none());
    }

    #[test]
    fn release_notes_without_html() {
        let body = "## Contributeurs\n- <a href=\"https://github.com/X\"><img src=\"https://github.com/X.png?size=40\" width=\"20\"></a> X\nHeure <t:1700000000:R> et 2 < 3";
        assert_eq!(strip_html(body), "## Contributeurs\n- X\nHeure <t:1700000000:R> et 2 < 3");
    }
}
