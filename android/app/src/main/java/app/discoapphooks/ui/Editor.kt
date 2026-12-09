@file:OptIn(ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import kotlinx.coroutines.launch
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState


import androidx.compose.ui.graphics.graphicsLayer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import uniffi.discohook_core.Severity
import uniffi.discohook_core.WebhookTarget
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.focus.focusRequester

/** Dialog requests raised from deep inside the editor. */
sealed class EditorDialog {
    data object AddTarget : EditorDialog()
    data class EditTarget(val target: WebhookTarget) : EditorDialog()
    data class Json(val messageIndex: Int) : EditorDialog()
    data class RenameMessage(val messageIndex: Int) : EditorDialog()
    /** Name of any element (embed, field, component…) shown in the editor only. */
    data class RenameElement(val path: String, val defaultName: String) : EditorDialog()
    /** JSON of any element (embed, field, component…). */
    data class ElementJson(val path: String, val title: String) : EditorDialog()
    data class Restore(val messageIndex: Int) : EditorDialog()
    data object AddMessage : EditorDialog()
    data class Confirm(val title: String, val text: String, val action: () -> Unit) : EditorDialog()
}

val LocalDialogs = staticCompositionLocalOf<(EditorDialog) -> Unit> { {} }

@Composable
fun EditorPane(vm: AppViewModel, modifier: Modifier = Modifier, revealConnections: Int = 0) {
    val dc = Dc.c
    val messages = vm.messages
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // Messages are reordered locally while dragging, committed on drop
    // (one undo step).
    var order by remember { mutableStateOf(messages.map { it.key }) }
    var dragging by remember { mutableStateOf(false) }
    if (!dragging && order != messages.map { it.key }) order = messages.map { it.key }
    val byKey = messages.associateBy { it.key }
    val shown = order.mapNotNull { byKey[it] }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val f = order.indexOf(from.key as? String)
        val t = order.indexOf(to.key as? String)
        if (f >= 0 && t >= 0) {
            order = order.toMutableList().apply { add(t, removeAt(f)) }
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        }
    }
    LaunchedEffect(revealConnections) {
        if (revealConnections > 0) listState.animateScrollToItem(0)
    }
    val issueCount = vm.errorCount + vm.warningCount
    val scope = rememberCoroutineScope()
    /** Opens the boxes of the path, scrolls to it and puts the cursor in its field. */
    fun goTo(rawPath: String) {
        scope.launch {
            val path = when {
                // the profile is shared by every message (Intégrations › Webhooks › Profil)
                Regex("^/messages/\\d+/data/(username|avatar_url)$").matches(rawPath) ->
                    "/messages/0/data/" + rawPath.substringAfterLast('/')
                // empty message: write in its content; empty embed: in its description
                Regex("^/messages/\\d+$").matches(rawPath) && vm.messages.getOrNull(rawPath.substringAfterLast('/').toInt())?.child("data")?.isV2() != true ->
                    "$rawPath/data/content"
                Regex("^/messages/\\d+/data/embeds/\\d+$").matches(rawPath) -> "$rawPath/description"
                else -> rawPath
            }
            openBoxes(*boxKeysFor(path, vm.doc).toTypedArray())
            val profile = Regex("^/messages/0/data/(username|avatar_url)$").matches(path)
            val msgIndex = Regex("^/messages/(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull()
            val msgKey = msgIndex?.let { vm.messages.getOrNull(it)?.key }
            val item = if (profile || msgKey == null) 0 else 1 + shown.indexOfFirst { it.key == msgKey }.coerceAtLeast(0)
            listState.animateScrollToItem(item)
            // The field of the path takes it, otherwise the closest box (parent path).
            var candidate = path
            while (true) {
                IssueNav.target = candidate
                kotlinx.coroutines.delay(900)
                if (IssueNav.target == null) break
                candidate = candidate.substringBeforeLast('/', "")
                if (candidate.isEmpty() || candidate == "/messages") {
                    IssueNav.target = null
                    break
                }
            }
        }
    }
    CompositionLocalProvider(LocalDoc provides vm.doc) {
    Box(modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().background(dc.bgPrimary),
        state = listState,
        // top: room for the problems pill; bottom: tab bar and preview bubble
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (issueCount > 0) 60.dp else 4.dp, bottom = LocalBottomInset.current + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "connections") { ConnectionsCard(vm) }
        items(shown, key = { it.key }) { m ->
            ReorderableItem(reorderState, key = m.key) { isDragging ->
                val realIndex = messages.indexOfFirst { it.key == m.key }
                val handle = Modifier.longPressDraggableHandle(
                    onDragStarted = { dragging = true; haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) },
                    onDragStopped = { dragging = false; vm.reorder("/messages", order) },
                )
                MessageEditor(vm, realIndex, m, messages.size, handle, isDragging)
            }
        }
        item(key = "add") {
            val dialogs = LocalDialogs.current
            DButton(
                "Ajouter un message", { dialogs(EditorDialog.AddMessage) },
                icon = Icons.Rounded.AddComment, modifier = Modifier.fillMaxWidth(),
                enabled = messages.size < vm.limits.messages.toInt(),
            )
        }
        item(key = "credits") { AppFooter(vm, full = false) }
    }
    if (issueCount > 0) IssuesPopup(vm, ::goTo)
    }
    }
}

/**
 * Boxes to open to reach a path: the `_key` of every element on the way
 * (message, embed, field, component…) plus the sub-box holding the field
 * (Fil, Options, Sondage, Corps, Images, Modal…).
 */
