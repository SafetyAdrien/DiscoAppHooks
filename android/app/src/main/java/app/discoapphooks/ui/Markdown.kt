package app.discoapphooks.ui

import android.text.format.DateUtils
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.discoapphooks.Lenient
import app.discoapphooks.arr
import app.discoapphooks.bool
import app.discoapphooks.int
import app.discoapphooks.long
import app.discoapphooks.str
import app.discoapphooks.ui.theme.DColors
import app.discoapphooks.ui.theme.Dc
import coil.compose.AsyncImage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.text.DateFormat
import java.util.Date

class MdParsed(val nodes: List<JsonObject>, val jumbo: Boolean)

private val mdCache = LruCache<String, MdParsed>(400)

/** Parses (in Rust) and caches markdown ASTs. */
fun parseMd(text: String, title: Boolean): MdParsed {
    val key = (if (title) "T" else "F") + text
    mdCache.get(key)?.let { return it }
    val parsed = runCatching {
        val root = Lenient.parseToJsonElement(uniffi.discohook_core.parseMarkdown(text, title)).jsonObject
        MdParsed(root.arr("nodes"), root.bool("jumbo") == true)
    }.getOrElse { MdParsed(listOf(JsonObject(mapOf("t" to kotlinx.serialization.json.JsonPrimitive("text"), "v" to kotlinx.serialization.json.JsonPrimitive(text)))), false) }
    mdCache.put(key, parsed)
    return parsed
}

private val BLOCKS = setOf("h", "sub", "pre", "quote", "list", "p")

private sealed class Seg {
    /** [trimTrail]: followed by a block, whose own spacing replaces one newline. */
    class Inline(val nodes: List<JsonObject>, val trimLead: Boolean, val trimTrail: Boolean = false) : Seg()
    class Block(val node: JsonObject) : Seg()
}

private fun segments(nodes: List<JsonObject>): List<Seg> {
    val out = mutableListOf<Seg>()
    val buf = mutableListOf<JsonObject>()
    var afterBlock = false
    for (n in nodes) {
        if (n.str("t") in BLOCKS) {
            if (buf.isNotEmpty()) out += Seg.Inline(buf.toList(), afterBlock, trimTrail = true)
            buf.clear()
            out += Seg.Block(n)
            afterBlock = true
        } else buf += n
    }
    if (buf.isNotEmpty()) out += Seg.Inline(buf.toList(), afterBlock)
    return out
}

private class MdCtx(
    val dc: DColors,
    val style: TextStyle,
    val revealed: Boolean,
    val onReveal: () -> Unit,
    val emojiSize: TextUnit,
    val guild: uniffi.discohook_core.GuildData?,
)

/** Server data (with a connected bot) used to show real mention names. */
val LocalGuild = staticCompositionLocalOf<uniffi.discohook_core.GuildData?> { null }

/**
 * Renders Discord markdown. [title] restricts the syntax like Discord does
 * for embed titles / field names.
 */
@Composable
fun Markdown(
    text: String,
    modifier: Modifier = Modifier,
    title: Boolean = false,
    style: TextStyle = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    color: Color = Dc.c.text,
    allowJumbo: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    /**
     * Room kept free at the top end (an accessory floating there): the lines
     * beside it are shorter, the ones below use the full width, like Discord.
     */
    floatEnd: DpSize? = null,
) {
    val dc = Dc.c
    val parsed = remember(text, title) { parseMd(text, title) }
    var revealed by remember(text) { mutableStateOf(false) }
    val base = style.copy(color = color)
    val emojiSize = if (allowJumbo && parsed.jumbo) 48.sp else (base.fontSize.value * 1.375f).sp
    val ctx = MdCtx(dc, base, revealed, { revealed = true }, emojiSize, LocalGuild.current)
    val segs = remember(parsed) { segments(parsed.nodes) }
    if (maxLines != Int.MAX_VALUE) {
        // compact single block (lists of titles, subtitles…)
        InlineText(parsed.nodes, ctx, false, maxLines = maxLines, modifier = modifier)
        return
    }
    Column(modifier) { Segments(segs, ctx, floatEnd) }
}

