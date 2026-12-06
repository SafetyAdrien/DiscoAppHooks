//! Syntax colouring of code blocks (```` ```lang ````), the way Discord does
//! it with highlight.js and its Solarized colours, for the common languages;
//! plus `diff` (added / removed lines) and `ansi` (colour escape codes).
//!
//! Token kinds (hljs classes): `keyword`, `string`, `number`, `comment`,
//! `literal`, `built_in`, `title` (defined function), `type` (class name,
//! type), `attr` (JSON / YAML keys, CSS properties, HTML attributes),
//! `variable`, `tag` (HTML tag name), `meta` (preprocessor, decorators),
//! `addition`, `deletion`, `section` (diff hunk).

use serde::Serialize;

/// A coloured range of the code. Offsets are UTF-16 code units.
#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize)]
pub struct CodeSpan {
    pub start: u32,
    pub end: u32,
    pub kind: String,
}

/// A run of `ansi` text: escape codes removed, colours as RGB.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AnsiSpan {
    pub start: u32,
    pub end: u32,
    pub fg: Option<u32>,
    pub bg: Option<u32>,
    pub bold: bool,
    pub underline: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AnsiText {
    /// The text without its escape codes.
    pub text: String,
    pub spans: Vec<AnsiSpan>,
}

struct Lang {
    keywords: &'static [&'static str],
    literals: &'static [&'static str],
    built_ins: &'static [&'static str],
    line_comments: &'static [&'static str],
    block_comment: Option<(&'static str, &'static str)>,
    quotes: &'static [char],
    /// Keywords followed by a defined name (`def foo`, `fn foo`…) → `title`.
    definers: &'static [&'static str],
    /// Keywords followed by a type name (`class Foo`) → `type`.
    type_definers: &'static [&'static str],
    case_insensitive: bool,
    /// `$name` is a variable (shell, PHP, Perl…).
    dollar_vars: bool,
    /// `@name` is metadata (decorators, annotations).
    at_meta: bool,
    /// `#…` at line start is a preprocessor line (C family).
    hash_meta: bool,
    /// Capitalised identifiers are types (Rust, Java, Kotlin, Swift, C#, Go…).
    caps_types: bool,
}

const C_LIKE: Lang = Lang {
    keywords: &[],
    literals: &["true", "false", "null"],
    built_ins: &[],
    line_comments: &["//"],
    block_comment: Some(("/*", "*/")),
    quotes: &['"', '\''],
    definers: &[],
    type_definers: &["class", "struct", "interface", "enum"],
    case_insensitive: false,
    dollar_vars: false,
    at_meta: false,
    hash_meta: false,
    caps_types: false,
};

const JS: Lang = Lang {
    keywords: &[
        "as", "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do",
        "else", "export", "extends", "finally", "for", "from", "function", "get", "if", "import", "in", "instanceof", "let",
        "new", "of", "return", "set", "static", "super", "switch", "this", "throw", "try", "typeof", "var", "void", "while",
        "with", "yield", "type", "interface", "enum", "implements", "private", "public", "protected", "readonly", "declare",
        "namespace", "abstract", "keyof",
    ],
    literals: &["true", "false", "null", "undefined", "NaN", "Infinity"],
    built_ins: &[
        "console", "window", "document", "Math", "JSON", "Promise", "Array", "Object", "String", "Number", "Boolean", "Map",
        "Set", "Date", "Error", "RegExp", "Symbol", "require", "module", "exports", "process", "globalThis", "fetch",
        "setTimeout", "setInterval", "parseInt", "parseFloat",
    ],
    quotes: &['"', '\'', '`'],
    definers: &["function"],
    at_meta: true,
    ..C_LIKE
};

const PY: Lang = Lang {
    keywords: &[
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else", "except",
        "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
        "return", "try", "while", "with", "yield", "match", "case",
    ],
    literals: &["True", "False", "None"],
    built_ins: &[
        "print", "len", "range", "int", "str", "float", "list", "dict", "set", "tuple", "bool", "type", "open", "input",
        "enumerate", "zip", "map", "filter", "sorted", "sum", "min", "max", "abs", "isinstance", "super", "self",
    ],
    line_comments: &["#"],
    block_comment: None,
    quotes: &['"', '\''],
    definers: &["def"],
    type_definers: &["class"],
    at_meta: true,
    ..C_LIKE
};

const RUST: Lang = Lang {
    keywords: &[
        "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum", "extern", "fn", "for", "if",
        "impl", "in", "let", "loop", "match", "mod", "move", "mut", "pub", "ref", "return", "self", "Self", "static",
        "struct", "super", "trait", "type", "unsafe", "use", "where", "while",
    ],
    literals: &["true", "false"],
    built_ins: &[
        "Some", "None", "Ok", "Err", "Option", "Result", "Vec", "String", "Box", "println", "print", "format", "vec",
        "panic", "assert", "assert_eq", "i8", "i16", "i32", "i64", "i128", "u8", "u16", "u32", "u64", "u128", "f32", "f64",
        "usize", "isize", "bool", "char", "str",
    ],
    definers: &["fn"],
    type_definers: &["struct", "enum", "trait", "impl", "type"],
    hash_meta: true,
    caps_types: true,
    ..C_LIKE
};

