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

/// What the rules need to know of the text already parsed: whether we are
/// at the start of a line / of a block. Kept as a few flags (not the text
/// itself): copying and re-scanning the whole parsed text at every token
/// made parsing quadratic (≈0.2 s for 4 000 characters).
#[derive(Clone, Copy)]
struct Done {
    /// Something was parsed already.
    started: bool,
    /// It contains a line break.
    newline: bool,
    /// Nothing after its last line break (or nothing at all).
    tail_empty: bool,
    /// Only spaces after its last line break.
    tail_blank: bool,
}

impl Done {
    const NONE: Done = Done { started: false, newline: false, tail_empty: true, tail_blank: true };

    fn append(&mut self, s: &str) {
        if s.is_empty() {
            return;
        }
        self.started = true;
        match s.rfind('\n') {
            Some(at) => {
                let t = &s[at + 1..];
                self.newline = true;
                self.tail_empty = t.is_empty();
                self.tail_blank = t.bytes().all(|b| b == b' ');
            }
            None => {
                self.tail_empty = false;
                self.tail_blank = self.tail_blank && s.bytes().all(|b| b == b' ');
            }
        }
    }

    /// `\n$|^$` on the parsed text.
    fn at_line_start(&self) -> bool {
        self.tail_empty
    }

    /// `^$|\n *$` on the parsed text.
    fn at_block_start(&self) -> bool {
        !self.started || (self.newline && self.tail_blank)
    }
}

