@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.compose.animation.core.animateFloat

import androidx.compose.animation.core.LinearEasing

import androidx.compose.animation.core.infiniteRepeatable

import androidx.compose.animation.core.rememberInfiniteTransition

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import uniffi.discohook_core.EmojiCategory
import uniffi.discohook_core.emojiCatalog
import uniffi.discohook_core.searchEmojis
import java.io.File

@Composable
private fun SheetFrame(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val dc = Dc.c
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 36.dp, height = 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f)))
        },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 16.dp), content = content)
    }
}

// ══ file import ══════════════════════════════════════════════════════════

private data class FileKind(val label: String, val icon: ImageVector, val pick: String, val matches: (String) -> Boolean)

private val fileKinds = listOf(
    FileKind("Tous", Icons.Rounded.AllInclusive, "*/*") { true },
    FileKind("Images", Icons.Rounded.Image, "image/*") { it.startsWith("image/") && it != "image/gif" },
    FileKind("GIF", Icons.Rounded.Gif, "image/gif") { it == "image/gif" },
    FileKind("Vidéos", Icons.Rounded.Movie, "video/*") { it.startsWith("video/") },
    FileKind("Audio", Icons.Rounded.MusicNote, "audio/*") { it.startsWith("audio/") },
    FileKind("Documents", Icons.Rounded.Description, "*/*") {
        it == "application/pdf" || it.startsWith("text/") || it.contains("document") || it.contains("sheet") ||
            it.contains("presentation") || it.contains("zip") || it.contains("rar") || it.contains("7z") || it == "application/json"
    },
)

private sealed class DropState {
    data object Idle : DropState()
    data class Loading(val name: String) : DropState()
    data class Success(val name: String, val detail: String) : DropState()
    data class Failed(val name: String, val detail: String) : DropState()
}

