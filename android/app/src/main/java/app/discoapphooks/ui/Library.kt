@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.child
import app.discoapphooks.arr
import app.discoapphooks.named
import app.discoapphooks.str
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import uniffi.discohook_core.BackupInfo
import uniffi.discohook_core.BackupMeta
import uniffi.discohook_core.HistoryEntry
import uniffi.discohook_core.HistoryReason
import uniffi.discohook_core.SaveKind
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ── shared looks ───────────────────────────────────────────────────────

/** Icons a backup / template can wear (key stored in the core). */
private val SAVE_ICONS: List<Pair<String, ImageVector>> = listOf(
    "bookmark" to Icons.Rounded.Bookmark, "campaign" to Icons.Rounded.Campaign, "gavel" to Icons.Rounded.Gavel,
    "waving" to Icons.Rounded.WavingHand, "poll" to Icons.Rounded.Poll, "dashboard" to Icons.Rounded.Dashboard,
    "star" to Icons.Rounded.Star, "favorite" to Icons.Rounded.Favorite, "event" to Icons.Rounded.Event,
    "celebration" to Icons.Rounded.Celebration, "rocket" to Icons.Rounded.RocketLaunch, "info" to Icons.Rounded.Info,
    "question" to Icons.Rounded.QuestionMark, "shield" to Icons.Rounded.Shield, "store" to Icons.Rounded.Storefront,
    "music" to Icons.Rounded.MusicNote, "games" to Icons.Rounded.SportsEsports, "code" to Icons.Rounded.Code,
    "palette" to Icons.Rounded.Palette, "news" to Icons.Rounded.Newspaper, "idea" to Icons.Rounded.Lightbulb,
    "gift" to Icons.Rounded.CardGiftcard, "lock" to Icons.Rounded.Lock, "bolt" to Icons.Rounded.Bolt,
)

/** Discord's colours, for the card's side strip. */
private val SAVE_COLORS = listOf(0x5865F2, 0x57F287, 0xFEE75C, 0xEB459E, 0xED4245, 0xE67E22, 0x1ABC9C, 0x3498DB, 0x9B59B6, 0x95A5A6)

private fun iconFor(key: String, kind: SaveKind): ImageVector =
    SAVE_ICONS.firstOrNull { it.first == key }?.second ?: if (kind == SaveKind.TEMPLATE) Icons.Rounded.AutoAwesomeMosaic else Icons.Rounded.Bookmark

private fun rgb(c: UInt?): Color? = c?.let { Color(0xFF000000 or it.toLong()) }

/** Rounded icon tile, tinted with the element's colour. */
@Composable
private fun SaveTile(icon: ImageVector, color: Color?, size: Dp = 32.dp, pinned: Boolean = false) {
    val dc = Dc.c
    val c = color ?: dc.brand
    Box {
        Box(Modifier.size(size).clip(Shapes.md).background(c.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c, modifier = Modifier.size(size * 0.58f))
        }
        if (pinned) {
            Box(
                Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp).size(16.dp).clip(CircleShape)
                    .background(dc.solid(dc.bgSecondary)).padding(2.dp).clip(CircleShape).background(dc.brand),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PushPin, "Épinglé", tint = Color.White, modifier = Modifier.size(8.dp)) }
        }
    }
}

private val FR = Locale.FRANCE

private fun sameDay(a: Long, b: Long): Boolean {
    val ca = Calendar.getInstance().apply { timeInMillis = a }
    val cb = Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
}

private fun time(ms: Long) = SimpleDateFormat("HH:mm", FR).format(Date(ms))

/** "aujourd'hui à 16:42", "hier à 9:05", "12 déc.", "12 déc. 2025". */
private fun frWhen(ms: Long): String {
    val now = System.currentTimeMillis()
    return when {
        sameDay(ms, now) -> "aujourd'hui à ${time(ms)}"
        sameDay(ms, now - 86_400_000) -> "hier à ${time(ms)}"
        SimpleDateFormat("yyyy", FR).format(Date(ms)) == SimpleDateFormat("yyyy", FR).format(Date(now)) -> SimpleDateFormat("d MMM", FR).format(Date(ms))
        else -> SimpleDateFormat("d MMM yyyy", FR).format(Date(ms))
    }
}

/** Day heading of the history: "Aujourd'hui", "Hier", "Lundi 1 décembre". */
private fun dayTitle(ms: Long): String {
    val now = System.currentTimeMillis()
    return when {
        sameDay(ms, now) -> "Aujourd'hui"
        sameDay(ms, now - 86_400_000) -> "Hier"
        else -> {
            val sameYear = SimpleDateFormat("yyyy", FR).format(Date(ms)) == SimpleDateFormat("yyyy", FR).format(Date(now))
            SimpleDateFormat(if (sameYear) "EEEE d MMMM" else "EEEE d MMMM yyyy", FR).format(Date(ms)).replaceFirstChar { it.uppercase() }
        }
    }
}

private fun messages(n: UInt) = "$n message${if (n > 1u) "s" else ""}"

/** A JSON export as a .json file, through Android's share sheet. */
private fun shareJsonFile(ctx: android.content.Context, fileName: String, json: String) {
    runCatching {
        val dir = java.io.File(ctx.cacheDir, "share").apply { mkdirs() }
        val safe = fileName.replace(Regex("[^\\w\\-]+"), "_").trim('_').ifBlank { "dishooks" }.take(60)
        val file = java.io.File(dir, "$safe.json").apply { writeText(json) }
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Exporter"))
    }
}

/** Markdown markers out, for one-line summaries ("**Salut** _toi_" → "Salut toi"). */
private val MD_MARKS = Regex("""\*\*|__|~~|\|\||`+|(?<!\w)[*_](?=\S)|(?<=\S)[*_](?!\w)|^#{1,3}\s+|^-#\s+|^>\s+""", RegexOption.MULTILINE)

