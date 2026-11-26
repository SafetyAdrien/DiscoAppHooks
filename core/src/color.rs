//! Colour parsing and conversions for the colour picker.
//!
//! Accepts every common notation: `#rgb`, `#rgba`, `#rrggbb`, `#rrggbbaa`,
//! `0xRRGGBB`, Discord integers (`5793266`), `rgb()/rgba()`, `hsl()/hsla()`,
//! `hsv()/hsb()`, and the 148 CSS named colours. Colours are ARGB `u32`.

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ColorInfo {
    pub argb: u32,
    /// `#RRGGBB` (or `#RRGGBBAA` when not opaque)
    pub hex: String,
    pub red: u8,
    pub green: u8,
    pub blue: u8,
    /// 0–255
    pub alpha: u8,
    /// HSL: hue 0–360, saturation / lightness 0–100
    pub hsl_h: f32,
    pub hsl_s: f32,
    pub hsl_l: f32,
    /// HSB / HSV: hue 0–360, saturation / brightness 0–100
    pub hsb_h: f32,
    pub hsb_s: f32,
    pub hsb_b: f32,
    pub css_rgb: String,
    pub css_hsl: String,
    /// Discord integer (`color` field of embeds)
    pub int_value: u32,
    /// Exact CSS name, if any
    pub css_name: Option<String>,
}

