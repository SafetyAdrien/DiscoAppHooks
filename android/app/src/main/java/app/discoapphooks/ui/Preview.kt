@file:OptIn(ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.compose.foundation.shape.CircleShape

import androidx.compose.ui.layout.positionInParent

import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.min

import android.os.Build
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch
import androidx.compose.material3.PlainTooltip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import app.discoapphooks.ui.theme.LocalPreviewScale
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import kotlinx.serialization.json.JsonObject
import uniffi.discohook_core.MessageDisplay
import uniffi.discohook_core.WebhookTarget
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Resolves `attachment://name` against a message's local / remote files. */
class MediaResolver(private val data: JsonObject) {
    private val local = data.arr("_files")
    private val remote = data.arr("attachments")
    private fun matches(f: JsonObject, name: String) = f.str("filename").let { it == name || "SPOILER_$it" == name }

    fun model(url: String?): Any? {
        if (url.isNullOrBlank()) return null
        if (!url.startsWith("attachment://")) return url
        val name = url.removePrefix("attachment://")
        local.firstOrNull { matches(it, name) }?.str("path")?.let { return File(it) }
        return remote.firstOrNull { matches(it, name) }?.str("url")
    }

    fun file(url: String?): JsonObject? {
        val name = url?.removePrefix("attachment://") ?: return null
        return local.firstOrNull { matches(it, name) } ?: remote.firstOrNull { matches(it, name) }
    }
}

fun humanSize(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.2f Mo".format(bytes / 1048576.0)
    bytes >= 1 shl 10 -> "%.1f Ko".format(bytes / 1024.0)
    else -> "$bytes octets"
}

private fun timeLabel(ms: Long): String {
    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
    return when {
        DateUtils.isToday(ms) -> "Aujourd'hui à $time"
        DateUtils.isToday(ms + DateUtils.DAY_IN_MILLIS) -> "Hier à $time"
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(ms)) + " $time"
    }
}

/** Full-screen image viewer state shared by the preview. */
val LocalOpenImage = staticCompositionLocalOf<(Any?) -> Unit> { {} }

@Composable
fun PreviewPane(vm: AppViewModel, modifier: Modifier = Modifier) {
    val dc = Dc.c
    var viewing by remember { mutableStateOf<Any?>(null) }
    var modal by remember { mutableStateOf<JsonObject?>(null) }
    val messages = vm.messages
    val profile = vm.previewProfile
    CompositionLocalProvider(
        LocalOpenImage provides { viewing = it }, LocalOpenModal provides { modal = it },
        LocalForumTags provides vm.forumDestination?.tags.orEmpty(),
        LocalIsForum provides (vm.forumDestination != null),
    ) {
        LazyColumn(
            modifier.fillMaxSize().background(dc.bgPrimary),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        ) {
            itemsIndexed(messages, key = { _, m -> m.key }) { i, m ->
                MessagePreview(m, messages.getOrNull(i - 1), profile, vm.settings.messageDisplay, vm.settings.compactAvatars)
            }
            if (messages.isEmpty()) {
                item {
                    Text("Aucun message", color = dc.muted, modifier = Modifier.padding(24.dp))
                }
            }
        }
    }
    modal?.let { DiscordModal(it, profile.name, profile.avatarUrl) { modal = null } }
    viewing?.let { model ->
        Dialog(onDismissRequest = { viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).clickable { viewing = null },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(model, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().padding(8.dp))
            }
        }
    }
}

private val renderTime = System.currentTimeMillis()