/** First lines of text, as a quote (like the editor's message summaries). */
@Composable
private fun PreviewQuote(raw: String) {
    val text = remember(raw) { raw.replace(MD_MARKS, "") }
    if (text.isBlank()) return
    val dc = Dc.c
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(dc.divider))
        Spacer(Modifier.width(10.dp))
        Text(text, color = dc.text, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SmallChip(text: String, onClick: (() -> Unit)? = null) {
    val dc = Dc.c
    Text(
        text, color = dc.header, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(CircleShape).background(dc.btnSecondary)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun EmptyState(icon: ImageVector, title: String, text: String) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ThingIcon(icon, 64.dp, dc.bgSecondary, dc.interactive)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, color = dc.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp))
    }
}

/** Search field + round tool buttons (sort, settings, ⋯). */
@Composable
private fun Toolbar(query: String, onQuery: (String) -> Unit, placeholder: String, tools: @Composable RowScope.() -> Unit) {
    val dc = Dc.c
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DField(
            query, onQuery, null, Modifier.weight(1f), placeholder = placeholder,
            leading = { Icon(Icons.Rounded.Search, null, tint = dc.interactive, modifier = Modifier.size(20.dp)) },
            trailing = if (query.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, "Effacer", { onQuery("") }, size = 32.dp) }) else null,
        )
        tools()
    }
}

/** "3 sélectionnés" with the bulk actions. */
@Composable
private fun SelectionBar(count: Int, onAll: () -> Unit, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val dc = Dc.c
    Row(
        Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.brand.copy(alpha = 0.14f)).border(1.dp, dc.brand.copy(alpha = 0.5f), Shapes.lg)
            .padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(Icons.Rounded.Close, "Terminer", onClose, tint = dc.header)
        Text(
            "$count sélectionné${if (count > 1) "s" else ""}", color = dc.header, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        IconAction(Icons.Rounded.SelectAll, "Tout sélectionner", onAll, tint = dc.header)
        actions()
    }
}

@Composable
private fun SelectBox(checked: Boolean, onChange: (Boolean) -> Unit) {
    val dc = Dc.c
    Checkbox(
        checked, onChange, Modifier.size(32.dp),
        colors = CheckboxDefaults.colors(checkedColor = dc.brand, uncheckedColor = dc.interactive, checkmarkColor = Color.White),
    )
}

/** Runs [action], after a confirmation when "Confirmer les suppressions" is on. */
private class Ask(val title: String, val text: String, val confirm: String, val danger: Boolean, val action: () -> Unit)

// ── profile › Sauvegardes ──────────────────────────────────────────────

/**
 * Profile › Sauvegardes: backups, templates and the history, three tabs of
 * one page, with the editor's look (folding boxes, header actions, ⋯).
 */
@Composable
fun LibraryContent(vm: AppViewModel, onLoaded: () -> Unit) {
    LaunchedEffect(Unit) { vm.refreshBackups(); vm.refreshHistory() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val backups = vm.backups.count { it.kind == SaveKind.BACKUP }
    val templates = vm.backups.count { it.kind == SaveKind.TEMPLATE } + if (vm.settings.showBuiltinTemplates) vm.builtinTemplates.size else 0
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        LibraryTabs(
            listOf(
                Triple(Icons.Rounded.Bookmarks, "Sauvegardes", backups),
                Triple(Icons.Rounded.AutoAwesomeMosaic, "Modèles", templates),
                Triple(Icons.Rounded.History, "Historique", vm.history.size),
            ),
            tab,
        ) { tab = it }
        when (tab) {
            0 -> SavesList(vm, SaveKind.BACKUP, onLoaded)
            1 -> SavesList(vm, SaveKind.TEMPLATE, onLoaded)
            else -> HistoryContent(vm, onLoaded)
        }
    }
}

@Composable
private fun LibraryTabs(items: List<Triple<ImageVector, String, Int>>, selected: Int, onSelect: (Int) -> Unit) {
    val dc = Dc.c
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { i, (icon, label, count) ->
            val on = i == selected
            Column(
                Modifier.weight(1f).clip(Shapes.lg).background(if (on) dc.brand else dc.bgSecondary).clickable { onSelect(i) }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, null, tint = if (on) Color.White else dc.interactive, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(4.dp))
                Text(label, color = if (on) Color.White else dc.header, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("$count", color = if (on) Color.White.copy(alpha = 0.8f) else dc.muted, fontSize = 12.sp)
            }
        }
    }
}

private val SORTS = listOf(
    "recent" to "Modifiés récemment", "name" to "Nom (A → Z)", "created" to "Date de création",
    "used" to "Les plus utilisés", "size" to "Nombre de messages",
)

private fun sorted(items: List<BackupInfo>, sort: String): List<BackupInfo> {
    val collator = java.text.Collator.getInstance(FR)
    val by: Comparator<BackupInfo> = when (sort) {
        "name" -> Comparator { a, b -> collator.compare(a.name, b.name) }
        "created" -> compareByDescending { it.createdMs }
        "used" -> compareByDescending<BackupInfo> { it.useCount }.thenByDescending { it.lastUsedMs ?: 0L }
        "size" -> compareByDescending { it.messageCount }
        else -> compareByDescending { it.updatedMs }
    }
    return items.sortedWith(compareByDescending<BackupInfo> { it.pinned }.then(by))
}

/** Create / edit a backup or template (null info = from the editor or [fromHistory]). */
private data class SaveEdit(val kind: SaveKind, val info: BackupInfo? = null, val fromHistory: HistoryEntry? = null)