const NAMED: &[(&str, u32)] = &[
    ("aliceblue", 0xF0F8FF), ("antiquewhite", 0xFAEBD7), ("aqua", 0x00FFFF), ("aquamarine", 0x7FFFD4),
    ("azure", 0xF0FFFF), ("beige", 0xF5F5DC), ("bisque", 0xFFE4C4), ("black", 0x000000),
    ("blanchedalmond", 0xFFEBCD), ("blue", 0x0000FF), ("blueviolet", 0x8A2BE2), ("brown", 0xA52A2A),
    ("burlywood", 0xDEB887), ("cadetblue", 0x5F9EA0), ("chartreuse", 0x7FFF00), ("chocolate", 0xD2691E),
    ("coral", 0xFF7F50), ("cornflowerblue", 0x6495ED), ("cornsilk", 0xFFF8DC), ("crimson", 0xDC143C),
    ("cyan", 0x00FFFF), ("darkblue", 0x00008B), ("darkcyan", 0x008B8B), ("darkgoldenrod", 0xB8860B),
    ("darkgray", 0xA9A9A9), ("darkgreen", 0x006400), ("darkgrey", 0xA9A9A9), ("darkkhaki", 0xBDB76B),
    ("darkmagenta", 0x8B008B), ("darkolivegreen", 0x556B2F), ("darkorange", 0xFF8C00), ("darkorchid", 0x9932CC),
    ("darkred", 0x8B0000), ("darksalmon", 0xE9967A), ("darkseagreen", 0x8FBC8F), ("darkslateblue", 0x483D8B),
    ("darkslategray", 0x2F4F4F), ("darkslategrey", 0x2F4F4F), ("darkturquoise", 0x00CED1), ("darkviolet", 0x9400D3),
    ("deeppink", 0xFF1493), ("deepskyblue", 0x00BFFF), ("dimgray", 0x696969), ("dimgrey", 0x696969),
    ("dodgerblue", 0x1E90FF), ("firebrick", 0xB22222), ("floralwhite", 0xFFFAF0), ("forestgreen", 0x228B22),
    ("fuchsia", 0xFF00FF), ("gainsboro", 0xDCDCDC), ("ghostwhite", 0xF8F8FF), ("gold", 0xFFD700),
    ("goldenrod", 0xDAA520), ("gray", 0x808080), ("green", 0x008000), ("greenyellow", 0xADFF2F),
    ("grey", 0x808080), ("honeydew", 0xF0FFF0), ("hotpink", 0xFF69B4), ("indianred", 0xCD5C5C),
    ("indigo", 0x4B0082), ("ivory", 0xFFFFF0), ("khaki", 0xF0E68C), ("lavender", 0xE6E6FA),
    ("lavenderblush", 0xFFF0F5), ("lawngreen", 0x7CFC00), ("lemonchiffon", 0xFFFACD), ("lightblue", 0xADD8E6),
    ("lightcoral", 0xF08080), ("lightcyan", 0xE0FFFF), ("lightgoldenrodyellow", 0xFAFAD2), ("lightgray", 0xD3D3D3),
    ("lightgreen", 0x90EE90), ("lightgrey", 0xD3D3D3), ("lightpink", 0xFFB6C1), ("lightsalmon", 0xFFA07A),
    ("lightseagreen", 0x20B2AA), ("lightskyblue", 0x87CEFA), ("lightslategray", 0x778899), ("lightslategrey", 0x778899),
    ("lightsteelblue", 0xB0C4DE), ("lightyellow", 0xFFFFE0), ("lime", 0x00FF00), ("limegreen", 0x32CD32),
    ("linen", 0xFAF0E6), ("magenta", 0xFF00FF), ("maroon", 0x800000), ("mediumaquamarine", 0x66CDAA),
    ("mediumblue", 0x0000CD), ("mediumorchid", 0xBA55D3), ("mediumpurple", 0x9370DB), ("mediumseagreen", 0x3CB371),
    ("mediumslateblue", 0x7B68EE), ("mediumspringgreen", 0x00FA9A), ("mediumturquoise", 0x48D1CC), ("mediumvioletred", 0xC71585),
    ("midnightblue", 0x191970), ("mintcream", 0xF5FFFA), ("mistyrose", 0xFFE4E1), ("moccasin", 0xFFE4B5),
    ("navajowhite", 0xFFDEAD), ("navy", 0x000080), ("oldlace", 0xFDF5E6), ("olive", 0x808000),
    ("olivedrab", 0x6B8E23), ("orange", 0xFFA500), ("orangered", 0xFF4500), ("orchid", 0xDA70D6),
    ("palegoldenrod", 0xEEE8AA), ("palegreen", 0x98FB98), ("paleturquoise", 0xAFEEEE), ("palevioletred", 0xDB7093),
    ("papayawhip", 0xFFEFD5), ("peachpuff", 0xFFDAB9), ("peru", 0xCD853F), ("pink", 0xFFC0CB),
    ("plum", 0xDDA0DD), ("powderblue", 0xB0E0E6), ("purple", 0x800080), ("rebeccapurple", 0x663399),
    ("red", 0xFF0000), ("rosybrown", 0xBC8F8F), ("royalblue", 0x4169E1), ("saddlebrown", 0x8B4513),
    ("salmon", 0xFA8072), ("sandybrown", 0xF4A460), ("seagreen", 0x2E8B57), ("seashell", 0xFFF5EE),
    ("sienna", 0xA0522D), ("silver", 0xC0C0C0), ("skyblue", 0x87CEEB), ("slateblue", 0x6A5ACD),
    ("slategray", 0x708090), ("slategrey", 0x708090), ("snow", 0xFFFAFA), ("springgreen", 0x00FF7F),
    ("steelblue", 0x4682B4), ("tan", 0xD2B48C), ("teal", 0x008080), ("thistle", 0xD8BFD8),
    ("tomato", 0xFF6347), ("turquoise", 0x40E0D0), ("violet", 0xEE82EE), ("wheat", 0xF5DEB3),
    ("white", 0xFFFFFF), ("whitesmoke", 0xF5F5F5), ("yellow", 0xFFFF00), ("yellowgreen", 0x9ACD32),
    // Discord brand colours, handy in an embed editor
    ("blurple", 0x5865F2), ("discord", 0x5865F2),
];

fn argb(a: u8, r: u8, g: u8, b: u8) -> u32 {
    (a as u32) << 24 | (r as u32) << 16 | (g as u32) << 8 | b as u32
}