@Composable
fun MessagePreview(
    m: JsonObject,
    previous: JsonObject?,
    /** Profile Discord shows without overrides (webhook, or the bot). */
    fallback: AppViewModel.Profile?,
    display: MessageDisplay,
    compactAvatars: Boolean,
) {
    val dc = Dc.c
    val scale = LocalPreviewScale.current
    val data = m.child("data") ?: EmptyObj
    val prev = previous?.child("data")
    val threadName = data.str("thread_name")?.takeIf { it.isNotBlank() }
    val username = data.str("username")?.takeIf { it.isNotBlank() } ?: fallback?.name ?: "Dishooks"
    val avatar = data.str("avatar_url")?.takeIf { it.isNotBlank() } ?: fallback?.avatarUrl
    val showHeader = prev == null || threadName != null ||
        prev.str("username") != data.str("username") || prev.str("avatar_url") != data.str("avatar_url")
    val v2 = data.isV2()
    val resolver = remember(data) { MediaResolver(data) }
    val edited = m.has("reference")
    val bodyStyle = TextStyle(fontSize = (16 * scale).sp, lineHeight = (22 * scale).sp)

    Column(Modifier.fillMaxWidth()) {
        // a post title is a forum post only in a forum / media channel;
        // anywhere else it is a thread, drawn under the message
        val isForum = LocalIsForum.current
        if (threadName != null && isForum) {
            val known = LocalForumTags.current
            val ids = (data["applied_tags"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
            ForumPostHeader(threadName, ids.mapNotNull { id -> known.firstOrNull { it.id == id } }, scale)
        }
        val compact = display == MessageDisplay.COMPACT
        // @silent: Discord's bell-with-a-z, right after the time
        val silent = ((data.long("flags") ?: 0L) and app.discoapphooks.Flags.SUPPRESS_NOTIFICATIONS) != 0L
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = if (showHeader && !compact) 14.dp else 2.dp),
        ) {
            if (!compact) {
                if (showHeader) Avatar(avatar, 40.dp)
                else Box(Modifier.width(40.dp).padding(top = 3.dp), contentAlignment = Alignment.TopCenter) {
                    // no header (same author just above): in the gutter, where Discord shows the time
                    if (silent) SilentIndicator(scale)
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showHeader || compact) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (compact) {
                            Text(
                                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(renderTime)),
                                color = dc.muted, fontSize = (11 * scale).sp,
                            )
                            if (silent) { Spacer(Modifier.width(3.dp)); SilentIndicator(scale) }
                            Spacer(Modifier.width(6.dp))
                            if (compactAvatars) {
                                Avatar(avatar, 16.dp); Spacer(Modifier.width(4.dp))
                            }
                        }
                        Text(
                            username, color = dc.header, fontWeight = FontWeight.Medium, fontSize = (16 * scale).sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(4.dp))
                        AppBadge()
                        if (!compact) {
                            Spacer(Modifier.width(6.dp))
                            Text(timeLabel(renderTime), color = dc.muted, fontSize = (12 * scale).sp, maxLines = 1)
                            if (silent) { Spacer(Modifier.width(4.dp)); SilentIndicator(scale) }
                        }
                    }
                }
                val content = data.str("content")?.trim()
                if (!v2 && !content.isNullOrEmpty()) {
                    Markdown(content, style = bodyStyle)
                }
                if (edited) Text("(modifié)", color = dc.muted, fontSize = (10 * scale).sp)
                MessageAttachments(data, resolver, v2)
                if (!v2) {
                    // A poll sits above the embeds
                    data.child("poll")?.let { PollPreview(it, scale) }
                    EmbedList(data.arr("embeds"), resolver, scale)
                    for (row in data.arr("components")) ActionRowPreview(row, scale)
                } else {
                    V2Components(data.arr("components"), resolver, scale, gap = 4.dp)
                }
                // A public thread started from this message: its bar sits under it
                val threadOf = (if (!isForum) threadName else null)
                    ?: data.child("_thread")?.str("name")?.trim()?.takeIf { it.isNotEmpty() && threadName == null }
                if (threadOf != null && !edited && !m.has("thread_id")) {
                    ThreadStarterBar(threadOf, fromAvatar = !compact, avatarShown = showHeader, scale = scale)
                }
            }
        }
    }
}

/**
 * Discord's indicator of a message sent with @silent: a small bell with a
 * "z", muted, right after the time. Touch: its tooltip, like the hover on
 * Discord.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SilentIndicator(scale: Float) {
    val dc = Dc.c
    val tip = androidx.compose.material3.rememberTooltipState()
    val scope = rememberCoroutineScope()
    androidx.compose.material3.TooltipBox(
        positionProvider = androidx.compose.material3.TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip(containerColor = dc.solid(dc.bgFloating), contentColor = dc.header) {
                Text("Message silencieux : envoyé sans notification", color = dc.header, fontSize = 13.sp)
            }
        },
        state = tip,
    ) {
        Icon(
            Icons.Rounded.NotificationsPaused, "Message silencieux", tint = dc.muted,
            modifier = Modifier.size((14 * scale).dp).clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
            ) { scope.launch { tip.show() } },
        )
    }
}

/**
 * Discord's bar under a message a thread was started from: the thread's
 * name, its message count and last activity, tied to the author's avatar
 * by the curved "spine".
 */