const JAVA: Lang = Lang {
    keywords: &[
        "abstract", "break", "case", "catch", "class", "continue", "default", "do", "else", "enum", "extends", "final",
        "finally", "for", "if", "implements", "import", "instanceof", "interface", "new", "package", "private", "protected",
        "public", "return", "static", "super", "switch", "synchronized", "this", "throw", "throws", "try", "void",
        "volatile", "while", "var", "record",
        // Kotlin
        "fun", "val", "when", "is", "in", "object", "companion", "data", "sealed", "override", "open", "lateinit", "by",
        "suspend", "inline", "internal", "typealias",
        // C# / Swift / Go
        "using", "namespace", "async", "await", "foreach", "readonly", "struct", "let", "func", "guard", "defer", "go",
        "chan", "select", "range", "type", "map", "const", "protocol", "extension", "init", "self", "where",
    ],
    literals: &["true", "false", "null", "nil"],
    built_ins: &[
        "System", "String", "Integer", "Math", "List", "Map", "println", "print", "printf", "fmt", "int", "long", "double",
        "float", "boolean", "char", "byte", "short", "Int", "Long", "Double", "Boolean", "Unit", "Any", "Console",
    ],
    definers: &["fun", "func"],
    type_definers: &["class", "interface", "enum", "object", "struct", "protocol", "record"],
    at_meta: true,
    caps_types: true,
    ..C_LIKE
};

const C: Lang = Lang {
    keywords: &[
        "auto", "break", "case", "class", "const", "continue", "default", "delete", "do", "else", "enum", "extern", "for",
        "goto", "if", "inline", "namespace", "new", "operator", "private", "protected", "public", "return", "sizeof",
        "static", "struct", "switch", "template", "this", "throw", "try", "catch", "typedef", "typename", "union", "using",
        "virtual", "void", "volatile", "while",
    ],
    literals: &["true", "false", "NULL", "nullptr"],
    built_ins: &[
        "int", "char", "float", "double", "long", "short", "unsigned", "signed", "bool", "size_t", "printf", "scanf",
        "malloc", "free", "std", "cout", "cin", "endl", "string", "vector",
    ],
    hash_meta: true,
    ..C_LIKE
};

const PHP: Lang = Lang {
    keywords: &[
        "abstract", "as", "break", "case", "catch", "class", "const", "continue", "default", "do", "echo", "else", "elseif",
        "extends", "final", "finally", "for", "foreach", "function", "if", "implements", "include", "interface", "namespace",
        "new", "private", "protected", "public", "require", "return", "static", "switch", "throw", "try", "use", "while", "fn",
    ],
    literals: &["true", "false", "null", "TRUE", "FALSE", "NULL"],
    line_comments: &["//", "#"],
    definers: &["function"],
    dollar_vars: true,
    ..C_LIKE
};

const RUBY: Lang = Lang {
    keywords: &[
        "alias", "and", "begin", "break", "case", "class", "def", "do", "else", "elsif", "end", "ensure", "for", "if", "in",
        "module", "next", "not", "or", "redo", "rescue", "retry", "return", "self", "super", "then", "unless", "until",
        "when", "while", "yield", "require", "attr_accessor", "puts",
    ],
    literals: &["true", "false", "nil"],
    line_comments: &["#"],
    block_comment: None,
    definers: &["def"],
    type_definers: &["class", "module"],
    ..C_LIKE
};

const LUA: Lang = Lang {
    keywords: &[
        "and", "break", "do", "else", "elseif", "end", "for", "function", "goto", "if", "in", "local", "not", "or", "repeat",
        "return", "then", "until", "while",
    ],
    literals: &["true", "false", "nil"],
    built_ins: &["print", "pairs", "ipairs", "require", "table", "string", "math", "type", "tostring", "tonumber", "game"],
    line_comments: &["--"],
    block_comment: Some(("--[[", "]]")),
    definers: &["function"],
    type_definers: &[],
    ..C_LIKE
};

const SHELL: Lang = Lang {
    keywords: &[
        "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in", "function", "return",
        "export", "local", "readonly", "unset", "shift", "source", "alias", "exit",
    ],
    literals: &["true", "false"],
    built_ins: &[
        "echo", "cd", "ls", "cat", "grep", "sed", "awk", "sudo", "rm", "cp", "mv", "mkdir", "chmod", "curl", "git", "npm",
        "pip", "printf", "read", "test", "apt", "docker",
    ],
    line_comments: &["#"],
    block_comment: None,
    type_definers: &[],
    dollar_vars: true,
    ..C_LIKE
};

