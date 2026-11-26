@file:OptIn(ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import java.util.Calendar
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.focus.focusRequester

/** Dialog requests raised from deep inside the editor. */
sealed class EditorDialog {
    data object AddTarget : EditorDialog()
    data class EditTarget(val target: WebhookTarget) : EditorDialog()
    data class Json(val messageIndex: Int) : EditorDialog()
    data class Restore(val messageIndex: Int) : EditorDialog()
    data object AddMessage : EditorDialog()
    data class Confirm(val title: String, val text: String, val action: () -> Unit) : EditorDialog()
}

val LocalDialogs = staticCompositionLocalOf<(EditorDialog) -> Unit> { {} }

@Composable
fun EditorPane(vm: AppViewModel, modifier: Modifier = Modifier) {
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
    LazyColumn(
        modifier.fillMaxSize().background(dc.bgPrimary),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (vm.errorCount + vm.warningCount > 0) item(key = "issues") { IssuesBanner(vm) }
        item(key = "targets") { TargetsCard(vm) }
        items(shown, key = { it.key }) { m ->
            ReorderableItem(reorderState, key = m.key) { isDragging ->
                val realIndex = messages.indexOfFirst { it.key == m.key }
                val handle = Modifier.draggableHandle(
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
        item(key = "credits") { Credits() }
    }
}

@Composable
private fun Credits() {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(color = dc.divider)
        Spacer(Modifier.height(12.dp))
        Hint("DiscoAppHooks · cœur en Rust, interface Jetpack Compose")
        Hint("Inspiré de Discohook (discohook.app) · AGPL-3.0")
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
            "items" -> { out += "Média ${(next ?: 0) + 1}"; i++ }
            "options" -> { out += "Option ${(next ?: 0) + 1}"; i++ }
            "data" -> {}
            else -> out += when (p) {
                "content" -> "Contenu"; "title" -> "Titre"; "description" -> "Description"; "url" -> "URL"
                "name" -> "Nom"; "value" -> "Valeur"; "footer" -> "Pied de page"; "author" -> "Auteur"
                "text" -> "Texte"; "username" -> "Nom"; "avatar_url" -> "Avatar"; "label" -> "Libellé"
                "accessory" -> "Accessoire"; "media" -> "Média"; "thread_name" -> "Titre du post"
                "reference" -> "Lien du message"; "custom_id" -> "Custom ID"; "image" -> "Image"
                "thumbnail" -> "Miniature"; "color" -> "Couleur"; "timestamp" -> "Horodatage"
                else -> p
            }
        }
        i++
    }
    return out.joinToString(" › ")
}

@Composable
private fun IssuesBanner(vm: AppViewModel) {
    val dc = Dc.c
    val errors = vm.errorCount
    val warnings = vm.warningCount
    DBox(
        "issues", if (errors > 0) "$errors erreur${if (errors > 1) "s" else ""} à corriger" else "$warnings avertissement${if (warnings > 1) "s" else ""}",
        icon = if (errors > 0) Icons.Rounded.Error else Icons.Rounded.Warning,
        accent = if (errors > 0) dc.danger else dc.warning,
        initiallyOpen = false,
        subtitle = if (errors > 0) "Discord refuserait ces messages en l'état" else null,
    ) {
        for (issue in vm.snapshot.issues.take(40)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    if (issue.severity == Severity.ERROR) Icons.Rounded.Error else Icons.Rounded.Warning, null,
                    tint = if (issue.severity == Severity.ERROR) dc.danger else dc.warning, modifier = Modifier.size(16.dp).padding(top = 2.dp),
                )
                Spacer(Modifier.width(6.dp))
                Column {
                    Text(describePath(issue.path), fontSize = 12.sp, color = dc.muted)
                    Text(issue.message, fontSize = 14.sp, color = dc.text)
                }
            }
        }
    }
}

// ── webhooks ───────────────────────────────────────────────────────────