@Composable
private fun SavesList(vm: AppViewModel, kind: SaveKind, onLoaded: () -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val isTemplate = kind == SaveKind.TEMPLATE
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var tag by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var selected by remember(kind) { mutableStateOf(setOf<String>()) }
    var editing by remember { mutableStateOf<SaveEdit?>(null) }
    var menuFor by remember { mutableStateOf<BackupInfo?>(null) }
    var previewOf by remember { mutableStateOf<BackupInfo?>(null) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val confirmFirst = vm.settings.confirmDestructive
    fun maybeAsk(a: Ask) = if (confirmFirst) ask = a else a.action()

    val mine = vm.backups.filter { it.kind == kind }
    val builtins = if (isTemplate && vm.settings.showBuiltinTemplates) vm.builtinTemplates else emptyList()
    val allTags = (mine + builtins).flatMap { it.tags }.distinctBy { it.lowercase() }.sortedWith(java.text.Collator.getInstance(FR))
    fun matches(b: BackupInfo): Boolean {
        val q = query.trim()
        val text = q.isEmpty() || listOf(b.name, b.description, b.preview).any { it.contains(q, true) } || b.tags.any { it.contains(q, true) }
        return text && (tag == null || b.tags.any { it.equals(tag, true) })
    }
    val shown = sorted(mine.filter(::matches), vm.settings.savesSort)
    val shownBuiltins = builtins.filter(::matches)
    val noun = if (isTemplate) "modèle" else "sauvegarde"

    fun load(b: BackupInfo) = maybeAsk(Ask(
        if (isTemplate) "Remplacer l'éditeur ?" else "Charger « ${b.name} » ?",
        "L'éditeur actuel sera remplacé. Il reste dans l'historique, et ↶ annule.", if (isTemplate) "Remplacer" else "Charger", false,
    ) { if (vm.loadBackup(b.id)) onLoaded() })
    fun append(b: BackupInfo) { if (vm.appendBackup(b.id)) { vm.toast("Ajouté à l'éditeur"); onLoaded() } }
    fun delete(ids: Set<String>) = maybeAsk(Ask(
        if (ids.size > 1) "Supprimer ${ids.size} éléments ?" else "Supprimer « ${mine.firstOrNull { it.id in ids }?.name} » ?",
        "C'est définitif.", "Supprimer", true,
    ) { vm.deleteBackups(ids); selected = selected - ids })

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DButton(
            if (isTemplate) "Nouveau modèle depuis l'éditeur" else "Sauvegarder l'éditeur", { editing = SaveEdit(kind) },
            icon = if (isTemplate) Icons.Rounded.AddCircle else Icons.Rounded.Save, modifier = Modifier.fillMaxWidth(),
        )
        Toolbar(query, { query = it }, "Rechercher") {
            IconAction(Icons.Rounded.SwapVert, "Trier", { sortMenu = true }, background = dc.bgSecondary)
            IconAction(Icons.Rounded.MoreHoriz, "Plus", { moreMenu = true }, background = dc.bgSecondary)
        }
        if (allTags.isNotEmpty()) {
            Segmented(listOf<Pair<String?, String>>(null to "Toutes") + allTags.map { it to "#$it" }, tag, { tag = it }, Modifier.horizontalScroll(rememberScrollState()))
        }
        if (selected.isNotEmpty()) {
            SelectionBar(selected.size, onAll = { selected = shown.map { it.id }.toSet() }, onClose = { selected = emptySet() }) {
                val items = mine.filter { it.id in selected }
                val pin = items.any { !it.pinned }
                IconAction(if (pin) Icons.Rounded.PushPin else Icons.Outlined.PushPin, if (pin) "Épingler" else "Désépingler", {
                    items.forEach { vm.updateBackup(it.id, BackupMeta(it.name, it.description, it.icon, it.color, pin, it.tags, it.kind)) }
                }, tint = dc.header)
                IconAction(Icons.Rounded.IosShare, "Exporter", {
                    vm.exportBackups(selected)?.let { shareJsonFile(ctx, if (isTemplate) "modeles" else "sauvegardes", it) }
                }, tint = dc.header)
                IconAction(Icons.Outlined.Delete, "Supprimer", { delete(selected) }, tint = dc.danger)
            }
        }

        if (mine.isEmpty() && shownBuiltins.isEmpty() && query.isBlank()) {
            EmptyState(
                if (isTemplate) Icons.Rounded.AutoAwesomeMosaic else Icons.Rounded.Bookmarks,
                if (isTemplate) "Aucun modèle" else "Aucune sauvegarde",
                if (isTemplate) "Un modèle est un point de départ : « Utiliser » ajoute ses messages à l'éditeur."
                else "Garde tes messages ici pour les recharger plus tard. Tout reste sur cet appareil.",
            )
        } else if (shown.isEmpty() && shownBuiltins.isEmpty()) {
            EmptyState(Icons.Rounded.SearchOff, "Aucun résultat", "Rien ne correspond à ta recherche.")
        }
        if (isTemplate && shownBuiltins.isNotEmpty() && shown.isNotEmpty()) SectionTitle("Mes modèles")
        for (b in shown) key(b.id) {
            SaveCard(
                b, selecting = selected.isNotEmpty(), checked = b.id in selected,
                onCheck = { on -> selected = if (on) selected + b.id else selected - b.id },
                onEdit = { editing = SaveEdit(b.kind, b) },
                onDuplicate = { vm.duplicateBackup(b.id) },
                onDelete = { delete(setOf(b.id)) },
                onMenu = { menuFor = b },
                onPreview = { previewOf = b },
                onLoad = { load(b) },
                onAppend = { append(b) },
                onTag = { tag = it },
            )
        }
        if (shownBuiltins.isNotEmpty()) {
            SectionTitle("Modèles intégrés")
            for (b in shownBuiltins) key(b.id) {
                SaveCard(
                    b, selecting = false, checked = false, onCheck = {}, onEdit = null,
                    onDuplicate = { vm.duplicateBackup(b.id) }, onDelete = null, onMenu = { menuFor = b },
                    onPreview = { previewOf = b }, onLoad = { load(b) }, onAppend = { append(b) }, onTag = { tag = it },
                )
            }
        }
        if (shown.isNotEmpty()) Hint("Toutes les ${noun}s restent sur cet appareil. Exporte-les pour les garder ailleurs ou les ouvrir dans Discohook.")
    }

    DMenu(sortMenu, { sortMenu = false }, title = "Trier par") {
        for ((key, label) in SORTS) {
            DMenuItem(label, if (vm.settings.savesSort == key) Icons.Rounded.Check else null, {
                sortMenu = false; vm.updateSettings { it.copy(savesSort = key) }
            })
        }
    }
    DMenu(moreMenu, { moreMenu = false }) {
        DMenuItem("Sélectionner plusieurs", Icons.Rounded.Checklist, { moreMenu = false; selected = shown.take(1).map { it.id }.toSet() }, enabled = shown.isNotEmpty())
        DMenuItem("Importer…", Icons.Rounded.FileOpen, { moreMenu = false; importing = true })
        DMenuItem("Tout exporter", Icons.Rounded.IosShare, {
            moreMenu = false
            vm.exportBackups(mine.map { it.id })?.let { shareJsonFile(ctx, if (isTemplate) "modeles" else "sauvegardes", it) }
        }, enabled = mine.isNotEmpty())
        if (isTemplate) {
            val show = vm.settings.showBuiltinTemplates
            DMenuItem(
                if (show) "Masquer les modèles intégrés" else "Afficher les modèles intégrés",
                if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                { moreMenu = false; vm.updateSettings { it.copy(showBuiltinTemplates = !show) } },
            )
        }
    }
    menuFor?.let { b ->
        DMenu(true, { menuFor = null }, title = b.name) {
            if (!b.builtin) {
                DMenuItem(if (b.pinned) "Désépingler" else "Épingler en haut", if (b.pinned) Icons.Outlined.PushPin else Icons.Rounded.PushPin, {
                    menuFor = null; vm.updateBackup(b.id, BackupMeta(b.name, b.description, b.icon, b.color, !b.pinned, b.tags, b.kind))
                })
                DMenuItem("Remplacer par l'éditeur actuel", Icons.Rounded.SaveAs, {
                    menuFor = null
                    maybeAsk(Ask("Remplacer « ${b.name} » ?", "Son contenu devient celui de l'éditeur. Son nom, son icône et ses étiquettes restent.", "Remplacer", false) {
                        vm.overwriteBackup(b.id)
                    })
                })
                val other = if (b.kind == SaveKind.TEMPLATE) SaveKind.BACKUP else SaveKind.TEMPLATE
                DMenuItem(if (other == SaveKind.TEMPLATE) "Transformer en modèle" else "Transformer en sauvegarde", Icons.Rounded.SwapHoriz, {
                    menuFor = null; vm.updateBackup(b.id, BackupMeta(b.name, b.description, b.icon, b.color, b.pinned, b.tags, other))
                    vm.toast(if (other == SaveKind.TEMPLATE) "Déplacé dans Modèles" else "Déplacé dans Sauvegardes")
                })
            }
            DMenuItem("Exporter en JSON", Icons.Rounded.IosShare, { menuFor = null; vm.exportBackup(b.id)?.let { shareJsonFile(ctx, b.name, it) } })
            if (!b.builtin) {
                DMenuItem("Sélectionner plusieurs", Icons.Rounded.Checklist, { menuFor = null; selected = setOf(b.id) })
            }
        }
    }
    editing?.let { e -> SaveSheet(vm, e) { editing = null } }
    previewOf?.let { b ->
        DocPreviewSheet(vm, b.name, messages(b.messageCount), vm.backupDoc(b.id), { previewOf = null }) {
            if (isTemplate) {
                DButton("Utiliser", { previewOf = null; append(b) }, Modifier.weight(1f), icon = Icons.Rounded.Add)
                DButton("Remplacer", { previewOf = null; load(b) }, Modifier.weight(1f), kind = BtnKind.SECONDARY)
            } else {
                DButton("Charger", { previewOf = null; load(b) }, Modifier.weight(1f), icon = Icons.Rounded.Download)
                DButton("Ajouter", { previewOf = null; append(b) }, Modifier.weight(1f), kind = BtnKind.SECONDARY, icon = Icons.Rounded.Add)
            }
        }
    }
    if (importing) ImportSavesDialog(vm, kind) { importing = false }
    ask?.let { a -> ConfirmDialog(a.title, a.text, confirm = a.confirm, danger = a.danger, onConfirm = a.action, onDismiss = { ask = null }) }
}

