@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import uniffi.discohook_core.WebhookTarget

@Composable
fun PasteButton(onPaste: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    IconAction(Icons.Rounded.ContentPaste, "Coller", { clipboard.getText()?.text?.let(onPaste) }, size = 28.dp)
}

@Composable
fun AddTargetDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = remember(url) { uniffi.discohook_core.isWebhookUrl(url.trim()) }
    DDialog(
        "Ajouter un webhook", onDismiss, confirmText = "Ajouter", confirmEnabled = valid && !vm.busy, loading = vm.busy,
        onConfirm = { error = null; vm.addTarget(url, { onDismiss() }) { error = it } },
    ) {
        Hint("Discord → Paramètres du salon → Intégrations → Webhooks → Copier l'URL du webhook.")
        DField(
            url, { url = it; error = null }, "URL du webhook", placeholder = "https://discord.com/api/webhooks/…",
            keyboardType = KeyboardType.Uri, trailing = { PasteButton { url = it.trim() } },
        )
        ErrorBox(error)
        if (url.isNotBlank() && !valid) Hint("Ce n'est pas une URL de webhook Discord.", color = Dc.c.danger)
        Hint("Ajoute ?thread_id=… à la fin de l'URL pour cibler un fil. L'URL est stockée uniquement sur cet appareil.")
    }
}

@Composable
fun EditTargetDialog(vm: AppViewModel, target: WebhookTarget, onDismiss: () -> Unit, onConnectBot: () -> Unit) {
    val dc = Dc.c
    var name by remember { mutableStateOf(target.name) }
    var avatar by remember { mutableStateOf<Uri?>(null) }
    var channel by remember { mutableStateOf(target.channelId) }
    var error by remember { mutableStateOf<String?>(null) }
    var guild by remember { mutableStateOf<uniffi.discohook_core.GuildData?>(null) }
    var guildError by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { avatar = it }
    LaunchedEffect(target.guildId, vm.hasBot) {
        val gid = target.guildId
        if (vm.hasBot && gid != null) vm.guildFor(gid).onSuccess { guild = it }.onFailure { guildError = it.message }
    }
    val profileChanged = name != target.name || avatar != null
    val channelChanged = channel != null && channel != target.channelId
    DDialog(
        "Modifier le webhook", onDismiss, confirmText = "Enregistrer", loading = vm.busy,
        confirmEnabled = profileChanged || channelChanged,
        onConfirm = {
            error = null
            val move = { if (channelChanged) vm.moveTarget(target.key, channel!!, { error = it }, onDismiss) else onDismiss() }
            if (profileChanged) vm.modifyTarget(target.key, name.takeIf { it != target.name }, avatar, { error = it }) { move() } else move()
        },
    ) {
        ErrorBox(error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { picker.launch("image/*") }) {
                if (avatar != null) coil.compose.AsyncImage(avatar, null, Modifier.size(64.dp).clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                else Avatar(target.avatarUrl, 64.dp)
                Icon(
                    Icons.Rounded.Edit, null, tint = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(dc.brand).padding(4.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            DField(name, { name = it }, "Nom", maxLength = 80)
        }
        // destination channel
        val g = guild
        when {
            !vm.hasBot -> {
                FieldLabel("Salon de destination")
                Hint("Discord ne permet de changer de salon qu'avec un bot. Connecte le tien (présent sur le serveur, permission « Gérer les webhooks »).")
                DButton("Connecter un bot", { onDismiss(); onConnectBot() }, kind = BtnKind.SECONDARY, small = true, icon = Icons.Rounded.SmartToy)
            }
            target.guildId == null -> Hint("Ce webhook n'appartient pas à un serveur.")
            g == null && guildError == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = dc.brand, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp)); Hint("Chargement des salons…")
            }
            g == null -> ErrorBox(guildError)
            else -> {
                ChannelPicker("Salon de destination", g, channel, { channel = it.id })
            }
        }
    }
}

@Composable
fun ImportDialog(vm: AppViewModel, initial: String, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    // a short link (?share=…) is loaded online from discohook.app
    val short = uniffi.discohook_core.isShortShareLink(text)
    DDialog("Importer", onDismiss, confirmText = "Remplacer", confirmEnabled = text.isNotBlank(), loading = vm.busy, onConfirm = {
        if (short) {
            vm.importShareLink(text, { error = it }) { onDismiss() }
        } else {
            error = vm.tryEdit { importText(text) }
            if (error == null) onDismiss()
        }
    }) {
        Hint("Colle un lien de partage Discohook (?data=… ou lien court ?share=…) ou du JSON (message, webhook payload ou backup).")
        DField(
            text, { text = it; error = null }, "Lien ou JSON", singleLine = false, minLines = 5, monospace = true,
            trailing = { PasteButton { text = it } },
        )
        ErrorBox(error)
        if (!short) DButton("Ajouter à la suite des messages", {
            error = vm.tryEdit { appendText(text) }
            if (error == null) onDismiss()
        }, kind = BtnKind.SECONDARY, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth())
    }
}