@Composable
private fun TargetsCard(vm: AppViewModel) {
    val dc = Dc.c
    val dialogs = LocalDialogs.current
    var adding by remember { mutableStateOf(false) }
    DBox("targets", "Webhooks", icon = Icons.Rounded.Webhook, badge = vm.targets.size.takeIf { it > 0 }?.toString()) {
        for (t in vm.targets) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Shapes.md)
                    .background(dc.bgTertiary.copy(alpha = 0.5f))
                    .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    t.enabled, { vm.setTargetEnabled(t.key, it) },
                    colors = CheckboxDefaults.colors(checkedColor = dc.brand, uncheckedColor = dc.interactive),
                )
                Avatar(t.avatarUrl, 32.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.name, fontWeight = FontWeight.SemiBold, color = dc.header, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (t.applicationOwned) { Spacer(Modifier.width(6.dp)); Badge("BOT") }
                    }
                    Text(
                        listOfNotNull(t.threadId?.let { "Fil $it" }, t.channelId?.let { "Salon $it" }).joinToString(" · "),
                        fontSize = 12.sp, color = dc.muted, maxLines = 1,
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
            InlineWebhookInput(vm, autoFocus = adding, onAdded = { adding = false }, onCancel = if (vm.targets.isNotEmpty()) ({ adding = false }) else null)
        }
        if (vm.targets.isNotEmpty() && !adding) {
            DButton(
                "Ajouter un webhook", { adding = true }, icon = Icons.Rounded.Add,
                kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(), enabled = vm.targets.size < 10,
            )
        }
    }
}