const SQL: Lang = Lang {
    keywords: &[
        "select", "from", "where", "and", "or", "not", "insert", "into", "values", "update", "set", "delete", "create",
        "table", "drop", "alter", "add", "join", "inner", "left", "right", "outer", "on", "as", "order", "by", "group",
        "having", "limit", "offset", "distinct", "union", "all", "primary", "key", "foreign", "references", "index", "is",
        "in", "like", "between", "exists", "case", "when", "then", "else", "end", "default", "unique", "if", "view", "asc",
        "desc", "with", "returning",
    ],
    literals: &["true", "false", "null"],
    built_ins: &["count", "sum", "avg", "min", "max", "int", "integer", "text", "varchar", "boolean", "date", "now"],
    line_comments: &["--"],
    type_definers: &[],
    case_insensitive: true,
    ..C_LIKE
};

const CSS: Lang = Lang {
    keywords: &["important"],
    literals: &[],
    line_comments: &[],
    quotes: &['"', '\''],
    type_definers: &[],
    at_meta: true,
    ..C_LIKE
};

fn lang_of(name: &str) -> Option<&'static Lang> {
    Some(match name.to_ascii_lowercase().as_str() {
        "js" | "javascript" | "jsx" | "mjs" | "cjs" | "ts" | "typescript" | "tsx" | "node" => &JS,
        "py" | "python" | "py3" | "gyp" => &PY,
        "rs" | "rust" => &RUST,
        "java" | "kt" | "kotlin" | "kts" | "cs" | "csharp" | "c#" | "swift" | "go" | "golang" | "dart" | "scala" => &JAVA,
        "c" | "h" | "cpp" | "c++" | "cc" | "hpp" | "cxx" | "arduino" | "ino" => &C,
        "php" => &PHP,
        "rb" | "ruby" => &RUBY,
        "lua" | "luau" => &LUA,
        "sh" | "bash" | "shell" | "zsh" | "console" | "shellsession" | "ps" | "ps1" | "powershell" | "bat" | "cmd" => &SHELL,
        "sql" | "mysql" | "pgsql" | "postgres" | "postgresql" | "sqlite" => &SQL,
        "css" | "scss" | "sass" | "less" => &CSS,
        _ => return None,
    })
}

/// Coloured ranges of `code` written in `lang` (empty when the language is
/// unknown: Discord shows it plain).
pub fn highlight_code(code: &str, lang: &str) -> Vec<CodeSpan> {
    let spans = highlight_bytes(code, lang);
    to_utf16(code, spans)
}

/// Same as [`highlight_code`], in byte offsets.
pub(crate) fn highlight_bytes(code: &str, lang: &str) -> Vec<(usize, usize, &'static str)> {
    let l = lang.trim().to_ascii_lowercase();
    match l.as_str() {
        "diff" | "patch" => diff(code),
        "json" | "json5" | "jsonc" => json(code),
        "yaml" | "yml" => yaml(code),
        "toml" | "ini" | "cfg" | "conf" | "properties" | "env" => ini(code),
        "html" | "xml" | "svg" | "xhtml" | "vue" | "plist" => markup(code),
        "md" | "markdown" => markdown_lines(code),
        _ => match lang_of(&l) {
            Some(def) => {
                let mut out = generic(code, def);
                if def as *const Lang == &CSS as *const Lang {
                    out.extend(css_extras(code));
                }
                out
            }
            None => vec![],
        },
    }
}