@Composable
private fun SaveCard(
    b: BackupInfo,
    selecting: Boolean,
    checked: Boolean,
    onCheck: (Boolean) -> Unit,
    onEdit: (() -> Unit)?,
    onDuplicate: () -> Unit,
    onDelete: (() -> Unit)?,
    onMenu: () -> Unit,
    onPreview: () -> Unit,
    onLoad: () -> Unit,
    onAppend: () -> Unit,
    onTag: (String) -> Unit,
) {
    val dc = Dc.c
    val isTemplate = b.kind == SaveKind.TEMPLATE
    val color = rgb(b.color)
    DBox(
        "save-${b.id}", b.name,
        subtitle = if (b.builtin) messages(b.messageCount) else "${messages(b.messageCount)} · ${frWhen(b.updatedMs)}",
        accent = color,
        leading = {
            if (selecting && !b.builtin) SelectBox(checked, onCheck)
            else SaveTile(iconFor(b.icon, b.kind), color, pinned = b.pinned)
        },
        actions = {
            if (!selecting) {
                if (onEdit != null) HeaderAction(Icons.Outlined.Edit, "Modifier", onEdit)
                HeaderAction(Icons.Outlined.ContentCopy, if (b.builtin) "Dupliquer dans mes modèles" else "Dupliquer", onDuplicate)
                if (onDelete != null) HeaderAction(Icons.Outlined.Delete, "Supprimer", onDelete)
                HeaderAction(Icons.Rounded.MoreHoriz, "Plus d'actions", onMenu)
            }
        },
    ) {
        if (b.description.isNotBlank()) Text(b.description, color = dc.text, fontSize = 14.sp)
        if (b.tags.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in b.tags) SmallChip("#$t") { onTag(t) }
            }
        }
        PreviewQuote(b.preview)
        if (!b.builtin) {
            val parts = buildList {
                add("Créé${if (isTemplate) "" else "e"} ${frWhen(b.createdMs)}")
                if (b.useCount > 0u) add("utilisé${if (isTemplate) "" else "e"} ${b.useCount} fois")
            }
            Text(parts.joinToString(" · "), color = dc.muted, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isTemplate) {
                DButton("Utiliser", onAppend, Modifier.weight(1f), icon = Icons.Rounded.Add, small = true)
                DButton("Remplacer", onLoad, Modifier.weight(1f), kind = BtnKind.SECONDARY, small = true)
            } else {
                DButton("Charger", onLoad, Modifier.weight(1f), icon = Icons.Rounded.Download, small = true)
                DButton("Ajouter", onAppend, Modifier.weight(1f), kind = BtnKind.SECONDARY, icon = Icons.Rounded.Add, small = true)
            }
            IconAction(Icons.Rounded.Visibility, "Aperçu", onPreview, background = dc.btnSecondary, size = 36.dp)
        }
    }
}

