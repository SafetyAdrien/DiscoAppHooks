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
import androidx.compose.ui.unit.dp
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

    /**
     * What the field draws behind the text (it knows the layout): code
     * blocks, rounded inline code / mentions / timestamps / spoilers, quote
     * bars. Ranges of the last styled text.
     */
    var decorations: List<MdSpanLite> = emptyList()
        private set

    class MdSpanLite(val start: Int, val end: Int, val kind: String)

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val styled = if (raw == lastText) lastResult!! else style(raw).also { lastText = raw; lastResult = it }
        return TransformedText(styled, OffsetMapping.Identity)
    }

    private fun style(raw: String): AnnotatedString {
        if (raw.isEmpty()) { decorations = emptyList(); return AnnotatedString(raw) }
        val spans = runCatching { uniffi.discohook_core.highlightMarkdown(raw, level == MdLevel.TITLE) }.getOrNull()
            ?: return AnnotatedString(raw)
        decorations = spans.filter { it.kind in DRAWN }.map { MdSpanLite(it.start.toInt(), it.end.toInt(), it.kind) }
        // flags per character, then one SpanStyle per run of identical flags
        // (so bold + underline + strike… combine instead of overriding)
        val flags = IntArray(raw.length)
        for (s in spans) {
            val bit = BITS[s.kind] ?: continue
            for (i in s.start.toInt() until s.end.toInt().coerceAtMost(raw.length)) flags[i] = flags[i] or bit
        }
        // bullets show as real bullets (same length: the cursor doesn't move)
        val shown = StringBuilder(raw)
        for (s in spans) {
            if (s.kind != "list") continue
            val from = s.start.toInt()
            val at = (from until s.end.toInt().coerceAtMost(raw.length)).firstOrNull { raw[it] != ' ' } ?: continue
            if (raw[at] == '-' || raw[at] == '*') shown.setCharAt(at, BULLETS[((at - from) / 2).coerceAtMost(2)])
        }
        val b = AnnotatedString.Builder(shown.toString())
        var i = 0
        while (i < raw.length) {
            var j = i + 1
            while (j < raw.length && flags[j] == flags[i]) j++
            styleFor(flags[i])?.let { b.addStyle(it, i, j) }
            i = j
        }
        // code colours, over the code style
        for (s in spans) {
            if (!s.kind.startsWith("tk-")) continue
            val style = tokenStyle(s.kind.removePrefix("tk-")) ?: continue
            b.addStyle(style, s.start.toInt(), s.end.toInt().coerceAtMost(raw.length))
        }
        return b.toAnnotatedString()
    }

    private fun has(f: Int, bit: Int) = f and bit != 0

    /** Code colours; `ansi-…`: the colours of Discord's `ansi` blocks. */
    private fun tokenStyle(kind: String): SpanStyle? = when {
        kind.startsWith("ansi-fg-") -> kind.removePrefix("ansi-fg-").toIntOrNull()?.let { SpanStyle(color = Color(0xFF000000 or ANSI_FG[it])) }
        kind.startsWith("ansi-bg-") -> kind.removePrefix("ansi-bg-").toIntOrNull()?.let { SpanStyle(background = Color(0xFF000000 or ANSI_BG[it])) }
        kind == "ansi-bold" -> SpanStyle(fontWeight = FontWeight.Bold)
        kind == "ansi-u" -> SpanStyle(textDecoration = TextDecoration.Underline)
        else -> codeTokenColor(kind, dc.dark)?.let { SpanStyle(color = it) }
    }

    private fun styleFor(f: Int): SpanStyle? {
        if (f == 0) return null
        val decorations = listOfNotNull(
            TextDecoration.Underline.takeIf { has(f, U) },
            TextDecoration.LineThrough.takeIf { has(f, S) },
        )
        val code = has(f, CODE) || has(f, PRE)
        val color: Color? = when {
            has(f, MK) -> dc.muted.copy(alpha = 0.65f)
            has(f, QUOTE) -> dc.muted
            has(f, LIST) -> dc.header
            has(f, MENTION) || has(f, EMOJI) -> dc.mentionText
            has(f, LINK) -> dc.link
            has(f, SUB) -> dc.muted
            has(f, H1 or H2 or H3) -> dc.header
            else -> null
        }
        // backgrounds are drawn by the field (rounded, whole code blocks)
        return SpanStyle(
            color = color ?: Color.Unspecified,
            fontWeight = if (has(f, B) || has(f, H1 or H2 or H3) || has(f, QUOTE)) FontWeight.Bold else null,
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

    companion object {
        /** Spans the field draws behind the text. */
        val DRAWN = setOf("pre", "code", "mention", "time", "spoiler", "quote")
        private val BULLETS = charArrayOf('•', '◦', '▪')
        private val ANSI_FG = longArrayOf(0x4F545C, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xFFFFFF)
        private val ANSI_BG = longArrayOf(0x002B36, 0xCB4B16, 0x586E75, 0x657B83, 0x839496, 0x6C71C4, 0x93A1A1, 0xFDF6E3)
        private const val MK = 1; private const val B = 2; private const val I = 4; private const val U = 8; private const val S = 16
        private const val SPOILER = 32; private const val CODE = 64; private const val PRE = 128
        private const val H1 = 256; private const val H2 = 512; private const val H3 = 1024; private const val SUB = 2048
        private const val QUOTE = 4096; private const val LIST = 8192; private const val LINK = 16384
        private const val MENTION = 32768; private const val EMOJI = 65536; private const val TIME = 131072
        private val BITS = mapOf(
            "mk" to MK, "b" to B, "i" to I, "u" to U, "s" to S, "spoiler" to SPOILER, "code" to CODE, "pre" to PRE,
            "h1" to H1, "h2" to H2, "h3" to H3, "sub" to SUB, "quote" to QUOTE, "list" to LIST, "link" to LINK,
            "mention" to MENTION, "emoji" to EMOJI, "time" to TIME,
        )
    }
}

/**
 * Behind an input's text (in its text layout): whole code blocks with their
 * border, quote bars, rounded inline code / mentions / timestamps / spoilers.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMarkdownDecorations(
    l: androidx.compose.ui.text.TextLayoutResult,
    decorations: List<MarkdownTransformation.MdSpanLite>,
    dc: DColors,
    /** Code blocks span from here to [blockRight] (text coordinates): the field's inner edges. */
    blockLeft: Float = -7.dp.toPx(),
    blockRight: Float = size.width + 4.dp.toPx(),
) {
    val text = l.layoutInput.text
    if (decorations.isEmpty() || text.isEmpty()) return
    fun line(offset: Int) = l.getLineForOffset(offset.coerceIn(0, text.length - 1))
    val inline = mutableListOf<Triple<Int, Int, Color>>()
    for (d in decorations) {
        val end = d.end.coerceAtMost(text.length)
        if (end <= d.start) continue
        when (d.kind) {
            // one block, from the ``` line to the closing ```, a little wider than the text
            "pre" -> {
                // 1 dp in on each side: two blocks in a row stay apart
                val top = l.getLineTop(line(d.start)) + 1.dp.toPx()
                val bottom = l.getLineBottom(line(end - 1)) - 1.dp.toPx()
                val left = blockLeft
                val width = blockRight - blockLeft
                val radius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                drawRoundRect(dc.codeBg, androidx.compose.ui.geometry.Offset(left, top), androidx.compose.ui.geometry.Size(width, bottom - top), radius)
                drawRoundRect(
                    dc.codeBorder, androidx.compose.ui.geometry.Offset(left, top), androidx.compose.ui.geometry.Size(width, bottom - top), radius,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                )
            }
            // the bar on the left: its line, or everything after a `>>>`
            "quote" -> {
                val all = text.substring(d.start, end).trimStart().startsWith(">>>")
                val lastOffset = if (all) text.length - 1 else (text.indexOf('\n', d.start).takeIf { it >= 0 } ?: text.length) - 1
                val top = l.getLineTop(line(d.start))
                val bottom = l.getLineBottom(line(maxOf(lastOffset, d.start)))
                drawRoundRect(
                    dc.interactive.copy(alpha = 0.45f), androidx.compose.ui.geometry.Offset(-10.dp.toPx(), top),
                    androidx.compose.ui.geometry.Size(3.dp.toPx(), bottom - top), androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()),
                )
            }
            "code" -> {
                // with its backticks, like a chip
                var s = d.start
                var e = end
                while (s > 0 && text[s - 1] == '`') s--
                while (e < text.length && text[e] == '`') e++
                inline += Triple(s, e, dc.codeBg)
            }
            "mention" -> inline += Triple(d.start, end, dc.mentionBg)
            "time" -> inline += Triple(d.start, end, dc.timestampBg)
            "spoiler" -> inline += Triple(d.start, end, dc.spoilerBg.copy(alpha = 0.45f))
        }
    }
    drawRoundedBackgrounds(l, inline, padX = 1.5.dp.toPx())
}
