//! Discord-flavoured markdown parser, ported rule by rule from Discohook's
//! preview renderer (AGPL-3.0, github.com/discohook/discohook,
//! `packages/site/app/components/preview/Markdown.tsx`).
//!
//! Output is a compact JSON AST consumed by the Compose renderer:
//!
//! | node            | shape                                                   |
//! |-----------------|---------------------------------------------------------|
//! | text            | `{"t":"text","v":"…"}`                                  |
//! | bold/italic/…   | `{"t":"b"|"i"|"u"|"s"|"spoiler","c":[…]}`               |
//! | inline code     | `{"t":"code","v":"…"}`                                  |
//! | code block      | `{"t":"pre","lang":"rs"?,"v":"…"}`                      |
//! | heading         | `{"t":"h","l":1..3,"c":[…]}`                            |
//! | subtext (`-#`)  | `{"t":"sub","c":[…]}`                                   |
//! | quote           | `{"t":"quote","c":[…]}`                                 |
//! | list            | `{"t":"list","ordered":b,"start":n,"depth":n,"items":[[…]]}` |
//! | paragraph       | `{"t":"p","c":[…]}`                                     |
//! | link            | `{"t":"link","url":"…","c":[…]?,"title":"…"?}`          |
//! | line break      | `{"t":"br"}`                                            |
//! | timestamp       | `{"t":"time","ts":secs,"f":"R"}`                        |
//! | mention         | `{"t":"mention","kind":"user|role|channel|everyone|here|command|guide|browse|customize|linked-roles","id":"…"?,"name":"…"?}` |
//! | custom emoji    | `{"t":"emoji","id":"…","name":"…","animated":b}`        |

use fancy_regex::Regex;
use serde_json::{json, Value};
use std::sync::LazyLock;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Features {
    /// Message content, embed description, field values, text displays.
    Full,
    /// Embed titles, field names, author names: inline subset only.
    Title,
}

struct State {
    completed: String,
    in_quote: bool,
    list_depth: u32,
    parse_paragraphs: bool,
}

type Capture = Option<(usize, Value)>;
type Rule = fn(&str, &mut State, Features) -> Capture;

macro_rules! re {
    ($name:ident, $pat:expr) => {
        static $name: LazyLock<Regex> = LazyLock::new(|| Regex::new($pat).expect(stringify!($name)));
    };
}

fn caps<'a>(re: &Regex, s: &'a str) -> Option<fancy_regex::Captures<'a>> {
    re.captures(s).ok().flatten()
}

fn group<'a>(c: &fancy_regex::Captures<'a>, i: usize) -> Option<&'a str> {
    c.get(i).map(|m| m.as_str())
}

re!(AT_LINE_START, r"\n$|^$");
re!(AT_BLOCK_START, r"^$|\n *$");

// ── block rules ──────────────────────────────────────────────────────────

re!(HEADING, r"^ *(#{1,3})\s+((?!#+)[^\n]+?)#*\s*(?:\n|$)");
fn heading(src: &str, st: &mut State, f: Features) -> Capture {
    if !AT_LINE_START.is_match(&st.completed).unwrap_or(false) {
        return None;
    }
    let c = caps(&HEADING, src)?;
    let content = parse_inner(group(&c, 2)?.trim(), st, f);
    Some((c.get(0)?.end(), json!({"t":"h","l":group(&c,1)?.len(),"c":content})))
}

re!(FOOTING, r"^-# +((?!(-#)+)[^\n]+?) *(?:\n|$)");
fn footing(src: &str, st: &mut State, f: Features) -> Capture {
    if !AT_LINE_START.is_match(&st.completed).unwrap_or(false) {
        return None;
    }
    let c = caps(&FOOTING, src)?;
    let content = parse_inner(group(&c, 1)?.trim(), st, f);
    Some((c.get(0)?.end(), json!({"t":"sub","c":content})))
}

re!(CODE_BLOCK, r"(?i)^```(?:([\w+.-]+?)\n)?\n*([^\n][\s\S]*?)\n*```");
fn code_block(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&CODE_BLOCK, src)?;
    let mut node = json!({"t":"pre","v":group(&c,2)?});
    if let Some(lang) = group(&c, 1) {
        node["lang"] = json!(lang);
    }
    Some((c.get(0)?.end(), node))
}