private fun boxKeysFor(path: String, doc: JsonObject): List<String> {
    if (Regex("^/messages/0/data/(username|avatar_url)$").matches(path)) return listOf("connections", "targets", "webhook-profile")
    val segs = path.trim('/').split('/').map { it.replace("~1", "/").replace("~0", "~") }
    val keys = mutableListOf<String>()
    var cur: kotlinx.serialization.json.JsonElement? = doc
    var kind = ""   // kind of the last element passed: message, embed, component, item
    var key = ""    // its key
    var inData = false
    for ((i, seg) in segs.withIndex()) {
        // the field's sub-box, named after its element
        when (kind) {
            "message" -> when {
                !inData && seg in listOf("thread_id", "reference") -> keys += "$key-thread"
                inData && seg in listOf("thread_name", "applied_tags", "_thread") -> keys += "$key-thread"
                inData && seg in listOf("flags", "allowed_mentions") -> keys += "$key-options"
                inData && seg == "poll" -> keys += "$key-poll"
                inData && seg == "_files" -> keys += "$key-files"
            }
            "embed" -> when (seg) {
                "author" -> keys += "$key-author"
                "title", "description", "url", "color" -> keys += "$key-body"
                "fields" -> keys += "$key-fields"
                "image", "thumbnail" -> keys += "$key-images"
                "footer", "timestamp" -> keys += "$key-footer"
            }
            "component" -> if (seg == "_modal") keys += "$key-modal"
        }
        cur = when (val c = cur) {
            is JsonObject -> c[seg]
            is kotlinx.serialization.json.JsonArray -> seg.toIntOrNull()?.let { c.getOrNull(it) }
            else -> null
        } ?: break
        if (seg == "data" && kind == "message") inData = true
        val obj = cur as? JsonObject
        if (obj != null && seg.toIntOrNull() != null) {
            // an element of a list: its box is keyed by its own key
            kind = when (segs.getOrNull(i - 1)) {
                "messages" -> "message"
                "embeds" -> "embed"
                "components" -> "component"
                else -> "item"
            }
            if (kind != "message") inData = false
            key = obj.key
            keys += key
        }
    }
    return keys
}


/**
 * Problems of the document: a floating pill at the top of the editor;
 * tapped, it unfolds the list, and each problem leads straight to the
 * field to fix ("Corriger").
 */
