@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import kotlinx.serialization.json.JsonObject

/** Discord's message components (buttons, menus, polls, modal fields): 8 px corners. */
val ComponentShape = RoundedCornerShape(8.dp)

/** Opens the modal attached to a button (provided by the preview). */
val LocalOpenModal = staticCompositionLocalOf<(JsonObject) -> Unit> { {} }

private const val TEXT_INPUT = 4
private const val LABEL = 18

// ── polls ──────────────────────────────────────────────────────────────

private fun pollTimeLeft(hours: Long): String = when {
    hours < 24 -> "Il reste $hours h"
    hours % 168 == 0L -> (hours / 168).let { "Il reste $it semaine${if (it > 1) "s" else ""}" }
    else -> (hours / 24).let { "Il reste $it jour${if (it > 1) "s" else ""}" }
}

/** A native Discord poll, as shown in the channel (answers can be picked). */
@Composable
fun PollPreview(poll: JsonObject, scale: Float) {
    val dc = Dc.c
    val multi = poll.bool("allow_multiselect") == true
    val answers = poll.arr("answers")
    var picked by remember(poll) { mutableStateOf(setOf<Int>()) }
    var voted by remember(poll) { mutableStateOf(false) }
    Column(
        Modifier.padding(top = 4.dp).widthIn(max = 440.dp).fillMaxWidth()
            .clip(ComponentShape).background(dc.bgSecondary).border(1.dp, dc.border, ComponentShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                poll.child("question")?.str("text").orEmpty(), color = dc.header,
                fontSize = (17 * scale).sp, fontWeight = FontWeight.SemiBold, lineHeight = (22 * scale).sp,
            )
            Text(
                if (multi) "Sélectionnez une ou plusieurs réponses" else "Sélectionnez une réponse",
                color = dc.muted, fontSize = (13 * scale).sp,
            )
        }
        answers.forEachIndexed { i, a ->
            val media = a.child("poll_media")
            val sel = i in picked
            // After voting: results, the bar filled by the share of votes
            val share = if (voted && sel) 1f else 0f
            Box(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(ComponentShape)
                    .background(if (sel && !voted) dc.brand.copy(alpha = 0.12f) else dc.bgPrimary)
                    .border(1.dp, if (sel) dc.brand else dc.border, ComponentShape)
                    .clickable(enabled = !voted) { picked = if (multi) (if (sel) picked - i else picked + i) else setOf(i) },
            ) {
                if (voted) Box(Modifier.matchParentSize().fillMaxWidth(share).background(dc.brand.copy(alpha = 0.18f)))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    media?.child("emoji")?.let { EmojiView(it, 22.dp); Spacer(Modifier.width(10.dp)) }
                    Text(
                        media?.str("text").orEmpty(), color = dc.header, fontSize = (15 * scale).sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    if (voted) {
                        if (sel) Icon(Icons.Rounded.CheckCircle, "Ton vote", tint = dc.brand, modifier = Modifier.size(18.dp).padding(end = 2.dp))
                        Text(
                            "${(share * 100).toInt()} %", color = dc.header, fontSize = (14 * scale).sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    } else {
                        // Radio (single answer) or checkbox (several)
                        val mark = if (multi) RoundedCornerShape(5.dp) else CircleShape
                        Box(
                            Modifier.size(22.dp).clip(mark)
                                .background(if (sel) dc.brand else Color.Transparent)
                                .border(2.dp, if (sel) dc.brand else dc.interactive, mark),
                            contentAlignment = Alignment.Center,
                        ) { if (sel) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(15.dp)) }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val votes = if (voted) 1 else 0
            Text(
                "$votes vote${if (votes > 1) "s" else ""} · ${pollTimeLeft(poll.long("duration") ?: 24)}",
                color = dc.muted, fontSize = (13 * scale).sp, modifier = Modifier.weight(1f),
            )
            if (voted) {
                Text(
                    "Retirer le vote", color = dc.link, fontSize = (14 * scale).sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clip(ComponentShape).clickable { voted = false; picked = emptySet() }.padding(horizontal = 6.dp, vertical = 6.dp),
                )
            } else {
                Box(
                    Modifier.heightIn(min = 32.dp).clip(ComponentShape)
                        .background(if (picked.isNotEmpty()) dc.brand else dc.brand.copy(alpha = 0.5f))
                        .clickable(enabled = picked.isNotEmpty()) { voted = true }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Voter", color = Color.White.copy(alpha = if (picked.isNotEmpty()) 1f else 0.6f), fontSize = (14 * scale).sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

private val pollDurations = listOf(1L to "1 h", 4L to "4 h", 8L to "8 h", 24L to "24 h", 72L to "3 jours", 168L to "1 semaine", 336L to "2 semaines")

/** Poll of a classic message: question, answers (emoji + text), duration, multiple answers. */
@Composable
fun PollBox(vm: AppViewModel, key: String, d: String, data: JsonObject) {
    val dc = Dc.c
    val poll = data.child("poll")
    val p = "$d/poll"
    DBox(
        "$key-poll", "Sondage", issuePath = p,
        subtitle = poll?.child("question")?.str("text")?.takeIf { it.isNotBlank() } ?: "Sondage natif Discord",
    ) {
        if (poll == null) {
            Hint("Les membres votent directement dans le salon, comme un sondage créé dans Discord. Il ne peut plus être modifié une fois envoyé.")
            DButton(
                "Ajouter un sondage", { vm.setJson(p, uniffi.discohook_core.templateJson("poll")) },
                icon = Icons.Rounded.Poll, kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(),
            )
            return@DBox
        }
        PathField(vm, "$p/question/text", poll.child("question")?.str("text"), "Question", maxLength = 300, singleLine = false)
        val answers = poll.arr("answers")
        // Label right above its content, answers close together
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel("Réponses · ${answers.size}/10")
            answers.forEachIndexed { i, a ->
                key(a.key) {
                    val ap = "$p/answers/$i/poll_media"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EmojiInput(vm, "$ap/emoji", a.child("poll_media")?.child("emoji"), Modifier.width(64.dp))
                        Spacer(Modifier.width(6.dp))
                        PathField(vm, "$ap/text", a.child("poll_media")?.str("text"), null, Modifier.weight(1f), placeholder = "Réponse ${i + 1}", maxLength = 55)
                        IconAction(Icons.Rounded.Close, "Retirer la réponse", { vm.remove("$p/answers/$i") }, size = 36.dp, enabled = answers.size > 1)
                    }
                }
            }
            if (answers.size < 10) {
                DButton("Ajouter une réponse", { vm.insertTemplate("$p/answers", "poll_answer") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY, small = true)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel("Durée")
            Segmented(pollDurations, poll.long("duration") ?: 24L, { vm.setNumber("$p/duration", it) })
        }
        DSwitch("Plusieurs réponses", poll.bool("allow_multiselect") == true, { vm.setBool("$p/allow_multiselect", it) }, subtitle = "Chacun peut choisir plusieurs réponses")
        DButton("Retirer le sondage", { vm.remove(p) }, icon = Icons.Rounded.Delete, kind = BtnKind.GHOST, small = true)
    }
}

/** Emoji of a poll answer: tap to pick (server emojis, used ones, all emojis). */
@Composable
private fun EmojiInput(vm: AppViewModel, path: String, emoji: JsonObject?, modifier: Modifier) {
    val dc = Dc.c
    var picking by remember { mutableStateOf(false) }
    Box(
        modifier.heightIn(min = 48.dp).clip(app.discoapphooks.ui.theme.Shapes.md).background(dc.input)
            .border(1.dp, dc.border, app.discoapphooks.ui.theme.Shapes.md).clickable { picking = true },
        contentAlignment = Alignment.Center,
    ) {
        if (emoji != null) EmojiView(emoji, 24.dp)
        else Icon(Icons.Rounded.AddReaction, "Choisir un emoji", tint = dc.muted, modifier = Modifier.size(22.dp))
    }
    if (picking) {
        EmojiPickerSheet(vm, { picking = false }, onClear = if (emoji != null) ({ vm.remove(path) }) else null) { e ->
            vm.setObject(path, e.toJson()); picking = false
        }
    }
}

// ── modals ─────────────────────────────────────────────────────────────

/**
 * Modal opened by a button. Discord only shows a modal in reply to a
 * click, so the user's bot sends it (interaction response type 9): it is
 * designed here, rendered like Discord, and its JSON is copied for the bot.
 */
@Composable
fun ModalSection(vm: AppViewModel, p: String, b: JsonObject) {
    val dc = Dc.c
    val clipboard = LocalClipboardManager.current
    val modal = b.child("_modal")
    val mp = "$p/_modal"
    var showing by remember { mutableStateOf(false) }
    DBox(
        "${b.key}-modal", "Modal", issuePath = mp,
        subtitle = modal?.str("title")?.takeIf { it.isNotBlank() } ?: "Formulaire ouvert au clic",
    ) {
        if (modal == null) {
            Hint("Au clic sur ce bouton, ton bot peut ouvrir un formulaire : champs de texte, paragraphes, menus déroulants. Conçois-le ici, vois son rendu réel, puis donne son JSON à ton bot.")
            DButton(
                "Créer un modal", { vm.setJson(mp, uniffi.discohook_core.templateJson("modal")) },
                icon = Icons.Rounded.DynamicForm, kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth(),
            )
            return@DBox
        }
        PathField(vm, "$mp/title", modal.str("title"), "Titre", maxLength = 45)
        PathField(vm, "$mp/custom_id", modal.str("custom_id"), "Custom ID du modal", maxLength = 100)
        val items = modal.arr("components")
        FieldLabel("Éléments · ${items.size}/5")
        ReorderBoxes(items, { it.key }, "$mp/components", vm, spacing = 10.dp) { i, item, handle, dragging ->
            ModalItemEditor(vm, "$mp/components/$i", i, item, items.size, handle, dragging)
        }
        if (items.size < 5) {
            AddRow {
                for ((label, icon, kind) in listOf(
                    Triple("Texte court", Icons.AutoMirrored.Rounded.ShortText, "modal_short"),
                    Triple("Paragraphe", Icons.AutoMirrored.Rounded.Notes, "modal_paragraph"),
                    Triple("Menu", Icons.Rounded.ArrowDropDownCircle, "modal_select"),
                    Triple("Texte", Icons.Rounded.TextFields, "modal_text"),
                )) DButton(label, { vm.insertTemplate("$mp/components", kind) }, icon = icon, kind = BtnKind.SECONDARY, small = true)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton("Rendu", { showing = true }, icon = Icons.Rounded.Visibility, small = true, modifier = Modifier.weight(1f))
            DButton(
                "JSON", { clipboard.setText(AnnotatedString(vm.modalResponseJson(p))); vm.toast("JSON du modal copié (réponse d'interaction type 9)") },
                icon = Icons.Rounded.ContentCopy, kind = BtnKind.SECONDARY, small = true, modifier = Modifier.weight(1f),
            )
        }
        Hint("Quand ce bouton (custom_id « ${b.str("custom_id").orEmpty()} ») est cliqué, ton bot répond à l'interaction avec ce JSON : Discord affiche alors ce formulaire.")
        DButton("Retirer le modal", { vm.remove(mp) }, icon = Icons.Rounded.Delete, kind = BtnKind.GHOST, small = true)
    }
    if (showing && modal != null) {
        val profile = vm.previewProfile
        DiscordModal(modal, profile.name, profile.avatarUrl) { showing = false }
    }
}

@Composable
private fun ModalItemEditor(vm: AppViewModel, ip: String, i: Int, item: JsonObject, count: Int, handle: Modifier, dragging: Boolean) {
    val type = item.int("type")
    val inner = item.child("component")
    val kind = when {
        type == CT.TEXT_DISPLAY -> "Texte"
        inner?.int("type") == CT.STRING_SELECT -> "Menu déroulant"
        inner?.int("style") == 2 -> "Paragraphe"
        else -> "Texte court"
    }
    DBox(
        item.key, kind, subtitle = item.str("label") ?: item.str("content"), issuePath = ip,
        dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(i, count, { a, b -> vm.move(ip.substringBeforeLast('/'), a, b) }, { vm.remove(ip) }, { vm.duplicate(ip) }, count < 5, jsonPath = ip, jsonTitle = "JSON · $kind")
        },
    ) {
        if (type == CT.TEXT_DISPLAY) {
            PathField(vm, "$ip/content", item.str("content"), "Texte", singleLine = false, minLines = 2, maxLength = 4000)
            return@DBox
        }
        PathField(vm, "$ip/label", item.str("label"), "Libellé", maxLength = 45)
        PathField(vm, "$ip/description", item.str("description"), "Description", maxLength = 100, placeholder = "Sous le libellé (facultatif)")
        val cp = "$ip/component"
        PathField(vm, "$cp/custom_id", inner?.str("custom_id"), "Custom ID", maxLength = 100)
        if (inner?.int("type") == CT.STRING_SELECT) {
            PathField(vm, "$cp/placeholder", inner.str("placeholder"), "Texte indicatif", maxLength = 150)
            val options = inner.arr("options")
            FieldLabel("Options · ${options.size}/25")
            options.forEachIndexed { oi, o ->
                key(o.key) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PathField(vm, "$cp/options/$oi/label", o.str("label"), null, Modifier.weight(1f), placeholder = "Libellé", maxLength = 100)
                        Spacer(Modifier.width(6.dp))
                        PathField(vm, "$cp/options/$oi/value", o.str("value"), null, Modifier.weight(1f), placeholder = "Valeur", maxLength = 100)
                        IconAction(Icons.Rounded.Close, "Retirer l'option", { vm.remove("$cp/options/$oi") }, size = 36.dp, enabled = options.size > 1)
                    }
                }
            }
            if (options.size < 25) DButton("Ajouter une option", { vm.insertTemplate("$cp/options", "select_option") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY, small = true)
        } else {
            Segmented(listOf(1 to "Court", 2 to "Paragraphe"), inner?.int("style") ?: 1, { vm.setNumber("$cp/style", it.toLong()) })
            PathField(vm, "$cp/placeholder", inner?.str("placeholder"), "Texte indicatif", maxLength = 100)
            PathField(vm, "$cp/value", inner?.str("value"), "Valeur pré-remplie", singleLine = inner?.int("style") != 2, maxLength = 4000)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(vm, "$cp/min_length", inner?.long("min_length"), "Min.", Modifier.weight(1f))
                NumberField(vm, "$cp/max_length", inner?.long("max_length"), "Max.", Modifier.weight(1f))
            }
        }
        DSwitch("Obligatoire", inner?.bool("required") != false, { vm.setBool("$cp/required", it) })
    }
}

@Composable
private fun NumberField(vm: AppViewModel, path: String, value: Long?, label: String, modifier: Modifier) {
    DField(
        value?.toString().orEmpty(), { t -> vm.setNumber(path, t.filter(Char::isDigit).take(4).toLongOrNull()) }, label, modifier,
        placeholder = "—", keyboardType = KeyboardType.Number, error = issueAt(path),
    )
}

/**
 * A modal as Discord shows it on mobile: sheet with a title bar, the
 * app that opened it, the fields (usable) and "Envoyer".
 */
@Composable
fun DiscordModal(modal: JsonObject, appName: String, appAvatar: String?, onDismiss: () -> Unit) {
    val dc = Dc.c
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgPrimary),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(Icons.Rounded.Close, "Fermer", onDismiss)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        modal.str("title").orEmpty(), color = dc.header, fontWeight = FontWeight.Bold, fontSize = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(appAvatar, 14.dp)
                        Spacer(Modifier.width(4.dp))
                        Text(appName, color = dc.muted, fontSize = 12.sp, maxLines = 1)
                    }
                }
                Spacer(Modifier.width(40.dp))
            }
            HorizontalDivider(color = dc.divider)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                for (item in modal.arr("components")) key(item.key) { ModalItem(item) }
            }
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(ComponentShape).background(dc.brand).clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) { Text("Envoyer", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            }
        }
    }
}