@Composable
private fun ThreadStarterBar(name: String, fromAvatar: Boolean, avatarShown: Boolean, scale: Float) {
    val dc = Dc.c
    // where the bar sits in the message column (the spine starts under the avatar)
    var top by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .padding(top = 4.dp)
            .onPlaced { top = it.positionInParent().y }
            .drawBehind {
                if (!fromAvatar) return@drawBehind
                val x = -34.dp.toPx() // centre of the 40 dp avatar, 14 dp left of the text
                val startY = (if (avatarShown) 46.dp.toPx() else 0f) - top
                val midY = size.height / 2
                val r = 10.dp.toPx()
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(x, startY)
                    lineTo(x, midY - r)
                    quadraticTo(x, midY, x + r, midY)
                    lineTo(0f, midY) // touches the box, as in Discord
                }
                drawPath(path, dc.interactive.copy(alpha = 0.4f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
            }
            // as wide as its text, like Discord (not the whole row)
            .widthIn(max = 480.dp)
            .clip(shape)
            .background(dc.bgSecondary)
            .border(1.dp, dc.border, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(IntrinsicSize.Max)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name, color = dc.header, fontWeight = FontWeight.Bold, fontSize = (15 * scale).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Text("Voir le fil ›", color = dc.link, fontWeight = FontWeight.SemiBold, fontSize = (15 * scale).sp, maxLines = 1)
            }
            Spacer(Modifier.height(2.dp))
            Text("Il n'y a pas encore de messages dans ce fil.", color = dc.text, fontSize = (14 * scale).sp, maxLines = 2)
        }
    }
}

@Composable
private fun AppBadge() {
    val dc = Dc.c
    Row(
        Modifier.clip(RoundedCornerShape(4.dp)).background(dc.brand).padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("APP", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
    }
}

@Composable
private fun ForumPostHeader(name: String, tags: List<uniffi.discohook_core.ForumTag>, scale: Float) {
    val dc = Dc.c
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp)
            .fillMaxWidth()
            .clip(Shapes.sm)
            .background(dc.bgSecondary)
            .border(1.dp, dc.border, Shapes.sm)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Forum, null, tint = dc.interactive, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(name, color = dc.header, fontWeight = FontWeight.Bold, fontSize = (18 * scale).sp)
            Text("Nouveau post de forum", color = dc.muted, fontSize = 12.sp)
            // the post's tags, under its title as in Discord
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { for (t in tags) ForumTagPill(t, selected = false, small = true) }
            }
        }
    }
}

/** Whether the messages go to a forum / media channel (post header above the message). */
val LocalIsForum = staticCompositionLocalOf { false }

/** Tags of the forum post shown by the preview (from the destination forum). */
val LocalForumTags = staticCompositionLocalOf<List<uniffi.discohook_core.ForumTag>> { emptyList() }

/**
 * A forum tag as Discord draws it: a rounded pill with its emoji. Chosen
 * tags (picker) are blurple; [small] is the post's tag list.
 */
