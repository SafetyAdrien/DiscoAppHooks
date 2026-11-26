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
    /// Chat input bar (values of Discord's own bar for dark themes)
    #[serde(default)]
    pub chat_input_bg: u32,
    #[serde(default)]
    pub chat_input_border: u32,
    #[serde(default)]
    pub chat_input_icon: u32,
    #[serde(default)]
    pub chat_input_placeholder: u32,
}

impl ThemeColors {
    /// Fills tokens added after a custom theme was saved.
    pub fn normalize(&mut self) {
        if self.chat_input_bg == 0 && self.chat_input_border == 0 {
            self.chat_input_bg = self.input_bg;
            self.chat_input_border = self.border;
            self.chat_input_icon = self.interactive_normal;
            self.chat_input_placeholder = self.text_muted;
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, serde::Serialize, serde::Deserialize)]
pub struct ThemePalette {
    pub id: String,
    pub name: String,
    pub dark: bool,
    /// Built-in palettes cannot be edited or deleted.
    pub builtin: bool,
    pub colors: ThemeColors,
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
        chat_input_bg: 0xFF393A41,
        chat_input_border: 0xFF3C3D44,
        chat_input_icon: 0xFFC5C6CA,
        chat_input_placeholder: 0xFFABACB2,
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
        chat_input_bg: 0xFF1A1A1E,
        chat_input_border: 0xFF26262B,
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
        chat_input_bg: 0xFFEBEBED,
        chat_input_border: 0xFFE1E1E4,
        chat_input_icon: 0xFF4E4F57,
        chat_input_placeholder: 0xFF6D6F78,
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
    };
    vec![
        p("light", "Light", false, light()),
        p("ash", "Ash", true, ash()),
        p("dark", "Dark", true, dark()),
        p("onyx", "Onyx", true, onyx()),
        p("mint-apple", "Mint Apple", false, mint_apple()),
        p("sakura", "Sakura", false, sakura()),
        p("noir", "Noir", true, noir()),
        p("midnight", "Minuit", true, midnight_blurple()),
    ]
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
    }
}
