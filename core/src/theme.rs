//! Discord-like colour palettes. Colours are ARGB (`0xAARRGGBB`).
//!
//! Follows Discord's current (2025+) design shared by desktop and mobile:
//! four base themes, **Light**, **Ash** (the former dark theme with improved
//! contrast), **Dark** and **Onyx** (true black, AMOLED), plus a few colour
//! themes in the spirit of Nitro themes. Discord does not publish its
//! tokens, so values are matched by eye on the public apps.

#[derive(Debug, Clone, PartialEq, uniffi::Record, serde::Serialize, serde::Deserialize)]
pub struct ThemeColors {
    /// Main background (chat, screens)
    pub bg_primary: u32,
    /// Raised surfaces: cards, grouped lists, boxes
    pub bg_secondary: u32,
    /// Navigation chrome: top header, bottom tab bar, chat bar
    pub bg_secondary_alt: u32,
    /// Deepest background (nested surfaces, tracks)
    pub bg_tertiary: u32,
    /// Bottom sheets, menus, dialogs
    pub bg_floating: u32,
    pub bg_modifier_hover: u32,
    pub bg_modifier_selected: u32,
    pub input_bg: u32,
    pub border: u32,
    pub divider: u32,
    pub text_normal: u32,
    pub text_muted: u32,
    pub header_primary: u32,
    pub header_secondary: u32,
    pub interactive_normal: u32,
    pub interactive_active: u32,
    pub text_link: u32,
    pub brand: u32,
    pub brand_text: u32,
    pub button_secondary: u32,
    pub button_success: u32,
    pub button_danger: u32,
    pub mention_bg: u32,
    pub mention_text: u32,
    pub code_bg: u32,
    pub code_border: u32,
    pub embed_bg: u32,
    pub embed_border: u32,
    pub spoiler_bg: u32,
    pub timestamp_bg: u32,
    pub status_danger: u32,
    pub status_warning: u32,
    pub status_positive: u32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, serde::Serialize, serde::Deserialize)]
pub struct ThemePalette {
    pub id: String,
    pub name: String,
    pub dark: bool,
    /// Built-in palettes cannot be edited or deleted.
    pub builtin: bool,
    pub colors: ThemeColors,
    /// Gradient themes: the colours chosen (empty = solid theme)
    #[serde(default)]
    pub gradient: Vec<u32>,
    /// Gradient direction, degrees (0 = left → right, 90 = top → bottom)
    #[serde(default = "default_angle")]
    pub gradient_angle: f32,
    /// How strongly the colours tint the theme, 0 – 1
    #[serde(default)]
    pub intensity: f32,
    /// Stops of the app background gradient (empty = plain bg_primary)
    #[serde(default)]
    pub background: Vec<u32>,
}

fn default_angle() -> f32 {
    135.0
}

/// Linear blend of two opaque ARGB colours (t = 0 → a, 1 → b).
fn mix(a: u32, b: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let ch = |c: u32, s: u32| ((c >> s) & 0xFF) as f32;
    let m = |s: u32| ((ch(a, s) * (1.0 - t) + ch(b, s) * t).round() as u32) << s;
    0xFF00_0000 | m(16) | m(8) | m(0)
}