@Composable
private fun BoxScope.IssuesPopup(vm: AppViewModel, goTo: (String) -> Unit) {
    val dc = Dc.c
    var open by remember { mutableStateOf(false) }
    val errors = vm.errorCount
    val warnings = vm.warningCount
    val color = if (errors > 0) dc.danger else dc.warning
    val issues = vm.shownIssues.sortedBy { if (it.severity == Severity.ERROR) 0 else 1 }
    if (open) {
        // tapping beside the list closes it
        Box(
            Modifier.matchParentSize().clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
            ) { open = false },
        )
    }
    Column(
        Modifier.align(Alignment.TopCenter).padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(dc.solid(dc.bgFloating))
                .border(1.dp, color.copy(alpha = 0.6f), CircleShape)
                .clickable { open = !open }
                .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (errors > 0) Icons.Rounded.Error else Icons.Rounded.Warning, null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (errors > 0) "$errors erreur${if (errors > 1) "s" else ""} à corriger"
                else "$warnings avertissement${if (warnings > 1) "s" else ""}",
                color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            )
            if (errors > 0 && warnings > 0) {
                Spacer(Modifier.width(6.dp))
                Text("· $warnings avertissement${if (warnings > 1) "s" else ""}", color = dc.muted, fontSize = 13.sp)
            }
            Spacer(Modifier.width(4.dp))
            val rot by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "chevron")
            Icon(Icons.Rounded.ExpandMore, null, tint = dc.interactive, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rot })
        }
        androidx.compose.animation.AnimatedVisibility(
            open,
            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
            exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(),
        ) {
            Column(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .shadow(12.dp, Shapes.lg)
                    .clip(Shapes.lg)
                    .background(dc.solid(dc.bgFloating))
                    .border(1.dp, dc.divider, Shapes.lg)
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
            ) {
                if (errors > 0) {
                    Text(
                        "Discord refuserait ces messages en l'état", color = dc.muted, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
                issues.take(60).forEachIndexed { i, issue ->
                    if (i > 0) HorizontalDivider(color = dc.divider, modifier = Modifier.padding(start = 42.dp))
                    val err = issue.severity == Severity.ERROR
                    Row(
                        Modifier.fillMaxWidth().clickable { open = false; goTo(issue.path) }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (err) Icons.Rounded.Error else Icons.Rounded.Warning, null, tint = if (err) dc.danger else dc.warning, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(describePath(issue.path), fontSize = 12.sp, color = dc.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(issue.message, fontSize = 14.sp, color = dc.text)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text("Corriger", color = dc.link, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Icon(Icons.Rounded.ChevronRight, null, tint = dc.link, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

/** Human readable location of an issue path. */
fun describePath(path: String): String {
    val parts = path.trim('/').split('/')
    val out = mutableListOf<String>()
    var i = 0
    while (i < parts.size) {
        val p = parts[i]
        val next = parts.getOrNull(i + 1)?.toIntOrNull()
        when (p) {
            "messages" -> { out += "Message ${(next ?: 0) + 1}"; i++ }
            "embeds" -> { out += "Embed ${(next ?: 0) + 1}"; i++ }
            "fields" -> { out += "Champ ${(next ?: 0) + 1}"; i++ }
            "components" -> { out += "Composant ${(next ?: 0) + 1}"; i++ }
            // a collapsible's groups hold components; a gallery's items, media
            "items" -> { out += (if (parts.getOrNull(i + 2) in setOf("label", "description", "expanded", "components")) "Groupe" else "Média") + " ${(next ?: 0) + 1}"; i++ }
            "options" -> { out += "Option ${(next ?: 0) + 1}"; i++ }
            "data" -> {}
            else -> out += when (p) {
                "content" -> "Contenu"; "title" -> "Titre"; "description" -> "Description"; "url" -> "URL"
                "name" -> "Nom"; "value" -> "Valeur"; "footer" -> "Pied de page"; "author" -> "Auteur"
                "text" -> "Texte"; "username" -> "Nom"; "avatar_url" -> "Avatar"; "label" -> "Libellé"
                "accessory", "trailing_accessory" -> "Accessoire"; "leading_accessory" -> "Image avant le texte"; "media" -> "Média"; "thread_name" -> "Titre du post"
                "reference" -> "Lien du message"; "custom_id" -> "Custom ID"; "image" -> "Image"
                "thumbnail" -> "Miniature"; "size" -> "Taille"; "color" -> "Couleur"; "timestamp" -> "Horodatage"
                "_thread" -> "Nouveau fil"; "thread_id" -> "ID du fil"; "applied_tags" -> "Tags"
                "poll" -> "Sondage"; "question" -> "Question"; "answers" -> "Réponses"; "_modal" -> "Modal"
                "_files" -> "Fichiers"; "embeds" -> "Embeds"; "fields" -> "Champs"; "components" -> "Composants"
                else -> p
            }
        }
        i++
    }
    return out.joinToString(" › ")
}


// ── webhooks & bots ────────────────────────────────────────────────────

/** Where messages go (webhooks) and the optional bot, in one foldable box. */
@Composable
private fun ConnectionsCard(vm: AppViewModel) {
    val n = vm.targets.size
    val bot = vm.botUser?.name ?: if (vm.hasBot) "bot connecté" else null
    val summary = when {
        n == 0 && bot == null -> "Aucun webhook · touche pour en ajouter"
        else -> listOfNotNull(
            if (n == 0) "Aucun webhook" else "$n webhook${if (n > 1) "s" else ""}",
            bot?.let { "Bot $it" },
        ).joinToString(" · ")
    }
    DBox("connections", "Intégrations", subtitle = summary, issuePath = null) {
        TargetsBox(vm)
        BotsBox(vm)
    }
}

@Composable
private fun TargetsBox(vm: AppViewModel) {
    val dc = Dc.c
    val dialogs = LocalDialogs.current
    var adding by remember { mutableStateOf(false) }
    // Briefly highlights the webhook that was just detected and added.
    var fresh by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(fresh) { if (fresh != null) { kotlinx.coroutines.delay(1800); fresh = null } }
    val channels = vm.guild?.channels.orEmpty()
    DBox(
        "targets", "Webhooks", badge = vm.targets.size.takeIf { it > 0 }?.toString(),
        subtitle = vm.targets.firstOrNull { it.enabled }?.name?.let { "Envoi avec « $it »" } ?: "Où les messages sont envoyés",
    ) {
        for (t in vm.targets) {
            val glow by androidx.compose.animation.animateColorAsState(
                if (t.key == fresh) dc.positive.copy(alpha = 0.18f) else dc.bgTertiary.copy(alpha = 0.5f), label = "fresh",
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Shapes.md)
                    .background(glow)
                    .border(1.dp, if (t.key == fresh) dc.positive else Color.Transparent, Shapes.md)
                    .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    t.enabled, { vm.setTargetEnabled(t.key, it) },
                    colors = CheckboxDefaults.colors(checkedColor = dc.brand, uncheckedColor = dc.interactive),
                )
                Avatar(t.avatarUrl, 36.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.name, fontWeight = FontWeight.SemiBold, color = dc.header, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (t.applicationOwned) { Spacer(Modifier.width(6.dp)); Badge("BOT") }
                    }
                    val channel = t.channelId?.let { id -> channels.firstOrNull { it.id == id }?.let { "#${it.name}" } ?: "Salon $id" }
                    Text(
                        listOfNotNull(channel, t.threadId?.let { "Fil $it" }).joinToString(" · "),
                        fontSize = 12.sp, color = dc.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconAction(Icons.Rounded.MoreVert, "Options du webhook", { menu = true })
                    DMenu(menu, { menu = false }, containerColor = dc.bgFloating) {
                        DMenuItem("Modifier profil", Icons.Rounded.Edit, { menu = false; dialogs(EditorDialog.EditTarget(t)) })
                        DMenuItem("Actualiser", Icons.Rounded.Refresh, { menu = false; vm.refreshTarget(t.key) })
                        DMenuItem("Retirer", Icons.Rounded.Delete, {
                            menu = false
                            dialogs(EditorDialog.Confirm("Retirer le webhook ?", "« ${t.name} » sera retiré de l'application (il n'est pas supprimé sur Discord).") { vm.removeTarget(t.key) })
                        }, danger = true)
                    }
                }
            }
        }
        // The URL input sits right where the next webhook will appear.
        androidx.compose.animation.AnimatedVisibility(
            vm.targets.isEmpty() || adding,
            enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
        ) {
            InlineWebhookInput(
                vm, autoFocus = adding,
                onAdded = { t -> adding = false; fresh = t.key },
                onCancel = if (vm.targets.isNotEmpty()) ({ adding = false }) else null,
            )
        }
        // the profile messages are posted with, right after the webhooks
        if (vm.targets.isNotEmpty()) WebhookProfileBox(vm)
        if (vm.targets.isNotEmpty() && !adding) {
            DButton(
                "Ajouter un webhook", { adding = true }, icon = Icons.Rounded.Add,
                kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(), enabled = vm.targets.size < 10,
            )
        }
    }
}

/**
 * Input that validates itself: once the text looks complete (debounced),
 * [check] runs on its own, with a spinner, then a success or error state.
 * The paste button checks immediately.
 */
@Composable
private fun AutoCheckField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    looksValid: (String) -> Boolean,
    invalidHint: String,
    checkingText: String,
    check: (value: String, onOk: () -> Unit, onError: (String) -> Unit) -> Unit,
    keyboardType: KeyboardType,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    onCancel: (() -> Unit)? = null,
) {
    val dc = Dc.c
    val text = value.trim()
    val valid = remember(text) { looksValid(text) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableIntStateOf(0) } // paste → no debounce
    // "Invalid" only once the user stops typing, not after two letters.
    var showInvalid by remember { mutableStateOf(false) }
    LaunchedEffect(text, now) {
        error = null
        showInvalid = false
        if (!valid) {
            if (text.isNotEmpty()) { kotlinx.coroutines.delay(1200); showInvalid = true }
            return@LaunchedEffect
        }
        if (now == 0) kotlinx.coroutines.delay(450)
        checking = true
        check(text, { checking = false }) { checking = false; error = it }
    }
    val border = when {
        error != null -> dc.danger
        checking -> dc.brand
        else -> null
    }
    DField(
        value, { onValueChange(it); now = 0 }, null,
        modifier = modifier.then(if (border != null) Modifier.border(1.dp, border, Shapes.md) else Modifier),
        placeholder = placeholder,
        keyboardType = keyboardType,
        secret = secret,
        leading = { Icon(leadingIcon, null, tint = if (valid) dc.brand else dc.muted, modifier = Modifier.size(20.dp)) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    checking -> CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(20.dp), color = dc.brand, strokeWidth = 2.dp)
                    value.isEmpty() -> {
                        PasteButton { onValueChange(it.trim()); now++ }
                        if (onCancel != null) IconAction(Icons.Rounded.Close, "Annuler", onCancel, size = 32.dp)
                    }
                    else -> IconAction(Icons.Rounded.Close, "Effacer", { onValueChange(""); error = null }, size = 32.dp)
                }
            }
        },
    )
    androidx.compose.animation.AnimatedContent(
        when { checking -> 1; error != null -> 2; showInvalid && !valid -> 3; else -> 0 }, label = "check",
    ) { state ->
        when (state) {
            1 -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.TravelExplore, null, tint = dc.brand, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Hint(checkingText, color = dc.brand)
            }
            2 -> ErrorBox(error)
            3 -> Hint(invalidHint, color = dc.danger)
            else -> Spacer(Modifier.height(0.dp))
        }
    }
}

/** URL input shown directly in the Webhooks box: pasting is enough. */
@Composable
private fun InlineWebhookInput(vm: AppViewModel, autoFocus: Boolean = false, onAdded: (WebhookTarget) -> Unit = {}, onCancel: (() -> Unit)? = null) {
    var url by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus() } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AutoCheckField(
            url, { url = it },
            placeholder = "Colle l'URL du webhook…",
            looksValid = { uniffi.discohook_core.isWebhookUrl(it) },
            invalidHint = "Ce n'est pas une URL de webhook Discord (https://discord.com/api/webhooks/…).",
            checkingText = "Détection du profil du webhook…",
            check = { v, ok, err -> vm.addTarget(v, { t -> ok(); url = ""; onAdded(t) }, err) },
            keyboardType = KeyboardType.Uri,
            leadingIcon = Icons.Rounded.Link,
            modifier = Modifier.focusRequester(focus),
            onCancel = onCancel,
        )
        if (vm.targets.isEmpty()) Hint("Discord → Paramètres du salon → Intégrations → Webhooks → Copier l'URL. Le nom et l'avatar sont détectés automatiquement.")
    }
}