struct State {
    completed: Done,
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


// ── block rules ──────────────────────────────────────────────────────────

re!(HEADING, r"^ *(#{1,3})[ \t]+((?!#+)[^\n]+?)#*[ \t]*(?:\n|$)");
fn heading(src: &str, st: &mut State, f: Features) -> Capture {
    if !st.completed.at_line_start() {
        return None;
    }
    let c = caps(&HEADING, src)?;
    let content = parse_inner(group(&c, 2)?.trim(), st, f);
    Some((c.get(0)?.end(), json!({"t":"h","l":group(&c,1)?.len(),"c":content})))
}

re!(FOOTING, r"^-# +((?!(-#)+)[^\n]+?) *(?:\n|$)");
fn footing(src: &str, st: &mut State, f: Features) -> Capture {
    if !st.completed.at_line_start() {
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
    if st.in_quote || !st.completed.at_block_start() {
        return None;
    }
    let c = caps(&BLOCK_QUOTE, src)?;
    let whole = group(&c, 0)?;
    let inner = match group(&c, 1) {
        Some(rest) => rest.to_string(),
        // the newline ending the last quoted line is not part of the quote
        None => QUOTE_PREFIX.replace_all(whole.strip_suffix('\n').unwrap_or(whole), "").into_owned(),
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
    if st.list_depth > 10 || !st.completed.at_block_start() {
        return None;
    }
    let c = caps(&LIST, src)?;
    let bullet = group(&c, 2)?;
    let ordered = bullet.len() > 1;
    let whole = same_kind_part(group(&c, 0)?, group(&c, 1)?.len(), ordered);
    let start: u64 = bullet.trim_end_matches('.').parse::<u64>().unwrap_or(1).clamp(1, 1_000_000_000);

    let body = LIST_TRAILING_BLANKS.replace(whole, "\n").into_owned();
    let raw_items: Vec<String> = LIST_ITEM
        .find_iter(&body)
        .filter_map(|m| m.ok().map(|m| m.as_str().to_string()))
        .collect();
    let completed = st.completed;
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
        st.completed = completed;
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

/// The list stops where an item of the other kind (numbered / bulleted)
/// starts at the same indentation: Discord shows two lists.
fn same_kind_part(whole: &str, indent: usize, ordered: bool) -> &str {
    let mut at = whole.find('\n').map(|n| n + 1).unwrap_or(whole.len());
    while at < whole.len() {
        let line = &whole[at..];
        let spaces = line.len() - line.trim_start_matches(' ').len();
        if spaces == indent {
            if let Some(m) = LIST_BULLET.find(line).ok().flatten() {
                let other = m.as_str().trim().len() > 1;
                if other != ordered {
                    return &whole[..at];
                }
            }
        }
        at += line.find('\n').map(|n| n + 1).unwrap_or(line.len());
    }
    whole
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
re!(LINK_START, r"(?:discohook|https?)://");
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
    // The target's pieces can't overlap (a "(…)" group, any other char but
    // ( ) < > \ and spaces, or an escape): no backtracking there, which
    // took seconds on texts like "[a](" repeated.
    r#"(?s)^\[((?:\[[^\]]*\]|[^\[\]]|\](?=[^\[]*\]))*)\]\(\s*<?((?:\([^)\s]*\)|[^\s\\()<>]|\\.)*)>?(?:\s+['"](.*?)['"])?\s*\)"#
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
    Some((c.get(0)?.end(), json!({"t":"code","v":code_padding(group(&c,2)?)})))
}

/// ``` `` `x` `` ``` shows `` `x` ``: a space next to the backticks only
/// makes room for a backtick inside (same rule as Discord).
fn code_padding(v: &str) -> &str {
    let mut v = v;
    if v.starts_with(' ') && v.trim_start().starts_with('`') {
        v = &v[1..];
    }
    if v.ends_with(' ') && v.trim_end().ends_with('`') {
        v = &v[..v.len() - 1];
    }
    v
}

re!(BREAK, r"^ {2,}\n");
fn line_break(src: &str, _: &mut State, _: Features) -> Capture {
    let m = BREAK.find(src).ok().flatten()?;
    Some((m.end(), json!({"t":"br"})))
}

re!(TIMESTAMP, r"^<t:(-?\d+)(?::([DFRSTdfst]))?>");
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

re!(GUILD_SECTION, r"^<id:(guide|browse|customize|linked-roles)(?::(\d+))?>");
fn guild_section(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&GUILD_SECTION, src)?;
    let kind = group(&c, 1)?;
    // only linked roles take an id (a given role's menu)
    if group(&c, 2).is_some() && kind != "linked-roles" {
        return None;
    }
    Some((c.get(0)?.end(), json!({"t":"mention","kind":kind})))
}

// `<@$id>`: a game.
re!(GAME_MENTION, r"^<@\$(\d+)>");
fn game_mention(src: &str, _: &mut State, _: Features) -> Capture {
    id_mention(&GAME_MENTION, "game", src)
}

// `<hello@dfr.gg>` / `<mailto:…>`: an e-mail link, shown as the address.
re!(EMAIL_LINK, r"^<(mailto:)?([^\s@<>:]+@[^\s@<>?]+\.[^\s@<>?]+)(\?[^\s<>]*)?>");
fn email_link(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&EMAIL_LINK, src)?;
    let addr = group(&c, 2)?;
    let url = format!("mailto:{addr}{}", group(&c, 3).unwrap_or(""));
    Some((c.get(0)?.end(), json!({"t":"link","url":url,"c":[{"t":"text","v":addr}]})))
}

// `<+33 1 23 45 67 89>`, `<tel:…>`, `<sms:…>`: a phone link, shown as the number.
re!(PHONE_LINK, r"^<(tel:|sms:)?(\+?[\d][\d ().-]{4,}\d)>");
fn phone_link(src: &str, _: &mut State, _: Features) -> Capture {
    let c = caps(&PHONE_LINK, src)?;
    let shown = group(&c, 2)?;
    if group(&c, 1).is_none() && !shown.starts_with('+') {
        return None; // a bare number needs + (or tel: / sms:)
    }
    let scheme = group(&c, 1).unwrap_or("tel:");
    let digits: String = shown.chars().filter(|ch| ch.is_ascii_digit() || *ch == '+').collect();
    Some((c.get(0)?.end(), json!({"t":"link","url":format!("{scheme}{digits}"),"c":[{"t":"text","v":shown}]})))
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
    // Stop before an auto-link that starts inside this run of letters. Only
    // the run and the "://" after it are searched (not the whole rest of the
    // text at every word, which was quadratic).
    let mut window = (end + 3).min(src.len());
    while !src.is_char_boundary(window) {
        window += 1;
    }
    if let Some(u) = LINK_START.find(&src[..window]).ok().flatten() {
        if u.start() > 0 && u.start() < end && auto_link_capture(&src[u.start()..]).is_some() {
            end = u.start();
        }
    }
    Some((end, json!({"t":"text","v":&src[..end]})))
}

/// A rule and the characters its match can start with ("" = any).
///
/// fancy-regex can't anchor a pattern with lookarounds: when `^…` fails at
/// the start, it still tries every later position, so each rule cost the
/// length of the whole remaining text at every token (quadratic). A rule is
/// only tried where its first character can be.
type Ruled = (Rule, &'static str);

const LT: &str = "<";

const FULL_RULES: &[Ruled] = &[
    (heading, " #"), (footing, "-"), (code_block, "`"), (inline_code, "`"), (block_quote, " >"),
    (list, " -*0123456789"), (paragraph, ""), (escape, "\\"), (angle_link, LT), (email_link, LT), (phone_link, LT),
    (auto_link, "hd"), (masked_link, "["), (emphasis, "*_"), (strong, "*"), (underline, "_"), (strike, "~"),
    (line_break, " "), (spoiler, "|"), (timestamp, LT), (global_mention, "@"), (guild_section, LT),
    (channel_mention, LT), (member_mention, LT), (role_mention, LT), (game_mention, LT), (command_mention, LT),
    (custom_emoji, LT), (text, ""),
];

const TITLE_RULES: &[Ruled] = &[
    (inline_code, "`"), (paragraph, ""), (escape, "\\"), (angle_link, LT), (email_link, LT), (phone_link, LT),
    (auto_link, "hd"), (emphasis, "*_"), (strong, "*"), (underline, "_"), (strike, "~"), (line_break, " "),
    (spoiler, "|"), (timestamp, LT), (channel_mention, LT), (custom_emoji, LT), (text, ""),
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
        let first = source.as_bytes()[0];
        for (rule, starts) in rules {
            if !starts.is_empty() && !starts.as_bytes().contains(&first) {
                continue;
            }
            let completed = st.completed;
            if let Some((size, node)) = rule(source, st, f) {
                // `size` is always on a char boundary: it comes from regex
                // match ends or full chars.
                let first = source.chars().next().map(char::len_utf8).unwrap_or(1);
                let mut size = size.clamp(first, source.len());
                while !source.is_char_boundary(size) {
                    size += 1;
                }
                st.completed = completed;
                st.completed.append(&source[..size]);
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


// ── live highlighting (inputs) ──────────────────────────────────────────

/// A styled range of the *source* text, so an input can show the real
/// rendering while keeping the markers visible (like Discord's composer).
/// Offsets are UTF-16 code units (what Android text uses).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MdSpan {
    pub start: u32,
    pub end: u32,
    /// mk (marker), b, i, u, s, spoiler, code, pre, h1, h2, h3, sub, quote,
    /// list, link, mention, emoji, time
    pub kind: String,
}

re!(HL_QUOTE_ALL, r"^ *>>> +");
re!(HL_QUOTE_LINE, r"^ *> +");
re!(HL_LIST, r"^ *(?:[*-]|\d+\.) +(?=\S)");

struct Hl<'a> {
    full: &'a str,
    f: Features,
    out: Vec<(usize, usize, &'static str)>,
}

impl Hl<'_> {
    fn push(&mut self, s: usize, e: usize, k: &'static str) {
        if e > s {
            self.out.push((s, e, k));
        }
    }

    /// `full[start..end]`: line rules (headings, quotes, lists…) when `lines`.
    fn run(&mut self, start: usize, end: usize, lines: bool) {
        let mut pos = start;
        while pos < end {
            if lines && (pos == 0 || self.full.as_bytes()[pos - 1] == b'\n') {
                let n = self.line(pos, end);
                if n > 0 {
                    pos += n;
                    continue;
                }
            }
            pos += self.inline(pos, end).max(1);
            while pos < end && !self.full.is_char_boundary(pos) {
                pos += 1;
            }
        }
    }

    /// Start of a line: quote prefix, then heading / subtext / list bullet.
    fn line(&mut self, pos: usize, end: usize) -> usize {
        let src = &self.full[pos..end];
        let mut p = 0;
        if let Some(m) = HL_QUOTE_ALL.find(src).ok().flatten().or_else(|| HL_QUOTE_LINE.find(src).ok().flatten()) {
            self.push(pos, pos + m.end(), "quote");
            p = m.end();
        }
        let rest = &src[p..];
        let at = pos + p;
        if let Some(c) = caps(&HEADING, rest) {
            let (hashes, content) = (c.get(1).unwrap(), c.get(2).unwrap());
            self.push(at, at + content.start(), "mk");
            self.push(at + content.start(), at + content.end(), ["h1", "h2", "h3"][hashes.as_str().len().clamp(1, 3) - 1]);
            self.run(at + content.start(), at + content.end(), false);
            return p + content.end();
        }
        if let Some(c) = caps(&FOOTING, rest) {
            let content = c.get(1).unwrap();
            self.push(at, at + content.start(), "mk");
            self.push(at + content.start(), at + content.end(), "sub");
            self.run(at + content.start(), at + content.end(), false);
            return p + content.end();
        }
        if let Some(m) = HL_LIST.find(rest).ok().flatten() {
            self.push(at, at + m.end(), "list");
            return p + m.end();
        }
        p
    }

    /// `**x**` and co: markers dimmed, content styled and highlighted inside.
    fn wrap(&mut self, re: &Regex, kind: &'static str, pos: usize, src: &str, groups: &[usize]) -> Option<usize> {
        let c = caps(re, src)?;
        let inner = groups.iter().find_map(|&g| c.get(g).filter(|m| !m.as_str().is_empty()))?;
        let whole = c.get(0)?;
        self.push(pos, pos + inner.start(), "mk");
        self.push(pos + inner.end(), pos + whole.end(), "mk");
        self.push(pos + inner.start(), pos + inner.end(), kind);
        self.run(pos + inner.start(), pos + inner.end(), false);
        Some(whole.end())
    }

    fn whole(&mut self, re: &Regex, kind: &'static str, pos: usize, src: &str) -> Option<usize> {
        let m = re.find(src).ok().flatten()?;
        self.push(pos, pos + m.end(), kind);
        Some(m.end())
    }

    /// One inline token at `pos`, in the parser's rule order. Returns its length.
    fn inline(&mut self, pos: usize, end: usize) -> usize {
        let src = &self.full[pos..end];
        let full = self.f == Features::Full;
        // same first-character guard as the parser (see `Ruled`)
        let b = src.as_bytes().first().copied().unwrap_or(0);
        if !b"`\\<hd[*_~|@".contains(&b) {
            return text(src, &mut State { completed: Done::NONE, in_quote: false, list_depth: 0, parse_paragraphs: false }, self.f)
                .map_or(1, |(n, _)| n);
        }
        if full && b == b'`' {
            if let Some(c) = caps(&CODE_BLOCK, src) {
                let m = c.get(0).unwrap();
                self.push(pos, pos + m.end(), "pre");
                let body = c.get(2).map_or(pos + 3, |g| pos + g.start());
                self.push(pos, body, "mk"); // ``` and the language
                self.push(pos + m.end() - 3, pos + m.end(), "mk");
                // the code's own colours, as in the preview
                if let (Some(lang), Some(code)) = (c.get(1), c.get(2)) {
                    let at = pos + code.start();
                    if lang.as_str().eq_ignore_ascii_case("ansi") {
                        for (s, e, k) in crate::codehl::ansi_raw(code.as_str()) {
                            self.push(at + s, at + e, k);
                        }
                    } else {
                        for (s, e, k) in crate::codehl::highlight_bytes(code.as_str(), lang.as_str()) {
                            self.push(at + s, at + e, token_kind(k));
                        }
                    }
                }
                return m.end();
            }
        }
        if b == b'`' {
        if let Some(c) = caps(&INLINE_CODE, src) {
            let (m, ticks) = (c.get(0).unwrap(), c.get(1).unwrap().as_str().len());
            self.push(pos, pos + ticks, "mk");
            self.push(pos + ticks, pos + m.end() - ticks, "code");
            self.push(pos + m.end() - ticks, pos + m.end(), "mk");
            return m.end();
        }
        }
        if b == b'\\' {
        if let Some(c) = caps(&ESCAPE, src) {
            self.push(pos, pos + 1, "mk");
            return c.get(0).unwrap().end();
        }
        }
        if b == b'<' {
        if let Some(c) = caps(&ANGLE_LINK, src) {
            if group(&c, 1).and_then(parse_url).is_some() {
                let n = c.get(0).unwrap().end();
                self.push(pos, pos + n, "link");
                return n;
            }
        }
        for re in [&*EMAIL_LINK, &*PHONE_LINK] {
            if let Some(c) = caps(re, src) {
                let ok = !std::ptr::eq(re, &*PHONE_LINK) || c.get(1).is_some() || group(&c, 2).is_some_and(|n| n.starts_with('+'));
                if ok {
                    let n = c.get(0).unwrap().end();
                    self.push(pos, pos + n, "link");
                    return n;
                }
            }
        }
        }
        if b == b'h' || b == b'd' {
        if let Some(url) = auto_link_capture(src) {
            self.push(pos, pos + url.len(), "link");
            return url.len();
        }
        }
        if full && b == b'[' {
            if let Some(c) = caps(&MASKED_LINK, src) {
                let whole = c.get(0).unwrap();
                let label = c.get(1).map(|m| m.as_str()).unwrap_or("");
                let ok = !label.trim().is_empty()
                    && url::Url::parse(label).is_err()
                    && !INVITE_RESOLVABLE.is_match(label).unwrap_or(false)
                    && group(&c, 2).and_then(parse_url).is_some();
                if ok {
                    let l = c.get(1).unwrap();
                    self.push(pos, pos + l.start(), "mk");
                    self.push(pos + l.start(), pos + l.end(), "link");
                    self.run(pos + l.start(), pos + l.end(), false);
                    self.push(pos + l.end(), pos + whole.end(), "mk");
                    return whole.end();
                }
            }
        }
        for (re, kind, groups, starts) in [
            (&*EMPHASIS, "i", &[2usize, 1][..], &b"*_"[..]),
            (&*STRONG, "b", &[1][..], &b"*"[..]),
            (&*UNDERLINE, "u", &[1][..], &b"_"[..]),
            (&*STRIKE, "s", &[1][..], &b"~"[..]),
            (&*SPOILER, "spoiler", &[1][..], &b"|"[..]),
        ] {
            if !starts.contains(&b) {
                continue;
            }
            if let Some(n) = self.wrap(re, kind, pos, src, groups) {
                return n;
            }
        }
        if b == b'<' {
        if let Some(c) = caps(&TIMESTAMP, src) {
            if group(&c, 1).and_then(|t| t.parse::<i64>().ok()).is_some_and(|t| t.unsigned_abs() <= 8_640_000_000_000) {
                let n = c.get(0).unwrap().end();
                self.push(pos, pos + n, "time");
                return n;
            }
        }
        }
        let mentions: &[&Regex] = if full {
            &[&GLOBAL_MENTION, &GUILD_SECTION, &CHANNEL_MENTION, &MEMBER_MENTION, &ROLE_MENTION, &GAME_MENTION, &COMMAND_MENTION]
        } else {
            &[&CHANNEL_MENTION]
        };
        if b == b'<' || b == b'@' {
            for re in mentions {
                if let Some(n) = self.whole(re, "mention", pos, src) {
                    return n;
                }
            }
        }
        if b == b'<' {
            if let Some(n) = self.whole(&CUSTOM_EMOJI, "emoji", pos, src) {
                return n;
            }
        }
        // plain text (same run splitting as the parser)
        text(src, &mut State { completed: Done::NONE, in_quote: false, list_depth: 0, parse_paragraphs: false }, self.f)
            .map_or(1, |(n, _)| n)
    }
}

fn token_kind(k: &str) -> &'static str {
    match k {
        "keyword" => "tk-keyword",
        "string" => "tk-string",
        "number" => "tk-number",
        "comment" => "tk-comment",
        "literal" => "tk-literal",
        "built_in" => "tk-built_in",
        "title" => "tk-title",
        "type" => "tk-type",
        "attr" => "tk-attr",
        "variable" => "tk-variable",
        "tag" => "tk-tag",
        "meta" => "tk-meta",
        "addition" => "tk-addition",
        "deletion" => "tk-deletion",
        _ => "tk-section",
    }
}

/// Styled ranges of `content` for live rendering in an input.
pub fn highlight(content: &str, features: Features) -> Vec<MdSpan> {
    let mut hl = Hl { full: content, f: features, out: vec![] };
    hl.run(0, content.len(), features == Features::Full);
    // byte offset → UTF-16 offset
    let mut u16_at = vec![0u32; content.len() + 1];
    let mut acc = 0u32;
    for (i, ch) in content.char_indices() {
        for b in 0..ch.len_utf8() {
            u16_at[i + b] = acc;
        }
        acc += ch.len_utf16() as u32;
    }
    u16_at[content.len()] = acc;
    hl.out
        .into_iter()
        .map(|(s, e, k)| MdSpan { start: u16_at[s], end: u16_at[e.min(content.len())], kind: k.into() })
        .collect()
}

pub fn parse(content: &str, features: Features) -> Vec<Value> {
    let mut st = State { completed: Done::NONE, in_quote: false, list_depth: 0, parse_paragraphs: false };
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

    fn hl(s: &str, f: Features) -> Vec<(u32, u32, String)> {
        highlight(s, f).into_iter().map(|m| (m.start, m.end, m.kind)).collect()
    }

    #[test]
    fn highlight_keeps_markers_and_styles_content() {
        let h = hl("**gras** et *ital*", Features::Full);
        assert!(h.contains(&(0, 2, "mk".into())));
        assert!(h.contains(&(2, 6, "b".into())));
        assert!(h.contains(&(6, 8, "mk".into())));
        assert!(h.contains(&(13, 17, "i".into())));
        // headings, subtext, quotes, lists only in full markdown
        let h = hl("# Titre\n-# petit\n> cité\n- item", Features::Full);
        assert!(h.contains(&(2, 7, "h1".into())));
        assert!(h.contains(&(11, 16, "sub".into())));
        assert!(h.iter().any(|(s, _, k)| *s == 17 && k == "quote"));
        assert!(h.iter().any(|(_, _, k)| k == "list"));
        let h = hl("# Titre <@123>", Features::Title);
        assert!(h.iter().all(|(_, _, k)| k != "h1" && k != "mention"));
        // UTF-16 offsets after an emoji (2 units)
        let h = hl("👋 **a**", Features::Full);
        assert!(h.contains(&(5, 6, "b".into())));
        // links, code, mentions
        let h = hl("`x` [lien](https://a.b) <@123> <t:1700000000:R>", Features::Full);
        assert!(h.contains(&(1, 2, "code".into())));
        assert!(h.iter().any(|(_, _, k)| k == "link"));
        assert!(h.iter().any(|(_, _, k)| k == "mention"));
        assert!(h.iter().any(|(_, _, k)| k == "time"));
    }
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
    fn discord_edge_cases() {
        // bulleted then numbered: two lists
        let v = p("- a\n- b\n1. c\n2. d\nfin");
        assert_eq!((v[0]["t"].as_str(), v[0]["ordered"].as_bool()), (Some("list"), Some(false)));
        assert_eq!(v[0]["items"].as_array().unwrap().len(), 2);
        assert_eq!((v[1]["t"].as_str(), v[1]["ordered"].as_bool()), (Some("list"), Some(true)));
        assert_eq!(v[1]["items"][1][0]["v"], "d");
        // nested numbered list under a bullet stays nested
        let v = p("- a\n  1. x\n- b");
        assert_eq!(v[0]["items"].as_array().unwrap().len(), 2);
        assert_eq!(v[0]["items"][0][1]["ordered"], true);
        // a quote has no trailing empty line
        let v = p("> cité\n> encore\nnormal");
        assert_eq!(v[0]["c"][0]["v"], "cité\nencore");
        // `#` alone on its line is not a heading
        assert_eq!(p("#\ntexte")[0]["t"], "text");
        // double backticks: the padding spaces go
        assert_eq!(p("`` `x` ``")[0]["v"], "`x`");
        assert_eq!(p("`` a ``")[0]["v"], " a ");
    }

    #[test]
    fn wiki_formats() {
        // https://dfr.gg/wiki/interface/salons-textuels/markdown
        let v = p("<t:0:s> <t:0:S> <t:0>");
        let f: Vec<_> = v.as_array().unwrap().iter().filter(|n| n["t"] == "time").map(|n| n["f"].as_str().unwrap().to_string()).collect();
        assert_eq!(f, ["s", "S", "f"]);
        let v = p("<hello@dfr.gg> <mailto:hello@dfr.gg?subject=Sujet> <+33 (0)1 23 45 67 89> <tel:01 23 45 67 89> <sms:+33(0)123456789>");
        let links: Vec<_> = v.as_array().unwrap().iter().filter(|n| n["t"] == "link").collect();
        assert_eq!(links.len(), 5);
        assert_eq!(links[0]["url"], "mailto:hello@dfr.gg");
        assert_eq!(links[0]["c"][0]["v"], "hello@dfr.gg");
        assert_eq!(links[1]["url"], "mailto:hello@dfr.gg?subject=Sujet");
        assert_eq!(links[2]["url"], "tel:+330123456789");
        assert_eq!(links[3]["url"], "tel:0123456789");
        assert_eq!(links[4]["url"], "sms:+330123456789");
        // a bare number without + is not a link
        assert_eq!(p("<0123456>")[0]["t"], "text");
        let v = p("<id:linked-roles:123> <@$1410791091501928458> <id:guide:1>");
        let m: Vec<_> = v.as_array().unwrap().iter().filter(|n| n["t"] == "mention").map(|n| n["kind"].as_str().unwrap().to_string()).collect();
        assert_eq!(m, ["linked-roles", "game"]);
        // masked link with a tooltip and an <url>
        let v = p("[Anciennement discord.fr](<https://dfr.gg> 'DFR')");
        assert_eq!(v[0]["t"], "link");
        assert_eq!(v[0]["title"], "DFR");
    }

    #[test]
    fn code_blocks_are_coloured_in_inputs() {
        let h = hl("```js\nconst a = 1;\n```", Features::Full);
        assert!(h.contains(&(6, 11, "tk-keyword".into())));
        assert!(h.contains(&(16, 17, "tk-number".into())));
        // no language: no colours
        assert!(!hl("```\nconst a\n```", Features::Full).iter().any(|(_, _, k)| k.starts_with("tk-")));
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