@Composable
private fun Segments(segs: List<Seg>, ctx: MdCtx, floatEnd: DpSize? = null) {
    if (floatEnd == null) {
        for (s in segs) {
            when (s) {
                is Seg.Inline -> InlineText(s.nodes, ctx, s.trimLead, trimTrail = s.trimTrail)
                is Seg.Block -> BlockNode(s.node, ctx)
            }
        }
        return
    }
    // each block gets what is left of the floating area at its own height
    val density = LocalDensity.current
    val tops = remember(segs) { mutableStateListOf(*Array(segs.size) { 0 }) }
    val floatH = with(density) { floatEnd.height.roundToPx() }
    segs.forEachIndexed { i, s ->
        val left = floatH - tops.getOrElse(i) { 0 }
        val here = if (left > 0) DpSize(floatEnd.width, with(density) { left.toDp() }) else null
        val at = Modifier.onGloballyPositioned { if (i < tops.size) tops[i] = it.positionInParent().y.toInt() }
        when (s) {
            is Seg.Inline -> InlineText(s.nodes, ctx, s.trimLead, trimTrail = s.trimTrail, modifier = at, floatEnd = here)
            is Seg.Block -> Box(at.then(if (here != null) Modifier.padding(end = here.width) else Modifier)) { BlockNode(s.node, ctx) }
        }
    }
}

@Composable
private fun InlineText(
    nodes: List<JsonObject>,
    ctx: MdCtx,
    trimLead: Boolean,
    style: TextStyle = ctx.style,
    maxLines: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
    trimTrail: Boolean = false,
    floatEnd: DpSize? = null,
) {
    val inline = remember { mutableMapOf<String, InlineTextContent>() }
    val annotated = remember(nodes, ctx.revealed, ctx.dc, style, ctx.guild) {
        inline.clear()
        var s = buildAnnotatedString { appendNodes(nodes, ctx, inline) }
        if (trimLead && s.text.startsWith("\n")) s = s.subSequence(1, s.length)
        if (trimTrail && s.text.endsWith("\n")) s = s.subSequence(0, s.length - 1)
        s
    }
    if (annotated.isEmpty()) return
    if (floatEnd != null && maxLines == Int.MAX_VALUE) {
        FloatingText(annotated, inline, style, floatEnd, modifier)
        return
    }
    AnnotatedText(annotated, inline, style, maxLines, modifier)
}

/**
 * Text flowing around a box at its top end: laid out at the narrow width,
 * then split at the first line below the box; the rest rewraps at full width.
 */
