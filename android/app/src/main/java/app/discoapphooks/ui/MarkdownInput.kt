package app.discoapphooks.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import app.discoapphooks.ui.theme.DColors

/** Which markdown Discord renders in a text: full (content, description…) or title (embed / field titles). */
enum class MdLevel { FULL, TITLE }

/**
 * Live markdown rendering inside an input, like Discord's composer: the
 * text keeps its markers (dimmed) and shows bold, italics, headings, code,
 * spoilers, links, mentions… with the exact rules of the preview (the
 * Rust parser, ported from Discohook). Offsets never change.
 */
class MarkdownTransformation(private val level: MdLevel, private val dc: DColors) : VisualTransformation {
    private var lastText: String? = null
    private var lastResult: AnnotatedString? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val styled = if (raw == lastText) lastResult!! else style(raw).also { lastText = raw; lastResult = it }
        return TransformedText(styled, OffsetMapping.Identity)
    }

    private fun style(raw: String): AnnotatedString {
        if (raw.isEmpty()) return AnnotatedString(raw)
        val spans = runCatching { uniffi.discohook_core.highlightMarkdown(raw, level == MdLevel.TITLE) }.getOrNull()
            ?: return AnnotatedString(raw)
        // flags per character, then one SpanStyle per run of identical flags
        // (so bold + underline + strike… combine instead of overriding)
        val flags = IntArray(raw.length)
        for (s in spans) {
            val bit = BITS[s.kind] ?: continue
            for (i in s.start.toInt() until s.end.toInt().coerceAtMost(raw.length)) flags[i] = flags[i] or bit
        }
        val b = AnnotatedString.Builder(raw)
        var i = 0
        while (i < raw.length) {
            var j = i + 1
            while (j < raw.length && flags[j] == flags[i]) j++
            styleFor(flags[i])?.let { b.addStyle(it, i, j) }
            i = j
        }
        return b.toAnnotatedString()
    }

    private fun has(f: Int, bit: Int) = f and bit != 0

    private fun styleFor(f: Int): SpanStyle? {
        if (f == 0) return null
        val decorations = listOfNotNull(
            TextDecoration.Underline.takeIf { has(f, U) },
            TextDecoration.LineThrough.takeIf { has(f, S) },
        )
        val code = has(f, CODE) || has(f, PRE)
        val color: Color? = when {
            has(f, MK) -> dc.muted.copy(alpha = 0.65f)
            has(f, QUOTE) || has(f, LIST) -> dc.muted
            has(f, MENTION) || has(f, EMOJI) -> dc.mentionText
            has(f, LINK) -> dc.link
            has(f, SUB) -> dc.muted
            has(f, H1 or H2 or H3) -> dc.header
            else -> null
        }
        val background: Color? = when {
            code -> dc.codeBg
            has(f, MENTION) -> dc.mentionBg
            has(f, TIME) -> dc.timestampBg
            has(f, SPOILER) -> dc.spoilerBg.copy(alpha = 0.45f)
            else -> null
        }
        return SpanStyle(
            color = color ?: Color.Unspecified,
            background = background ?: Color.Unspecified,
            fontWeight = if (has(f, B) || has(f, H1 or H2 or H3) || has(f, QUOTE) || has(f, LIST)) FontWeight.Bold else null,
            fontStyle = if (has(f, I)) FontStyle.Italic else null,
            textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
            fontFamily = if (code) FontFamily.Monospace else null,
            fontSize = when {
                has(f, H1) -> 1.5.em
                has(f, H2) -> 1.25.em
                has(f, H3) -> 1.1.em
                has(f, SUB) -> 0.85.em
                code -> 0.9.em
                else -> androidx.compose.ui.unit.TextUnit.Unspecified
            },
        )
    }

    // equality: Compose may skip work when the transformation didn't change
    override fun equals(other: Any?) = other is MarkdownTransformation && other.level == level && other.dc == dc
    override fun hashCode() = level.hashCode() * 31 + dc.hashCode()

    private companion object {
        const val MK = 1; const val B = 2; const val I = 4; const val U = 8; const val S = 16
        const val SPOILER = 32; const val CODE = 64; const val PRE = 128
        const val H1 = 256; const val H2 = 512; const val H3 = 1024; const val SUB = 2048
        const val QUOTE = 4096; const val LIST = 8192; const val LINK = 16384
        const val MENTION = 32768; const val EMOJI = 65536; const val TIME = 131072
        val BITS = mapOf(
            "mk" to MK, "b" to B, "i" to I, "u" to U, "s" to S, "spoiler" to SPOILER, "code" to CODE, "pre" to PRE,
            "h1" to H1, "h2" to H2, "h3" to H3, "sub" to SUB, "quote" to QUOTE, "list" to LIST, "link" to LINK,
            "mention" to MENTION, "emoji" to EMOJI, "time" to TIME,
        )
    }
}