/** URL input shown directly in the Webhooks card. */
@Composable
private fun InlineWebhookInput(vm: AppViewModel, autoFocus: Boolean = false, onAdded: () -> Unit = {}, onCancel: (() -> Unit)? = null) {
    val dc = Dc.c
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = remember(url) { uniffi.discohook_core.isWebhookUrl(url.trim()) }
    val add = { if (valid && !vm.busy) { error = null; vm.addTarget(url, onDone = { url = ""; onAdded() }) { error = it } } }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus() } }
    DField(
        url, { url = it; error = null }, null,
        modifier = Modifier.focusRequester(focus),
        placeholder = "https://discord.com/api/webhooks/…",
        keyboardType = KeyboardType.Uri,
        trackFocus = false,
        onDone = add,
        leading = { Icon(Icons.Rounded.Link, null, tint = dc.muted, modifier = Modifier.size(20.dp)) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (url.isEmpty()) PasteButton { url = it.trim() }
                if (vm.busy) {
                    CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(20.dp), color = dc.brand, strokeWidth = 2.dp)
                } else if (url.isNotEmpty()) {
                    IconAction(
                        Icons.Rounded.Check, "Ajouter ce webhook", add, enabled = valid, size = 32.dp,
                        tint = if (valid) dc.brandText else dc.muted, background = if (valid) dc.brand else dc.btnSecondary,
                    )
                } else if (onCancel != null) {
                    IconAction(Icons.Rounded.Close, "Annuler", onCancel, size = 32.dp)
                }
            }
        },
    )
    when {
        error != null -> ErrorBox(error)
        url.isNotBlank() && !valid -> Hint("Ce n'est pas une URL de webhook Discord.", color = dc.danger)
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
        m.key, "Message ${index + 1}", subtitle = subtitle, icon = if (v2) Icons.AutoMirrored.Rounded.ViewQuilt else Icons.Rounded.ChatBubble,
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
        ProfileBox(vm, m.key, d, data)
        if (!v2) {
            PathField(
                vm, "$d/content", data.str("content"), "Contenu", singleLine = false, minLines = 3,
                maxLength = vm.limits.content.toInt(), placeholder = "Écris ton message… (markdown Discord)", tools = true,
            )
        }
        ThreadBox(vm, m, base, data)
        FilesBox(vm, index, m.key, d, data)
        if (!v2) {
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

@Composable
private fun ProfileBox(vm: AppViewModel, key: String, d: String, data: JsonObject) {
    DBox(
        "$key-profile", "Profil", subtitle = data.str("username") ?: "Nom et avatar du webhook par défaut",
        icon = Icons.Rounded.AccountCircle, initiallyOpen = false, issuePath = "$d/username",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(data.str("avatar_url"), 44.dp)
            Spacer(Modifier.width(12.dp))
            PathField(vm, "$d/username", data.str("username"), "Nom d'utilisateur", maxLength = vm.limits.username.toInt(), placeholder = "Nom par défaut du webhook")
        }
        PathField(vm, "$d/avatar_url", data.str("avatar_url"), "URL de l'avatar", placeholder = "https://…", keyboardType = KeyboardType.Uri)
    }
}

@Composable
private fun ThreadBox(vm: AppViewModel, m: JsonObject, base: String, data: JsonObject) {
    val dialogs = LocalDialogs.current
    val index = base.substringAfterLast('/').toInt()
    val hasThread = data.has("thread_name") || m.has("thread_id") || m.has("reference")
    DBox(
        "${m.key}-thread", "Fil, post de forum & modification",
        subtitle = when {
            m.has("reference") -> "Modifie un message existant"
            data.has("thread_name") -> "Crée un post : ${data.str("thread_name")}"
            m.has("thread_id") -> "Dans le fil ${m.str("thread_id")}"
            else -> "Salon du webhook"
        },
        icon = Icons.Rounded.Forum, initiallyOpen = hasThread, issuePath = base + "/thread_id",
    ) {
        PathField(
            vm, "$base/data/thread_name", data.str("thread_name"), "Titre du post de forum",
            maxLength = vm.limits.threadName.toInt(), placeholder = "Seulement pour un salon forum / média",
        )
        Hint("Crée un nouveau post quand le webhook appartient à un salon forum ou média.")
        PathField(
            vm, "$base/thread_id", m.str("thread_id"), "ID du fil existant", keyboardType = KeyboardType.Number,
            placeholder = "Envoyer dans un fil / post existant",
        )
        PathField(
            vm, "$base/reference", m.str("reference"), "Lien du message à modifier",
            placeholder = "https://discord.com/channels/…", keyboardType = KeyboardType.Uri,
            trailing = {
                IconAction(Icons.Rounded.CloudDownload, "Charger depuis Discord", { dialogs(EditorDialog.Restore(index)) })
            },
        )
        Hint("Avec un lien, « Envoyer » modifie ce message au lieu d'en créer un (le webhook doit en être l'auteur).")
    }
}

/** Files of the message: opens the import sheet (no writing anchor). */
@Composable
private fun FilesBox(vm: AppViewModel, index: Int, key: String, d: String, data: JsonObject) {
    val dc = Dc.c
    val actions = LocalRichActions.current
    val files = data.arr("_files") + data.arr("attachments")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.md)
            .background(dc.bgPrimary)
            .border(1.dp, if (severityUnder("$d/_files") == Severity.ERROR) dc.danger else dc.border, Shapes.md)
            .clickable {
                actions?.openImport(ActiveField(-1, null, RichTarget(index, d), { "" }, {}, {}))
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clip(Shapes.sm).background(dc.bgTertiary.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PermMedia, null, tint = dc.headerSecondary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Fichiers", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(
                if (files.isEmpty()) "Images, vidéos, documents…" else files.joinToString { it.str("filename") ?: "?" },
                color = dc.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (files.isNotEmpty()) Badge(files.size.toString())
        Icon(Icons.Rounded.ChevronRight, null, tint = dc.interactive)
    }
}

@Composable
private fun OptionsBox(vm: AppViewModel, index: Int, key: String, d: String, data: JsonObject, v2: Boolean) {
    val flags = data.long("flags") ?: 0L
    val am = data.child("allowed_mentions")
    DBox("$key-options", "Options", icon = Icons.Rounded.Tune, initiallyOpen = false) {
        if (!v2) {
            DSwitch("Masquer les aperçus de liens", flags and Flags.SUPPRESS_EMBEDS != 0L, { vm.setFlag(index, Flags.SUPPRESS_EMBEDS, it) })
        }
        DSwitch(
            "Message silencieux", flags and Flags.SUPPRESS_NOTIFICATIONS != 0L, { vm.setFlag(index, Flags.SUPPRESS_NOTIFICATIONS, it) },
            subtitle = "@silent : pas de notification push",
        )
        DSwitch(
            "Restreindre les mentions", am != null,
            { on -> if (on) vm.setJson("$d/allowed_mentions", """{"parse":[]}""") else vm.remove("$d/allowed_mentions") },
            subtitle = "Choisis qui peut être notifié par ce message",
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
        e.key, "Embed ${i + 1}", subtitle = e.str("title") ?: e.str("description") ?: e.child("author")?.str("name"),
        accent = color?.let { Color(0xFF000000 or it) } ?: dc.embedBorder,
        issuePath = p, dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(i, count, { a, b -> vm.move("$d/embeds", a, b) }, { vm.remove(p) }, { vm.duplicate(p) }, count < vm.limits.embeds.toInt())
        },
    ) {
        DBox("${e.key}-author", "Auteur", icon = Icons.Rounded.Person, initiallyOpen = e.has("author"), issuePath = "$p/author") {
            val a = e.child("author")
            PathField(vm, "$p/author/name", a?.str("name"), "Nom", maxLength = vm.limits.authorName.toInt())
            PathField(vm, "$p/author/url", a?.str("url"), "URL", keyboardType = KeyboardType.Uri, placeholder = "https://…")
            MediaUrlField(vm, "$p/author/icon_url", a?.str("icon_url"), "URL de l'icône", data)
        }
        DBox("${e.key}-body", "Corps", icon = Icons.AutoMirrored.Rounded.Notes, issuePath = "$p/title") {
            PathField(vm, "$p/title", e.str("title"), "Titre", maxLength = vm.limits.embedTitle.toInt())
            PathField(vm, "$p/url", e.str("url"), "URL du titre", keyboardType = KeyboardType.Uri, placeholder = "https://…")
            PathField(
                vm, "$p/description", e.str("description"), "Description", singleLine = false, minLines = 3,
                maxLength = vm.limits.embedDescription.toInt(), tools = true,
            )
            ColorField("Couleur", color, { vm.setNumber("$p/color", it) })
        }
        val fields = e.arr("fields")
        DBox(
            "${e.key}-fields", "Champs · ${fields.size}/${vm.limits.fields}", icon = Icons.Rounded.ViewColumn,
            initiallyOpen = fields.isNotEmpty(), issuePath = "$p/fields",
        ) {
            fields.forEachIndexed { fi, f ->
                key(f.key) {
                    val fp = "$p/fields/$fi"
                    DBox(
                        f.key, f.str("name")?.takeIf { it.isNotBlank() } ?: "Champ ${fi + 1}", issuePath = fp,
                        subtitle = if (f.bool("inline") == true) "En ligne" else null,
                        actions = {
                            ItemActions(fi, fields.size, { a, b -> vm.move("$p/fields", a, b) }, { vm.remove(fp) }, { vm.duplicate(fp) }, fields.size < vm.limits.fields.toInt())
                        },
                    ) {
                        PathField(vm, "$fp/name", f.str("name"), "Nom", maxLength = vm.limits.fieldName.toInt())
                        PathField(vm, "$fp/value", f.str("value"), "Valeur", singleLine = false, minLines = 2, maxLength = vm.limits.fieldValue.toInt(), tools = true)
                        DSwitch("En ligne", f.bool("inline") == true, { vm.setBool("$fp/inline", it) }, subtitle = "Jusqu'à 3 champs côte à côte")
                    }
                }
            }
            DButton(
                "Ajouter un champ", { vm.insertTemplate("$p/fields", "field") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY,
                small = true, enabled = fields.size < vm.limits.fields.toInt(),
            )
        }
        DBox("${e.key}-images", "Images", icon = Icons.Rounded.Image, initiallyOpen = e.has("image") || e.has("thumbnail"), issuePath = "$p/image") {
            MediaUrlField(vm, "$p/image/url", e.child("image")?.str("url"), "Image", data)
            MediaUrlField(vm, "$p/thumbnail/url", e.child("thumbnail")?.str("url"), "Miniature", data)
        }
        DBox("${e.key}-footer", "Pied de page", icon = Icons.AutoMirrored.Rounded.ShortText, initiallyOpen = e.has("footer") || e.has("timestamp"), issuePath = "$p/footer") {
            val f = e.child("footer")
            PathField(vm, "$p/footer/text", f?.str("text"), "Texte", singleLine = false, maxLength = vm.limits.footerText.toInt())
            MediaUrlField(vm, "$p/footer/icon_url", f?.str("icon_url"), "URL de l'icône", data)
            TimestampField(e.str("timestamp"), { vm.setText("$p/timestamp", it ?: "") }, issueAt("$p/timestamp")?.message)
        }
    }
}

/** URL input that can also pick one of the message's files (attachment://). */
@Composable
fun MediaUrlField(vm: AppViewModel, path: String, value: String?, label: String, data: JsonObject) {
    val names = (data.arr("_files") + data.arr("attachments")).mapNotNull { it.str("filename") }
    var menu by remember { mutableStateOf(false) }
    PathField(
        vm, path, value, label, keyboardType = KeyboardType.Uri, placeholder = "https://… ou attachment://…",
        trailing = if (names.isEmpty()) null else ({
            Box {
                IconAction(Icons.Rounded.AttachFile, "Utiliser un fichier du message", { menu = true }, size = 28.dp)
                DMenu(menu, { menu = false }, title = "Fichiers du message") {
                    names.forEachIndexed { i, n ->
                        if (i > 0) MenuDivider()
                        DMenuItem(n, Icons.Rounded.AttachFile, { menu = false; vm.setText(path, "attachment://$n") })
                    }
                }
            }
        }),
    )
}

@Composable
fun ColorField(label: String, color: Long?, onChange: (Long?) -> Unit) {
    val dc = Dc.c
    var picking by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(label)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.md).background(dc.input).clickable { picking = true }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(6.dp))
                    .background(color?.let { Color(0xFF000000 or it) } ?: Color.Transparent)
                    .border(1.dp, dc.border, RoundedCornerShape(6.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Text(color?.let { "#%06X".format(it) } ?: "Aucune", color = dc.text, modifier = Modifier.weight(1f))
            if (color != null) IconAction(Icons.Rounded.Close, "Retirer la couleur", { onChange(null) }, size = 28.dp)
            Icon(Icons.Rounded.Palette, null, tint = dc.interactive)
        }
    }
    if (picking) ColorPickerDialog(color, onDismiss = { picking = false }, onPick = { onChange(it); picking = false })
}