/// Builds a gradient theme: the app background is a gradient of the chosen
/// colours blended into the base (dark or light) background; surfaces are
/// translucent so the gradient shows through, floating ones stay opaque.
pub fn gradient_palette(id: &str, name: &str, dark: bool, colors: &[u32], angle: f32, intensity: f32, builtin: bool) -> ThemePalette {
    let base = if dark { self::dark() } else { light() };
    let colors: Vec<u32> = colors.iter().map(|c| c | 0xFF00_0000).take(5).collect();
    let intensity = intensity.clamp(0.0, 1.0);
    let k = if dark { 0.15 + 0.55 * intensity } else { 0.15 + 0.6 * intensity };
    let stops: Vec<u32> = colors.iter().map(|c| mix(base.bg_primary, *c, k)).collect();
    let avg = if stops.is_empty() {
        base.bg_primary
    } else {
        let n = stops.len() as u32;
        let ch = |s: u32| stops.iter().map(|c| (c >> s) & 0xFF).sum::<u32>() / n;
        0xFF00_0000 | (ch(16) << 16) | (ch(8) << 8) | ch(0)
    };
    let c = if dark {
        ThemeColors {
            bg_primary: 0x0000_0000,
            bg_secondary: 0x29FF_FFFF,
            bg_secondary_alt: 0x59000000,
            bg_tertiary: 0x40000000,
            bg_floating: mix(base.bg_floating, avg, 0.55),
            bg_modifier_hover: 0x1FFF_FFFF,
            bg_modifier_selected: 0x33FF_FFFF,
            input_bg: 0x40000000,
            border: 0x24FF_FFFF,
            divider: 0x1FFF_FFFF,
            button_secondary: 0x33FF_FFFF,
            embed_bg: 0x40000000,
            code_bg: 0x4D000000,
            code_border: 0x24FF_FFFF,
            spoiler_bg: 0x66000000,
            timestamp_bg: 0x33FF_FFFF,
            ..base
        }
    } else {
        ThemeColors {
            bg_primary: 0x0000_0000,
            bg_secondary: 0x99FF_FFFF,
            bg_secondary_alt: 0x80FF_FFFF,
            bg_tertiary: 0x1A00_0000,
            bg_floating: mix(base.bg_floating, avg, 0.35),
            bg_modifier_hover: 0x1400_0000,
            bg_modifier_selected: 0x2600_0000,
            input_bg: 0x99FF_FFFF,
            border: 0x1F00_0000,
            divider: 0x1A00_0000,
            button_secondary: 0x1F00_0000,
            embed_bg: 0x80FF_FFFF,
            code_bg: 0x99FF_FFFF,
            code_border: 0x1F00_0000,
            timestamp_bg: 0x1F00_0000,
            ..base
        }
    };
    ThemePalette {
        id: id.into(),
        name: name.into(),
        dark,
        builtin,
        colors: c,
        gradient: colors,
        gradient_angle: angle.rem_euclid(360.0),
        intensity,
        background: stops,
    }
}

const BLURPLE: u32 = 0xFF5865F2;
const GREEN: u32 = 0xFF00863A;
const RED: u32 = 0xFFD22D39;

/// Dark: the new default dark theme (deep, neutral greys).
pub fn dark() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFF1A1A1E,
        bg_secondary: 0xFF242429,
        bg_secondary_alt: 0xFF121214,
        bg_tertiary: 0xFF121214,
        bg_floating: 0xFF1F1F24,
        bg_modifier_hover: 0x14FFFFFF,
        bg_modifier_selected: 0x29FFFFFF,
        input_bg: 0xFF2A2A30,
        border: 0xFF2F2F35,
        divider: 0xFF2A2A2F,
        text_normal: 0xFFDFE0E2,
        text_muted: 0xFF94959C,
        header_primary: 0xFFFBFBFB,
        header_secondary: 0xFFB5B6BC,
        interactive_normal: 0xFFB5B6BC,
        interactive_active: 0xFFFFFFFF,
        text_link: 0xFF00A8FC,
        brand: BLURPLE,
        brand_text: 0xFFFFFFFF,
        button_secondary: 0xFF34343B,
        button_success: GREEN,
        button_danger: RED,
        mention_bg: 0x4D5865F2,
        mention_text: 0xFFC9CDFB,
        code_bg: 0xFF202025,
        code_border: 0xFF2F2F35,
        embed_bg: 0xFF242429,
        embed_border: 0xFF34343B,
        spoiler_bg: 0xFF34343B,
        timestamp_bg: 0x29FFFFFF,
        status_danger: 0xFFF04952,
        status_warning: 0xFFF0B232,
        status_positive: 0xFF2DC771,
    }
}