fn clamp_u8(v: f32) -> u8 {
    v.round().clamp(0.0, 255.0) as u8
}

/// `h` 0–360, `s`/`l` 0–1 → (r, g, b) 0–255
pub fn hsl_to_rgb(h: f32, s: f32, l: f32) -> (u8, u8, u8) {
    let h = h.rem_euclid(360.0) / 360.0;
    let (s, l) = (s.clamp(0.0, 1.0), l.clamp(0.0, 1.0));
    if s == 0.0 {
        let v = clamp_u8(l * 255.0);
        return (v, v, v);
    }
    let q = if l < 0.5 { l * (1.0 + s) } else { l + s - l * s };
    let p = 2.0 * l - q;
    let f = |t: f32| {
        let t = t.rem_euclid(1.0);
        let v = if t < 1.0 / 6.0 {
            p + (q - p) * 6.0 * t
        } else if t < 0.5 {
            q
        } else if t < 2.0 / 3.0 {
            p + (q - p) * (2.0 / 3.0 - t) * 6.0
        } else {
            p
        };
        clamp_u8(v * 255.0)
    };
    (f(h + 1.0 / 3.0), f(h), f(h - 1.0 / 3.0))
}

/// `h` 0–360, `s`/`v` 0–1 → (r, g, b)
pub fn hsv_to_rgb(h: f32, s: f32, v: f32) -> (u8, u8, u8) {
    let (s, v) = (s.clamp(0.0, 1.0), v.clamp(0.0, 1.0));
    let h = h.rem_euclid(360.0) / 60.0;
    let c = v * s;
    let x = c * (1.0 - (h % 2.0 - 1.0).abs());
    let (r, g, b) = match h as u32 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    let m = v - c;
    (clamp_u8((r + m) * 255.0), clamp_u8((g + m) * 255.0), clamp_u8((b + m) * 255.0))
}

fn rgb_to_hue(r: f32, g: f32, b: f32, max: f32, d: f32) -> f32 {
    if d == 0.0 {
        return 0.0;
    }
    let h = if max == r {
        ((g - b) / d).rem_euclid(6.0)
    } else if max == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    };
    (h * 60.0).rem_euclid(360.0)
}