private val botTokenRegex = Regex("^[A-Za-z0-9_-]{17,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{20,}$")

/** Optional bot: lists channels, roles and members, moves webhooks. */
@Composable
private fun BotsBox(vm: AppViewModel) {
    val dc = Dc.c
    val user = vm.botUser
    DBox(
        "bots", "Bot Discord",
        subtitle = when {
            !vm.hasBot -> "Optionnel · salons, rôles et membres du serveur"
            user != null -> user.name + (vm.botDestination?.let { " · ${it.label.removeSuffix(" (bot)")}" } ?: "")
            else -> "Connecté"
        },
        badge = if (vm.hasBot) "BOT" else null,
    ) {
        if (vm.hasBot) {
            val dialogs = LocalDialogs.current
            Row(
                Modifier.fillMaxWidth().clip(Shapes.md).background(dc.bgTertiary.copy(alpha = 0.5f))
                    .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(user?.avatarUrl, 40.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(user?.name ?: "Bot connecté", color = dc.header, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val bg = vm.botGuild
                    Text(
                        when {
                            vm.botGuildLoading -> "Chargement du serveur…"
                            bg != null -> "${bg.name} · ${bg.channels.count { it.webhookCapable }} salons · ${bg.roles.size} rôles"
                            vm.botGuildError != null -> vm.botGuildError!!
                            vm.botGuilds?.isEmpty() == true -> "Membre d'aucun serveur : invite-le d'abord"
                            else -> "Connecté"
                        },
                        color = if (vm.botGuildError != null && bg == null) dc.warning else dc.muted, fontSize = 12.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                // Refresh: bot renamed / new avatar, new channels or roles on the server…
                if (vm.botGuildLoading) CircularProgressIndicator(Modifier.padding(horizontal = 10.dp).size(20.dp), color = dc.brand, strokeWidth = 2.dp)
                else IconAction(Icons.Rounded.Refresh, "Actualiser le bot et le serveur", { vm.refreshBot() }, size = 36.dp)
                IconAction(
                    Icons.Rounded.LinkOff, "Déconnecter le bot", {
                        dialogs(EditorDialog.Confirm("Déconnecter le bot ?", "Le token sera effacé de ce téléphone. Tu pourras le recoller plus tard.") { vm.disconnectBot() })
                    },
                    tint = dc.danger, size = 36.dp,
                )
            }
            // Where "Envoyer › Bot" posts: chosen once, right here.
            val guilds = vm.botGuilds.orEmpty()
            if (guilds.size > 1) {
                DSelect("Serveur", guilds.map { it.id to it.name }, vm.settings.botGuildId, { vm.selectBotGuild(it) })
            }
            val bg = vm.botGuild
            if (bg != null) {
                ChannelPicker("Salon d'envoi", bg, vm.settings.botChannelId, { vm.selectBotChannel(it.id) }, placeholder = "Choisir le salon où le bot envoie")
                Hint("« Envoyer » propose alors d'envoyer avec le bot dans ce salon : c'est le bot lui-même qui publie (son compte, ses interactions), et il peut ensuite modifier ou supprimer ses messages. Permissions : Envoyer des messages, Intégrer des liens, Joindre des fichiers (Créer des posts pour un forum).")
            }
        } else if (vm.account == null) {
            // First your own Discord account, then your bot.
            Column(
                Modifier.fillMaxWidth().clip(Shapes.md).background(dc.bgTertiary.copy(alpha = 0.5f)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Connecte d'abord ton compte Discord", color = dc.header, fontWeight = FontWeight.SemiBold)
                Hint("Une fois connecté à ton compte, tu pourras ajouter ton bot avec son token.")
                DButton("Se connecter avec Discord", { signInWithDiscord(vm) }, icon = Icons.AutoMirrored.Rounded.Login, small = true)
            }
        } else {
            var token by remember { mutableStateOf("") }
            AutoCheckField(
                token, { token = it },
                placeholder = "Colle le token de ton bot…",
                looksValid = { botTokenRegex.matches(it.removePrefix("Bot ").trim()) },
                invalidHint = "Un token de bot ressemble à MTA1…xYz.Gh12Ab.… (trois parties séparées par des points).",
                checkingText = "Vérification du token et détection du bot…",
                check = { v, ok, err -> vm.connectBot(v, err) { ok(); token = "" } },
                keyboardType = KeyboardType.Password,
                leadingIcon = Icons.Rounded.Key,
                secret = true,
            )
            Hint("Discord ne donne pas aux webhooks la liste des salons, rôles et membres. Avec le token de ton propre bot (invité sur le serveur), l'app peut les afficher, déplacer un webhook et connaître la taille maximale des fichiers. Le token reste uniquement sur ce téléphone.")
            Hint("Portail développeur Discord → ton application → Bot → Reset Token. Active « Server Members Intent » pour lister les membres.")
        }
    }
}

// ── message ────────────────────────────────────────────────────────────

@Composable
fun MessageEditor(vm: AppViewModel, index: Int, m: JsonObject, count: Int, handle: Modifier? = null, dragging: Boolean = false) {
    val dc = Dc.c
    val dialogs = LocalDialogs.current
    val base = "/messages/$index"
    val d = "$base/data"
    val data = m.child("data") ?: EmptyObj
    val v2 = data.isV2()
    val subtitle = remember(data) { messageSubtitle(data) }
    val badge = when {
        m.has("reference") -> "MODIF"
        data.has("thread_name") -> "POST"
        v2 -> "V2"
        else -> null
    }
    DBox(
        m.key, vm.messageLabel(index), subtitle = subtitle,
        issuePath = base, badge = badge, dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(
                index, count,
                onMove = { a, b -> vm.move("/messages", a, b) },
                onDelete = {
                    if (vm.settings.confirmDestructive) dialogs(EditorDialog.Confirm("Supprimer le message ${index + 1} ?", "Tu pourras l'annuler avec ↶.") { vm.remove(base) })
                    else vm.remove(base)
                },
                onDuplicate = { vm.duplicate(base) },
                canDuplicate = count < vm.limits.messages.toInt(),
                // Pencil: names the message, to find it among many
                onEdit = { dialogs(EditorDialog.RenameMessage(index)) },
                editLabel = "Renommer le message",
                foldPath = base,
            ) { dismiss ->
                DMenuItem("Éditer le JSON", Icons.Rounded.DataObject, { dismiss(); dialogs(EditorDialog.Json(index)) })
                DMenuItem("Charger un message envoyé", Icons.Rounded.CloudDownload, { dismiss(); dialogs(EditorDialog.Restore(index)) })
                if (!v2) DMenuItem("Convertir en Components V2", Icons.AutoMirrored.Rounded.ViewQuilt, {
                    dismiss()
                    dialogs(EditorDialog.Confirm("Convertir en Components V2 ?", "Le contenu et les embeds deviennent des conteneurs et des textes. Annulable avec ↶.") { vm.convertToV2(index) })
                })
            }
        },
    ) {
        if (!v2) {
            PathField(
                vm, "$d/content", data.str("content"), "Contenu", singleLine = false, minLines = 3,
                maxLength = vm.limits.content.toInt(), placeholder = "Écris ton message… (markdown Discord)", tools = true, markdown = MdLevel.FULL, resizable = true,
            )
        }
        ThreadBox(vm, m, base, data)
        FilesBox(vm, index, m.key, d, data)
        if (!v2) {
            PollBox(vm, m.key, d, data)
            EmbedsSection(vm, d, data)
            ActionRowsV1Section(vm, d, data)
        } else {
            ComponentsV2Section(vm, d, data)
        }
        OptionsBox(vm, index, m.key, d, data, v2)
    }
}

private fun messageSubtitle(data: JsonObject): String {
    data.str("thread_name")?.let { return "Post : $it" }
    data.str("content")?.takeIf { it.isNotBlank() }?.let { return it.lineSequence().first() }
    data.arr("embeds").firstOrNull()?.let { e -> (e.str("title") ?: e.str("description"))?.let { return "Embed : $it" } }
    if (data.arr("components").isNotEmpty()) return "${data.arr("components").size} composant(s)"
    return "Vide"
}

/**
 * Name and avatar the webhook posts with, for every message (Discord uses
 * the webhook's own profile when they are empty). Shown once a webhook is
 * added, right under it.
 */
@Composable
private fun WebhookProfileBox(vm: AppViewModel) {
    val hook = vm.previewProfile
    val msgs = vm.messages.map { it.child("data") ?: EmptyObj }
    val first = msgs.firstOrNull() ?: EmptyObj
    val name = first.str("username")?.takeIf { it.isNotBlank() }
    val avatar = first.str("avatar_url")?.takeIf { it.isNotBlank() }
    val mixed = msgs.map { it.str("username").orEmpty() to it.str("avatar_url").orEmpty() }.distinct().size > 1
    DBox(
        "webhook-profile", "Profil",
        subtitle = name ?: "${hook.name} (profil du webhook)",
        issuePath = "/messages/0/data/username",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(avatar ?: hook.avatarUrl, 44.dp)
            Spacer(Modifier.width(12.dp))
            DField(
                first.str("username").orEmpty(), { vm.setProfile("username", it) }, "Nom d'utilisateur",
                maxLength = vm.limits.username.toInt(), placeholder = hook.name, error = issueAt("/messages/0/data/username"),
                navPath = "/messages/0/data/username",
            )
        }
        DField(
            first.str("avatar_url").orEmpty(), { vm.setProfile("avatar_url", it) }, "URL de l'avatar",
            placeholder = "Avatar de « ${hook.name} »", keyboardType = KeyboardType.Uri, error = issueAt("/messages/0/data/avatar_url"),
            navPath = "/messages/0/data/avatar_url",
        )
        Hint(
            if (mixed) "Tes messages avaient des profils différents : modifier ici applique le même à tous."
            else "S'applique à tous les messages. Vide = le nom et l'avatar du webhook. (Un bot publie toujours avec son propre profil.)",
        )
    }
}

@Composable
private fun ThreadBox(vm: AppViewModel, m: JsonObject, base: String, data: JsonObject) {
    val dialogs = LocalDialogs.current
    val index = base.substringAfterLast('/').toInt()
    val d = "$base/data"
    val forum = vm.forumDestination
    val thread = data.child("_thread")
    DBox(
        "${m.key}-thread", "Fil, post de forum & modification",
        subtitle = when {
            m.has("reference") -> "Modifie un message existant"
            data.has("thread_name") -> "Crée un post : ${data.str("thread_name")}"
            thread != null -> "Crée le fil « ${thread.str("name").orEmpty()} »"
            m.has("thread_id") -> "Dans le fil ${m.str("thread_id")}"
            else -> "Salon du webhook"
        },
        issuePath = base + "/thread_id",
    ) {
        // ── forum / media post: title and tags. In a channel known not to be
        // a forum, only the thread below remains (one way to name a thread).
        val showPostTitle = forum != null || !vm.destinationKnown || data.has("thread_name")
        if (forum != null) SectionTitle("Post dans #${forum.name}")
        if (showPostTitle) {
            PathField(
                vm, "$d/thread_name", data.str("thread_name"), "Titre du post",
                maxLength = vm.limits.threadName.toInt(), required = forum != null,
                placeholder = if (forum != null) "Titre du post" else "Seulement pour un salon forum / média",
            )
        }
        when {
            forum != null -> if (forum.tags.isNotEmpty()) ForumTagPicker(vm, d, data, forum)
            vm.destinationKnown && data.has("thread_name") ->
                Hint("Ce salon n'est pas un forum : ce titre ouvre un fil sous le message (avec ton bot).")
            showPostTitle -> Hint("Crée un nouveau post quand le webhook appartient à un salon forum ou média.")
        }

        // ── a public thread started from the message (the bot creates it)
        if (forum == null) {
            DSwitch(
                "Créer un fil à l'envoi", thread != null,
                { on ->
                    if (on) vm.setTemplateJson("$d/_thread", """{"name":"","auto_archive_duration":1440}""")
                    else vm.remove("$d/_thread")
                },
                subtitle = if (vm.hasBot) "Le bot ouvre un fil public sous le message, comme « Créer un fil » dans Discord"
                else "Connecte un bot (Intégrations › Bot Discord) pour créer un fil à l'envoi",
                enabled = vm.hasBot || thread != null,
            )
            if (thread != null) {
                PathField(
                    vm, "$d/_thread/name", thread.str("name"), "Nom du fil",
                    maxLength = vm.limits.threadName.toInt(), required = true, placeholder = "Discussion",
                )
                FieldLabel("Archiver après inactivité")
                Segmented(
                    listOf(60L to "1 h", 1440L to "24 h", 4320L to "3 jours", 10080L to "1 semaine"),
                    thread.long("auto_archive_duration") ?: 1440L,
                    { vm.setNumber("$d/_thread/auto_archive_duration", it) },
                )
            }
        }

        // ── existing thread / message
        PathField(
            vm, "$base/thread_id", m.str("thread_id"), "ID du fil existant", keyboardType = KeyboardType.Number,
            placeholder = "Envoyer dans un fil / post existant",
        )
        PathField(
            vm, "$base/reference", m.str("reference"), "Lien du message à modifier",
            placeholder = "https://discord.com/channels/… ou ID", keyboardType = KeyboardType.Uri,
            trailing = {
                IconAction(Icons.Rounded.CloudDownload, "Charger depuis Discord", { dialogs(EditorDialog.Restore(index)) })
            },
        )
        Hint("Avec un lien ou un ID, « Envoyer » devient ✏ et modifie ce message au lieu d'en créer un (le webhook ou le bot doit en être l'auteur).")
    }
}

/**
 * Tags of a forum / media post, like Discord's tag filter: rounded pills
 * with their emoji, the chosen ones in blurple (5 max).
 */
@Composable
private fun ForumTagPicker(vm: AppViewModel, d: String, data: JsonObject, forum: uniffi.discohook_core.GuildChannel) {
    val dc = Dc.c
    val chosen = ((data["applied_tags"] as? JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }).orEmpty()
    FieldLabel("Tags") {
        Text("${chosen.size}/5", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = dc.muted)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (tag in forum.tags) {
            val on = tag.id in chosen
            val enabled = on || chosen.size < 5
            ForumTagPill(
                tag, selected = on,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(enabled = enabled) {
                        val next = if (on) chosen - tag.id else chosen + tag.id
                        if (next.isEmpty()) vm.remove("$d/applied_tags")
                        else vm.setJson("$d/applied_tags", JsonArray(next.map { jstr(it) }).toString())
                    }
                    .graphicsLayer { alpha = if (enabled) 1f else 0.45f },
            )
        }
    }
}

/** Files of the message: opens the import sheet (no writing anchor). */
/**
 * Files of the message: same row as before, now foldable. Unfolded, it
 * lists the imported files (thumbnail, size, spoiler, remove) and, below,
 * the button that opens the import sheet.
 */
@Composable
private fun FilesBox(vm: AppViewModel, index: Int, key: String, d: String, data: JsonObject) {
    val dc = Dc.c
    val actions = LocalRichActions.current
    val local = data.arr("_files")
    val remote = data.arr("attachments")
    val files = remote + local
    val stateKey = "$key-files"
    val open = isBoxOpen(stateKey)
    val rot by androidx.compose.animation.core.animateFloatAsState(if (open) 90f else 0f, label = "files")
    Column(
        Modifier
            .fillMaxWidth()
            .fieldOutline(severityAt("$d/_files") == Severity.ERROR, Shapes.md)
            .clip(Shapes.md)
            .background(dc.bgPrimary),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { setBoxOpen(stateKey, !open) }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Fichiers", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    if (files.isEmpty()) "Images, vidéos, documents…" else files.joinToString { it.str("filename") ?: "?" },
                    color = dc.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (files.isNotEmpty()) Badge(files.size.toString())
            Icon(Icons.Rounded.ChevronRight, if (open) "Replier" else "Déplier", tint = dc.interactive, modifier = Modifier.rotate(rot))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (f in remote) key("r" + (f.str("id") ?: f.hashCode())) {
                    FileItem(f, java.io.File(""), remoteUrl = f.str("url"), sub = "Déjà sur Discord", onSpoiler = null, onRemove = null)
                }
                local.forEachIndexed { fi, f ->
                    key(f.key) {
                        val p = "$d/_files/$fi"
                        FileItem(
                            f, java.io.File(f.str("path") ?: ""), remoteUrl = null, sub = "attachment://${f.str("filename")}",
                            onSpoiler = { vm.setBool("$p/spoiler", it) },
                            onRemove = { vm.remove(p) },
                        )
                    }
                }
                if (files.isEmpty()) Hint("Aucun fichier importé pour l'instant.", Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                DButton(
                    if (files.isEmpty()) "Importer des fichiers" else "Importer d'autres fichiers",
                    { actions?.openImport(ActiveField(-1, null, RichTarget(index, d), { "" }, {}, {})) },
                    icon = Icons.Rounded.UploadFile, kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(),
                    enabled = files.size < 10,
                )
            }
        }
    }
}

@Composable
private fun OptionsBox(vm: AppViewModel, index: Int, key: String, d: String, data: JsonObject, v2: Boolean) {
    val flags = data.long("flags") ?: 0L
    val am = data.child("allowed_mentions")
    DBox("$key-options", "Options") {
        if (!v2) {
            DSwitch("Masquer les aperçus de liens", flags and Flags.SUPPRESS_EMBEDS != 0L, { vm.setFlag(index, Flags.SUPPRESS_EMBEDS, it) }, icon = Icons.Rounded.LinkOff)
        }
        // Discord's @silent: the bell-with-a-z it shows next to the time, and the mention itself
        DSwitch(
            "Message silencieux", flags and Flags.SUPPRESS_NOTIFICATIONS != 0L, { vm.setFlag(index, Flags.SUPPRESS_NOTIFICATIONS, it) },
            icon = Icons.Rounded.NotificationsPaused,
            subtitleContent = {
                val dc = Dc.c
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        append("\u200A@silent\u200A")
                        addStyle(androidx.compose.ui.text.SpanStyle(color = dc.mentionText, background = dc.mentionBg, fontWeight = FontWeight.Medium), 0, length)
                        append(" : ni notification push, ni de bureau")
                    },
                    color = dc.muted, fontSize = 13.sp,
                )
            },
        )
        DSwitch(
            "Restreindre les mentions", am != null,
            { on -> if (on) vm.setJson("$d/allowed_mentions", """{"parse":[]}""") else vm.remove("$d/allowed_mentions") },
            subtitle = "Choisis qui peut être notifié par ce message", icon = Icons.Rounded.AlternateEmail,
        )
        if (am != null) {
            val parse = (am["parse"] as? JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
            for ((k, label) in listOf("users" to "Utilisateurs", "roles" to "Rôles", "everyone" to "@everyone et @here")) {
                DSwitch(label, k in parse, { on ->
                    val next = if (on) parse + k else parse - k
                    vm.setJson("$d/allowed_mentions/parse", JsonArray(next.distinct().map(::jstr)).toString())
                })
            }
        }
    }
}