@Composable
fun ImportSheet(vm: AppViewModel, field: ActiveField, onDismiss: () -> Unit) {
    val dc = Dc.c
    val target = field.rich ?: return
    val i = target.messageIndex
    val data = vm.messages.getOrNull(i)?.child("data") ?: EmptyObj
    var tab by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<DropState>(DropState.Idle) }
    val scope = rememberCoroutineScope()
    val success = Color(0xFF23A55A)
    val blurple = Color(0xFF5865F2)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            for (uri in uris) {
                state = DropState.Loading("Fichier")
                val copied = runCatching { vm.copyIntoApp(uri) }
                val f = copied.getOrNull()
                if (f == null) {
                    state = DropState.Failed("Fichier", copied.exceptionOrNull()?.message ?: "Lecture impossible")
                    delay(2200)
                    continue
                }
                state = DropState.Loading(f.name)
                delay(450) // let the measuring animation be seen
                val files = vm.messages.getOrNull(i)?.child("data")?.let { it.arr("_files").size + it.arr("attachments").size } ?: 0
                val check = vm.uploadCheck(f.size, files)
                if (check.ok) {
                    state = DropState.Success(f.name, check.message)
                    delay(800)
                    vm.attachFile(i, f, target.anchorPath)
                    delay(600)
                } else {
                    File(f.path).parentFile?.deleteRecursively()
                    state = DropState.Failed(f.name, check.message)
                    delay(2600)
                }
            }
            state = DropState.Idle
        }
    }

    SheetFrame(onDismiss) {
        Text("Fichiers du message ${i + 1}", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        // type tabs
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fileKinds.forEachIndexed { k, kind ->
                val sel = k == tab
                Row(
                    Modifier.clip(CircleShape).background(if (sel) dc.brand else dc.btnSecondary).clickable { tab = k }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(kind.icon, null, tint = if (sel) Color.White else dc.header, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(kind.label, color = if (sel) Color.White else dc.header, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        // imported files: below the tabs, above the import zone
        val kind = fileKinds[tab]
        val local = data.arr("_files").mapIndexed { idx, f -> idx to f }.filter { kind.matches(it.second.str("content_type") ?: "") }
        val remote = data.arr("attachments").filter { kind.matches(it.str("content_type") ?: "") }
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(remote, key = { "r" + (it.str("id") ?: it.hashCode()) }) { f ->
                FileItem(f, File(""), remoteUrl = f.str("url"), sub = "Déjà sur Discord", onSpoiler = null, onRemove = null)
            }
            items(local, key = { it.second.key }) { (idx, f) ->
                val p = "/messages/$i/data/_files/$idx"
                FileItem(
                    f, File(f.str("path") ?: ""), remoteUrl = null, sub = "attachment://${f.str("filename")}",
                    onSpoiler = { vm.setBool("$p/spoiler", it) },
                    onRemove = { vm.remove(p) },
                    modifier = Modifier.animateItem(),
                )
            }
            if (local.isEmpty() && remote.isEmpty()) {
                item { Hint(if (tab == 0) "Aucun fichier dans ce message." else "Aucun fichier de ce type.", Modifier.padding(vertical = 4.dp)) }
            }
        }
        Spacer(Modifier.height(14.dp))
        // import zone
        val borderColor by animateColorAsState(
            when (state) {
                is DropState.Success -> success
                is DropState.Failed -> dc.danger
                else -> blurple
            },
            animationSpec = tween(350), label = "border",
        )
        val busy = state !is DropState.Idle
        // Dashes running round the frame: the phase slides one dash+gap per
        // cycle, read in the draw phase only (redraws, no recomposition).
        val march = rememberInfiniteTransition(label = "march").animateFloat(
            1f, 0f, infiniteRepeatable(tween(400, easing = LinearEasing)), label = "phase",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 168.dp)
                .clip(Shapes.lg)
                .background(borderColor.copy(alpha = 0.06f))
                .drawBehind {
                    val w = 1.5.dp.toPx()
                    val rw = size.width - w
                    val rh = size.height - w
                    val r = minOf(16.dp.toPx(), rw / 2, rh / 2)
                    // a whole number of "6 dp dash + 4 dp gap" around the frame,
                    // so every gap is the same, even where the loop closes
                    val perimeter = 2 * (rw - 2 * r) + 2 * (rh - 2 * r) + (2 * Math.PI * r).toFloat()
                    val base = 10.dp.toPx()
                    val period = perimeter / maxOf(1, Math.round(perimeter / base))
                    val dash = period * 0.6f
                    val gap = period - dash
                    drawRoundRect(
                        borderColor,
                        topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
                        size = androidx.compose.ui.geometry.Size(rw, rh),
                        cornerRadius = CornerRadius(r),
                        style = Stroke(
                            width = w,
                            pathEffect = if (state is DropState.Success) null
                            else PathEffect.dashPathEffect(floatArrayOf(dash, gap), period * march.value),
                        ),
                    )
                }
                .clickable(enabled = !busy) { picker.launch(kind.pick) }
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(state, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(200)) }, label = "drop") { st ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    when (st) {
                        DropState.Idle -> {
                            Icon(Icons.Rounded.CloudUpload, null, tint = blurple, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(8.dp))
                            Text("Importer un fichier", color = dc.header, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                            Spacer(Modifier.height(4.dp))
                            RotatingHint(importHints(vm))
                        }
                        is DropState.Loading -> {
                            CircularProgressIndicator(color = blurple, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
                            Spacer(Modifier.height(10.dp))
                            Text(st.name, color = dc.header, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint("Calcul de la taille réelle…")
                        }
                        is DropState.Success -> {
                            Icon(Icons.Rounded.CheckCircle, null, tint = success, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(8.dp))
                            Text(st.name, color = dc.header, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(st.detail, color = success)
                        }
                        is DropState.Failed -> {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = dc.danger, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(8.dp))
                            Text(st.name, color = dc.header, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Hint(st.detail, color = dc.danger)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

private fun importHints(vm: AppViewModel): List<String> {
    val g = vm.guild
    val limit = if (g != null) "Ce serveur (boost niveau ${g.premiumTier}) : ${g.maxFileSize.toLong() / 1_048_576} Mo max par fichier"
    else "20 Mo max par fichier · 50 Mo au boost niveau 2 · 100 Mo au niveau 3"
    return listOf(
        "Images PNG, JPG, WEBP et GIF animés",
        "Vidéos MP4, MOV, WEBM · Audio MP3, OGG, WAV",
        "Documents PDF, TXT, ZIP… tous les types sont acceptés",
        limit,
        "Jusqu'à 10 fichiers par message",
        "Images et vidéos s'affichent directement dans Discord",
    )
}

/** Subtitle that scrolls through its lines. */
@Composable
private fun RotatingHint(lines: List<String>) {
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(lines) {
        while (true) {
            delay(2600)
            index = (index + 1) % lines.size
        }
    }
    AnimatedContent(
        index,
        transitionSpec = {
            (slideInVertically(tween(380)) { it } + fadeIn(tween(380))) togetherWith (slideOutVertically(tween(380)) { -it } + fadeOut(tween(300)))
        },
        label = "hint",
    ) { i ->
        Text(lines[i], color = Dc.c.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun FileItem(
    f: JsonObject,
    file: File,
    remoteUrl: String?,
    sub: String,
    onSpoiler: ((Boolean) -> Unit)?,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val dc = Dc.c
    val mime = f.str("content_type") ?: ""
    Row(
        modifier.fillMaxWidth().clip(Shapes.md).background(dc.bgSecondary).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(Shapes.sm).background(dc.bgTertiary), contentAlignment = Alignment.Center) {
            if (mime.startsWith("image/")) {
                AsyncImage(remoteUrl ?: file, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    when {
                        mime.startsWith("video/") -> Icons.Rounded.Movie
                        mime.startsWith("audio/") -> Icons.Rounded.MusicNote
                        else -> Icons.AutoMirrored.Rounded.InsertDriveFile
                    },
                    null, tint = dc.brand,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(f.str("filename") ?: "fichier", color = dc.header, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(f.long("size")?.let(::humanSize), sub).joinToString(" · "), color = dc.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onSpoiler != null) {
            val on = f.bool("spoiler") == true
            IconAction(if (on) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (on) "Retirer le spoiler" else "Mettre en spoiler", { onSpoiler(!on) },
                tint = if (on) dc.brand else dc.interactive, size = 36.dp)
        }
        if (onRemove != null) IconAction(Icons.Rounded.Close, "Retirer", onRemove, tint = dc.danger, size = 36.dp)
    }
}

// ══ mentions ═════════════════════════════════════════════════════════════

@Composable
private fun Collapsible(title: String, count: Int?, icon: ImageVector, initiallyOpen: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val dc = Dc.c
    var open by remember(title) { mutableStateOf(initiallyOpen) }
    val rot by animateFloatAsState(if (open) 0f else -90f, label = "rot")
    Column(Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = dc.interactive, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, color = dc.header, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (count != null) Text("$count", color = dc.muted, fontSize = 13.sp)
            Icon(Icons.Rounded.ExpandMore, null, tint = dc.interactive, modifier = Modifier.padding(start = 6.dp).rotate(rot))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), content = content)
        }
    }
}

@Composable
private fun MentionRow(label: String, sub: String?, color: Color?, leading: @Composable () -> Unit, onClick: () -> Unit) {
    val dc = Dc.c
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = color ?: dc.header, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = dc.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MentionIcon(icon: ImageVector, tint: Color = Dc.c.interactive) {
    Box(Modifier.size(32.dp).clip(CircleShape).background(Dc.c.bgTertiary), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

private fun roleColor(c: UInt): Color? = if (c == 0u) null else Color(0xFF000000 or c.toLong())

@Composable
fun MentionSheet(vm: AppViewModel, field: ActiveField, onDismiss: () -> Unit, onConnectBot: () -> Unit) {
    val dc = Dc.c
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    fun pick(text: String) {
        field.insert(text)
        onDismiss()
        field.focus()
    }
    LaunchedEffect(Unit) { vm.loadGuild() }
    val g = vm.guild
    SheetFrame(onDismiss) {
        Text("Mentionner", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        DField(query, { query = it }, null, placeholder = "Rechercher un rôle, un membre, un salon…",
            leading = { Icon(Icons.Rounded.Search, null, tint = dc.muted, modifier = Modifier.size(20.dp)) })
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Collapsible("Mentions générales", null, Icons.Rounded.Campaign, true) {
                    for ((t, sub) in listOf("@everyone" to "Notifie tout le monde dans le salon", "@here" to "Notifie les membres en ligne")) {
                        if (q.isEmpty() || t.contains(q)) MentionRow(t, sub, null, { MentionIcon(Icons.Rounded.Groups) }) { pick(t) }
                    }
                }
            }
            when {
                !vm.hasBot -> item { BotNeededCard(onConnectBot) }
                vm.guildLoading && g == null -> item {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator(color = dc.brand) }
                }
                g == null -> item {
                    Column(Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Hint(vm.guildError ?: if (vm.guildIdOfTargets() == null) "Ajoute un webhook pour savoir de quel serveur charger les rôles et membres." else "Serveur non chargé.")
                        DButton("Réessayer", { vm.loadGuild(refresh = true) }, kind = BtnKind.SECONDARY, small = true, icon = Icons.Rounded.Refresh)
                    }
                }
                else -> {
                    val roles = g.roles.filter { q.isEmpty() || it.name.lowercase().contains(q) }
                    item {
                        Collapsible("Rôles", roles.size, Icons.Rounded.Shield, true) {
                            if (roles.isEmpty()) Hint("Aucun rôle", Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                            for (r in roles) {
                                val c = roleColor(r.color)
                                MentionRow("@${r.name}", if (r.managed) "Rôle d'intégration" else if (!r.mentionable) "Non mentionnable par tous" else null, c,
                                    { MentionIcon(Icons.Rounded.Shield, c ?: dc.interactive) }) { pick("<@&${r.id}>") }
                            }
                        }
                    }
                    val members = g.members.filter { q.isEmpty() || it.displayName.lowercase().contains(q) || it.username.lowercase().contains(q) }
                    item {
                        Collapsible("Membres", if (g.membersError == null) members.size else null, Icons.Rounded.Person, q.isNotEmpty()) {
                            g.membersError?.let { Hint(it, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = dc.warning) }
                            for ((title, list) in listOf("Membres" to members.filter { !it.bot }, "Bots" to members.filter { it.bot })) {
                                if (list.isEmpty()) continue
                                Text(title, color = dc.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp, top = 6.dp))
                                for (m in list.take(300)) {
                                    MentionRow(m.displayName, "@${m.username}", roleColor(m.color), { Avatar(m.avatarUrl, 32.dp) }) { pick("<@${m.id}>") }
                                }
                            }
                        }
                    }
                    item {
                        val byCategory = g.channels.filter { it.kind != 4u && (q.isEmpty() || it.name.lowercase().contains(q)) }.groupBy { it.parentId }
                        Collapsible("Salons", byCategory.values.sumOf { it.size }, Icons.Rounded.Tag, q.isNotEmpty()) {
                            val categories = listOf<Pair<String?, String>>(null to "Sans catégorie") +
                                g.channels.filter { it.kind == 4u }.map { it.id to it.name }
                            for ((cid, cname) in categories) {
                                val list = byCategory[cid] ?: continue
                                Text(cname.uppercase(), color = dc.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 2.dp))
                                for (c in list) MentionRow(c.name, null, null, {
                                    Box(Modifier.size(32.dp).clip(CircleShape).background(Dc.c.bgTertiary), contentAlignment = Alignment.Center) { ChannelIcon(c, 18.dp) }
                                }) { pick("<#${c.id}>") }
                            }
                        }
                    }
                }
            }
            item { ManualMention(::pick) }
        }
    }
}


@Composable
private fun BotNeededCard(onConnectBot: () -> Unit) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ThingIcon(Icons.Rounded.SmartToy, 36.dp)
            Spacer(Modifier.width(10.dp))
            Text("Rôles, membres et salons", color = dc.header, fontWeight = FontWeight.Bold)
        }
        Hint("Discord ne les fournit pas aux webhooks. Connecte ton propre bot (présent sur le serveur) pour les lister ici.")
        DButton("Connecter un bot", onConnectBot, small = true, icon = Icons.Rounded.Link)
    }
}

@Composable
private fun ManualMention(pick: (String) -> Unit) {
    var kind by remember { mutableIntStateOf(0) }
    var id by remember { mutableStateOf("") }
    Collapsible("Saisie manuelle par ID", null, Icons.Rounded.Pin, false) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Segmented(listOf(0 to "Membre", 1 to "Rôle", 2 to "Salon"), kind, { kind = it })
            DField(id, { id = it.filter(Char::isDigit) }, null, placeholder = "123456789012345678",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            DButton("Insérer", {
                pick(when (kind) { 0 -> "<@$id>"; 1 -> "<@&$id>"; else -> "<#$id>" })
            }, small = true, enabled = id.length >= 15)
        }
    }
}

// ══ emojis ═══════════════════════════════════════════════════════════════

private val categoryIcons = mapOf(
    "server" to Icons.Rounded.Dns, "used" to Icons.Rounded.History, "people" to Icons.Rounded.EmojiEmotions, "nature" to Icons.Rounded.Pets,
    "food" to Icons.Rounded.LunchDining, "activities" to Icons.Rounded.SportsSoccer, "travel" to Icons.Rounded.DirectionsCar,
    "objects" to Icons.Rounded.Lightbulb, "symbols" to Icons.Rounded.EmojiSymbols, "flags" to Icons.Rounded.Flag,
)

private val catalog: List<EmojiCategory> by lazy { emojiCatalog() }

/** Emoji picked: unicode (no [id]) or a custom server emoji. */
data class PickedEmoji(val name: String, val id: String? = null, val animated: Boolean = false) {
    /** As typed in a message. */
    val text: String get() = if (id != null) customEmoji(name, id, animated) else name
    /** As a component's / poll answer's `emoji` object. */
    fun toJson(): JsonObject = if (id != null) JsonObject(mapOf("id" to jstr(id), "name" to jstr(name), "animated" to jbool(animated)))
    else JsonObject(mapOf("name" to jstr(name)))
}

/** Opens Intégrations › Bot Discord (provided by the main screen). */
val LocalConnectBot = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Emoji sheet of the writing tools: inserts at the cursor. */
@Composable
fun EmojiSheet(vm: AppViewModel, field: ActiveField, onConnectBot: (() -> Unit)? = null, onDismiss: () -> Unit) {
    EmojiPickerSheet(vm, onDismiss, onConnectBot = onConnectBot) { e ->
        field.insert(e.text)
        onDismiss()
        field.focus()
    }
}

/**
 * Emoji picker: the server's own emojis (read with the bot: Discord does
 * not give them to webhooks), custom emojis already used in the messages,
 * then every standard emoji by category, with search.
 */
@Composable
fun EmojiPickerSheet(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onClear: (() -> Unit)? = null,
    onConnectBot: (() -> Unit)? = LocalConnectBot.current,
    onPick: (PickedEmoji) -> Unit,
) {
    val dc = Dc.c
    var query by remember { mutableStateOf("") }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val server = vm.emojiGuild
    val guildEmojis = server?.emojis.orEmpty()
    val used = remember(vm.doc, guildEmojis) { vm.documentEmojis().filter { u -> guildEmojis.none { it.id == u.id } } }
    // index of each category header in the grid
    val sections = remember(guildEmojis, used) {
        val out = mutableListOf<Pair<String, String>>()
        if (guildEmojis.isNotEmpty()) out += "server" to (server?.name ?: "Serveur")
        if (used.isNotEmpty()) out += "used" to "Dans tes messages"
        catalog.forEach { out += it.id to it.name }
        out
    }
    val botCard = !vm.hasBot
    val headerIndex = remember(sections, botCard) {
        var idx = if (botCard) 1 else 0
        val map = mutableMapOf<String, Int>()
        if (guildEmojis.isNotEmpty()) { map["server"] = idx; idx += 1 + guildEmojis.size }
        if (used.isNotEmpty()) { map["used"] = idx; idx += 1 + used.size }
        catalog.forEach { map[it.id] = idx; idx += 1 + it.emojis.size }
        map
    }
    fun pick(e: PickedEmoji) = onPick(e)
    SheetFrame(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DField(query, { query = it }, null, Modifier.weight(1f), placeholder = "Rechercher un emoji (:smile:)",
                leading = { Icon(Icons.Rounded.Search, null, tint = dc.muted, modifier = Modifier.size(20.dp)) })
            if (onClear != null) {
                Spacer(Modifier.width(8.dp))
                DButton("Aucun", { onClear(); onDismiss() }, kind = BtnKind.SECONDARY, small = true)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (query.isBlank()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((id, name) in sections) {
                    IconAction(categoryIcons[id] ?: Icons.Rounded.EmojiEmotions, name, {
                        scope.launch { grid.animateScrollToItem(headerIndex[id] ?: 0) }
                    }, size = 40.dp)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        val q = query.trim(':', ' ').lowercase()
        val results = remember(query) { if (query.isBlank()) emptyList() else searchEmojis(query, 120u) }
        val customResults = (guildEmojis + used).filter { q.isNotEmpty() && it.name.lowercase().contains(q) }
        LazyVerticalGrid(GridCells.Adaptive(48.dp), state = grid, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (query.isNotBlank()) {
                items(customResults, key = { "c" + it.id }) { e -> CustomEmojiCell(e.id, e.name, e.animated) { pick(PickedEmoji(e.name, e.id, e.animated)) } }
                items(results, key = { "s" + it.emoji }) { e -> EmojiCell(e.emoji) { pick(PickedEmoji(e.emoji)) } }
                if (results.isEmpty() && customResults.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Hint("Aucun emoji trouvé.", Modifier.padding(12.dp)) }
                }
            } else {
                if (botCard) item(span = { GridItemSpan(maxLineSpan) }, key = "bot-card") {
                    Column(
                        Modifier.padding(bottom = 6.dp).fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Emojis de ton serveur", color = dc.header, fontWeight = FontWeight.Bold)
                        Hint("Discord ne donne pas la liste des emojis d'un serveur aux webhooks : connecte ton bot (membre du serveur) pour les voir ici. Ceux déjà présents dans tes messages restent disponibles.")
                        if (onConnectBot != null) DButton("Connecter un bot", { onDismiss(); onConnectBot() }, small = true, icon = Icons.Rounded.SmartToy)
                    }
                }
                if (guildEmojis.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "h-server") { EmojiHeader(server?.name ?: "Serveur") }
                    items(guildEmojis, key = { "g" + it.id }) { e -> CustomEmojiCell(e.id, e.name, e.animated) { pick(PickedEmoji(e.name, e.id, e.animated)) } }
                }
                if (used.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "h-used") { EmojiHeader("Dans tes messages") }
                    items(used, key = { "u" + it.id }) { e -> CustomEmojiCell(e.id, e.name, e.animated) { pick(PickedEmoji(e.name, e.id, e.animated)) } }
                }
                for (cat in catalog) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "h-" + cat.id) { EmojiHeader(cat.name) }
                    items(cat.emojis, key = { "e" + cat.id + it.emoji }) { e -> EmojiCell(e.emoji) { pick(PickedEmoji(e.emoji)) } }
                }
            }
        }
    }
}

private fun customEmoji(name: String, id: String, animated: Boolean) = "<${if (animated) "a" else ""}:$name:$id>"

@Composable
private fun EmojiHeader(name: String) {
    Text(name.uppercase(), color = Dc.c.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun EmojiCell(emoji: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(Shapes.sm).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(emoji, fontSize = 28.sp)
    }
}

@Composable
private fun CustomEmojiCell(id: String, name: String, animated: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(Shapes.sm).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        AsyncImage("https://cdn.discordapp.com/emojis/$id.${if (animated) "gif" else "webp"}?size=64", name, modifier = Modifier.size(32.dp))
    }
}