re!(BLOCK_QUOTE, r"(?s)^(?: *>>> +(.*))|^(?: *>(?!>>) +[^\n]*(?:\n *>(?!>>) +[^\n]*)*\n?)");
re!(QUOTE_PREFIX, r"(?m)^ *> ?");
fn block_quote(src: &str, st: &mut State, f: Features) -> Capture {
    if st.in_quote || !AT_BLOCK_START.is_match(&st.completed).unwrap_or(false) {
        return None;
    }
    let c = caps(&BLOCK_QUOTE, src)?;
    let whole = group(&c, 0)?;
    let inner = match group(&c, 1) {
        Some(rest) => rest.to_string(),
        None => QUOTE_PREFIX.replace_all(whole, "").into_owned(),
    };
    st.in_quote = true;
    let content = parse_inner(&inner, st, f);
    st.in_quote = false;
    Some((whole.len(), json!({"t":"quote","c":content})))
}

re!(LIST, r"(?s)^( *)([*-]|\d+\.) .+?(?:\n(?! )(?!\1(?:[*-]|\d+\.) )|$)");
re!(LIST_TRAILING_BLANKS, r"\n{2,}$");
re!(LIST_ITEM, r"(?m)( *)(?:[*-]|\d+\.) +[^\n]*(?:\n(?!\1(?:[*-]|\d+\.) )[^\n]*)*(?:\n|$)");
re!(LIST_BULLET, r"^ *(?:[*-]|\d+\.) +");
re!(LIST_ITEM_TAIL, r" *\n+$");
fn list(src: &str, st: &mut State, f: Features) -> Capture {
    if st.list_depth > 10 || !AT_BLOCK_START.is_match(&st.completed).unwrap_or(false) {
        return None;
    }
    let c = caps(&LIST, src)?;
    let whole = group(&c, 0)?;
    let bullet = group(&c, 2)?;
    let ordered = bullet.len() > 1;
    let start: u64 = bullet.trim_end_matches('.').parse::<u64>().unwrap_or(1).clamp(1, 1_000_000_000);

    let body = LIST_TRAILING_BLANKS.replace(whole, "\n").into_owned();
    let raw_items: Vec<String> = LIST_ITEM
        .find_iter(&body)
        .filter_map(|m| m.ok().map(|m| m.as_str().to_string()))
        .collect();
    let completed = st.completed.clone();
    let mut last_was_paragraph = false;
    let mut items = vec![];
    let count = raw_items.len();
    for (index, item) in raw_items.iter().enumerate() {
        let spaces = LIST_BULLET.find(item).ok().flatten().map(|m| m.as_str().len()).unwrap_or(1).max(1);
        let indent = Regex::new(&format!("(?m)^ {{1,{spaces}}}")).ok()?;
        let dedented = indent.replace_all(item, "").into_owned();
        let content = LIST_BULLET.replace(&dedented, "").into_owned();
        let is_paragraph = content.contains("\n\n") || (index == count - 1 && last_was_paragraph);
        last_was_paragraph = is_paragraph;

        let depth = st.list_depth;
        st.list_depth += 1;
        st.parse_paragraphs = is_paragraph;
        st.completed = completed.clone();
        let text = LIST_ITEM_TAIL
            .replace(&content, if is_paragraph { "\n\n" } else { "" })
            .into_owned();
        let parsed = parse_inner(&text, st, f);
        st.list_depth = depth;
        st.parse_paragraphs = false;
        items.push(Value::Array(parsed));
    }
    Some((
        whole.len(),
        json!({"t":"list","ordered":ordered,"start":start,"depth":st.list_depth + 1,"items":items}),
    ))
}

re!(PARAGRAPH, r"^((?:[^\n]|\n(?! *\n))+)(?:\n *)+\n");
fn paragraph(src: &str, st: &mut State, f: Features) -> Capture {
    if !st.parse_paragraphs {
        return None;
    }
    let c = caps(&PARAGRAPH, src)?;
    st.parse_paragraphs = false;
    let content = parse_inner(group(&c, 1)?, st, f);
    st.parse_paragraphs = true;
    Some((c.get(0)?.end(), json!({"t":"p","c":content})))
}