/** New backup / template (from the editor or a history version), or its details. */
@Composable
private fun SaveSheet(vm: AppViewModel, edit: SaveEdit, onDismiss: () -> Unit) {
    val dc = Dc.c
    val info = edit.info
    val fromEditor = info == null && edit.fromHistory == null
    val msgs = vm.messages
    var name by remember {
        mutableStateOf(
            info?.name ?: edit.fromHistory?.let { h -> h.label.ifBlank { "Version du ${SimpleDateFormat("d MMM à HH:mm", FR).format(Date(h.createdMs))}" } }
                ?: msgs.firstOrNull()?.str("_name").orEmpty(),
        )
    }
    var description by remember { mutableStateOf(info?.description.orEmpty()) }
    var kind by remember { mutableStateOf(info?.kind ?: edit.kind) }
    var icon by remember { mutableStateOf(info?.icon.orEmpty()) }
    var color by remember { mutableStateOf(info?.color) }
    var tags by remember { mutableStateOf(info?.tags.orEmpty()) }
    var pinned by remember { mutableStateOf(info?.pinned ?: false) }
    var picked by remember { mutableStateOf(msgs.indices.toSet()) }
    var tagDraft by remember { mutableStateOf("") }
    var customColor by remember { mutableStateOf(false) }
    val known = (vm.backups + vm.builtinTemplates).flatMap { it.tags }.distinctBy { it.lowercase() }
    fun addTag() {
        val t = tagDraft.trim().trimStart('#')
        if (t.isNotEmpty() && tags.none { it.equals(t, true) } && tags.size < 10) tags = tags + t.take(24)
        tagDraft = ""
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.88f).dp)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // how it will look in the list
            Row(verticalAlignment = Alignment.CenterVertically) {
                SaveTile(iconFor(icon, kind), rgb(color), 48.dp, pinned)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            info != null -> if (kind == SaveKind.TEMPLATE) "Modifier le modèle" else "Modifier la sauvegarde"
                            kind == SaveKind.TEMPLATE -> "Nouveau modèle"
                            else -> "Nouvelle sauvegarde"
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(name.ifBlank { "Sans titre" }, color = dc.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DField(name, { name = it.take(80) }, "Nom", placeholder = if (kind == SaveKind.TEMPLATE) "Annonce du vendredi" else "Ma sauvegarde")
            DField(description, { description = it.take(300) }, "Description", singleLine = false, minLines = 2, placeholder = "À quoi ça sert (facultatif)")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FieldLabel("Type")
                Segmented(listOf(SaveKind.BACKUP to "Sauvegarde", SaveKind.TEMPLATE to "Modèle"), kind, { kind = it }, columns = 2)
                Hint(
                    if (kind == SaveKind.TEMPLATE) "Un point de départ : « Utiliser » ajoute ses messages à l'éditeur."
                    else "Un instantané de tes messages, à recharger tel quel.",
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldLabel("Icône")
                FlowRow(maxItemsInEachRow = 6, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, v) in SAVE_ICONS) {
                        val on = (icon.ifBlank { null } ?: "") == k
                        val tint = rgb(color) ?: dc.brand
                        Box(
                            Modifier.weight(1f).height(48.dp).clip(Shapes.md).background(if (on) tint else dc.bgSecondary)
                                .clickable { icon = if (on) "" else k },
                            contentAlignment = Alignment.Center,
                        ) { Icon(v, k, tint = if (on) Color.White else dc.interactive, modifier = Modifier.size(22.dp)) }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldLabel("Couleur")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ColorDot(null, color == null) { color = null }
                    for (c in SAVE_COLORS) ColorDot(c.toUInt(), color == c.toUInt()) { color = c.toUInt() }
                    val custom = color?.takeIf { c -> SAVE_COLORS.none { it.toUInt() == c } }
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(custom?.let { rgb(it) } ?: dc.btnSecondary)
                            .then(if (custom != null) Modifier.border(2.dp, dc.header, CircleShape) else Modifier)
                            .clickable { customColor = true },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Colorize, "Couleur perso", tint = if (custom != null) Color.White else dc.interactive, modifier = Modifier.size(18.dp)) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldLabel("Étiquettes")
                if (tags.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (t in tags) {
                            Row(
                                Modifier.clip(CircleShape).background(dc.brand).clickable { tags = tags - t }.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("#$t", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Rounded.Close, "Retirer", tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
                DField(
                    tagDraft, { tagDraft = it.take(24) }, null, placeholder = "Ajouter une étiquette", onDone = ::addTag,
                    trailing = if (tagDraft.isNotBlank()) ({ IconAction(Icons.Rounded.Add, "Ajouter", ::addTag, size = 32.dp) }) else null,
                )
                val suggestions = known.filter { k -> tags.none { it.equals(k, true) } }.take(8)
                if (suggestions.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (s in suggestions) SmallChip("+ #$s") { if (tags.size < 10) tags = tags + s }
                    }
                }
            }
            DSwitch("Épingler en haut de la liste", pinned, { pinned = it })
            if (fromEditor && msgs.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldLabel("Messages à garder · ${picked.size} sur ${msgs.size}")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        msgs.forEachIndexed { i, m ->
                            val on = i in picked
                            Row(
                                Modifier.clip(CircleShape).background(if (on) dc.brand else dc.btnSecondary)
                                    .clickable { picked = if (on) picked - i else picked + i }.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, tint = if (on) Color.White else dc.interactive, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(m.named("Message ${i + 1}"), color = if (on) Color.White else dc.header, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
            DButton(
                when {
                    info != null -> "Enregistrer"
                    kind == SaveKind.TEMPLATE -> "Créer le modèle"
                    else -> "Sauvegarder"
                },
                {
                    val meta = BackupMeta(name, description, icon, color, pinned, tags, kind)
                    val ok = when {
                        info != null -> vm.updateBackup(info.id, meta) != null
                        edit.fromHistory != null -> vm.historyToBackup(edit.fromHistory.id, meta) != null
                        else -> vm.createBackup(meta, if (picked.size == msgs.size) emptyList() else picked.sorted()) != null
                    }
                    if (ok) onDismiss()
                },
                Modifier.fillMaxWidth(), icon = Icons.Rounded.Check, enabled = !fromEditor || picked.isNotEmpty(),
            )
        }
    }
    if (customColor) {
        ColorPickerDialog(color?.toLong(), onDismiss = { customColor = false }, onPick = { v ->
            color = v?.let { (it and 0xFFFFFF).toUInt() }; customColor = false
        })
    }
}

@Composable
private fun ColorDot(c: UInt?, selected: Boolean, onClick: () -> Unit) {
    val dc = Dc.c
    Box(
        Modifier.size(34.dp).clip(CircleShape)
            .then(if (selected) Modifier.border(2.dp, dc.header, CircleShape).padding(4.dp).clip(CircleShape) else Modifier)
            .background(rgb(c) ?: dc.btnSecondary).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { if (c == null) Icon(Icons.Rounded.Block, "Aucune couleur", tint = dc.interactive, modifier = Modifier.size(18.dp)) }
}

/** Import a file from "Exporter", or one message / link / JSON. */
@Composable
private fun ImportSavesDialog(vm: AppViewModel, kind: SaveKind, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { (ctx.contentResolver.openInputStream(uri) ?: error("Impossible de lire ce fichier")).use { it.readBytes().decodeToString() } }
            .onSuccess { text = it; error = null }.onFailure { error = "Lecture impossible : ${it.message}" }
    }
    val bundle = remember(text) { text.contains("\"backups\"") }
    DDialog("Importer", onDismiss, confirmText = "Importer", onConfirm = {
        error = vm.importBackups(text, kind, name)
        if (error == null) onDismiss()
    }) {
        Hint("Un fichier exporté depuis Dishooks (plusieurs d'un coup, avec leurs icônes et étiquettes), ou un message, un lien Discohook ou du JSON.")
        ErrorBox(error)
        DButton("Choisir un fichier", { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }, Modifier.fillMaxWidth(), kind = BtnKind.SECONDARY, icon = Icons.Rounded.FileOpen)
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
            DField(text, { text = it; error = null }, "Ou colle ici", singleLine = false, minLines = 4, monospace = true)
        }
        if (!bundle) DField(name, { name = it }, "Nom", placeholder = if (kind == SaveKind.TEMPLATE) "Mon modèle" else "Ma sauvegarde")
    }
}

/** Messages of a backup / template / version, as Discord shows them. */
@Composable
private fun DocPreviewSheet(
    vm: AppViewModel,
    title: String,
    subtitle: String,
    doc: JsonObject?,
    onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val dc = Dc.c
    val list = doc.arr("messages")
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgPrimary),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = dc.muted, fontSize = 13.sp)
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = dc.divider)
            Column(Modifier.weight(1f, fill = false).heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                if (list.isEmpty()) Text("Impossible d'afficher cet élément", color = dc.muted, modifier = Modifier.padding(16.dp))
                list.forEachIndexed { i, m ->
                    MessagePreview(m, list.getOrNull(i - 1), vm.previewProfile, vm.settings.messageDisplay, vm.settings.compactAvatars)
                }
            }
            HorizontalDivider(color = dc.divider)
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
    }
}