/// Ash: the former dark theme, with improved contrast.
pub fn ash() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFF323339,
        bg_secondary: 0xFF393A41,
        bg_secondary_alt: 0xFF2A2B30,
        bg_tertiary: 0xFF26272B,
        bg_floating: 0xFF35363C,
        input_bg: 0xFF404148,
        border: 0xFF46474F,
        divider: 0xFF404148,
        text_normal: 0xFFE8E9EB,
        text_muted: 0xFFA4A6AD,
        header_primary: 0xFFFFFFFF,
        header_secondary: 0xFFC4C5CA,
        interactive_normal: 0xFFC4C5CA,
        button_secondary: 0xFF4A4B53,
        code_bg: 0xFF2A2B30,
        code_border: 0xFF46474F,
        embed_bg: 0xFF393A41,
        embed_border: 0xFF4A4B53,
        spoiler_bg: 0xFF4A4B53,
        ..dark()
    }
}

/// Onyx: true AMOLED black backgrounds.
pub fn onyx() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFF000000,
        bg_secondary: 0xFF111113,
        bg_secondary_alt: 0xFF000000,
        bg_tertiary: 0xFF000000,
        bg_floating: 0xFF141416,
        input_bg: 0xFF19191C,
        border: 0xFF222226,
        divider: 0xFF1C1C20,
        button_secondary: 0xFF26262B,
        code_bg: 0xFF111113,
        code_border: 0xFF222226,
        embed_bg: 0xFF111113,
        embed_border: 0xFF26262B,
        spoiler_bg: 0xFF26262B,
        ..dark()
    }
}

pub fn light() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFFFBFBFB,
        bg_secondary: 0xFFFFFFFF,
        bg_secondary_alt: 0xFFF3F3F4,
        bg_tertiary: 0xFFEBEBED,
        bg_floating: 0xFFFFFFFF,
        bg_modifier_hover: 0x0F000000,
        bg_modifier_selected: 0x1F000000,
        input_bg: 0xFFF3F3F4,
        border: 0xFFE4E4E7,
        divider: 0xFFE9E9EC,
        text_normal: 0xFF2E2F34,
        text_muted: 0xFF5C5E65,
        header_primary: 0xFF060607,
        header_secondary: 0xFF4E4F57,
        interactive_normal: 0xFF4E4F57,
        interactive_active: 0xFF060607,
        text_link: 0xFF006CE7,
        brand: BLURPLE,
        brand_text: 0xFFFFFFFF,
        button_secondary: 0xFFE4E4E7,
        button_success: GREEN,
        button_danger: RED,
        mention_bg: 0x265865F2,
        mention_text: 0xFF4752C4,
        code_bg: 0xFFF3F3F4,
        code_border: 0xFFE4E4E7,
        embed_bg: 0xFFF3F3F4,
        embed_border: 0xFFE4E4E7,
        spoiler_bg: 0xFFD9D9DC,
        timestamp_bg: 0x1F000000,
        status_danger: 0xFFD22D39,
        status_warning: 0xFFC77E00,
        status_positive: 0xFF00863A,
    }
}

fn mint_apple() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFFEFF8F1,
        bg_secondary: 0xFFF8FDF9,
        bg_secondary_alt: 0xFFE2F2E6,
        bg_tertiary: 0xFFD6ECDB,
        bg_floating: 0xFFF8FDF9,
        input_bg: 0xFFE2F2E6,
        border: 0xFFCDE5D3,
        divider: 0xFFD6ECDB,
        embed_bg: 0xFFE2F2E6,
        embed_border: 0xFFCDE5D3,
        code_bg: 0xFFE2F2E6,
        code_border: 0xFFCDE5D3,
        button_secondary: 0xFFD6ECDB,
        brand: 0xFF2E9E62,
        text_link: 0xFF1F7A4A,
        mention_bg: 0x262E9E62,
        mention_text: 0xFF1F7A4A,
        ..light()
    }
}