fn to_utf16(code: &str, spans: Vec<(usize, usize, &'static str)>) -> Vec<CodeSpan> {
    let mut at = vec![0u32; code.len() + 1];
    let mut acc = 0u32;
    for (i, ch) in code.char_indices() {
        for b in 0..ch.len_utf8() {
            at[i + b] = acc;
        }
        acc += ch.len_utf16() as u32;
    }
    at[code.len()] = acc;
    spans
        .into_iter()
        .filter(|(s, e, _)| e > s)
        .map(|(s, e, k)| CodeSpan { start: at[s.min(code.len())], end: at[e.min(code.len())], kind: k.into() })
        .collect()
}

fn is_ident_start(c: char) -> bool {
    c.is_alphabetic() || c == '_'
}
fn is_ident(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

/// Length of a number starting at `s` (0 if none).
fn number_len(s: &str) -> usize {
    let b = s.as_bytes();
    if b.is_empty() || !(b[0].is_ascii_digit() || (b[0] == b'.' && b.len() > 1 && b[1].is_ascii_digit())) {
        return 0;
    }
    let mut i = 0;
    if b.len() > 2 && b[0] == b'0' && matches!(b[1], b'x' | b'X' | b'b' | b'B' | b'o' | b'O') {
        i = 2;
        while i < b.len() && (b[i].is_ascii_hexdigit() || b[i] == b'_') {
            i += 1;
        }
        return i;
    }
    while i < b.len() && (b[i].is_ascii_digit() || b[i] == b'_' || b[i] == b'.') {
        if b[i] == b'.' && !(i + 1 < b.len() && b[i + 1].is_ascii_digit()) {
            break;
        }
        i += 1;
    }
    if i < b.len() && matches!(b[i], b'e' | b'E') {
        let mut j = i + 1;
        if j < b.len() && matches!(b[j], b'+' | b'-') {
            j += 1;
        }
        if j < b.len() && b[j].is_ascii_digit() {
            i = j;
            while i < b.len() && b[i].is_ascii_digit() {
                i += 1;
            }
        }
    }
    // suffixes: 10u32, 1.5f, 100L
    while i < b.len() && (b[i].is_ascii_alphanumeric()) {
        i += 1;
    }
    i
}

/// End (exclusive) of a string opened by `q` at `start`.
fn string_end(code: &str, start: usize, q: char) -> usize {
    let triple: String = std::iter::repeat(q).take(3).collect();
    if code[start..].starts_with(&triple) && q != '`' {
        return code[start + 3..].find(&triple).map(|e| start + 3 + e + 3).unwrap_or(code.len());
    }
    let mut escaped = false;
    for (i, c) in code[start + q.len_utf8()..].char_indices() {
        let at = start + q.len_utf8() + i;
        if escaped {
            escaped = false;
        } else if c == '\\' {
            escaped = true;
        } else if c == q {
            return at + c.len_utf8();
        } else if c == '\n' && q != '`' {
            return at;
        }
    }
    code.len()
}

fn generic(code: &str, l: &Lang) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut i = 0;
    let mut line_start = true;
    let mut pending: Option<&'static str> = None; // after `def` / `class`
    while i < code.len() {
        let rest = &code[i..];
        let c = rest.chars().next().unwrap();
        if c == '\n' {
            line_start = true;
            i += 1;
            continue;
        }
        if c.is_whitespace() {
            i += c.len_utf8();
            continue;
        }
        let at_line_start = std::mem::replace(&mut line_start, false)
            || code[..i].rsplit('\n').next().map(|p| p.trim().is_empty()).unwrap_or(true);
        // comments
        if let Some((open, close)) = l.block_comment {
            if rest.starts_with(open) {
                let end = rest[open.len()..].find(close).map(|e| i + open.len() + e + close.len()).unwrap_or(code.len());
                out.push((i, end, "comment"));
                i = end;
                continue;
            }
        }
        if l.line_comments.iter().any(|lc| rest.starts_with(lc)) && !(l.hash_meta && c == '#' && at_line_start) {
            let end = rest.find('\n').map(|e| i + e).unwrap_or(code.len());
            out.push((i, end, "comment"));
            i = end;
            continue;
        }
        if l.hash_meta && c == '#' && at_line_start {
            let end = rest.find('\n').map(|e| i + e).unwrap_or(code.len());
            out.push((i, end, "meta"));
            i = end;
            continue;
        }
        // strings (Python / JS prefixes: f"…", r"…", b"…")
        if l.quotes.contains(&c) {
            let end = string_end(code, i, c);
            out.push((i, end, "string"));
            i = end;
            continue;
        }
        if l.at_meta && c == '@' {
            let len = 1 + rest[1..].chars().take_while(|&ch| is_ident(ch) || ch == '.').map(char::len_utf8).sum::<usize>();
            if len > 1 {
                out.push((i, i + len, "meta"));
                i += len;
                continue;
            }
        }
        if l.dollar_vars && c == '$' {
            let len = 1 + rest[1..].chars().take_while(|&ch| is_ident(ch) || ch == '{' || ch == '}').map(char::len_utf8).sum::<usize>();
            if len > 1 {
                out.push((i, i + len, "variable"));
                i += len;
                continue;
            }
        }
        let prev_ident = code[..i].chars().next_back().map(is_ident).unwrap_or(false);
        if !prev_ident {
            let n = number_len(rest);
            if n > 0 {
                out.push((i, i + n, "number"));
                i += n;
                continue;
            }
        }
        if is_ident_start(c) && !prev_ident {
            let len: usize = rest.chars().take_while(|&ch| is_ident(ch)).map(char::len_utf8).sum();
            let word = &rest[..len];
            // string prefixes: f"…", r'…', b"…"
            let after = rest[len..].chars().next();
            if len <= 2 && after.is_some_and(|q| l.quotes.contains(&q)) && word.chars().all(|ch| "fFrRbBuU".contains(ch)) {
                let end = string_end(code, i + len, after.unwrap());
                out.push((i, end, "string"));
                i = end;
                continue;
            }
            let lw = word.to_ascii_lowercase();
            let key = if l.case_insensitive { lw.as_str() } else { word };
            let kind = if let Some(k) = pending.take() {
                Some(k)
            } else if l.keywords.contains(&key) {
                if l.definers.contains(&key) {
                    pending = Some("title");
                } else if l.type_definers.contains(&key) {
                    pending = Some("type");
                }
                Some("keyword")
            } else if l.literals.contains(&key) {
                Some("literal")
            } else if l.built_ins.contains(&key) {
                Some("built_in")
            } else if l.caps_types && word.chars().next().is_some_and(char::is_uppercase) && word.chars().any(char::is_lowercase) {
                Some("type")
            } else {
                None
            };
            if let Some(k) = kind {
                out.push((i, i + len, k));
            }
            i += len;
            continue;
        }
        pending = None;
        i += c.len_utf8();
    }
    out
}

/// CSS: properties (before `:`), `#hex` colours, numbers with units.
fn css_extras(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut offset = 0;
    for line in code.split_inclusive('\n') {
        let t = line.trim_start();
        let lead = line.len() - t.len();
        if let Some(colon) = t.find(':') {
            let prop = &t[..colon];
            if !prop.is_empty() && prop.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') && t.trim_end().ends_with(';') {
                out.push((offset + lead, offset + lead + colon, "attr"));
            }
        }
        let mut search = 0;
        while let Some(h) = line[search..].find('#') {
            let s = search + h;
            let len = 1 + line[s + 1..].chars().take_while(|c| c.is_ascii_hexdigit()).count();
            if [4, 5, 7, 9].contains(&len) && line[s..].contains(';') {
                out.push((offset + s, offset + s + len, "number"));
            }
            search = s + 1;
        }
        offset += line.len();
    }
    out
}