// ── embeds ─────────────────────────────────────────────────────────────

@Composable
private fun EmbedsSection(vm: AppViewModel, d: String, data: JsonObject) {
    val embeds = data.arr("embeds")
    val max = vm.limits.embeds.toInt()
    SectionTitle("Embeds · ${embeds.size}/$max")
    ReorderBoxes(embeds, { it.key }, "$d/embeds", vm, spacing = 12.dp) { i, e, handle, dragging ->
        EmbedEditor(vm, d, i, e, embeds.size, data, handle, dragging)
    }
    DButton(
        "Ajouter un embed", { vm.insertTemplate("$d/embeds", "embed") }, icon = Icons.Rounded.Add,
        kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(), enabled = embeds.size < max,
    )
}

@Composable
private fun EmbedEditor(vm: AppViewModel, d: String, i: Int, e: JsonObject, count: Int, data: JsonObject, handle: Modifier? = null, dragging: Boolean = false) {
    val dc = Dc.c
    val p = "$d/embeds/$i"
    val color = e.long("color")
    DBox(
        e.key, e.named("Embed ${i + 1}"), subtitle = e.str("title") ?: e.str("description") ?: e.child("author")?.str("name"),
        accent = color?.let { Color(0xFF000000 or it) } ?: dc.embedBorder,
        issuePath = p, dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(i, count, { a, b -> vm.move("$d/embeds", a, b) }, { vm.remove(p) }, { vm.duplicate(p) }, count < vm.limits.embeds.toInt(), jsonPath = p, jsonTitle = "JSON de l'embed ${i + 1}", renameDefault = "Embed ${i + 1}")
        },
    ) {
        DBox("${e.key}-author", "Auteur", issuePath = "$p/author") {
            val a = e.child("author")
            PathField(vm, "$p/author/name", a?.str("name"), "Nom", maxLength = vm.limits.authorName.toInt())
            PathField(vm, "$p/author/url", a?.str("url"), "URL", keyboardType = KeyboardType.Uri, placeholder = "https://…")
            MediaUrlField(vm, "$p/author/icon_url", a?.str("icon_url"), "URL de l'icône", data)
        }
        DBox("${e.key}-body", "Corps", issuePath = "$p/title") {
            PathField(vm, "$p/title", e.str("title"), "Titre", maxLength = vm.limits.embedTitle.toInt(), markdown = MdLevel.TITLE, emojiTool = true)
            PathField(vm, "$p/url", e.str("url"), "URL du titre", keyboardType = KeyboardType.Uri, placeholder = "https://…")
            PathField(
                vm, "$p/description", e.str("description"), "Description", singleLine = false, minLines = 3,
                maxLength = vm.limits.embedDescription.toInt(), tools = true, markdown = MdLevel.FULL, resizable = true,
            )
            ColorField("Couleur", color, { vm.setNumber("$p/color", it) })
        }
        val fields = e.arr("fields")
        DBox(
            "${e.key}-fields", "Champs · ${fields.size}/${vm.limits.fields}",
            issuePath = "$p/fields",
        ) {
            fields.forEachIndexed { fi, f ->
                key(f.key) {
                    val fp = "$p/fields/$fi"
                    DBox(
                        // a field is just a name and a value: "Champ N", its name as a hint
                        f.key, f.named("Champ ${fi + 1}"), issuePath = fp,
                        subtitle = f.str("name")?.takeIf { it.isNotBlank() }?.lineSequence()?.first(),
                        actions = {
                            ItemActions(fi, fields.size, { a, b -> vm.move("$p/fields", a, b) }, { vm.remove(fp) }, { vm.duplicate(fp) }, fields.size < vm.limits.fields.toInt(), jsonPath = fp, jsonTitle = "JSON du champ ${fi + 1}", renameDefault = "Champ ${fi + 1}")
                        },
                    ) {
                        // both required by Discord, as Discohook marks them
                        PathField(vm, "$fp/name", f.str("name"), "Nom", maxLength = vm.limits.fieldName.toInt(), required = true, markdown = MdLevel.TITLE)
                        PathField(vm, "$fp/value", f.str("value"), "Valeur", singleLine = false, minLines = 2, maxLength = vm.limits.fieldValue.toInt(), tools = true, required = true, markdown = MdLevel.FULL)
                        DSwitch("En ligne", f.bool("inline") == true, { vm.setBool("$fp/inline", it) }, subtitle = "Jusqu'à 3 champs côte à côte")
                    }
                }
            }
            DButton(
                "Ajouter un champ", { vm.insertTemplate("$p/fields", "field") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY,
                small = true, enabled = fields.size < vm.limits.fields.toInt(),
            )
        }
        DBox("${e.key}-images", "Images", issuePath = "$p/image") {
            MediaUrlField(vm, "$p/image/url", e.child("image")?.str("url"), "Image", data)
            MediaUrlField(vm, "$p/thumbnail/url", e.child("thumbnail")?.str("url"), "Miniature", data)
        }
        DBox("${e.key}-footer", "Pied de page", issuePath = "$p/footer") {
            val f = e.child("footer")
            PathField(vm, "$p/footer/text", f?.str("text"), "Texte", singleLine = false, maxLength = vm.limits.footerText.toInt())
            MediaUrlField(vm, "$p/footer/icon_url", f?.str("icon_url"), "URL de l'icône", data)
            TimestampField(e.str("timestamp"), { vm.setText("$p/timestamp", it ?: "") }, issueAt("$p/timestamp")?.message)
        }
    }
}