fn noir() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFF0E0E10,
        bg_secondary: 0xFF1A1A1D,
        bg_secondary_alt: 0xFF080809,
        bg_tertiary: 0xFF080809,
        bg_floating: 0xFF161618,
        input_bg: 0xFF222225,
        border: 0xFF2A2A2E,
        divider: 0xFF222225,
        brand: 0xFFE6E6E8,
        brand_text: 0xFF0E0E10,
        mention_bg: 0x33FFFFFF,
        mention_text: 0xFFFFFFFF,
        ..dark()
    }
}

fn midnight_blurple() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFF15162B,
        bg_secondary: 0xFF1E2040,
        bg_secondary_alt: 0xFF0F1022,
        bg_tertiary: 0xFF0F1022,
        bg_floating: 0xFF1A1C38,
        input_bg: 0xFF23264A,
        border: 0xFF2C2F5A,
        divider: 0xFF23264A,
        embed_bg: 0xFF1E2040,
        embed_border: 0xFF2C2F5A,
        code_bg: 0xFF1A1C38,
        code_border: 0xFF2C2F5A,
        button_secondary: 0xFF2C2F5A,
        brand: 0xFF7984F5,
        text_link: 0xFF8EB8FF,
        ..dark()
    }
}

fn sakura() -> ThemeColors {
    ThemeColors {
        bg_primary: 0xFFFFF5F8,
        bg_secondary: 0xFFFFFBFC,
        bg_secondary_alt: 0xFFFDE8EF,
        bg_tertiary: 0xFFFADDE7,
        input_bg: 0xFFFDE8EF,
        embed_bg: 0xFFFDE8EF,
        embed_border: 0xFFF6D0DD,
        code_bg: 0xFFFDE8EF,
        code_border: 0xFFF6D0DD,
        border: 0xFFF6D0DD,
        divider: 0xFFF6D0DD,
        button_secondary: 0xFFF6D0DD,
        brand: 0xFFD6457A,
        text_link: 0xFFB8336A,
        mention_bg: 0x26D6457A,
        mention_text: 0xFFB8336A,
        ..light()
    }
}