/// `diff`: added / removed lines, hunks.
fn diff(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut offset = 0;
    for line in code.split_inclusive('\n') {
        let body = line.trim_end_matches('\n').len();
        let kind = if line.starts_with("+++") || line.starts_with("---") || line.starts_with("diff ") || line.starts_with("index ") {
            Some("meta")
        } else if line.starts_with('+') || line.starts_with('>') {
            Some("addition")
        } else if line.starts_with('-') || line.starts_with('<') {
            Some("deletion")
        } else if line.starts_with("@@") {
            Some("section")
        } else if line.starts_with('!') {
            Some("meta")
        } else {
            None
        };
        if let Some(k) = kind {
            out.push((offset, offset + body, k));
        }
        offset += line.len();
    }
    out
}

fn json(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut i = 0;
    while i < code.len() {
        let rest = &code[i..];
        let c = rest.chars().next().unwrap();
        if c == '"' {
            let end = string_end(code, i, '"');
            let next = code[end..].trim_start().chars().next();
            out.push((i, end, if next == Some(':') { "attr" } else { "string" }));
            i = end;
            continue;
        }
        if rest.starts_with("//") {
            let end = rest.find('\n').map(|e| i + e).unwrap_or(code.len());
            out.push((i, end, "comment"));
            i = end;
            continue;
        }
        let prev_ident = code[..i].chars().next_back().map(is_ident).unwrap_or(false);
        if !prev_ident && (c == '-' || c.is_ascii_digit()) {
            let n = if c == '-' { number_len(&rest[1..]).checked_add(1).filter(|n| *n > 1).unwrap_or(0) } else { number_len(rest) };
            if n > 0 {
                out.push((i, i + n, "number"));
                i += n;
                continue;
            }
        }
        if !prev_ident {
            for lit in ["true", "false", "null"] {
                if rest.starts_with(lit) && !rest[lit.len()..].chars().next().is_some_and(is_ident) {
                    out.push((i, i + lit.len(), "literal"));
                    i += lit.len() - 1;
                    break;
                }
            }
        }
        i += c.len_utf8();
    }
    out
}

/// YAML: keys, comments, strings, scalars.
fn yaml(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut offset = 0;
    for line in code.split_inclusive('\n') {
        let t = line.trim_start();
        let lead = line.len() - t.len();
        let t2 = t.strip_prefix("- ").unwrap_or(t);
        let lead2 = lead + (t.len() - t2.len());
        if t2.starts_with('#') {
            out.push((offset + lead2, offset + line.trim_end_matches('\n').len(), "comment"));
        } else if let Some(colon) = t2.find(": ").or_else(|| t2.trim_end().strip_suffix(':').map(|k| k.len())) {
            if !t2[..colon].contains(['"', '\'', '#']) {
                out.push((offset + lead2, offset + lead2 + colon, "attr"));
            }
            let value = &t2[colon + 1..];
            let v = value.trim();
            let vs = offset + lead2 + colon + 1 + (value.len() - value.trim_start().len());
            if !v.is_empty() {
                let kind = if v.starts_with(['"', '\'']) {
                    "string"
                } else if number_len(v) == v.len() {
                    "number"
                } else if ["true", "false", "null", "yes", "no", "~"].contains(&v) {
                    "literal"
                } else if v.starts_with('#') {
                    "comment"
                } else {
                    "string"
                };
                out.push((vs, vs + v.len(), kind));
            }
        }
        offset += line.len();
    }
    out
}