/**
 * Where a media URL goes, for the import sheet's "Pour : …" line:
 * "Image de l'embed 2", "Miniature de la section"…
 */
private fun slotLabel(path: String, fallback: String): String {
    val embed = Regex("/embeds/(\\d+)/").find(path)?.groupValues?.get(1)?.toInt()?.plus(1)
    return when {
        embed != null && path.endsWith("/image/url") -> "Image de l'embed $embed"
        embed != null && path.endsWith("/thumbnail/url") -> "Miniature de l'embed $embed"
        embed != null && path.endsWith("/author/icon_url") -> "Icône de l'auteur de l'embed $embed"
        embed != null && path.endsWith("/footer/icon_url") -> "Icône du pied de page de l'embed $embed"
        path.endsWith("accessory/media/url") -> "Miniature de la section"
        Regex("/items/(\\d+)/media/url$").containsMatchIn(path) ->
            "Média ${Regex("/items/(\\d+)/").find(path)!!.groupValues[1].toInt() + 1} de la galerie"
        else -> fallback
    }
}

/**
 * URL input of an image (embed image / thumbnail / icons, V2 thumbnails and
 * gallery items). Its import button opens the same import sheet as the
 * writing tools, for this slot: import new files or use one of the message.
 */
@Composable
fun MediaUrlField(vm: AppViewModel, path: String, value: String?, label: String, data: JsonObject) {
    val actions = LocalRichActions.current
    val messageIndex = remember(path) { Regex("^/messages/(\\d+)/").find(path)?.groupValues?.get(1)?.toInt() }
    // an embed's main image takes several pictures (Discord's 4-image gallery)
    val multiple = remember(path) { Regex("/embeds/\\d+/image/url$").containsMatchIn(path) }
    // gallery items also take videos
    val accept = remember(path) { if (Regex("/items/\\d+/media/url$").containsMatchIn(path)) listOf("image/*", "video/*") else listOf("image/*") }
    PathField(
        vm, path, value, label, keyboardType = KeyboardType.Uri, placeholder = "https://… ou attachment://…",
        trailing = if (messageIndex != null && actions != null) ({
            IconAction(
                Icons.Rounded.PermMedia, if (multiple) "Importer une ou plusieurs images" else "Importer une image",
                { actions.openMediaImport(messageIndex, path, MediaSlot(slotLabel(path, label), accept, multiple)) }, size = 28.dp,
            )
        }) else null,
    )
    if (multiple && messageIndex != null) {
        Hint("Plusieurs images : Discord les affiche en galerie dans cet embed (4 max).")
    }
}