pub fn builtin_palettes() -> Vec<ThemePalette> {
    let p = |id: &str, name: &str, dark: bool, colors: ThemeColors| ThemePalette {
        id: id.into(),
        name: name.into(),
        dark,
        builtin: true,
        colors,
        gradient: vec![],
        gradient_angle: default_angle(),
        intensity: 0.0,
        background: vec![],
    };
    let g = |id: &str, name: &str, dark: bool, colors: &[u32], angle: f32, intensity: f32| {
        gradient_palette(id, name, dark, colors, angle, intensity, true)
    };
    let mut all = vec![
        p("light", "Light", false, light()),
        p("ash", "Ash", true, ash()),
        p("dark", "Dark", true, dark()),
        p("onyx", "Onyx", true, onyx()),
        p("mint-apple", "Mint Apple", false, mint_apple()),
        p("sakura", "Sakura", false, sakura()),
        p("noir", "Noir", true, noir()),
        p("midnight", "Minuit", true, midnight_blurple()),
    ];
    // Gradient themes
    all.extend([
        g("g-sunset", "Coucher de soleil", true, &[0xFF3B1C5A, 0xFFA23E6E, 0xFFE8894A], 135.0, 0.75),
        g("g-forest", "Forêt", true, &[0xFF173B2A, 0xFF2F6B45, 0xFF6E8A3E], 160.0, 0.7),
        g("g-blurple", "Minuit blurple", true, &[0xFF1D1F5C, 0xFF4049C9, 0xFF7A45C9], 140.0, 0.75),
        g("g-mars", "Mars", true, &[0xFF4A1818, 0xFFA3402C, 0xFFD06A3E], 150.0, 0.7),
        g("g-sea", "Fond marin", true, &[0xFF0F3346, 0xFF1F6B80, 0xFF34A39A], 160.0, 0.7),
        g("g-storm", "Orage rétro", true, &[0xFF2B3150, 0xFF55628C, 0xFF9AA6C4], 135.0, 0.6),
        g("g-strawberry", "Limonade fraise", true, &[0xFF6B1F45, 0xFFC94F78, 0xFFEFAE45], 135.0, 0.75),
        g("g-aurora", "Aurore", true, &[0xFF0E3A4A, 0xFF22907A, 0xFF7A55C2], 120.0, 0.7),
        g("g-sepia", "Sépia", true, &[0xFF3A2A1C, 0xFF7A5A3A], 160.0, 0.6),
        g("g-citrus", "Agrumes", false, &[0xFFFFC98A, 0xFFFFEDA0, 0xFFC9F0B0], 135.0, 0.75),
        g("g-hanami", "Hanami", false, &[0xFFF6BED3, 0xFFF4E3C3, 0xFFC6E8CF], 135.0, 0.75),
        g("g-sunrise", "Lever du soleil", false, &[0xFFF7C9A8, 0xFFF0B3CF, 0xFFC9BFF2], 135.0, 0.75),
        g("g-lofi", "LoFi", false, &[0xFFC2D8F5, 0xFFDCCFF5, 0xFFF5DFC6], 135.0, 0.75),
        g("g-desert", "Désert", false, &[0xFFEBCFA6, 0xFFD4B48A], 160.0, 0.7),
    ]);
    all
}

/// Ids of themes that existed in earlier versions of the app.
pub fn migrate_theme_id(id: &str) -> &str {
    match id {
        "amoled" => "onyx",
        other => other,
    }
}

/// Creates a new editable palette starting from `base`.
pub fn derive_custom(base: &ThemePalette, name: &str) -> ThemePalette {
    ThemePalette {
        id: format!("custom-{}", crate::util::random_key(8)),
        name: name.into(),
        dark: base.dark,
        builtin: false,
        colors: base.colors.clone(),
        gradient: base.gradient.clone(),
        gradient_angle: base.gradient_angle,
        intensity: base.intensity,
        background: base.background.clone(),
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn ids_are_unique_and_four_base_themes_exist() {
        let p = super::builtin_palettes();
        let mut ids: Vec<_> = p.iter().map(|p| p.id.clone()).collect();
        ids.sort();
        ids.dedup();
        assert_eq!(ids.len(), p.len());
        for base in ["light", "ash", "dark", "onyx"] {
            assert!(ids.iter().any(|i| i == base));
        }
        assert_eq!(super::onyx().bg_primary, 0xFF000000);
        assert!(p.iter().filter(|t| !t.background.is_empty()).count() >= 10);
    }

    #[test]
    fn gradient_themes_are_see_through_with_opaque_sheets() {
        let t = super::gradient_palette("x", "X", true, &[0xFF0000, 0x0000FF], 90.0, 1.0, false);
        assert_eq!(t.background.len(), 2);
        assert_eq!(t.colors.bg_primary >> 24, 0, "page background shows the gradient");
        assert_eq!(t.colors.bg_floating >> 24, 0xFF, "sheets stay opaque");
        // intensity 0 stays close to the base background
        let faint = super::gradient_palette("y", "Y", true, &[0xFFFF0000], 0.0, 0.0, false);
        let strong = super::gradient_palette("z", "Z", true, &[0xFFFF0000], 0.0, 1.0, false);
        assert!((strong.background[0] >> 16 & 0xFF) > (faint.background[0] >> 16 & 0xFF));
        assert_eq!(super::gradient_palette("a", "A", false, &[0xFF00FF00], 450.0, 0.5, false).gradient_angle, 90.0);
    }
}