/// TOML / INI: sections, keys, values.
fn ini(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut offset = 0;
    for line in code.split_inclusive('\n') {
        let t = line.trim();
        let lead = line.len() - line.trim_start().len();
        if t.starts_with('#') || t.starts_with(';') {
            out.push((offset + lead, offset + lead + t.len(), "comment"));
        } else if t.starts_with('[') {
            out.push((offset + lead, offset + lead + t.len(), "section"));
        } else if let Some(eq) = t.find('=') {
            out.push((offset + lead, offset + lead + t[..eq].trim_end().len(), "attr"));
            let v = t[eq + 1..].trim();
            let vs = offset + lead + t.len() - v.len();
            let kind = if v.starts_with(['"', '\'']) {
                "string"
            } else if number_len(v) == v.len() && !v.is_empty() {
                "number"
            } else if ["true", "false"].contains(&v) {
                "literal"
            } else {
                "string"
            };
            if !v.is_empty() {
                out.push((vs, vs + v.len(), kind));
            }
        }
        offset += line.len();
    }
    out
}

/// HTML / XML: tags, attributes, values, comments.
fn markup(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut i = 0;
    while let Some(lt) = code[i..].find('<') {
        let s = i + lt;
        if code[s..].starts_with("<!--") {
            let end = code[s..].find("-->").map(|e| s + e + 3).unwrap_or(code.len());
            out.push((s, end, "comment"));
            i = end;
            continue;
        }
        let Some(gt) = code[s..].find('>') else { break };
        let end = s + gt + 1;
        let inner = &code[s + 1..end - 1];
        let name_off = inner.len() - inner.trim_start_matches(['/', '!', '?']).len();
        let name_len = inner[name_off..].chars().take_while(|&c| is_ident(c) || c == '-' || c == ':' || c == '.').map(char::len_utf8).sum::<usize>();
        out.push((s + 1 + name_off, s + 1 + name_off + name_len, "tag"));
        // attributes
        let mut j = name_off + name_len;
        while j < inner.len() {
            let c = inner[j..].chars().next().unwrap();
            if c == '"' || c == '\'' {
                let e = inner[j + 1..].find(c).map(|e| j + 1 + e + 1).unwrap_or(inner.len());
                out.push((s + 1 + j, s + 1 + e, "string"));
                j = e;
                continue;
            }
            if is_ident_start(c) {
                let len = inner[j..].chars().take_while(|&ch| is_ident(ch) || ch == '-' || ch == ':').map(char::len_utf8).sum::<usize>();
                out.push((s + 1 + j, s + 1 + j + len, "attr"));
                j += len;
                continue;
            }
            j += c.len_utf8();
        }
        i = end;
    }
    out
}

/// `md`: headings, lists, quotes (by line).
fn markdown_lines(code: &str) -> Vec<(usize, usize, &'static str)> {
    let mut out = vec![];
    let mut offset = 0;
    for line in code.split_inclusive('\n') {
        let body = line.trim_end_matches('\n');
        if body.starts_with('#') {
            out.push((offset, offset + body.len(), "section"));
        } else if body.starts_with("> ") {
            out.push((offset, offset + body.len(), "comment"));
        } else if body.trim_start().starts_with("- ") || body.trim_start().starts_with("* ") {
            let lead = body.len() - body.trim_start().len();
            out.push((offset + lead, offset + lead + 1, "keyword"));
        }
        offset += line.len();
    }
    out
}

// ── ansi ────────────────────────────────────────────────────────────────

/// Discord's `ansi` palette (foreground 30–37, background 40–47).
const ANSI_FG: [u32; 8] = [0x4F545C, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xFFFFFF];
const ANSI_BG: [u32; 8] = [0x002B36, 0xCB4B16, 0x586E75, 0x657B83, 0x839496, 0x6C71C4, 0x93A1A1, 0xFDF6E3];