@Composable
fun ForumTagPill(tag: uniffi.discohook_core.ForumTag, selected: Boolean, small: Boolean = false, modifier: Modifier = Modifier) {
    val dc = Dc.c
    val emoji = if (small) 14.dp else 16.dp
    Row(
        modifier
            .clip(CircleShape)
            .background(if (selected) dc.brand else dc.btnSecondary)
            .padding(horizontal = if (small) 8.dp else 12.dp, vertical = if (small) 3.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            tag.emojiId != null -> {
                coil.compose.AsyncImage("https://cdn.discordapp.com/emojis/${tag.emojiId}.webp?size=32", tag.emojiName, Modifier.size(emoji))
                Spacer(Modifier.width(if (small) 4.dp else 6.dp))
            }
            tag.emojiName != null -> {
                Text(tag.emojiName!!, fontSize = if (small) 12.sp else 14.sp)
                Spacer(Modifier.width(if (small) 4.dp else 6.dp))
            }
        }
        Text(
            tag.name, color = if (selected) Color.White else dc.header, maxLines = 1,
            fontSize = if (small) 12.sp else 14.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}

// ── attachments ────────────────────────────────────────────────────────

@Composable
private fun MessageAttachments(data: JsonObject, resolver: MediaResolver, v2: Boolean) {
    // Attachments referenced with attachment:// are displayed where they are
    // used; V2 messages never show unreferenced attachments.
    if (v2) return
    val raw = remember(data) { data.toString() }
    val all = data.arr("_files").map { it to (it.str("path")?.let(::File) as Any?) } +
        data.arr("attachments").map { it to (it.str("url") as Any?) }
    val shown = all.filter { (f, _) -> !raw.contains("attachment://${f.str("filename")}") }
    if (shown.isEmpty()) return
    val images = shown.filter { (f, _) -> f.str("content_type")?.startsWith("image/") == true }
    val others = shown - images.toSet()
    if (images.isNotEmpty()) {
        MediaMosaic(images.map { (f, model) -> MosaicItem(model, f.bool("spoiler") == true || f.str("filename")?.startsWith("SPOILER_") == true) })
    }
    for ((f, _) in others) FileCard(f.str("filename") ?: "fichier", f.long("size"))
}

@Composable
fun FileCard(name: String, size: Long?, spoiler: Boolean = false) {
    val dc = Dc.c
    Row(
        Modifier
            .widthIn(max = 432.dp)
            .fillMaxWidth()
            .clip(Shapes.sm)
            .background(dc.bgSecondary)
            .border(1.dp, dc.border, Shapes.sm)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Description, null, tint = dc.brand, modifier = Modifier.size(36.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(if (spoiler) "SPOILER · $name" else name, color = dc.link, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (size != null) Text(humanSize(size), color = dc.muted, fontSize = 12.sp)
        }
        Icon(Icons.Rounded.Download, null, tint = dc.interactive)
    }
}

// ── media ──────────────────────────────────────────────────────────────

data class MosaicItem(val model: Any?, val spoiler: Boolean = false, val description: String? = null)

@Composable
private fun Spoilerable(spoiler: Boolean, modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    var revealed by remember { mutableStateOf(!spoiler) }
    Box(modifier) {
        content(if (!revealed && Build.VERSION.SDK_INT >= 31) Modifier.blur(32.dp) else Modifier)
        if (!revealed) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(if (Build.VERSION.SDK_INT >= 31) Color.Black.copy(alpha = 0.35f) else Dc.c.spoilerBg)
                    .clickable { revealed = true },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "SPOILER", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Tile(item: MosaicItem, modifier: Modifier) {
    val open = LocalOpenImage.current
    Spoilerable(item.spoiler, modifier.clip(RoundedCornerShape(4.dp)).background(Dc.c.bgTertiary)) { extra ->
        AsyncImage(
            item.model, item.description, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().then(extra).clickable { open(item.model) },
        )
    }
}

/** Image shown with its natural aspect ratio (single image, embed image). */
@Composable
fun NaturalImage(model: Any?, modifier: Modifier = Modifier, maxHeight: Int = 350, spoiler: Boolean = false, description: String? = null) {
    val painter = rememberAsyncImagePainter(model)
    val state = painter.state
    val ratio = (state as? AsyncImagePainter.State.Success)?.painter?.intrinsicSize?.let {
        if (it.width > 0 && it.height > 0) it.width / it.height else null
    } ?: (16f / 9f)
    val open = LocalOpenImage.current
    Spoilerable(
        spoiler,
        modifier
            .widthIn(max = 400.dp)
            .heightIn(max = maxHeight.dp)
            .aspectRatio(ratio.coerceIn(0.3f, 4f), matchHeightConstraintsFirst = false)
            .clip(Shapes.sm)
            .background(Dc.c.bgTertiary),
    ) { extra ->
        androidx.compose.foundation.Image(
            painter, description, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().then(extra).clickable { open(model) },
        )
    }
}

/** Discord's media mosaic for 1–10 items. */
@Composable
fun MediaMosaic(items: List<MosaicItem>, modifier: Modifier = Modifier) {
    val gap = 4.dp
    val list = items.take(10)
    if (list.isEmpty()) return
    if (list.size == 1) {
        NaturalImage(list[0].model, modifier, spoiler = list[0].spoiler, description = list[0].description)
        return
    }
    @Composable
    fun row(slice: List<MosaicItem>, ratio: Float) {
        Row(Modifier.fillMaxWidth().aspectRatio(ratio), horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (it in slice) Tile(it, Modifier.weight(1f).fillMaxHeight())
        }
    }
    Column(
        modifier.widthIn(max = 520.dp).fillMaxWidth().clip(Shapes.sm),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        when (list.size) {
            2 -> row(list, 2f)
            3 -> Row(Modifier.fillMaxWidth().aspectRatio(1.5f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Tile(list[0], Modifier.weight(2f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Tile(list[1], Modifier.weight(1f).fillMaxWidth())
                    Tile(list[2], Modifier.weight(1f).fillMaxWidth())
                }
            }
            4 -> { row(list.subList(0, 2), 2f); row(list.subList(2, 4), 2f) }
            5 -> { row(list.subList(0, 2), 2f); row(list.subList(2, 5), 3f) }
            6 -> { row(list.subList(0, 3), 3f); row(list.subList(3, 6), 3f) }
            7 -> { row(list.subList(0, 1), 16f / 9f); row(list.subList(1, 4), 3f); row(list.subList(4, 7), 3f) }
            8 -> { row(list.subList(0, 2), 2f); row(list.subList(2, 5), 3f); row(list.subList(5, 8), 3f) }
            9 -> { row(list.subList(0, 3), 3f); row(list.subList(3, 6), 3f); row(list.subList(6, 9), 3f) }
            else -> { row(list.subList(0, 1), 16f / 9f); row(list.subList(1, 4), 3f); row(list.subList(4, 7), 3f); row(list.subList(7, 10), 3f) }
        }
    }
}

// ── embeds ─────────────────────────────────────────────────────────────

@Composable
private fun EmbedList(embeds: List<JsonObject>, resolver: MediaResolver, scale: Float) {
    // Like Discord: consecutive embeds sharing the first embed's URL merge
    // their images into a 4-image gallery.
    var i = 0
    while (i < embeds.size) {
        val e = embeds[i]
        val extra = mutableListOf<String>()
        val url = e.str("url")
        var j = i + 1
        if (url != null) {
            while (j < embeds.size && embeds[j].str("url") == url && extra.size < 3) {
                embeds[j].child("image")?.str("url")?.let { extra += it }
                j++
            }
        }
        EmbedPreview(e, resolver, extra, scale)
        i = if (url != null) j else i + 1
    }
}

@Composable
fun EmbedPreview(e: JsonObject, resolver: MediaResolver, extraImages: List<String>, scale: Float) {
    val dc = Dc.c
    val uri = LocalUriHandler.current
    val bar = e.long("color")?.let { Color(0xFF000000 or it) } ?: dc.embedBorder
    val s = { v: Float -> (v * scale).sp }
    Column(
        Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(dc.embedBg)
            .drawBehind { drawRoundRect(bar, size = Size(4.dp.toPx(), size.height), cornerRadius = CornerRadius(4.dp.toPx())) }
            .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
    ) {
        val thumb = e.child("thumbnail")?.str("url")
        Row {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                e.child("author")?.let { a ->
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        a.str("icon_url")?.let { Avatar(resolver.model(it)?.toString(), 24.dp); Spacer(Modifier.width(8.dp)) }
                        Text(
                            a.str("name") ?: "", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = s(14f),
                            modifier = a.str("url")?.let { u -> Modifier.clickable { runCatching { uri.openUri(u) } } } ?: Modifier,
                        )
                    }
                }
                e.str("title")?.let { t ->
                    val link = e.str("url")
                    Markdown(
                        t, title = true,
                        style = TextStyle(fontSize = s(16f), lineHeight = s(22f), fontWeight = FontWeight.SemiBold),
                        color = if (link != null) dc.link else dc.header,
                        modifier = Modifier.padding(top = 8.dp).then(
                            if (link != null) Modifier.clickable { runCatching { uri.openUri(link) } } else Modifier,
                        ),
                    )
                }
                e.str("description")?.let { d ->
                    Markdown(d, style = TextStyle(fontSize = s(14f), lineHeight = s(18f)), allowJumbo = false, modifier = Modifier.padding(top = 8.dp))
                }
                val fields = e.arr("fields")
                if (fields.isNotEmpty()) EmbedFields(fields, scale)
            }
            if (thumb != null) {
                Spacer(Modifier.width(16.dp))
                AsyncImage(
                    resolver.model(thumb), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.padding(top = 8.dp).size(80.dp).clip(RoundedCornerShape(4.dp)),
                )
            }
        }
        val image = e.child("image")?.str("url")
        val images = listOfNotNull(image) + extraImages
        if (images.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            MediaMosaic(images.map { MosaicItem(resolver.model(it)) })
        }
        val footer = e.child("footer")
        val ts = e.str("timestamp")?.let { uniffi.discohook_core.iso8601ToMillis(it) }
        if (footer != null || ts != null) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                footer?.str("icon_url")?.let { Avatar(resolver.model(it)?.toString(), 20.dp); Spacer(Modifier.width(8.dp)) }
                val parts = listOfNotNull(footer?.str("text"), ts?.let(::timeLabel))
                Text(parts.joinToString(" • "), color = dc.text.copy(alpha = 0.85f), fontSize = s(12f), fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun EmbedFields(fields: List<JsonObject>, scale: Float) {
    val lines = remember(fields) {
        val out = mutableListOf<MutableList<JsonObject>>()
        for (f in fields) {
            val cur = out.lastOrNull()
            if (cur != null && f.bool("inline") == true && cur.last().bool("inline") == true && cur.size < 3) cur += f
            else out += mutableListOf(f)
        }
        out
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (line in lines) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in line) {
                    Column(Modifier.weight(1f)) {
                        Markdown(
                            f.str("name") ?: "", title = true,
                            style = TextStyle(fontSize = (14 * scale).sp, lineHeight = (18 * scale).sp, fontWeight = FontWeight.SemiBold),
                            color = Dc.c.header,
                        )
                        Markdown(f.str("value") ?: "", style = TextStyle(fontSize = (14 * scale).sp, lineHeight = (18 * scale).sp), allowJumbo = false)
                    }
                }
                if (line.size in 1..2 && line.all { it.bool("inline") == true }) {
                    repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

// ── components ─────────────────────────────────────────────────────────

@Composable
fun ActionRowPreview(row: JsonObject, scale: Float) {
    FlowRow(
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (c in row.arr("components")) {
            if (c.int("type") == CT.BUTTON) ButtonPreview(c, scale) else SelectPreview(c, scale)
        }
    }
}

@Composable
fun ButtonPreview(b: JsonObject, scale: Float) {
    val dc = Dc.c
    val uri = LocalUriHandler.current
    val style = b.int("style") ?: BS.SECONDARY
    val bg = when (style) {
        BS.PRIMARY -> dc.brand
        BS.SUCCESS -> dc.btnSuccess
        BS.DANGER -> dc.btnDanger
        BS.PREMIUM -> dc.brand
        else -> dc.btnSecondary
    }
    val disabled = b.bool("disabled") == true
    // Grey buttons (secondary, link) use the theme's strong text colour so
    // they stay readable on light themes; coloured ones are always white.
    val fg = if (style == BS.SECONDARY || style == BS.LINK || style !in BS.PRIMARY..BS.PREMIUM) dc.header else Color.White
    val openModal = LocalOpenModal.current
    val modal = b.child("_modal")
    Row(
        Modifier
            .heightIn(min = 32.dp)
            .clip(ComponentShape)
            .background(if (disabled) bg.copy(alpha = 0.5f) else bg)
            .border(1.dp, Color.White.copy(alpha = 0.08f), ComponentShape)
            .clickable(enabled = !disabled && (style == BS.LINK || modal != null)) {
                if (style == BS.LINK) b.str("url")?.let { runCatching { uri.openUri(it) } } else modal?.let(openModal)
            }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        b.child("emoji")?.let { EmojiView(it, 18.dp); if (b.str("label") != null) Spacer(Modifier.width(6.dp)) }
        b.str("label")?.let {
            Text(it, color = fg.copy(alpha = if (disabled) 0.6f else 1f), fontSize = (14 * scale).sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        if (style == BS.LINK) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = fg, modifier = Modifier.size(14.dp))
        }
        if (style == BS.PREMIUM) Text("💎 Premium", color = Color.White, fontSize = (14 * scale).sp)
    }
}

@Composable
fun EmojiView(e: JsonObject, size: androidx.compose.ui.unit.Dp) {
    val id = e.str("id")
    if (id != null) {
        AsyncImage(
            "https://cdn.discordapp.com/emojis/$id.${if (e.bool("animated") == true) "gif" else "webp"}?size=48",
            e.str("name"), modifier = Modifier.size(size),
        )
    } else {
        Text(e.str("name") ?: "", fontSize = (size.value * 0.8f).sp)
    }
}

@Composable
private fun SelectPreview(s: JsonObject, scale: Float) {
    val dc = Dc.c
    val default = s.arr("options").filter { it.bool("default") == true }.joinToString { it.str("label") ?: "" }
    val placeholder = s.str("placeholder") ?: when (s.int("type")) {
        CT.USER_SELECT -> "Sélectionne un utilisateur"
        CT.ROLE_SELECT -> "Sélectionne un rôle"
        CT.MENTIONABLE_SELECT -> "Sélectionne un utilisateur ou un rôle"
        CT.CHANNEL_SELECT -> "Sélectionne un salon"
        else -> "Fais un choix"
    }
    Row(
        Modifier
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(ComponentShape)
            .background(dc.bgTertiary)
            .border(1.dp, dc.border, ComponentShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            default.ifEmpty { placeholder }, color = if (default.isEmpty()) dc.muted else dc.text,
            fontSize = (15 * scale).sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Rounded.ExpandMore, null, tint = dc.interactive)
    }
}

/**
 * Side of a section thumbnail. Discord's sizes (Bot UI Kit): 1 large (85),
 * 3 medium (64), 4 small (40); the responsive ones (0, and 2) shrink when
 * the section is narrow. No size: large responsive, Discord's default.
 */
private fun thumbnailSide(size: Int?, sectionWidth: Dp): Dp = when (size) {
    1 -> 85.dp
    3 -> 64.dp
    4 -> 40.dp
    2 -> min(64.dp, sectionWidth * 0.22f)
    else -> min(85.dp, sectionWidth * 0.3f)
}

@Composable
private fun SectionThumbnail(t: JsonObject, resolver: MediaResolver, sectionWidth: Dp) {
    Spoilerable(t.bool("spoiler") == true, Modifier.size(thumbnailSide(t.int("size"), sectionWidth)).clip(Shapes.sm)) { extra ->
        AsyncImage(
            resolver.model(t.child("media")?.str("url")), t.str("description"),
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().then(extra),
        )
    }
}

/**
 * Texts of a section with [accessory] at their top end: the lines beside it
 * are shorter and the next ones take the whole width, as in Discord.
 */
@Composable
private fun TextsAroundEnd(texts: List<JsonObject>, style: TextStyle, modifier: Modifier, accessory: @Composable () -> Unit) {
    val density = LocalDensity.current
    var box by remember { mutableStateOf(IntSize.Zero) }
    val tops = remember(texts.size) { mutableStateListOf(*Array(texts.size) { 0 }) }
    Box(modifier) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            texts.forEachIndexed { i, t ->
                val left = box.height - tops.getOrElse(i) { 0 }
                val float = if (box.width > 0 && left > 0) with(density) { DpSize(box.width.toDp() + 12.dp, left.toDp()) } else null
                Markdown(
                    t.str("content") ?: "", style = style, allowJumbo = false, floatEnd = float,
                    modifier = Modifier.onGloballyPositioned { if (i < tops.size) tops[i] = it.positionInParent().y.toInt() },
                )
            }
        }
        Box(Modifier.align(Alignment.TopEnd).onSizeChanged { box = it }) { accessory() }
    }
}

/**
 * Collapsible (Bot UI Kit): groups separated by lines, each with its title,
 * description and chevron; tapping the header folds / unfolds it.
 */
@Composable
private fun CollapsiblePreview(c: JsonObject, resolver: MediaResolver, scale: Float) {
    val dc = Dc.c
    @Composable fun line() = Box(Modifier.fillMaxWidth().height(1.dp).background(dc.divider))
    Column(Modifier.fillMaxWidth()) {
        line()
        for (item in c.arr("items")) {
            val initially = item.bool("expanded") == true
            var open by remember(item.key, initially) { mutableStateOf(initially) }
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        item.str("label").orEmpty(), color = dc.header, fontWeight = FontWeight.SemiBold,
                        fontSize = (15 * scale).sp, lineHeight = (20 * scale).sp,
                    )
                    item.str("description")?.takeIf(String::isNotBlank)?.let {
                        Text(it, color = dc.headerSecondary, fontSize = (13 * scale).sp, lineHeight = (16 * scale).sp)
                    }
                }
                Icon(
                    if (open) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                    if (open) "Replier" else "Déplier", tint = dc.header, modifier = Modifier.size((22 * scale).dp),
                )
            }
            if (open) {
                Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    V2Components(item.arr("components"), resolver, scale, gap = 8.dp)
                }
            }
            line()
        }
    }
}

/**
 * Components of a list spaced by [gap]: a collapsible right after another
 * one joins it (a single line between them, as one block), like Discord.
 */
@Composable
private fun V2Components(list: List<JsonObject>, resolver: MediaResolver, scale: Float, gap: Dp) {
    list.forEachIndexed { i, c ->
        val joins = i > 0 && c.int("type") == CT.COLLAPSIBLE && list[i - 1].int("type") == CT.COLLAPSIBLE
        if (!joins) V2Component(c, resolver, scale)
        else Box(
            Modifier.layout { m, k ->
                // up over the gap and this collapsible's own top line
                val up = (gap + 1.dp).roundToPx()
                val p = m.measure(k)
                layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
            },
        ) { V2Component(c, resolver, scale) }
    }
}

@Composable
fun V2Component(c: JsonObject, resolver: MediaResolver, scale: Float) {
    val dc = Dc.c
    val text = TextStyle(fontSize = (16 * scale).sp, lineHeight = (22 * scale).sp)
    when (c.int("type")) {
        CT.TEXT_DISPLAY -> Markdown(c.str("content") ?: "", style = text, allowJumbo = false)
        CT.ACTION_ROW -> ActionRowPreview(c, scale)
        CT.SEPARATOR -> {
            val big = c.int("spacing") == 2
            Box(Modifier.fillMaxWidth().padding(vertical = if (big) 12.dp else 4.dp)) {
                if (c.bool("divider") != false) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(dc.divider))
                }
            }
        }
        CT.MEDIA_GALLERY -> MediaMosaic(
            c.arr("items").map {
                MosaicItem(resolver.model(it.child("media")?.str("url")), it.bool("spoiler") == true, it.str("description"))
            },
        )
        CT.FILE -> {
            val url = c.child("file")?.str("url")
            val f = resolver.file(url)
            FileCard(f?.str("filename") ?: url?.removePrefix("attachment://") ?: "fichier", f?.long("size"), c.bool("spoiler") == true)
        }
        CT.SECTION -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxWidth
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (t in c.arr("components")) Markdown(t.str("content") ?: "", style = text, allowJumbo = false)
                }
                val acc = c.child("accessory")
                when (acc?.int("type")) {
                    CT.THUMBNAIL -> SectionThumbnail(acc, resolver, width)
                    CT.BUTTON -> Box(Modifier.align(Alignment.CenterVertically)) { ButtonPreview(acc, scale) }
                }
            }
        }
        CT.SECTION_V2 -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            // image in front of the text (every line starts after it), accessory after it
            val width = maxWidth
            val leading = c.child("leading_accessory")
            val trailing = c.child("trailing_accessory")
            val texts = c.arr("components")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (leading != null) SectionThumbnail(leading, resolver, width)
                when {
                    trailing?.int("type") == CT.BUTTON ->
                        // the button floats at the top end: the text goes on below it
                        TextsAroundEnd(texts, text, Modifier.weight(1f)) { ButtonPreview(trailing, scale) }
                    else -> {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (t in texts) Markdown(t.str("content") ?: "", style = text, allowJumbo = false)
                        }
                        if (trailing != null) SectionThumbnail(trailing, resolver, width)
                    }
                }
            }
        }
        CT.COLLAPSIBLE -> CollapsiblePreview(c, resolver, scale)
        CT.CONTAINER -> {
            val accent = c.long("accent_color")?.let { Color(0xFF000000 or it) }
            Spoilerable(
                c.bool("spoiler") == true,
                Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 2.dp),
            ) { extra ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(Shapes.sm)
                        .background(dc.embedBg)
                        .border(1.dp, dc.border, Shapes.sm)
                        .then(
                            if (accent != null) Modifier.drawBehind {
                                drawRoundRect(accent, size = Size(4.dp.toPx(), size.height), cornerRadius = CornerRadius(4.dp.toPx()))
                            } else Modifier,
                        )
                        .then(extra)
                        .padding(start = if (accent != null) 18.dp else 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    V2Components(c.arr("components"), resolver, scale, gap = 8.dp)
                }
            }
        }
        else -> Text("Composant non pris en charge (${c.int("type")})", color = dc.muted, fontSize = 12.sp)
    }
}