@Composable
private fun TimestampField(iso: String?, onChange: (String?) -> Unit, error: String?) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val millis = iso?.let { uniffi.discohook_core.iso8601ToMillis(it) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel("Horodatage")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                millis?.let { formatDiscordTimestamp(it / 1000, "f") } ?: "Aucun",
                color = if (millis != null) dc.text else dc.muted, modifier = Modifier.weight(1f),
            )
            DButton("Maintenant", { onChange(uniffi.discohook_core.millisToIso8601(System.currentTimeMillis())) }, kind = BtnKind.SECONDARY, small = true)
            IconAction(Icons.Rounded.CalendarMonth, "Choisir la date", {
                val cal = Calendar.getInstance().apply { timeInMillis = millis ?: System.currentTimeMillis() }
                DatePickerDialog(ctx, { _, y, mo, day ->
                    TimePickerDialog(ctx, { _, h, mi ->
                        val c = Calendar.getInstance().apply { set(y, mo, day, h, mi, 0); set(Calendar.MILLISECOND, 0) }
                        onChange(uniffi.discohook_core.millisToIso8601(c.timeInMillis))
                    }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(ctx)).show()
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
            })
            if (millis != null || iso != null) IconAction(Icons.Rounded.Close, "Retirer", { onChange(null) }, tint = dc.danger)
        }
        if (error != null) Text(error, color = dc.danger, fontSize = 12.sp)
    }
}