/** Names a message (editor only, never sent to Discord). */
@Composable
fun RenameMessageDialog(vm: AppViewModel, index: Int, onDismiss: () -> Unit) {
    val current = vm.messages.getOrNull(index)?.str("_name").orEmpty()
    var name by remember { mutableStateOf(current) }
    val apply = { vm.setText("/messages/$index/_name", name.trim()); onDismiss() }
    DDialog("Renommer le message", onDismiss, confirmText = "Enregistrer", onConfirm = apply) {
        DField(
            name, { name = it }, "Nom", placeholder = "Message ${index + 1}", maxLength = 80, onDone = apply,
            trailing = if (name.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, "Effacer", { name = "" }, size = 28.dp) }) else null,
        )
        Hint("Pour t'y retrouver dans l'éditeur : le nom n'est pas envoyé sur Discord. Laisse vide pour revenir à « Message ${index + 1} ».")
    }
}

/** Names an element (embed, field, component…) for the editor; never sent to Discord. */
@Composable
fun RenameDialog(vm: AppViewModel, path: String, defaultName: String, onDismiss: () -> Unit) {
    val current = (vm.doc.at(path) as? kotlinx.serialization.json.JsonObject)?.str("_name").orEmpty()
    var name by remember { mutableStateOf(current) }
    val apply = { vm.setText("$path/_name", name.trim()); onDismiss() }
    DDialog("Renommer « $defaultName »", onDismiss, confirmText = "Enregistrer", onConfirm = apply) {
        DField(
            name, { name = it }, "Nom", placeholder = defaultName, maxLength = 80, onDone = apply,
            trailing = if (name.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, "Effacer", { name = "" }, size = 28.dp) }) else null,
        )
        Hint("Pour t'y retrouver dans l'éditeur : le nom n'est pas envoyé sur Discord. Laisse vide pour revenir à « $defaultName ».")
    }
}

@Composable
fun JsonEditorDialog(vm: AppViewModel, index: Int, onDismiss: () -> Unit) =
    JsonEditor(vm, "JSON du message ${index + 1}", vm.messageJson(index), { replaceMessageJson(index.toUInt(), it) }, onDismiss)

@Composable
fun ElementJsonDialog(vm: AppViewModel, path: String, title: String, onDismiss: () -> Unit) =
    JsonEditor(vm, title, vm.elementJson(path), { replaceElementJson(path, it) }, onDismiss)

@Composable
private fun JsonEditor(
    vm: AppViewModel,
    title: String,
    initial: String,
    apply: uniffi.discohook_core.Engine.(String) -> uniffi.discohook_core.Snapshot,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    DDialog(title, onDismiss, confirmText = "Appliquer", onConfirm = {
        error = vm.tryEdit { apply(text) }
        if (error == null) onDismiss()
    }) {
        ErrorBox(error)
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            DField(text, { text = it }, null, singleLine = false, minLines = 10, monospace = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton("Copier", { clipboard.setText(AnnotatedString(text)); vm.toast("JSON copié") }, kind = BtnKind.SECONDARY, small = true, icon = Icons.Rounded.ContentCopy)
            DButton("Coller", { clipboard.getText()?.text?.let { text = it } }, kind = BtnKind.SECONDARY, small = true, icon = Icons.Rounded.ContentPaste)
        }
    }
}