@Composable
fun ColorField(label: String, color: Long?, onChange: (Long?) -> Unit) {
    val dc = Dc.c
    var picking by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(label)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.md).background(dc.input).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Tapping the colour opens the colour picker.
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp))
                    .background(color?.let { Color(0xFF000000 or it) } ?: dc.bgTertiary)
                    .border(1.dp, if (color == null) dc.interactive.copy(alpha = 0.5f) else dc.border, RoundedCornerShape(8.dp))
                    .clickable { picking = true },
                contentAlignment = Alignment.Center,
            ) {
                if (color == null) Icon(Icons.Rounded.Add, "Choisir une couleur", tint = dc.interactive, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Text(color?.let { "#%06X".format(it) } ?: "Aucune", color = if (color != null) dc.text else dc.muted, modifier = Modifier.weight(1f))
            if (color != null) IconAction(Icons.Rounded.Close, "Retirer la couleur", { onChange(null) }, size = 32.dp)
        }
    }
    if (picking) ColorPickerDialog(color, onDismiss = { picking = false }, onPick = { onChange(it); picking = false })
}

@Composable
private fun TimestampField(iso: String?, onChange: (String?) -> Unit, error: String?) {
    val dc = Dc.c
    val millis = iso?.let { uniffi.discohook_core.iso8601ToMillis(it) }
    var picking by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel("Horodatage")
        Row(
            Modifier.fillMaxWidth().clip(Shapes.md).background(dc.input).padding(start = 8.dp, top = 6.dp, bottom = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(Icons.Rounded.CalendarMonth, "Choisir la date et l'heure", { picking = true }, tint = dc.brand, size = 36.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                millis?.let { formatDiscordTimestamp(it / 1000, "f") } ?: "Aucun",
                color = if (millis != null) dc.text else dc.muted,
                modifier = Modifier.weight(1f).clickable { picking = true },
            )
            DButton("Maintenant", { onChange(uniffi.discohook_core.millisToIso8601(System.currentTimeMillis())) }, kind = BtnKind.SECONDARY, small = true)
            if (millis != null || iso != null) IconAction(Icons.Rounded.Close, "Retirer", { onChange(null) }, tint = dc.danger, size = 36.dp)
        }
        if (error != null) Text(error, color = dc.danger, fontSize = 12.sp)
    }
    if (picking) {
        DateTimePickerSheet(
            initialMillis = millis ?: System.currentTimeMillis(),
            onDismiss = { picking = false },
            onPick = { onChange(uniffi.discohook_core.millisToIso8601(it)); picking = false },
        )
    }
}