// ── inline rules ─────────────────────────────────────────────────────────

re!(ESCAPE, r"^\\([^\d\sA-Za-z])");
fn escape(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&ESCAPE, src)?;
    Some((c.get(0)?.end(), json!({"t":"text","v":group(&c,1)?})))
}

fn parse_url(s: &str) -> Option<String> {
    url::Url::parse(s).ok().map(|u| u.to_string())
}

re!(ANGLE_LINK, r"^<([^ :>]+:\/[^ >]+)>");
fn angle_link(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&ANGLE_LINK, src)?;
    let url = parse_url(group(&c, 1)?)?;
    Some((c.get(0)?.end(), json!({"t":"link","url":url})))
}

re!(AUTO_LINK, r#"^(?:discohook|https?):\/\/[^\s<]+[^\s"',.:;<\]]"#);
re!(AUTO_LINK_ANYWHERE, r#"(?:discohook|https?):\/\/[^\s<]+[^\s"',.:;<\]]"#);
fn auto_link_capture(src: &str) -> Option<String> {
    let m = AUTO_LINK.find(src).ok().flatten()?;
    let mut url = m.as_str().to_string();
    let open = url.matches('(').count();
    let mut close = url.matches(')').count();
    while url.ends_with(')') && close > open {
        url.pop();
        close -= 1;
    }
    url::Url::parse(&url).ok()?;
    Some(url)
}
fn auto_link(src: &str, _: &mut State, _: Features) -> Capture {
    let url = auto_link_capture(src)?;
    Some((url.len(), json!({"t":"link","url":url})))
}

re!(
    MASKED_LINK,
    r#"(?s)^\[((?:\[[^\]]*\]|[^\[\]]|\](?=[^\[]*\]))*)\]\(\s*<?((?:\([^)]*\)|[^\s\\]|\\.)*?)>?(?:\s+['"](.*?)['"])?\s*\)"#
);
re!(INVITE_RESOLVABLE, r"^(https://)?((?:www\.)?(discord(?:app)?\.com/invite)|(discord\.gg))/(.+)");
fn masked_link(src: &str, st: &mut State, f: Features) -> Capture {
    let c = caps(&MASKED_LINK, src)?;
    let whole = group(&c, 0)?;
    let label = group(&c, 1).unwrap_or("");
    let target = group(&c, 2).unwrap_or("");
    let invalid = Some((whole.len(), json!({"t":"text","v":whole})));
    if label.trim().is_empty() || url::Url::parse(label).is_ok() || INVITE_RESOLVABLE.is_match(label).unwrap_or(false) {
        return invalid;
    }
    let url = parse_url(target)?;
    let content = parse_inner(label, st, f);
    let mut node = json!({"t":"link","url":url,"c":content});
    if let Some(title) = group(&c, 3) {
        node["title"] = json!(title);
    }
    Some((whole.len(), node))
}

fn wrap(re: &Regex, kind: &str, src: &str, st: &mut State, f: Features, groups: &[usize]) -> Capture {
    let c = caps(re, src)?;
    let inner = groups.iter().find_map(|&g| group(&c, g).filter(|s| !s.is_empty()))?;
    let content = parse_inner(inner, st, f);
    Some((c.get(0)?.end(), json!({"t":kind,"c":content})))
}

re!(
    EMPHASIS,
    r"(?s)^\b_((?:__|\\.|[^\\_])+?)_\b|^\*(?=\S)((?:\*\*|\\.|\s+(?:\\.|[^\s*\\]|\*\*)|[^\s*\\])+?)\*(?!\*)"
);
fn emphasis(src: &str, st: &mut State, f: Features) -> Capture {
    wrap(&EMPHASIS, "i", src, st, f, &[2, 1])
}
re!(STRONG, r"(?s)^\*\*((?:\\.|[^\\])+?)\*\*(?!\*)");
fn strong(src: &str, st: &mut State, f: Features) -> Capture {
    wrap(&STRONG, "b", src, st, f, &[1])
}
re!(UNDERLINE, r"(?s)^__((?:\\.|[^\\])+?)__(?!_)");
fn underline(src: &str, st: &mut State, f: Features) -> Capture {
    wrap(&UNDERLINE, "u", src, st, f, &[1])
}
re!(STRIKE, r"(?s)^~~(.+?)~~(?!_)");
fn strike(src: &str, st: &mut State, f: Features) -> Capture {
    wrap(&STRIKE, "s", src, st, f, &[1])
}
re!(SPOILER, r"(?s)^\|\|(.+?)\|\|");
fn spoiler(src: &str, st: &mut State, f: Features) -> Capture {
    wrap(&SPOILER, "spoiler", src, st, f, &[1])
}

re!(INLINE_CODE, r"(?s)^(`+)(.*?[^`])\1(?!`)");
fn inline_code(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&INLINE_CODE, src)?;
    Some((c.get(0)?.end(), json!({"t":"code","v":group(&c,2)?})))
}

re!(BREAK, r"^ {2,}\n");
fn line_break(src: &str, _: &mut State, _: Features) -> Capture {
    let m = BREAK.find(src).ok().flatten()?;
    Some((m.end(), json!({"t":"br"})))
}

re!(TIMESTAMP, r"^<t:(-?\d+)(?::([DFRTdft]))?>");
fn timestamp(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&TIMESTAMP, src)?;
    let ts: i64 = group(&c, 1)?.parse().ok()?;
    // JS Date range: ±8.64e15 ms
    if ts.unsigned_abs() > 8_640_000_000_000 {
        return None;
    }
    Some((c.get(0)?.end(), json!({"t":"time","ts":ts,"f":group(&c,2).unwrap_or("f")})))
}