@Composable
fun RestoreDialog(vm: AppViewModel, index: Int, onDismiss: () -> Unit) {
    val targets = vm.targets
    // Authors: saved webhooks, and the bot when connected
    val authors = targets.map { it.key to it.name } + (if (vm.hasBot) listOf(vm.BOT_KEY to "Bot · ${vm.botUser?.name ?: "connecté"}") else emptyList())
    var target by remember { mutableStateOf(targets.firstOrNull { it.enabled }?.key ?: authors.firstOrNull()?.first) }
    val isBot = target == vm.BOT_KEY
    var link by remember { mutableStateOf(vm.messages.getOrNull(index)?.str("reference") ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    DDialog(
        "Charger un message envoyé", onDismiss, confirmText = "Charger", loading = vm.busy,
        confirmEnabled = target != null && link.isNotBlank(),
        onConfirm = {
            error = null
            if (isBot) vm.restoreMessageViaBot(index, link, { e -> error = e }) { onDismiss() }
            else target?.let { vm.restoreMessage(index, it, link, { e -> error = e }) { onDismiss() } }
        },
    ) {
        ErrorBox(error)
        if (authors.isEmpty()) {
            Hint("Ajoute d'abord le webhook qui a envoyé le message, ou connecte le bot qui l'a envoyé.", color = Dc.c.warning)
        } else {
            DSelect("Auteur du message", authors, target, { target = it })
        }
        DField(
            link, { link = it }, "Lien du message", placeholder = "Clic droit / appui long → Copier le lien",
            keyboardType = KeyboardType.Uri, trailing = { PasteButton { link = it.trim() } },
        )
        Hint(
            if (isBot) "Le message remplace le message ${index + 1} de l'éditeur ; « Envoyer avec le bot » le modifiera sur Discord."
            else "Le message remplace le message ${index + 1} de l'éditeur ; « Envoyer » le modifiera sur Discord.",
        )
        DButton(
            "Supprimer ce message sur Discord", { confirmDelete = true }, kind = BtnKind.DANGER, small = true,
            icon = Icons.Rounded.DeleteForever, enabled = target != null && link.isNotBlank() && !vm.busy,
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Supprimer sur Discord ?", "Le message sera définitivement supprimé du salon. Cette action est irréversible.",
            confirm = "Supprimer",
            onConfirm = {
                if (isBot) vm.deleteRemoteViaBot(link, { e -> error = e }) { onDismiss() }
                else target?.let { vm.deleteRemote(it, link, vm.messages.getOrNull(index)?.str("thread_id"), { e -> error = e }) { onDismiss() } }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
fun AddMessageDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val dc = Dc.c
    DDialog("Ajouter un message", onDismiss) {
        @Composable
        fun choice(title: String, desc: String, icon: androidx.compose.ui.graphics.vector.ImageVector, isNew: Boolean, onClick: () -> Unit) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Shapes.md)
                    .background(dc.bgSecondary)
                    .border(1.dp, dc.border, Shapes.md)
                    .clickable(onClick = onClick)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = dc.header, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = dc.header)
                        if (isNew) { Spacer(Modifier.width(6.dp)); Badge("NOUVEAU") }
                    }
                    Text(desc, color = dc.muted, fontSize = 13.sp)
                }
            }
        }
        choice("Message standard", "Contenu, jusqu'à 10 embeds et des rangées de boutons.", Icons.Rounded.ChatBubble, false) {
            vm.addMessage(false); onDismiss()
        }
        choice("Components V2", "Conteneurs, sections, galeries, séparateurs, fichiers : mise en page libre.", Icons.AutoMirrored.Rounded.ViewQuilt, true) {
            vm.addMessage(true); onDismiss()
        }
    }
}

// ── send ───────────────────────────────────────────────────────────────