@Composable
private fun FloatingText(
    annotated: AnnotatedString, inline: Map<String, InlineTextContent>, style: TextStyle, floatEnd: DpSize, modifier: Modifier,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val narrowPx = (constraints.maxWidth - with(density) { floatEnd.width.roundToPx() }).coerceAtLeast(1)
        val floatH = with(density) { floatEnd.height.toPx() }
        val split = remember(annotated, narrowPx, floatH, style, inline.size) {
            // emojis and other inline content take their real room
            val placeholders = annotated.getStringAnnotations(INLINE_CONTENT_TAG, 0, annotated.length)
                .mapNotNull { a -> inline[a.item]?.let { AnnotatedString.Range(it.placeholder, a.start, a.end) } }
            val r = measurer.measure(annotated, style, constraints = Constraints(maxWidth = narrowPx), placeholders = placeholders, density = density)
            (0 until r.lineCount).firstOrNull { r.getLineTop(it) >= floatH - 0.5f }?.let { r.getLineStart(it) }
        }
        val narrow = with(density) { narrowPx.toDp() }
        Column {
            when {
                split == null -> AnnotatedText(annotated, inline, style, Int.MAX_VALUE, Modifier.width(narrow))
                split <= 0 -> AnnotatedText(annotated, inline, style, Int.MAX_VALUE, Modifier.fillMaxWidth())
                else -> {
                    var head = annotated.subSequence(0, split)
                    // the hard line break is the gap between both parts
                    if (head.text.endsWith("\n")) head = head.subSequence(0, head.length - 1)
                    AnnotatedText(head, inline, style, Int.MAX_VALUE, Modifier.width(narrow))
                    AnnotatedText(annotated.subSequence(split, annotated.length), inline, style, Int.MAX_VALUE, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Compose's tag for [appendInlineContent] ranges. */
private const val INLINE_CONTENT_TAG = "androidx.compose.foundation.text.inlineContent"

@Composable
private fun AnnotatedText(
    annotated: AnnotatedString, inline: Map<String, InlineTextContent>, style: TextStyle, maxLines: Int, modifier: Modifier,
) {
    // rounded backgrounds (inline code, mentions, timestamps, spoilers), like Discord
    val backgrounds = remember(annotated) {
        annotated.getStringAnnotations(BG, 0, annotated.length).map { Triple(it.start, it.end, Color(it.item.toULong())) }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        annotated, style = style, inlineContent = inline, maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
        modifier = modifier.then(
            if (backgrounds.isEmpty()) Modifier
            else Modifier.drawBehind { layout?.let { l -> drawRoundedBackgrounds(l, backgrounds) } },
        ),
    )
}

/** Annotation tag of a rounded background; its item is the colour (`Color.value`). */
private const val BG = "md-bg"

private inline fun AnnotatedString.Builder.background(color: Color, block: AnnotatedString.Builder.() -> Unit) {
    val start = length
    block()
    if (length > start) addStringAnnotation(BG, color.value.toString(), start, length)
}

/**
 * Rounded rectangle behind each line of each range (Compose span backgrounds
 * are square and as tall as the line).
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRoundedBackgrounds(
    l: TextLayoutResult,
    ranges: List<Triple<Int, Int, Color>>,
    padX: Float = 0f,
) {
    val radius = CornerRadius(3.dp.toPx())
    val text = l.layoutInput.text
    for ((start, end, color) in ranges) {
        val e = end.coerceAtMost(text.length)
        if (e <= start) continue
        for (line in l.getLineForOffset(start)..l.getLineForOffset(e - 1)) {
            val ls = maxOf(start, l.getLineStart(line))
            var le = minOf(e, l.getLineEnd(line))
            while (le > ls && text[le - 1] == '\n') le--
            if (le <= ls) continue
            val left = l.getBoundingBox(ls).left
            val right = l.getBoundingBox(le - 1).right
            val top = l.getLineTop(line)
            val bottom = l.getLineBottom(line)
            val inset = (bottom - top) * 0.09f
            drawRoundRect(
                color,
                topLeft = androidx.compose.ui.geometry.Offset(minOf(left, right) - padX, top + inset),
                size = Size(kotlin.math.abs(right - left) + 2 * padX, bottom - top - 2 * inset),
                cornerRadius = radius,
            )
        }
    }
}

private fun children(n: JsonObject): List<JsonObject> = n.arr("c")

private fun AnnotatedString.Builder.appendNodes(nodes: List<JsonObject>, ctx: MdCtx, inline: MutableMap<String, InlineTextContent>) {
    val dc = ctx.dc
    for (n in nodes) {
        when (n.str("t")) {
            "text" -> append(n.str("v") ?: "")
            "b" -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendNodes(children(n), ctx, inline) }
            "i" -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendNodes(children(n), ctx, inline) }
            "u" -> withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { appendNodes(children(n), ctx, inline) }
            "s" -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendNodes(children(n), ctx, inline) }
            // monospace, 85 %, a little room on each side, rounded background
            "code" -> background(dc.codeBg) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.85.em)) {
                    append(" "); append(n.str("v") ?: ""); append(" ")
                }
            }
            "spoiler" -> {
                if (ctx.revealed) {
                    background(dc.spoilerBg.copy(alpha = 0.35f)) { appendNodes(children(n), ctx, inline) }
                } else {
                    withLink(LinkAnnotation.Clickable("spoiler") { ctx.onReveal() }) {
                        background(dc.spoilerBg) {
                            withStyle(SpanStyle(color = Color.Transparent)) { appendNodes(children(n), ctx, inline) }
                        }
                    }
                }
            }
            "link" -> {
                val url = n.str("url") ?: ""
                withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = dc.link)))) {
                    val c = children(n)
                    if (c.isEmpty()) append(url) else appendNodes(c, ctx, inline)
                }
            }
            "br" -> append("\n")
            "time" -> background(dc.timestampBg) {
                append(" "); append(formatDiscordTimestamp(n.long("ts") ?: 0L, n.str("f") ?: "f")); append(" ")
            }
            "mention" -> {
                // a coloured role mention uses the role colour, like Discord
                val roleColor = if (n.str("kind") == "role") ctx.guild?.roles?.firstOrNull { it.id == n.str("id") }?.color?.takeIf { it != 0u } else null
                val fg = roleColor?.let { Color(0xFF000000 or it.toLong()) } ?: dc.mentionText
                val bg = roleColor?.let { fg.copy(alpha = 0.15f) } ?: dc.mentionBg
                background(bg) {
                    withStyle(SpanStyle(color = fg, fontWeight = FontWeight.Medium)) {
                        append(" "); append(mentionLabel(n, ctx.guild)); append(" ")
                    }
                }
            }
            "emoji" -> {
                val id = n.str("id") ?: ""
                val animated = n.bool("animated") == true
                val key = "emoji_${id}_$animated"
                if (key !in inline) {
                    inline[key] = InlineTextContent(
                        Placeholder(ctx.emojiSize, ctx.emojiSize, PlaceholderVerticalAlign.TextCenter),
                    ) {
                        AsyncImage(
                            model = "https://cdn.discordapp.com/emojis/$id.${if (animated) "gif" else "webp"}?size=96",
                            contentDescription = n.str("name"),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                appendInlineContent(key, ":${n.str("name")}:")
            }
            // Block nodes nested in inline-only contexts (title mode paragraphs)
            "p", "h", "sub", "quote" -> {
                appendNodes(children(n), ctx, inline); append("\n")
            }
            "pre" -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = dc.codeBg)) { append(n.str("v") ?: "") }
            "list" -> {
                for (item in (n["items"] as? JsonArray).orEmpty()) {
                    append("• ")
                    appendNodes((item as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty(), ctx, inline)
                    append("\n")
                }
            }
        }
    }
}

private fun mentionLabel(n: JsonObject, g: uniffi.discohook_core.GuildData?): String = when (n.str("kind")) {
    "everyone" -> "@everyone"
    "here" -> "@here"
    "user" -> g?.members?.firstOrNull { it.id == n.str("id") }?.let { "@${it.displayName}" } ?: "@utilisateur·${n.str("id")?.takeLast(4)}"
    "role" -> g?.roles?.firstOrNull { it.id == n.str("id") }?.let { "@${it.name}" } ?: "@rôle·${n.str("id")?.takeLast(4)}"
    "channel" -> g?.channels?.firstOrNull { it.id == n.str("id") }?.let { "# ${it.name}" } ?: "# salon·${n.str("id")?.takeLast(4)}"
    "command" -> "/${n.str("name")}"
    "guide" -> "🧭 Guide du serveur"
    "browse" -> "☰ Parcourir les salons"
    "customize" -> "☰ Salons et rôles"
    "linked-roles" -> "🔗 Rôles associés"
    "game" -> "🎮 jeu·${n.str("id")?.takeLast(4)}"
    else -> "@?"
}

/** Discord `<t:…:style>` formatting, localised by the system locale. */
fun formatDiscordTimestamp(seconds: Long, style: String): String {
    val ms = seconds * 1000
    val date = Date(ms)
    return when (style) {
        "t" -> DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
        "T" -> DateFormat.getTimeInstance(DateFormat.MEDIUM).format(date)
        "d" -> DateFormat.getDateInstance(DateFormat.SHORT).format(date)
        "D" -> DateFormat.getDateInstance(DateFormat.LONG).format(date)
        "F" -> DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(date)
        "s" -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(date)
        "S" -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(date)
        "R" -> relativeTime(ms)
        else -> DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(date)
    }
}

/**
 * `<t:…:R>` like Discord: "il y a 3 jours", "dans 2 mois"… with its
 * thresholds (45 s, 45 min, 22 h, 26 days, 11 months), never a date.
 */
private fun relativeTime(ms: Long): String {
    val diff = ms - System.currentTimeMillis()
    val past = diff < 0
    val secs = kotlin.math.abs(diff) / 1000.0
    val mins = secs / 60
    val hours = mins / 60
    val days = hours / 24
    if (android.os.Build.VERSION.SDK_INT >= 24) {
        val f = android.icu.text.RelativeDateTimeFormatter.getInstance()
        val dir = if (past) android.icu.text.RelativeDateTimeFormatter.Direction.LAST else android.icu.text.RelativeDateTimeFormatter.Direction.NEXT
        fun fmt(q: Double, unit: android.icu.text.RelativeDateTimeFormatter.RelativeUnit) = f.format(kotlin.math.max(1.0, kotlin.math.round(q)), dir, unit)
        return when {
            secs < 45 -> fmt(secs, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.SECONDS)
            mins < 45 -> fmt(mins, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.MINUTES)
            hours < 22 -> fmt(hours, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.HOURS)
            days < 26 -> fmt(days, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.DAYS)
            days < 320 -> fmt(days / 30.4, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.MONTHS)
            else -> fmt(days / 365.25, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.YEARS)
        }
    }
    return DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
}

@Composable
private fun BlockNode(n: JsonObject, ctx: MdCtx) {
    val dc = ctx.dc
    val size = ctx.style.fontSize
    when (n.str("t")) {
        "h" -> {
            val level = n.int("l") ?: 1
            val factor = when (level) { 1 -> 1.5f; 2 -> 1.25f; else -> 1f }
            val st = ctx.style.copy(
                fontSize = (size.value * factor).sp,
                lineHeight = (size.value * factor * 1.375f).sp,
                fontWeight = FontWeight.Bold,
                color = dc.header,
            )
            InlineText(children(n), ctx, false, style = st, modifier = Modifier.padding(top = if (level == 3) 4.dp else 8.dp, bottom = 4.dp))
        }
        "sub" -> InlineText(
            children(n), ctx, false,
            style = ctx.style.copy(fontSize = (size.value * 0.8125f).sp, lineHeight = (size.value * 1.1f).sp, color = dc.muted),
        )
        // long lines wrap, like Discord; colours for the language
        "pre" -> {
            val code = n.str("v") ?: ""
            val lang = n.str("lang")
            val styled = remember(code, lang, dc) { codeBlockText(code, lang, dc) }
            Box(
                Modifier
                    .padding(vertical = 4.dp)
                    .fillMaxWidth()
                    .background(dc.codeBg, RoundedCornerShape(4.dp))
                    .border(1.dp, dc.codeBorder, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                Text(
                    styled,
                    fontFamily = FontFamily.Monospace,
                    fontSize = (size.value * 0.875f).sp,
                    lineHeight = (size.value * 1.125f).sp,
                    color = dc.text,
                )
            }
        }
        "quote" -> {
            val bar = dc.interactive.copy(alpha = 0.45f)
            Column(
                Modifier
                    .padding(vertical = 2.dp)
                    .drawBehind { drawRoundRect(bar, size = Size(4.dp.toPx(), this.size.height), cornerRadius = CornerRadius(2.dp.toPx())) }
                    .padding(start = 16.dp),
            ) { Segments(segments(children(n)), ctx) }
        }
        "list" -> {
            val ordered = n.bool("ordered") == true
            val start = n.long("start") ?: 1L
            val depth = n.int("depth") ?: 1
            val items = (n["items"] as? JsonArray).orEmpty()
            Column(Modifier.padding(start = 4.dp, top = 2.dp)) {
                items.forEachIndexed { i, item ->
                    val nodes = (item as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                    Row(Modifier.padding(bottom = 2.dp)) {
                        // disc, circle, then square as lists nest (like Discord); numbers keep counting
                        val digits = (start + items.size - 1).toString().length
                        Text(
                            if (ordered) "${start + i}." else when (depth) { 1 -> "•"; 2 -> "◦"; else -> "▪" },
                            style = ctx.style,
                            textAlign = if (ordered) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(end = 6.dp).width(if (ordered) (10 + 9 * digits).dp else 14.dp),
                        )
                        Column(Modifier.weight(1f)) { Segments(segments(nodes), ctx) }
                    }
                }
            }
        }
        "p" -> Column(Modifier.padding(bottom = 6.dp)) { Segments(segments(children(n)), ctx) }
    }
}

/** Discord's code colours (highlight.js, Solarized). */
fun codeTokenColor(kind: String, dark: Boolean): Color? = when (kind) {
    "comment" -> if (dark) Color(0xFF6C7E86) else Color(0xFF93A1A1)
    "keyword" -> Color(0xFF859900)
    // diff: a real green, a little dark
    "addition" -> Color(0xFF2EA043)
    "string", "number", "literal" -> Color(0xFF2AA198)
    "title", "section", "tag" -> Color(0xFF268BD2)
    "attr", "variable", "type" -> Color(0xFFB58900)
    "meta" -> Color(0xFFCB4B16)
    "built_in", "deletion" -> Color(0xFFDC322F)
    else -> null
}

/** A code block's text with its colours (`ansi`: escape codes turned into colours). */
private fun codeBlockText(code: String, lang: String?, dc: DColors): AnnotatedString {
    if (lang.equals("ansi", ignoreCase = true)) {
        val a = runCatching { uniffi.discohook_core.ansiCode(code) }.getOrNull() ?: return AnnotatedString(code)
        return buildAnnotatedString {
            append(a.text)
            for (sp in a.spans) {
                addStyle(
                    SpanStyle(
                        color = sp.fg?.let { Color(0xFF000000 or it.toLong()) } ?: Color.Unspecified,
                        background = sp.bg?.let { Color(0xFF000000 or it.toLong()) } ?: Color.Unspecified,
                        fontWeight = if (sp.bold) FontWeight.Bold else null,
                        textDecoration = if (sp.underline) TextDecoration.Underline else null,
                    ),
                    sp.start.toInt(), sp.end.toInt().coerceAtMost(a.text.length),
                )
            }
        }
    }
    val spans = if (lang.isNullOrBlank()) emptyList() else runCatching { uniffi.discohook_core.highlightCode(code, lang) }.getOrDefault(emptyList())
    return buildAnnotatedString {
        append(code)
        for (sp in spans) {
            val c = codeTokenColor(sp.kind, dc.dark) ?: continue
            addStyle(SpanStyle(color = c), sp.start.toInt(), sp.end.toInt().coerceAtMost(code.length))
        }
    }
}