// ── history ────────────────────────────────────────────────────────────

private val FILTERS = listOf("all" to "Tout", "pinned" to "Épinglés", "sent" to "Envoyés", "replace" to "Remplacés", "manual" to "Points", "auto" to "Auto")

private fun reasonOf(r: HistoryReason): Triple<ImageVector, String, String> = when (r) {
    HistoryReason.AUTO -> Triple(Icons.Rounded.Schedule, "auto", "Copie automatique")
    HistoryReason.MANUAL -> Triple(Icons.Rounded.Flag, "manual", "Point de restauration")
    HistoryReason.BEFORE_REPLACE -> Triple(Icons.Rounded.SwapHoriz, "replace", "Avant un remplacement")
    HistoryReason.SENT -> Triple(Icons.AutoMirrored.Rounded.Send, "sent", "Envoyé")
}

@Composable
private fun reasonColor(r: HistoryReason): Color = when (r) {
    HistoryReason.AUTO -> Dc.c.interactive
    HistoryReason.MANUAL -> Dc.c.brand
    HistoryReason.BEFORE_REPLACE -> Dc.c.warning
    HistoryReason.SENT -> Dc.c.positive
}

/** Éditeur › ⋯ › Historique: a page of its own. */
@Composable
fun HistoryScreen(vm: AppViewModel, onRestored: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Dc.c.bgPrimary).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = LocalBottomInset.current + 16.dp),
    ) { HistoryContent(vm, onRestored) }
}

/**
 * Every kept version of the editor, by day: restore, add, preview, rename,
 * pin, save as a backup / template, export, delete (one or many), and how
 * much is kept.
 */