@Composable
fun SendSheet(vm: AppViewModel, onDismiss: () -> Unit, onAddTarget: () -> Unit) {
    val dc = Dc.c
    val clipboard = LocalClipboardManager.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val messages = vm.messages
    var selectedTargets by remember { mutableStateOf(vm.targets.filter { it.enabled }.map { it.key }.toSet()) }
    var selectedMessages by remember { mutableStateOf(messages.indices.toSet()) }
    // Send with the bot, in the channel chosen under Intégrations › Bot Discord
    val botDest = vm.botDestination
    var useBot by remember { mutableStateOf(vm.targets.isEmpty() && botDest != null) }
    ModalBottomSheet(
        onDismissRequest = { if (!vm.sending) { vm.clearSendRows(); onDismiss() } },
        sheetState = sheet, containerColor = dc.solid(dc.bgPrimary),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Envoyer", style = MaterialTheme.typography.titleLarge)
            if (vm.sendRows.isNotEmpty()) {
                SendResults(vm, clipboard)
                return@Column
            }
            if (vm.targets.isEmpty() && !vm.hasBot) {
                Hint("Aucun webhook : ajoute-en un pour envoyer.")
                DButton("Ajouter un webhook", onAddTarget, icon = Icons.Rounded.Add, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            if (vm.targets.isNotEmpty()) {
                SectionTitle("Webhooks")
                for (t in vm.targets) {
                    CheckRow(t.key in selectedTargets, { selectedTargets = if (it) selectedTargets + t.key else selectedTargets - t.key }) {
                        Avatar(t.avatarUrl, 28.dp); Spacer(Modifier.width(8.dp))
                        Text(t.name, color = dc.text, fontWeight = FontWeight.Medium)
                    }
                }
            }
            if (vm.hasBot) {
                SectionTitle("Bot")
                CheckRow(useBot && botDest != null, { if (botDest != null) useBot = it }) {
                    Avatar(vm.botUser?.avatarUrl, 28.dp); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Envoyer avec ${vm.botUser?.name ?: "le bot"}", color = dc.text, fontWeight = FontWeight.Medium)
                        Text("Publié par le compte du bot (BOT), ses boutons et menus lui répondent", color = dc.muted, fontSize = 12.sp)
                        Text(
                            botDest?.let { d -> "${d.label.removeSuffix(" (bot)")} · ${vm.botGuild?.name.orEmpty()}" }
                                ?: "Choisis le salon d'envoi dans Intégrations › Bot Discord",
                            color = if (botDest == null) dc.warning else dc.muted, fontSize = 12.sp,
                        )
                    }
                }
            }
            SectionTitle("Messages")
            messages.forEachIndexed { i, m ->
                val editing = m.has("reference")
                val errors = vm.issuesUnder("/messages/$i").count { it.severity == uniffi.discohook_core.Severity.ERROR }
                CheckRow(i in selectedMessages, { selectedMessages = if (it) selectedMessages + i else selectedMessages - i }) {
                    Column(Modifier.weight(1f)) {
                        Text(vm.messageLabel(i), color = dc.text, fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                errors > 0 -> "$errors erreur(s) : sera refusé"
                                editing -> "Modification du message existant"
                                m.child("data")?.has("thread_name") == true -> "Nouveau post de forum"
                                else -> "Nouveau message"
                            },
                            color = if (errors > 0) dc.danger else dc.muted, fontSize = 12.sp,
                        )
                    }
                    if (editing) Badge("MODIF", dc.warning)
                }
            }
            val bot = botDest?.takeIf { useBot }
            val n = selectedMessages.size * (vm.targets.count { it.key in selectedTargets } + if (bot != null) 1 else 0)
            DButton(
                if (n <= 1) "Envoyer" else "Envoyer ($n envois)",
                { vm.send(selectedMessages.sorted(), vm.targets.map { it.key }.filter { it in selectedTargets }, bot) },
                icon = Icons.AutoMirrored.Rounded.Send, modifier = Modifier.fillMaxWidth(), enabled = n > 0,
            )
            Hint("Les messages partent dans l'ordre, un webhook après l'autre.")
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, content: @Composable RowScope.() -> Unit) {
    val dc = Dc.c
    Row(
        Modifier.fillMaxWidth().clip(Shapes.md).background(dc.bgSecondary).clickable { onChange(!checked) }.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onChange, colors = CheckboxDefaults.colors(checkedColor = dc.brand, uncheckedColor = dc.interactive))
        content()
    }
}

@Composable
private fun SendResults(vm: AppViewModel, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    val dc = Dc.c
    val singleTarget = vm.sendRows.map { it.targetKey }.distinct().size == 1
    for (row in vm.sendRows) {
        Row(
            Modifier.fillMaxWidth().clip(Shapes.md).background(dc.bgSecondary).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (row.status) {
                SendStatus.PENDING -> Icon(Icons.Rounded.Schedule, null, tint = dc.muted)
                SendStatus.RUNNING -> CircularProgressIndicator(Modifier.size(22.dp), color = dc.brand, strokeWidth = 2.dp)
                SendStatus.OK -> Icon(Icons.Rounded.CheckCircle, null, tint = dc.positive)
                SendStatus.ERROR -> Icon(Icons.Rounded.Error, null, tint = dc.danger)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${vm.messageLabel(row.messageIndex)} → ${row.targetName}", color = dc.text, fontWeight = FontWeight.Medium)
                when (row.status) {
                    SendStatus.OK -> {
                        Text(if (row.edited) "Modifié" else "Envoyé", color = dc.positive, fontSize = 12.sp)
                        // thread started on the message (or why not)
                        row.note?.let { Text(it, color = if (it.startsWith("Fil «")) dc.positive else dc.warning, fontSize = 12.sp) }
                    }
                    SendStatus.ERROR -> Text(row.detail ?: "Erreur", color = dc.danger, fontSize = 12.sp)
                    else -> {}
                }
            }
            if (row.status == SendStatus.OK && row.link != null) {
                IconAction(Icons.Rounded.Link, "Copier le lien", { clipboard.setText(AnnotatedString(row.link)); vm.toast("Lien copié") })
                if (!row.edited && singleTarget) {
                    IconAction(Icons.Rounded.EditNote, "Lier pour modifier plus tard", {
                        vm.linkMessage(row.messageIndex, row.link); vm.toast("Message ${row.messageIndex + 1} lié : le prochain envoi le modifiera")
                    })
                }
            }
        }
    }
    if (!vm.sending) {
        DButton("Terminé", { vm.clearSendRows() }, kind = BtnKind.SECONDARY, modifier = Modifier.fillMaxWidth())
    }
}