re!(GLOBAL_MENTION, r"^@everyone|^@here");
fn global_mention(src: &str, _: &mut State, _: Features) -> Capture {
    let m = GLOBAL_MENTION.find(src).ok().flatten()?;
    Some((m.end(), json!({"t":"mention","kind":&m.as_str()[1..]})))
}

re!(GUILD_SECTION, r"^<id:(guide|browse|customize|linked-roles)>");
fn guild_section(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&GUILD_SECTION, src)?;
    Some((c.get(0)?.end(), json!({"t":"mention","kind":group(&c,1)?})))
}

fn id_mention(re: &Regex, kind: &str, src: &str) -> Capture {
    let c = caps(re, src)?;
    Some((c.get(0)?.end(), json!({"t":"mention","kind":kind,"id":group(&c,1)?})))
}
re!(CHANNEL_MENTION, r"^<#(\d+)>");
fn channel_mention(src: &str, _: &mut State, _: Features) -> Capture {
    id_mention(&CHANNEL_MENTION, "channel", src)
}
re!(MEMBER_MENTION, r"^<@!?(\d+)>");
fn member_mention(src: &str, _: &mut State, _: Features) -> Capture {
    id_mention(&MEMBER_MENTION, "user", src)
}
re!(ROLE_MENTION, r"^<@&(\d+)>");
fn role_mention(src: &str, _: &mut State, _: Features) -> Capture {
    id_mention(&ROLE_MENTION, "role", src)
}

re!(COMMAND_MENTION, r"^</((?:[-_\p{L}\p{N}]{1,32})(?: [-_\p{L}\p{N}]{1,32}){0,2}):(\d+)>");
fn command_mention(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&COMMAND_MENTION, src)?;
    Some((c.get(0)?.end(), json!({"t":"mention","kind":"command","name":group(&c,1)?,"id":group(&c,2)?})))
}

re!(CUSTOM_EMOJI, r"^<(a)?:(\w+):(\d+)>");
fn custom_emoji(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&CUSTOM_EMOJI, src)?;
    Some((
        c.get(0)?.end(),
        json!({"t":"emoji","name":group(&c,2)?,"id":group(&c,3)?,"animated":c.get(1).is_some()}),
    ))
}