@Composable
fun HistoryContent(vm: AppViewModel, onRestored: () -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    // copies are taken in the background while editing: keep the list fresh
    LaunchedEffect(Unit) { while (true) { vm.refreshHistory(); delay(15_000) } }
    val s = vm.settings
    var filter by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var renaming by remember { mutableStateOf<HistoryEntry?>(null) }
    var creating by remember { mutableStateOf(false) }
    var saveAs by remember { mutableStateOf<SaveEdit?>(null) }
    var menuFor by remember { mutableStateOf<HistoryEntry?>(null) }
    var previewOf by remember { mutableStateOf<HistoryEntry?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    fun maybeAsk(a: Ask) = if (s.confirmDestructive) ask = a else a.action()

    val all = vm.history
    val shown = all.filter { h ->
        val q = query.trim()
        (q.isEmpty() || listOf(h.label, h.detail, h.preview).any { it.contains(q, true) }) && when (filter) {
            "pinned" -> h.pinned
            "all" -> true
            else -> reasonOf(h.reason).second == filter
        }
    }

    fun restore(h: HistoryEntry) = maybeAsk(Ask(
        "Restaurer cette version ?", "L'éditeur actuel sera remplacé. Il est gardé dans l'historique, et ↶ annule.", "Restaurer", false,
    ) { if (vm.restoreHistory(h.id)) { vm.toast("Version restaurée"); onRestored() } })
    fun append(h: HistoryEntry) { if (vm.appendHistory(h.id)) { vm.toast("Ajouté à l'éditeur"); onRestored() } }
    fun delete(ids: Set<String>) = maybeAsk(Ask(
        if (ids.size > 1) "Supprimer ${ids.size} versions ?" else "Supprimer cette version ?", "C'est définitif.", "Supprimer", true,
    ) { vm.deleteHistory(ids); selected = selected - ids })

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DButton("Créer un point de restauration", { creating = true }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Flag)
        // what is kept, at a glance (touch: the settings)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).clickable { settingsOpen = true }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SaveTile(Icons.Rounded.History, if (s.historyEnabled) dc.brand else dc.interactive, 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (s.historyEnabled) "Historique activé" else "Historique désactivé", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    if (s.historyEnabled) {
                        "Une copie toutes les ${interval(s.historyIntervalMin)} · ${s.historyMaxEntries} au plus · " +
                            (if (s.historyMaxDays == 0u) "gardées sans limite" else "gardées ${days(s.historyMaxDays)}")
                    } else "Seuls les points créés à la main sont gardés",
                    color = dc.muted, fontSize = 13.sp,
                )
            }
            Icon(Icons.Rounded.Tune, "Réglages de l'historique", tint = dc.interactive)
        }
        Toolbar(query, { query = it }, "Rechercher dans l'historique") {
            IconAction(Icons.Rounded.MoreHoriz, "Plus", { moreMenu = true }, background = dc.bgSecondary)
        }
        Segmented(FILTERS, filter, { filter = it }, Modifier.horizontalScroll(rememberScrollState()))
        if (selected.isNotEmpty()) {
            SelectionBar(selected.size, onAll = { selected = shown.map { it.id }.toSet() }, onClose = { selected = emptySet() }) {
                val items = all.filter { it.id in selected }
                val pin = items.any { !it.pinned }
                IconAction(if (pin) Icons.Rounded.PushPin else Icons.Outlined.PushPin, if (pin) "Épingler" else "Désépingler", {
                    items.forEach { vm.updateHistory(it.id, it.label, pin) }
                }, tint = dc.header)
                IconAction(Icons.Outlined.Delete, "Supprimer", { delete(selected) }, tint = dc.danger)
            }
        }
        when {
            all.isEmpty() -> EmptyState(
                Icons.Rounded.History, "Aucune version pour l'instant",
                if (s.historyEnabled) "Pendant que tu écris, une copie de l'éditeur est gardée toutes les ${interval(s.historyIntervalMin)}."
                else "Crée un point de restauration, ou active l'historique dans ses réglages.",
            )
            shown.isEmpty() -> EmptyState(Icons.Rounded.SearchOff, "Aucun résultat", "Aucune version ne correspond.")
        }
        // by day, newest first
        var lastDay: String? = null
        for (h in shown) {
            val day = dayTitle(h.createdMs)
            if (day != lastDay) {
                lastDay = day
                SectionTitle(day) { Text("${shown.count { dayTitle(it.createdMs) == day }}", color = dc.muted, fontSize = 13.sp) }
            }
            key(h.id) {
                HistoryCard(
                    h, selecting = selected.isNotEmpty(), checked = h.id in selected,
                    onCheck = { on -> selected = if (on) selected + h.id else selected - h.id },
                    onRename = { renaming = h },
                    onPin = { vm.updateHistory(h.id, h.label, !h.pinned) },
                    onDelete = { delete(setOf(h.id)) },
                    onMenu = { menuFor = h },
                    onRestore = { restore(h) },
                    onAppend = { append(h) },
                    onPreview = { previewOf = h },
                )
            }
        }
        if (all.isNotEmpty()) Hint("Les versions épinglées ne sont jamais supprimées automatiquement. Tout reste sur cet appareil.")
    }

    DMenu(moreMenu, { moreMenu = false }) {
        DMenuItem("Sélectionner plusieurs", Icons.Rounded.Checklist, { moreMenu = false; selected = shown.take(1).map { it.id }.toSet() }, enabled = shown.isNotEmpty())
        DMenuItem("Réglages de l'historique", Icons.Rounded.Tune, { moreMenu = false; settingsOpen = true })
        DMenuItem("Effacer (sauf les épinglés)", Icons.Rounded.DeleteSweep, {
            moreMenu = false
            ask = Ask("Effacer l'historique ?", "Toutes les versions sauf les épinglées seront supprimées.", "Effacer", true) { vm.clearHistory(keepPinned = true) }
        }, danger = true, enabled = all.any { !it.pinned })
    }
    menuFor?.let { h ->
        DMenu(true, { menuFor = null }, title = h.label.ifBlank { "Version de ${time(h.createdMs)}" }) {
            DMenuItem("Enregistrer comme sauvegarde", Icons.Rounded.Bookmark, { menuFor = null; saveAs = SaveEdit(SaveKind.BACKUP, fromHistory = h) })
            DMenuItem("Enregistrer comme modèle", Icons.Rounded.AutoAwesomeMosaic, { menuFor = null; saveAs = SaveEdit(SaveKind.TEMPLATE, fromHistory = h) })
            DMenuItem("Exporter en JSON", Icons.Rounded.IosShare, {
                menuFor = null; vm.exportHistory(h.id)?.let { shareJsonFile(ctx, h.label.ifBlank { "version-${time(h.createdMs)}" }, it) }
            })
            DMenuItem("Sélectionner plusieurs", Icons.Rounded.Checklist, { menuFor = null; selected = setOf(h.id) })
        }
    }
    saveAs?.let { e -> SaveSheet(vm, e) { saveAs = null } }
    previewOf?.let { h ->
        DocPreviewSheet(
            vm, h.label.ifBlank { "${dayTitle(h.createdMs)} à ${time(h.createdMs)}" },
            "${messages(h.messageCount)} · ${h.detail.ifBlank { reasonOf(h.reason).third }}", vm.historyDoc(h.id), { previewOf = null },
        ) {
            DButton("Restaurer", { previewOf = null; restore(h) }, Modifier.weight(1f), icon = Icons.Rounded.Restore)
            DButton("Ajouter", { previewOf = null; append(h) }, Modifier.weight(1f), kind = BtnKind.SECONDARY, icon = Icons.Rounded.Add)
        }
    }
    renaming?.let { h ->
        var label by remember { mutableStateOf(h.label) }
        DDialog("Renommer la version", { renaming = null }, confirmText = "Enregistrer", onConfirm = {
            vm.updateHistory(h.id, label, h.pinned); renaming = null
        }) {
            DField(label, { label = it.take(80) }, "Nom", placeholder = "Avant la refonte")
            Hint("Laisse vide pour revenir à l'heure (${time(h.createdMs)}).")
        }
    }
    if (creating) {
        var label by remember { mutableStateOf("") }
        DDialog("Point de restauration", { creating = false }, confirmText = "Créer", onConfirm = {
            if (vm.historyNow(label) != null) creating = false
        }) {
            Hint("Une copie de l'éditeur tel qu'il est maintenant, pour y revenir plus tard.")
            DField(label, { label = it.take(80) }, "Nom (facultatif)", placeholder = "Avant la refonte")
        }
    }
    if (settingsOpen) HistorySettingsSheet(vm, onClearAll = {
        ask = Ask("Tout effacer ?", "Toutes les versions, épinglées comprises, seront supprimées.", "Tout effacer", true) { vm.clearHistory(keepPinned = false) }
    }) { settingsOpen = false }
    ask?.let { a -> ConfirmDialog(a.title, a.text, confirm = a.confirm, danger = a.danger, onConfirm = a.action, onDismiss = { ask = null }) }
}