@Composable
private fun ModalItem(item: JsonObject) {
    val dc = Dc.c
    if (item.int("type") == CT.TEXT_DISPLAY) {
        Markdown(item.str("content").orEmpty(), style = TextStyle(fontSize = 15.sp, lineHeight = 20.sp))
        return
    }
    val inner = item.child("component") ?: return
    val required = inner.bool("required") != false
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(item.str("label").orEmpty(), color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (required) Text(" *", color = dc.danger, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        item.str("description")?.takeIf { it.isNotBlank() }?.let { Text(it, color = dc.muted, fontSize = 13.sp) }
        if (inner.int("type") == CT.STRING_SELECT) {
            var open by remember { mutableStateOf(false) }
            var chosen by remember(inner) { mutableStateOf<String?>(null) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(ComponentShape).background(dc.input)
                    .border(1.dp, dc.border, ComponentShape).clickable { open = true }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    chosen ?: inner.str("placeholder") ?: "Fais un choix", color = if (chosen == null) dc.muted else dc.text,
                    fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Rounded.ExpandMore, null, tint = dc.interactive)
            }
            DMenu(open, { open = false }, title = item.str("label")) {
                inner.arr("options").forEachIndexed { i, o ->
                    if (i > 0) MenuDivider()
                    DMenuItem(o.str("label").orEmpty(), if (chosen == o.str("label")) Icons.Rounded.Check else null, { chosen = o.str("label"); open = false })
                }
            }
        } else {
            val paragraph = inner.int("style") == 2
            val max = inner.long("max_length")?.toInt()
            var text by remember(inner) { mutableStateOf(inner.str("value").orEmpty()) }
            BasicTextField(
                text, { text = if (max != null) it.take(max) else it },
                singleLine = !paragraph, minLines = if (paragraph) 4 else 1,
                keyboardOptions = KeyboardOptions(),
                textStyle = TextStyle(color = dc.text, fontSize = 15.sp),
                cursorBrush = SolidColor(dc.brand),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner2 ->
                    Column(
                        Modifier.fillMaxWidth().clip(ComponentShape).background(dc.input).border(1.dp, dc.border, ComponentShape)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Box {
                            if (text.isEmpty()) Text(inner.str("placeholder").orEmpty(), color = dc.muted, fontSize = 15.sp)
                            inner2()
                        }
                        if (paragraph && max != null) {
                            Text("${text.length}/$max", color = dc.muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.End))
                        }
                    }
                },
            )
        }
    }
}