re!(TEXT, r"^(?:[\p{L}\p{M}\p{N}\p{Z}]+|¯\\_\(ツ\)_/¯)");
fn text(src: &str, _: &mut State, _: Features) -> Capture {
    let first_len = src.chars().next().map(char::len_utf8).unwrap_or(1);
    let Some(m) = TEXT.find(src).ok().flatten() else {
        return Some((first_len, json!({"t":"text","v":&src[..first_len]})));
    };
    let mut end = m.end();
    // Stop before an auto-link that starts inside this run of letters.
    if let Some(u) = AUTO_LINK_ANYWHERE.find(src).ok().flatten() {
        if u.start() > 0 && u.start() < end && auto_link_capture(&src[u.start()..]).is_some() {
            end = u.start();
        }
    }
    Some((end, json!({"t":"text","v":&src[..end]})))
}

const FULL_RULES: &[Rule] = &[
    heading, footing, code_block, inline_code, block_quote, list, paragraph, escape, angle_link, auto_link,
    masked_link, emphasis, strong, underline, strike, line_break, spoiler, timestamp, global_mention,
    guild_section, channel_mention, member_mention, role_mention, command_mention, custom_emoji, text,
];

const TITLE_RULES: &[Rule] = &[
    inline_code, paragraph, escape, angle_link, auto_link, emphasis, strong, underline, strike, line_break,
    spoiler, timestamp, channel_mention, custom_emoji, text,
];

fn parse_inner(content: &str, st: &mut State, f: Features) -> Vec<Value> {
    let rules = match f {
        Features::Full => FULL_RULES,
        Features::Title => TITLE_RULES,
    };
    let mut nodes: Vec<Value> = vec![];
    let mut source = content;
    while !source.is_empty() {
        let mut matched = false;
        for rule in rules {
            let completed = st.completed.clone();
            if let Some((size, node)) = rule(source, st, f) {
                // `size` is always on a char boundary: it comes from regex
                // match ends or full chars.
                let first = source.chars().next().map(char::len_utf8).unwrap_or(1);
                let mut size = size.clamp(first, source.len());
                while !source.is_char_boundary(size) {
                    size += 1;
                }
                st.completed = completed + &source[..size];
                source = &source[size..];
                push_merged(&mut nodes, node);
                matched = true;
                break;
            }
        }
        if !matched {
            // unreachable in practice: `text` always matches
            break;
        }
    }
    nodes
}

fn push_merged(nodes: &mut Vec<Value>, node: Value) {
    if node["t"] == "text" {
        if let Some(last) = nodes.last_mut() {
            if last["t"] == "text" {
                let merged = format!("{}{}", last["v"].as_str().unwrap_or(""), node["v"].as_str().unwrap_or(""));
                last["v"] = Value::String(merged);
                return;
            }
        }
    }
    nodes.push(node);
}

pub fn parse(content: &str, features: Features) -> Vec<Value> {
    let mut st = State { completed: String::new(), in_quote: false, list_depth: 0, parse_paragraphs: false };
    parse_inner(content.trim(), &mut st, features)
}

/// True when the content only consists of (at most 30) emojis and
/// whitespace: Discord then renders them "jumbo".
pub fn is_jumbo(nodes: &[Value]) -> bool {
    let mut count = 0;
    for n in nodes {
        match n["t"].as_str() {
            Some("emoji") => count += 1,
            Some("text") => {
                for ch in n["v"].as_str().unwrap_or("").chars() {
                    if ch.is_whitespace() {
                        continue;
                    }
                    if is_emoji_char(ch) {
                        if !matches!(ch, '\u{200D}' | '\u{FE0F}' | '\u{1F3FB}'..='\u{1F3FF}') {
                            count += 1;
                        }
                    } else {
                        return false;
                    }
                }
            }
            _ => return false,
        }
    }
    count > 0 && count <= 30
}

fn is_emoji_char(c: char) -> bool {
    matches!(c,
        '\u{1F000}'..='\u{1FAFF}' | '\u{2600}'..='\u{27BF}' | '\u{2B00}'..='\u{2BFF}' |
        '\u{2190}'..='\u{21FF}' | '\u{2300}'..='\u{23FF}' | '\u{3030}' | '\u{303D}' | '\u{3297}' | '\u{3299}' |
        '\u{200D}' | '\u{FE0F}' | '\u{20E3}' | '\u{E0020}'..='\u{E007F}' | '\u{00A9}' | '\u{00AE}')
}