/// → (h 0–360, s 0–1, l 0–1)
pub fn rgb_to_hsl(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let (r, g, b) = (r as f32 / 255.0, g as f32 / 255.0, b as f32 / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let l = (max + min) / 2.0;
    let s = if d == 0.0 { 0.0 } else { d / (1.0 - (2.0 * l - 1.0).abs()) };
    (rgb_to_hue(r, g, b, max, d), s, l)
}

/// → (h 0–360, s 0–1, v 0–1)
pub fn rgb_to_hsv(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let (r, g, b) = (r as f32 / 255.0, g as f32 / 255.0, b as f32 / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let s = if max == 0.0 { 0.0 } else { d / max };
    (rgb_to_hue(r, g, b, max, d), s, max)
}

/// Parses a number possibly suffixed with `%` (scaled to `percent_of`) or
/// `deg`/`turn`.
fn num(token: &str, percent_of: f32) -> Option<f32> {
    let t = token.trim();
    if let Some(p) = t.strip_suffix('%') {
        return p.trim().parse::<f32>().ok().map(|v| v / 100.0 * percent_of);
    }
    if let Some(d) = t.strip_suffix("deg") {
        return d.trim().parse().ok();
    }
    if let Some(d) = t.strip_suffix("turn") {
        return d.trim().parse::<f32>().ok().map(|v| v * 360.0);
    }
    t.parse().ok()
}

/// Splits `a, b, c / d` or `a b c / d` into components.
fn args(inner: &str) -> Vec<String> {
    inner
        .replace(['/', ','], " ")
        .split_whitespace()
        .map(str::to_string)
        .collect()
}

fn alpha_of(parts: &[String]) -> Option<u8> {
    match parts.get(3) {
        Some(a) => num(a, 1.0).map(|v| clamp_u8(v.clamp(0.0, 1.0) * 255.0)),
        None => Some(255),
    }
}

pub fn parse_color(input: &str) -> Option<u32> {
    let s = input.trim().to_ascii_lowercase();
    if s.is_empty() {
        return None;
    }
    if let Some(hex) = s.strip_prefix('#').or_else(|| s.strip_prefix("0x")) {
        if !hex.chars().all(|c| c.is_ascii_hexdigit()) {
            return None;
        }
        let d = |i: usize| u8::from_str_radix(&hex[i..i + 1], 16).ok().map(|v| v * 17);
        let dd = |i: usize| u8::from_str_radix(&hex[i..i + 2], 16).ok();
        return match hex.len() {
            3 => Some(argb(255, d(0)?, d(1)?, d(2)?)),
            4 => Some(argb(d(3)?, d(0)?, d(1)?, d(2)?)),
            6 => Some(argb(255, dd(0)?, dd(2)?, dd(4)?)),
            8 => Some(argb(dd(6)?, dd(0)?, dd(2)?, dd(4)?)),
            _ => None,
        };
    }
    if s.chars().all(|c| c.is_ascii_digit()) {
        let v: u32 = s.parse().ok()?;
        return (v <= 0xFF_FF_FF).then_some(0xFF00_0000 | v);
    }
    if let Some(open) = s.find('(') {
        let name = s[..open].trim();
        let inner = s[open + 1..].trim_end().strip_suffix(')')?;
        let p = args(inner);
        if p.len() < 3 {
            return None;
        }
        let a = alpha_of(&p)?;
        return match name {
            "rgb" | "rgba" => Some(argb(
                a,
                clamp_u8(num(&p[0], 255.0)?),
                clamp_u8(num(&p[1], 255.0)?),
                clamp_u8(num(&p[2], 255.0)?),
            )),
            "hsl" | "hsla" => {
                let (r, g, b) = hsl_to_rgb(num(&p[0], 360.0)?, num(&p[1], 100.0)? / 100.0, num(&p[2], 100.0)? / 100.0);
                Some(argb(a, r, g, b))
            }
            "hsv" | "hsva" | "hsb" | "hsba" => {
                let (r, g, b) = hsv_to_rgb(num(&p[0], 360.0)?, num(&p[1], 100.0)? / 100.0, num(&p[2], 100.0)? / 100.0);
                Some(argb(a, r, g, b))
            }
            _ => None,
        };
    }
    if s == "transparent" {
        return Some(0);
    }
    NAMED.iter().find(|(n, _)| *n == s).map(|(_, v)| 0xFF00_0000 | v)
}

fn round1(v: f32) -> f32 {
    (v * 10.0).round() / 10.0
}

pub fn color_info(argb: u32) -> ColorInfo {
    let a = (argb >> 24) as u8;
    let r = (argb >> 16) as u8;
    let g = (argb >> 8) as u8;
    let b = argb as u8;
    let (hh, hs, hl) = rgb_to_hsl(r, g, b);
    let (vh, vs, vv) = rgb_to_hsv(r, g, b);
    let rgb = argb & 0xFF_FF_FF;
    let alpha_str = if a == 255 { String::new() } else { format!(" / {}", round1(a as f32 / 255.0 * 100.0) / 100.0) };
    ColorInfo {
        argb,
        hex: if a == 255 { format!("#{rgb:06X}") } else { format!("#{rgb:06X}{a:02X}") },
        red: r,
        green: g,
        blue: b,
        alpha: a,
        hsl_h: round1(hh),
        hsl_s: round1(hs * 100.0),
        hsl_l: round1(hl * 100.0),
        hsb_h: round1(vh),
        hsb_s: round1(vs * 100.0),
        hsb_b: round1(vv * 100.0),
        css_rgb: format!("rgb({r} {g} {b}{alpha_str})"),
        css_hsl: format!("hsl({} {}% {}%{alpha_str})", round1(hh), round1(hs * 100.0), round1(hl * 100.0)),
        int_value: rgb,
        css_name: NAMED.iter().find(|(n, v)| *v == rgb && a == 255 && *n != "discord").map(|(n, _)| n.to_string()),
    }
}

#[uniffi::export]
pub fn parse_color_text(text: String) -> Option<u32> {
    parse_color(&text)
}

#[uniffi::export]
pub fn describe_color(argb: u32) -> ColorInfo {
    color_info(argb)
}

/// HSB/HSV (h 0–360, s/b 0–100) + alpha 0–255 → ARGB
#[uniffi::export]
pub fn hsb_color(h: f32, s: f32, b: f32, alpha: u8) -> u32 {
    let (r, g, bl) = hsv_to_rgb(h, s / 100.0, b / 100.0);
    argb(alpha, r, g, bl)
}

/// HSL (h 0–360, s/l 0–100) + alpha → ARGB
#[uniffi::export]
pub fn hsl_color(h: f32, s: f32, l: f32, alpha: u8) -> u32 {
    let (r, g, b) = hsl_to_rgb(h, s / 100.0, l / 100.0);
    argb(alpha, r, g, b)
}

/// All CSS colour names, for autocompletion.
#[uniffi::export]
pub fn css_color_names() -> Vec<String> {
    NAMED.iter().map(|(n, _)| n.to_string()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_every_notation() {
        assert_eq!(parse_color("#5865F2"), Some(0xFF5865F2));
        assert_eq!(parse_color("#fff"), Some(0xFFFFFFFF));
        assert_eq!(parse_color("#5865F280"), Some(0x805865F2));
        assert_eq!(parse_color("0x5865f2"), Some(0xFF5865F2));
        assert_eq!(parse_color("5793266"), Some(0xFF5865F2));
        assert_eq!(parse_color("rgb(88, 101, 242)"), Some(0xFF5865F2));
        assert_eq!(parse_color("rgba(88 101 242 / 50%)"), Some(0x805865F2));
        assert_eq!(parse_color("rgb(100% 0% 0%)"), Some(0xFFFF0000));
        assert_eq!(parse_color("hsl(0, 100%, 50%)"), Some(0xFFFF0000));
        assert_eq!(parse_color("hsl(120deg 100% 25%)"), Some(0xFF008000));
        assert_eq!(parse_color("hsb(240, 100, 100)"), Some(0xFF0000FF));
        assert_eq!(parse_color("RebeccaPurple"), Some(0xFF663399));
        assert_eq!(parse_color("blurple"), Some(0xFF5865F2));
        assert_eq!(parse_color("nope"), None);
        assert_eq!(parse_color("#12"), None);
        assert_eq!(parse_color("99999999"), None);
    }

    #[test]
    fn conversions_roundtrip() {
        for c in [0xFF5865F2u32, 0xFF000000, 0xFFFFFFFF, 0xFF23A55A, 0xFFF0B232, 0xFF7F7F7F] {
            let i = color_info(c);
            assert_eq!(hsb_color(i.hsb_h, i.hsb_s, i.hsb_b, 255), c, "hsb {c:08X}");
            assert_eq!(hsl_color(i.hsl_h, i.hsl_s, i.hsl_l, 255), c, "hsl {c:08X}");
            assert_eq!(parse_color(&i.css_rgb), Some(c));
            assert_eq!(parse_color(&i.hex), Some(c));
        }
        let i = color_info(0xFF5865F2);
        assert_eq!(i.hex, "#5865F2");
        assert_eq!(i.int_value, 5793266);
        assert_eq!(i.css_name.as_deref(), Some("blurple"));
        assert_eq!(color_info(0xFFFF0000).css_name.as_deref(), Some("red"));
    }
}