private fun interval(min: UInt) = if (min >= 60u && min % 60u == 0u) "${min / 60u} h" else "$min min"
private fun days(d: UInt) = when (d) { 365u -> "1 an"; else -> "$d jours" }

@Composable
private fun HistoryCard(
    h: HistoryEntry,
    selecting: Boolean,
    checked: Boolean,
    onCheck: (Boolean) -> Unit,
    onRename: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
    onMenu: () -> Unit,
    onRestore: () -> Unit,
    onAppend: () -> Unit,
    onPreview: () -> Unit,
) {
    val dc = Dc.c
    val (icon, _, reasonText) = reasonOf(h.reason)
    val what = h.detail.ifBlank { reasonText }
    DBox(
        "hist-${h.id}",
        h.label.ifBlank { time(h.createdMs) },
        subtitle = if (h.label.isBlank()) what else "${time(h.createdMs)} · $what",
        leading = {
            if (selecting) SelectBox(checked, onCheck) else SaveTile(icon, reasonColor(h.reason), pinned = h.pinned)
        },
        actions = {
            if (!selecting) {
                HeaderAction(Icons.Outlined.Edit, "Renommer", onRename)
                HeaderAction(if (h.pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin, if (h.pinned) "Désépingler" else "Épingler", onPin)
                HeaderAction(Icons.Outlined.Delete, "Supprimer", onDelete)
                HeaderAction(Icons.Rounded.MoreHoriz, "Plus d'actions", onMenu)
            }
        },
    ) {
        PreviewQuote(h.preview)
        Text("${messages(h.messageCount)} · ${what}", color = dc.muted, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DButton("Restaurer", onRestore, Modifier.weight(1f), icon = Icons.Rounded.Restore, small = true)
            DButton("Ajouter", onAppend, Modifier.weight(1f), kind = BtnKind.SECONDARY, icon = Icons.Rounded.Add, small = true)
            IconAction(Icons.Rounded.Visibility, "Aperçu", onPreview, background = dc.btnSecondary, size = 36.dp)
        }
    }
}

@Composable
private fun HistorySettingsSheet(vm: AppViewModel, onClearAll: () -> Unit, onDismiss: () -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    DMenu(true, onDismiss, title = "Réglages de l'historique") {
        Column(Modifier.fillMaxWidth().background(dc.bgSecondary).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            DSwitch(
                "Historique", s.historyEnabled, { v -> vm.updateSettings { it.copy(historyEnabled = v) } },
                subtitle = "Garde des copies de l'éditeur sur cet appareil",
            )
            AnimatedVisibility(s.historyEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FieldLabel("Une copie toutes les")
                        Segmented(listOf(1u to "1 min", 5u to "5 min", 15u to "15 min", 30u to "30 min", 60u to "1 h"), s.historyIntervalMin, { v ->
                            vm.updateSettings { it.copy(historyIntervalMin = v) }
                        }, columns = 5)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FieldLabel("Garder au plus")
                        Segmented(listOf(25u, 50u, 100u, 250u, 500u).map { it to "$it" }, s.historyMaxEntries, { v ->
                            vm.updateSettings { it.copy(historyMaxEntries = v) }
                        }, columns = 5)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FieldLabel("Supprimer après")
                        Segmented(listOf(7u to "7 j", 30u to "30 j", 90u to "90 j", 365u to "1 an", 0u to "Jamais"), s.historyMaxDays, { v ->
                            vm.updateSettings { it.copy(historyMaxDays = v) }
                        }, columns = 5)
                    }
                    DSwitch(
                        "Avant de remplacer l'éditeur", s.historyBeforeReplace, { v -> vm.updateSettings { it.copy(historyBeforeReplace = v) } },
                        subtitle = "Import, sauvegarde chargée, réinitialisation…",
                    )
                    DSwitch(
                        "Après un envoi", s.historyOnSend, { v -> vm.updateSettings { it.copy(historyOnSend = v) } },
                        subtitle = "Ce qui a été envoyé, et où",
                    )
                }
            }
            Hint("Les versions épinglées restent toujours. ${vm.history.size} version${if (vm.history.size > 1) "s" else ""} gardée${if (vm.history.size > 1) "s" else ""}.")
            DButton("Tout effacer, épinglées comprises", { onDismiss(); onClearAll() }, Modifier.fillMaxWidth(), kind = BtnKind.GHOST, icon = Icons.Rounded.DeleteForever, enabled = vm.history.isNotEmpty())
        }
    }
}