/// `ansi` code blocks: the escape codes (`ESC[…m`, also written `\u001b`)
/// are removed and their colours / bold / underline applied, like Discord.
pub fn ansi(code: &str) -> AnsiText {
    #[derive(Clone, Copy, Default, PartialEq)]
    struct St {
        fg: Option<u32>,
        bg: Option<u32>,
        bold: bool,
        underline: bool,
    }
    let mut text = String::new();
    let mut runs: Vec<(usize, usize, St)> = vec![];
    let mut st = St::default();
    let mut run_start = 0;
    let mut i = 0;
    let src = code.replace("\\u001b", "\u{1b}").replace("\\x1b", "\u{1b}").replace("\\e[", "\u{1b}[");
    let b = src.as_str();
    while i < b.len() {
        if b[i..].starts_with("\u{1b}[") {
            if let Some(m) = b[i + 2..].find('m').filter(|m| b[i + 2..i + 2 + m].chars().all(|c| c.is_ascii_digit() || c == ';')) {
                let params = &b[i + 2..i + 2 + m];
                if text.len() > run_start {
                    runs.push((run_start, text.len(), st));
                }
                for p in params.split(';') {
                    match p.parse::<u32>().unwrap_or(0) {
                        0 => st = St::default(),
                        1 => st.bold = true,
                        4 => st.underline = true,
                        n @ 30..=37 => st.fg = Some(ANSI_FG[(n - 30) as usize]),
                        n @ 40..=47 => st.bg = Some(ANSI_BG[(n - 40) as usize]),
                        39 => st.fg = None,
                        49 => st.bg = None,
                        _ => {}
                    }
                }
                run_start = text.len();
                i += 2 + m + 1;
                continue;
            }
        }
        let c = b[i..].chars().next().unwrap();
        if c != '\u{1b}' {
            text.push(c);
        }
        i += c.len_utf8();
    }
    if text.len() > run_start {
        runs.push((run_start, text.len(), st));
    }
    let mut at = vec![0u32; text.len() + 1];
    let mut acc = 0u32;
    for (idx, ch) in text.char_indices() {
        for k in 0..ch.len_utf8() {
            at[idx + k] = acc;
        }
        acc += ch.len_utf16() as u32;
    }
    at[text.len()] = acc;
    let spans = runs
        .into_iter()
        .filter(|(_, _, s)| *s != St::default())
        .map(|(s, e, x)| AnsiSpan { start: at[s], end: at[e], fg: x.fg, bg: x.bg, bold: x.bold, underline: x.underline })
        .collect();
    AnsiText { text, spans }
}

