package app.discoapphooks.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uniffi.discohook_core.ThemeColors
import uniffi.discohook_core.ThemePalette

fun argb(v: UInt): Color = Color(v.toLong())

/** Accessibility saturation control (1 = unchanged, 0 = greyscale). */
fun Color.saturate(amount: Float): Color {
    if (amount >= 0.999f) return this
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(android.graphics.Color.rgb((red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt()), hsv)
    hsv[1] *= amount
    return Color(android.graphics.Color.HSVToColor(hsv)).copy(alpha = alpha)
}
fun Color.toArgbUInt(): UInt {
    val a = (alpha * 255 + 0.5f).toInt()
    val r = (red * 255 + 0.5f).toInt()
    val g = (green * 255 + 0.5f).toInt()
    val b = (blue * 255 + 0.5f).toInt()
    return ((a shl 24) or (r shl 16) or (g shl 8) or b).toUInt()
}

/** Discord design tokens resolved for the active palette. */
@Immutable
data class DColors(
    val dark: Boolean,
    val bgPrimary: Color,
    val bgSecondary: Color,
    val bgSecondaryAlt: Color,
    val bgTertiary: Color,
    val bgFloating: Color,
    val hover: Color,
    val selected: Color,
    val input: Color,
    val border: Color,
    val divider: Color,
    val text: Color,
    val muted: Color,
    val header: Color,
    val headerSecondary: Color,
    val interactive: Color,
    val interactiveActive: Color,
    val link: Color,
    val brand: Color,
    val brandText: Color,
    val btnSecondary: Color,
    val btnSuccess: Color,
    val btnDanger: Color,
    val mentionBg: Color,
    val mentionText: Color,
    val codeBg: Color,
    val codeBorder: Color,
    val embedBg: Color,
    val embedBorder: Color,
    val spoilerBg: Color,
    val timestampBg: Color,
    val danger: Color,
    val warning: Color,
    val positive: Color,
    val chatBg: Color,
    val chatBorder: Color,
    val chatIcon: Color,
    val chatPlaceholder: Color,
)

fun ThemeColors.toDColors(dark: Boolean, sat: Float = 1f): DColors {
    fun argb(v: UInt) = app.discoapphooks.ui.theme.argb(v).saturate(sat)
    return DColors(
    dark = dark,
    bgPrimary = argb(bgPrimary),
    bgSecondary = argb(bgSecondary),
    bgSecondaryAlt = argb(bgSecondaryAlt),
    bgTertiary = argb(bgTertiary),
    bgFloating = argb(bgFloating),
    hover = argb(bgModifierHover),
    selected = argb(bgModifierSelected),
    input = argb(inputBg),
    border = argb(border),
    divider = argb(divider),
    text = argb(textNormal),
    muted = argb(textMuted),
    header = argb(headerPrimary),
    headerSecondary = argb(headerSecondary),
    interactive = argb(interactiveNormal),
    interactiveActive = argb(interactiveActive),
    link = argb(textLink),
    brand = argb(brand),
    brandText = argb(brandText),
    btnSecondary = argb(buttonSecondary),
    btnSuccess = argb(buttonSuccess),
    btnDanger = argb(buttonDanger),
    mentionBg = argb(mentionBg),
    mentionText = argb(mentionText),
    codeBg = argb(codeBg),
    codeBorder = argb(codeBorder),
    embedBg = argb(embedBg),
    embedBorder = argb(embedBorder),
    spoilerBg = argb(spoilerBg),
    timestampBg = argb(timestampBg),
    danger = argb(statusDanger),
    warning = argb(statusWarning),
    positive = argb(statusPositive),
    chatBg = argb(chatInputBg),
    chatBorder = argb(chatInputBorder),
    chatIcon = argb(chatInputIcon),
    chatPlaceholder = argb(chatInputPlaceholder),
    )
}

val LocalDc = staticCompositionLocalOf<DColors> { error("DiscordTheme missing") }
/** Preview text scale (Settings → font size). */
val LocalPreviewScale = staticCompositionLocalOf { 1f }

object Dc {
    val c: DColors @Composable get() = LocalDc.current
}

@Composable
fun DiscordTheme(palette: ThemePalette, previewScale: Float, saturation: Float = 1f, content: @Composable () -> Unit) {
    val dc = remember(palette, saturation) { palette.colors.toDColors(palette.dark, saturation) }
    val scheme = if (palette.dark) {
        darkColorScheme(
            primary = dc.brand, onPrimary = dc.brandText,
            secondary = dc.btnSecondary, onSecondary = Color.White,
            background = dc.bgPrimary, onBackground = dc.text,
            surface = dc.bgSecondary, onSurface = dc.text,
            surfaceVariant = dc.bgTertiary, onSurfaceVariant = dc.muted,
            surfaceContainer = dc.bgFloating, surfaceContainerHigh = dc.bgFloating,
            surfaceContainerHighest = dc.bgSecondary, surfaceContainerLow = dc.bgSecondary,
            outline = dc.border, outlineVariant = dc.divider,
            error = dc.danger, onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = dc.brand, onPrimary = dc.brandText,
            secondary = dc.btnSecondary, onSecondary = Color.White,
            background = dc.bgPrimary, onBackground = dc.text,
            surface = dc.bgPrimary, onSurface = dc.text,
            surfaceVariant = dc.bgSecondary, onSurfaceVariant = dc.muted,
            surfaceContainer = dc.bgFloating, surfaceContainerHigh = dc.bgFloating,
            surfaceContainerHighest = dc.bgSecondary, surfaceContainerLow = dc.bgSecondary,
            outline = dc.border, outlineVariant = dc.divider,
            error = dc.danger, onError = Color.White,
        )
    }
    val base = TextStyle(color = dc.text)
    val typography = Typography(
        headlineSmall = base.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold, color = dc.header),
        titleLarge = base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.ExtraBold, color = dc.header),
        titleMedium = base.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = dc.header),
        titleSmall = base.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = dc.header),
        bodyLarge = base.copy(fontSize = 16.sp, lineHeight = 22.sp),
        bodyMedium = base.copy(fontSize = 14.sp, lineHeight = 18.sp),
        bodySmall = base.copy(fontSize = 12.sp, lineHeight = 16.sp, color = dc.muted),
        labelLarge = base.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
        labelMedium = base.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = dc.muted),
        labelSmall = base.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = dc.muted),
    )
    val shapes = androidx.compose.material3.Shapes(
        // Material components we don't restyle; ours use SquircleShape directly.
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(24.dp),
    )
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
        CompositionLocalProvider(LocalDc provides dc, LocalPreviewScale provides previewScale, content = content)
    }
}