#[cfg(test)]
mod tests {
    use super::*;

    fn p(s: &str) -> Value {
        Value::Array(parse(s, Features::Full))
    }

    #[test]
    fn inline_styles() {
        let v = p("**bold** *it* __u__ ~~s~~ ||sp|| `c`");
        let kinds: Vec<_> = v.as_array().unwrap().iter().map(|n| n["t"].as_str().unwrap().to_string()).collect();
        assert_eq!(kinds, ["b", "text", "i", "text", "u", "text", "s", "text", "spoiler", "text", "code"]);
        assert_eq!(v[0]["c"][0]["v"], "bold");
    }

    #[test]
    fn nested_bold_italic() {
        let v = p("***both***");
        assert_eq!(v[0]["t"], "i");
        assert_eq!(v[0]["c"][0]["t"], "b");
    }

    #[test]
    fn headings_subtext_and_quotes() {
        let v = p("# Title\n-# small\n> quoted\nafter");
        assert_eq!(v[0]["t"], "h");
        assert_eq!(v[0]["l"], 1);
        assert_eq!(v[1]["t"], "sub");
        assert_eq!(v[2]["t"], "quote");
        assert_eq!(v[3]["v"], "after");
        // heading only at line start
        let v = p("a # not");
        assert_eq!(v[0]["t"], "text");
    }

    #[test]
    fn code_block_with_language() {
        let v = p("```rust\nfn main() {}\n```");
        assert_eq!(v[0]["t"], "pre");
        assert_eq!(v[0]["lang"], "rust");
        assert_eq!(v[0]["v"], "fn main() {}");
    }

    #[test]
    fn lists() {
        let v = p("- one\n- two\n  - nested\nafter");
        assert_eq!(v[0]["t"], "list");
        assert_eq!(v[0]["items"].as_array().unwrap().len(), 2);
        assert_eq!(v[0]["items"][1][1]["t"], "list");
        assert_eq!(v[1]["v"], "after");
        let v = p("3. a\n4. b");
        assert_eq!(v[0]["ordered"], true);
        assert_eq!(v[0]["start"], 3);
    }

    #[test]
    fn links_and_mentions() {
        let v = p("see [docs](https://discord.com) and https://example.com/a_(b) <@123> <@&456> <#789> @everyone <t:1700000000:R> <:wave:111222333444555666>");
        let types: Vec<_> = v.as_array().unwrap().iter().map(|n| n["t"].as_str().unwrap().to_string()).collect();
        assert!(types.contains(&"link".to_string()));
        let links: Vec<_> = v.as_array().unwrap().iter().filter(|n| n["t"] == "link").collect();
        assert_eq!(links[0]["url"], "https://discord.com/");
        assert_eq!(links[0]["c"][0]["v"], "docs");
        assert_eq!(links[1]["url"], "https://example.com/a_(b)");
        let mentions: Vec<_> = v.as_array().unwrap().iter().filter(|n| n["t"] == "mention").map(|n| n["kind"].as_str().unwrap()).collect();
        assert_eq!(mentions, ["user", "role", "channel", "everyone"]);
        assert!(v.as_array().unwrap().iter().any(|n| n["t"] == "time" && n["f"] == "R"));
        assert!(v.as_array().unwrap().iter().any(|n| n["t"] == "emoji" && n["name"] == "wave"));
    }

    #[test]
    fn masked_links_disabled_in_titles() {
        let v = Value::Array(parse("[x](https://a.b)", Features::Title));
        assert_eq!(v[0]["t"], "text");
    }

    #[test]
    fn unicode_and_escapes() {
        let v = p("héllo 👋 \\*not italic\\*");
        assert_eq!(v.as_array().unwrap().len(), 1);
        assert_eq!(v[0]["v"], "héllo 👋 *not italic*");
    }

    #[test]
    fn jumbo() {
        assert!(is_jumbo(&parse("👋 🎉", Features::Full)));
        assert!(is_jumbo(&parse("<:a:123456789012345678>", Features::Full)));
        assert!(!is_jumbo(&parse("hi 👋", Features::Full)));
    }
}