/// `ansi` in an input (raw text kept): the escape codes (`mk`, dimmed) and
/// the styles of the text between them (`tk-ansi-fg-N`, `tk-ansi-bg-N`,
/// `tk-ansi-bold`, `tk-ansi-u`), in byte offsets of `code`.
pub(crate) fn ansi_raw(code: &str) -> Vec<(usize, usize, &'static str)> {
    const FG: [&str; 8] = ["tk-ansi-fg-0", "tk-ansi-fg-1", "tk-ansi-fg-2", "tk-ansi-fg-3", "tk-ansi-fg-4", "tk-ansi-fg-5", "tk-ansi-fg-6", "tk-ansi-fg-7"];
    const BG: [&str; 8] = ["tk-ansi-bg-0", "tk-ansi-bg-1", "tk-ansi-bg-2", "tk-ansi-bg-3", "tk-ansi-bg-4", "tk-ansi-bg-5", "tk-ansi-bg-6", "tk-ansi-bg-7"];
    let mut out = vec![];
    let (mut fg, mut bg, mut bold, mut under): (Option<usize>, Option<usize>, bool, bool) = (None, None, false, false);
    let mut run = 0;
    let mut i = 0;
    let flush = |out: &mut Vec<(usize, usize, &'static str)>, from: usize, to: usize, fg: Option<usize>, bg: Option<usize>, bold: bool, under: bool| {
        if to > from {
            if let Some(n) = fg { out.push((from, to, FG[n])); }
            if let Some(n) = bg { out.push((from, to, BG[n])); }
            if bold { out.push((from, to, "tk-ansi-bold")); }
            if under { out.push((from, to, "tk-ansi-u")); }
        }
    };
    while i < code.len() {
        let esc = ["\u{1b}[", "\\u001b[", "\\x1b[", "\\e["].iter().find(|p| code[i..].starts_with(**p)).map(|p| p.len());
        if let Some(open) = esc {
            if let Some(m) = code[i + open..].find('m').filter(|m| code[i + open..i + open + m].chars().all(|c| c.is_ascii_digit() || c == ';')) {
                flush(&mut out, run, i, fg, bg, bold, under);
                for p in code[i + open..i + open + m].split(';') {
                    match p.parse::<usize>().unwrap_or(0) {
                        0 => (fg, bg, bold, under) = (None, None, false, false),
                        1 => bold = true,
                        4 => under = true,
                        n @ 30..=37 => fg = Some(n - 30),
                        n @ 40..=47 => bg = Some(n - 40),
                        39 => fg = None,
                        49 => bg = None,
                        _ => {}
                    }
                }
                let end = i + open + m + 1;
                out.push((i, end, "mk"));
                i = end;
                run = i;
                continue;
            }
        }
        i += code[i..].chars().next().map(char::len_utf8).unwrap_or(1);
    }
    flush(&mut out, run, code.len(), fg, bg, bold, under);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn kinds(code: &str, lang: &str) -> Vec<(String, String)> {
        highlight_bytes(code, lang).into_iter().map(|(s, e, k)| (code[s..e].to_string(), k.to_string())).collect()
    }

    #[test]
    fn javascript() {
        let k = kinds("const a = 1; // note\nfunction hi(x) { return \"salut\" + `t${x}`; }\nconsole.log(true, null)", "js");
        assert!(k.contains(&("const".into(), "keyword".into())));
        assert!(k.contains(&("1".into(), "number".into())));
        assert!(k.contains(&("// note".into(), "comment".into())));
        assert!(k.contains(&("hi".into(), "title".into())));
        assert!(k.contains(&("\"salut\"".into(), "string".into())));
        assert!(k.contains(&("console".into(), "built_in".into())));
        assert!(k.contains(&("true".into(), "literal".into())));
        assert!(!k.iter().any(|(t, _)| t == "a" || t == "x"));
    }

    #[test]
    fn python_rust_and_unknown() {
        let k = kinds("@bot.command\ndef ping(ctx):\n    print(f\"pong {ctx}\")  # répond\nclass A: pass", "py");
        assert!(k.contains(&("@bot.command".into(), "meta".into())));
        assert!(k.contains(&("ping".into(), "title".into())));
        assert!(k.contains(&("f\"pong {ctx}\"".into(), "string".into())));
        assert!(k.contains(&("# répond".into(), "comment".into())));
        assert!(k.contains(&("A".into(), "type".into())));
        let k = kinds("#[derive(Debug)]\nfn main() { let v: Vec<u8> = vec![0x1F]; }", "rust");
        assert!(k.contains(&("#[derive(Debug)]".into(), "meta".into())));
        assert!(k.contains(&("main".into(), "title".into())));
        assert!(k.contains(&("Vec".into(), "built_in".into())));
        assert!(k.contains(&("0x1F".into(), "number".into())));
        assert!(kinds("anything 1 \"x\"", "brainfuck").is_empty());
        assert!(kinds("anything", "").is_empty());
    }

    #[test]
    fn data_formats() {
        let k = kinds("{\"nom\": \"Wumpus\", \"age\": -3.5, \"ok\": true}", "json");
        assert!(k.contains(&("\"nom\"".into(), "attr".into())));
        assert!(k.contains(&("\"Wumpus\"".into(), "string".into())));
        assert!(k.contains(&("-3.5".into(), "number".into())));
        assert!(k.contains(&("true".into(), "literal".into())));
        let k = kinds("- discord.fr\n+ dfr.gg\n@@ -1 +1 @@\n  same", "diff");
        assert_eq!(k, vec![("- discord.fr".into(), "deletion".into()), ("+ dfr.gg".into(), "addition".into()), ("@@ -1 +1 @@".into(), "section".into())]);
        let k = kinds("<a href=\"x\">lien</a><!-- c -->", "html");
        assert!(k.contains(&("a".into(), "tag".into())));
        assert!(k.contains(&("href".into(), "attr".into())));
        assert!(k.contains(&("<!-- c -->".into(), "comment".into())));
        let k = kinds("nom: Wumpus\nage: 3\n# note", "yaml");
        assert!(k.contains(&("nom".into(), "attr".into())));
        assert!(k.contains(&("3".into(), "number".into())));
        assert!(k.contains(&("# note".into(), "comment".into())));
        let k = kinds("SELECT * FROM users WHERE id = 1", "sql");
        assert!(k.contains(&("SELECT".into(), "keyword".into())));
    }

    #[test]
    fn utf16_offsets() {
        let s = highlight_code("// é👋\nx", "js");
        assert_eq!(s[0], CodeSpan { start: 0, end: 6, kind: "comment".into() });
    }

    #[test]
    fn ansi_codes() {
        let a = ansi("\u{1b}[2;31mRouge\u{1b}[0m normal \u{1b}[1;4;34;45mbleu\u{1b}[0m");
        assert_eq!(a.text, "Rouge normal bleu");
        assert_eq!(a.spans.len(), 2);
        assert_eq!((a.spans[0].start, a.spans[0].end, a.spans[0].fg), (0, 5, Some(0xDC322F)));
        assert!(a.spans[1].bold && a.spans[1].underline);
        assert_eq!(a.spans[1].bg, Some(0x6C71C4));
        // the escape written as text, as people paste it
        assert_eq!(ansi("\\u001b[32mvert").text, "vert");
        // in an input: codes dimmed, text coloured
        let raw = ansi_raw("\u{1b}[1;31mRouge\u{1b}[0m ok");
        assert!(raw.contains(&(0, 7, "mk")));
        assert!(raw.contains(&(7, 12, "tk-ansi-fg-1")));
        assert!(raw.contains(&(7, 12, "tk-ansi-bold")));
        assert!(raw.contains(&(12, 16, "mk")));
    }
}
