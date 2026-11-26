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
    Column(modifier) { Segments(segs, ctx) }
}

@Composable
private fun Segments(segs: List<Seg>, ctx: MdCtx) {
    for (s in segs) {
        when (s) {
            is Seg.Inline -> InlineText(s.nodes, ctx, s.trimLead, trimTrail = s.trimTrail)
            is Seg.Block -> BlockNode(s.node, ctx)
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
    Text(
        annotated, style = style, inlineContent = inline, maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = modifier,
    )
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
            "code" -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = dc.codeBg, fontSize = 0.85.em),
            ) { append(" "); append(n.str("v") ?: ""); append(" ") }
            "spoiler" -> {
                if (ctx.revealed) {
                    withStyle(SpanStyle(background = dc.spoilerBg.copy(alpha = 0.35f))) { appendNodes(children(n), ctx, inline) }
                } else {
                    withLink(LinkAnnotation.Clickable("spoiler") { ctx.onReveal() }) {
                        withStyle(SpanStyle(color = Color.Transparent, background = dc.spoilerBg)) {
                            appendNodes(children(n), ctx, inline)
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
            "time" -> withStyle(SpanStyle(background = dc.timestampBg)) {
                append(formatDiscordTimestamp(n.long("ts") ?: 0L, n.str("f") ?: "f"))
            }
            "mention" -> {
                // a coloured role mention uses the role colour, like Discord
                val roleColor = if (n.str("kind") == "role") ctx.guild?.roles?.firstOrNull { it.id == n.str("id") }?.color?.takeIf { it != 0u } else null
                val fg = roleColor?.let { Color(0xFF000000 or it.toLong()) } ?: dc.mentionText
                val bg = roleColor?.let { fg.copy(alpha = 0.15f) } ?: dc.mentionBg
                withStyle(SpanStyle(color = fg, background = bg, fontWeight = FontWeight.Medium)) {
                    append(mentionLabel(n, ctx.guild))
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
        "R" -> DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
        else -> DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(date)
    }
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
        "pre" -> Box(
            Modifier
                .padding(vertical = 4.dp)
                .fillMaxWidth()
                .background(dc.codeBg, RoundedCornerShape(4.dp))
                .border(1.dp, dc.codeBorder, RoundedCornerShape(4.dp))
                .horizontalScroll(rememberScrollState())
                .padding(8.dp),
        ) {
            Text(
                n.str("v") ?: "",
                fontFamily = FontFamily.Monospace,
                fontSize = (size.value * 0.875f).sp,
                lineHeight = (size.value * 1.125f).sp,
                color = dc.text,
                softWrap = false,
            )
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
                        Text(
                            if (ordered) "${start + i}." else if (depth > 1) "◦" else "•",
                            style = ctx.style,
                            modifier = Modifier.widthIn(min = if (ordered) 24.dp else 16.dp),
                        )
                        Column(Modifier.weight(1f)) { Segments(segments(nodes), ctx) }
                    }
                }
            }
        }
        "p" -> Column(Modifier.padding(bottom = 6.dp)) { Segments(segments(children(n)), ctx) }
    }
}
