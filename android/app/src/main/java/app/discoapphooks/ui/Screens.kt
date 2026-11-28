@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.BuildConfig
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.DiscordTheme
import app.discoapphooks.ui.theme.Shapes
import app.discoapphooks.ui.theme.argb
import app.discoapphooks.ui.theme.toDColors
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import uniffi.discohook_core.MessageDisplay
import uniffi.discohook_core.ThemeColors
import uniffi.discohook_core.ThemePalette
import java.text.DateFormat
import java.util.Date

@Composable
fun SubScreen(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val dc = Dc.c
    Scaffold(
        containerColor = dc.bgPrimary,
        topBar = {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Retour", onBack, tint = dc.header)
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                actions()
            }
        },
        content = content,
    )
}

fun shareText(ctx: android.content.Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, title))
}

// ── backups tab ────────────────────────────────────────────────────────

@Composable
fun BackupsScreen(vm: AppViewModel, onLoaded: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Dc.c.bgPrimary).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
    ) { BackupsContent(vm, onLoaded) }
}

/** Backups list with its actions (Sauvegardes tab and profile). */
@Composable
fun BackupsContent(vm: AppViewModel, onLoaded: () -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshBackups() }
    var naming by remember { mutableStateOf<Pair<String?, String>?>(null) } // (id to rename or null = new, initial name)
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var menuFor by remember { mutableStateOf<uniffi.discohook_core.BackupInfo?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        run {
            DButton("Sauvegarder l'éditeur actuel", { naming = null to "" }, icon = Icons.Rounded.Save, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Hint("Les sauvegardes restent sur cet appareil. Exporte-les en JSON pour les partager ou les ouvrir dans Discohook.")
        }
        if (vm.backups.isEmpty()) {
            run {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ThingIcon(Icons.Rounded.Bookmarks, 64.dp, dc.bgSecondary, dc.interactive)
                    Spacer(Modifier.height(12.dp))
                    Text("Aucune sauvegarde", style = MaterialTheme.typography.titleMedium)
                    Hint("Garde tes messages favoris ici pour les renvoyer plus tard.", Modifier.padding(top = 4.dp))
                }
            }
        }
        for (b in vm.backups) key(b.id) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Shapes.lg)
                    .background(dc.bgSecondary)
                    .clickable {
                        confirm = "Charger « ${b.name} » ? L'éditeur actuel sera remplacé (annulable avec ↶)." to {
                            if (vm.loadBackup(b.id)) onLoaded()
                        }
                    }
                    .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThingIcon(Icons.Rounded.Description, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(b.name, color = dc.header, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${b.messageCount} message(s) · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(b.updatedMs)),
                        color = dc.muted, fontSize = 13.sp,
                    )
                    if (b.preview.isNotBlank()) Text(b.preview, color = dc.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconAction(Icons.Rounded.MoreHoriz, "Options", { menuFor = b })
            }
        }
    }
    menuFor?.let { b ->
        DMenu(true, { menuFor = null }, title = b.name) {
            DMenuItem("Écraser avec l'éditeur actuel", Icons.Rounded.SaveAs, {
                menuFor = null; confirm = "Remplacer le contenu de « ${b.name} » par l'éditeur actuel ?" to { vm.saveBackup(b.name, b.id) }
            })
            MenuDivider()
            DMenuItem("Renommer", Icons.Rounded.Edit, { menuFor = null; naming = b.id to b.name })
            MenuDivider()
            DMenuItem("Exporter en JSON", Icons.Rounded.Share, { menuFor = null; vm.exportBackup(b.id)?.let { shareText(ctx, it, "Exporter ${b.name}") } })
            MenuDivider()
            DMenuItem("Supprimer", Icons.Rounded.Delete, {
                menuFor = null; confirm = "Supprimer définitivement « ${b.name} » ?" to { vm.deleteBackup(b.id) }
            }, danger = true)
        }
    }
    naming?.let { (id, initial) ->
        var name by remember { mutableStateOf(initial) }
        DDialog(if (id == null) "Nouvelle sauvegarde" else "Renommer", { naming = null }, confirmText = "Enregistrer", onConfirm = {
            if (id == null) vm.saveBackup(name) else vm.renameBackup(id, name)
            naming = null
        }) { DField(name, { name = it }, "Nom", placeholder = "Annonce du serveur") }
    }
    confirm?.let { (text, action) ->
        ConfirmDialog("Confirmer", text, danger = false, onConfirm = action, onDismiss = { confirm = null })
    }
}

// ── "Vous" tab: settings ───────────────────────────────────────────────

/** Round theme swatch, like Discord's Appearance settings. */
@Composable
private fun ThemeSwatch(p: ThemePalette, selected: Boolean, onClick: () -> Unit) {
    val dc = Dc.c
    val c = remember(p) { p.colors.toDColors(p.dark) }
    Column(Modifier.width(72.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(
                    // base themes are solid, colour themes show their accent
                    if (p.id in BASE) Brush.linearGradient(listOf(c.bgPrimary, c.bgPrimary))
                    else Brush.linearGradient(listOf(c.bgPrimary, c.bgSecondary, c.brand)),
                )
                .border(if (selected) 3.dp else 1.dp, if (selected) dc.brand else dc.border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(dc.brand), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(p.name, color = if (selected) dc.header else dc.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

private val BASE = setOf("light", "ash", "dark", "onyx")

@Composable
fun SettingsScreen(vm: AppViewModel, onEditTheme: (String) -> Unit, jump: Pair<String, Int>? = null) {
    val dc = Dc.c
    val s = vm.settings
    var creating by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var highlight by remember { mutableStateOf<String?>(null) }
    // "À propos" requested from elsewhere (update popup)
    LaunchedEffect(jump) {
        val target = jump?.first ?: return@LaunchedEffect
        kotlinx.coroutines.delay(120)
        val index = listState.layoutInfo.totalItemsCount - 1
        if (index >= 0) listState.animateScrollToItem(index)
        highlight = target
        kotlinx.coroutines.delay(1600)
        highlight = null
    }
    LazyColumn(
        Modifier.fillMaxSize().background(dc.bgPrimary),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            val base = vm.palettes.filter { it.id in BASE }.sortedBy { listOf("light", "ash", "dark", "onyx").indexOf(it.id) }
            val others = vm.palettes.filter { it.id !in BASE }
            SettingsGroup("Thème") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        for (p in base) ThemeSwatch(p, !s.followSystem && p.id == s.themeId) {
                            vm.updateSettings { it.copy(themeId = p.id, followSystem = false) }
                        }
                    }
                    Text("Thèmes de couleur", color = dc.headerSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (p in others) ThemeSwatch(p, !s.followSystem && p.id == s.themeId) {
                            vm.updateSettings { it.copy(themeId = p.id, followSystem = false) }
                        }
                        Column(Modifier.width(72.dp).clickable { creating = true }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(56.dp).clip(CircleShape).background(dc.btnSecondary), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Add, null, tint = dc.header)
                            }
                            Spacer(Modifier.height(6.dp))
                            Text("Créer", color = dc.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                MenuDivider()
                SettingsRow("Comme l'appareil", Icons.Rounded.Contrast, subtitle = "Suit le mode clair / sombre du téléphone", trailing = {
                    Switch(
                        s.followSystem, { v -> vm.updateSettings { it.copy(followSystem = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = dc.brand, checkedBorderColor = dc.brand, uncheckedTrackColor = dc.btnSecondary, uncheckedBorderColor = dc.btnSecondary, uncheckedThumbColor = Color.White),
                    )
                })
                if (s.followSystem) {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DSelect("Thème clair", vm.palettes.filter { !it.dark }.map { it.id to it.name }, s.lightThemeId, { id -> vm.updateSettings { it.copy(lightThemeId = id) } })
                        DSelect("Thème sombre", vm.palettes.filter { it.dark }.map { it.id to it.name }, s.darkThemeId, { id -> vm.updateSettings { it.copy(darkThemeId = id) } })
                    }
                }
                val current = vm.palettes.firstOrNull { it.id == s.themeId }
                if (current != null && !current.builtin) {
                    MenuDivider()
                    SettingsRow("Modifier « ${current.name} »", Icons.Rounded.Palette, onClick = { onEditTheme(current.id) })
                }
            }
        }
        item {
            SettingsGroup("Accessibilité") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FieldLabel("Saturation · ${(s.saturation * 100).toInt()} %")
                    DSlider(s.saturation, { v -> vm.updateSettings { it.copy(saturation = (v * 20).toInt() / 20f) } })
                    FieldLabel("Taille du texte de l'aperçu · ${(s.fontScale * 100).toInt()} %")
                    DSlider(s.fontScale, { v -> vm.updateSettings { it.copy(fontScale = (v * 20).toInt() / 20f) } }, 0.8f..1.4f)
                }
            }
        }
        item {
            SettingsGroup("Affichage des messages") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Segmented(
                        listOf(MessageDisplay.COZY to "Confortable", MessageDisplay.COMPACT to "Compact"), s.messageDisplay,
                        { v -> vm.updateSettings { it.copy(messageDisplay = v) } },
                    )
                    if (s.messageDisplay == MessageDisplay.COMPACT) {
                        DSwitch("Afficher les avatars", s.compactAvatars, { v -> vm.updateSettings { it.copy(compactAvatars = v) } })
                    }
                }
            }
        }
        item {
            SettingsGroup("Éditeur") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DField(s.defaultUsername ?: "", { v -> vm.updateSettings { it.copy(defaultUsername = v.ifBlank { null }) } }, "Nom par défaut des nouveaux messages", placeholder = "Nom du webhook")
                    DField(s.defaultAvatarUrl ?: "", { v -> vm.updateSettings { it.copy(defaultAvatarUrl = v.ifBlank { null }) } }, "Avatar par défaut", placeholder = "https://…", keyboardType = KeyboardType.Uri)
                    DSwitch("Confirmer les suppressions", s.confirmDestructive, { v -> vm.updateSettings { it.copy(confirmDestructive = v) } })
                    DSwitch("Afficher les avertissements", s.showWarnings, { v -> vm.updateSettings { it.copy(showWarnings = v) } }, subtitle = "Ex. : boutons interactifs sans webhook de bot")
                    DSwitch("Double volet", s.dualPane, { v -> vm.updateSettings { it.copy(dualPane = v) } }, subtitle = "Éditeur et aperçu côte à côte (automatique sur grand écran)")
                }
            }
        }
        item(key = "about") { AboutGroup(vm, highlight == "about") }
        item(key = "footer") { AppFooter(vm, full = true) }
    }
    if (creating) {
        var name by remember { mutableStateOf("Mon thème") }
        var base by remember { mutableStateOf(s.themeId) }
        DDialog("Nouveau thème", { creating = false }, confirmText = "Créer", onConfirm = {
            vm.createCustomTheme(base, name)?.let { onEditTheme(it) }
            creating = false
        }) {
            DField(name, { name = it }, "Nom")
            DSelect("Partir de", vm.palettes.map { it.id to it.name }, base, { base = it })
        }
    }
}

// ── theme editor ───────────────────────────────────────────────────────

private data class Token(val label: String, val get: (ThemeColors) -> UInt, val set: (ThemeColors, UInt) -> ThemeColors)

private val tokens = listOf(
    Token("Fond principal", { it.bgPrimary }, { c, v -> c.copy(bgPrimary = v) }),
    Token("Surfaces (cartes)", { it.bgSecondary }, { c, v -> c.copy(bgSecondary = v) }),
    Token("Barres de navigation", { it.bgSecondaryAlt }, { c, v -> c.copy(bgSecondaryAlt = v) }),
    Token("Fond profond", { it.bgTertiary }, { c, v -> c.copy(bgTertiary = v) }),
    Token("Feuilles et menus", { it.bgFloating }, { c, v -> c.copy(bgFloating = v) }),
    Token("Champs de saisie", { it.inputBg }, { c, v -> c.copy(inputBg = v) }),
    Token("Bordures", { it.border }, { c, v -> c.copy(border = v) }),
    Token("Séparateurs", { it.divider }, { c, v -> c.copy(divider = v) }),
    Token("Texte", { it.textNormal }, { c, v -> c.copy(textNormal = v) }),
    Token("Texte atténué", { it.textMuted }, { c, v -> c.copy(textMuted = v) }),
    Token("Titres", { it.headerPrimary }, { c, v -> c.copy(headerPrimary = v) }),
    Token("Titres secondaires", { it.headerSecondary }, { c, v -> c.copy(headerSecondary = v) }),
    Token("Icônes", { it.interactiveNormal }, { c, v -> c.copy(interactiveNormal = v) }),
    Token("Liens", { it.textLink }, { c, v -> c.copy(textLink = v) }),
    Token("Accent (blurple)", { it.brand }, { c, v -> c.copy(brand = v) }),
    Token("Texte sur l'accent", { it.brandText }, { c, v -> c.copy(brandText = v) }),
    Token("Bouton secondaire", { it.buttonSecondary }, { c, v -> c.copy(buttonSecondary = v) }),
    Token("Bouton succès", { it.buttonSuccess }, { c, v -> c.copy(buttonSuccess = v) }),
    Token("Bouton danger", { it.buttonDanger }, { c, v -> c.copy(buttonDanger = v) }),
    Token("Fond des mentions", { it.mentionBg }, { c, v -> c.copy(mentionBg = v) }),
    Token("Texte des mentions", { it.mentionText }, { c, v -> c.copy(mentionText = v) }),
    Token("Fond du code", { it.codeBg }, { c, v -> c.copy(codeBg = v) }),
    Token("Fond des embeds", { it.embedBg }, { c, v -> c.copy(embedBg = v) }),
    Token("Bordure des embeds", { it.embedBorder }, { c, v -> c.copy(embedBorder = v) }),
    Token("Spoilers", { it.spoilerBg }, { c, v -> c.copy(spoilerBg = v) }),
    Token("Erreurs", { it.statusDanger }, { c, v -> c.copy(statusDanger = v) }),
    Token("Avertissements", { it.statusWarning }, { c, v -> c.copy(statusWarning = v) }),
    Token("Succès", { it.statusPositive }, { c, v -> c.copy(statusPositive = v) }),
)

private val sampleMessage: JsonObject by lazy {
    app.discoapphooks.Lenient.parseToJsonElement(
        """{"_id":"sample","data":{"username":"Aperçu","content":"Salut **@everyone** ! Voici un `code`, un [lien](https://discord.com) et un ||spoiler||.",
        "embeds":[{"title":"Embed","description":"Description de l'embed","color":5793266,"fields":[{"name":"Champ","value":"Valeur","inline":true}]}],
        "components":[{"type":1,"components":[{"type":2,"style":1,"label":"Primaire","custom_id":"a"},{"type":2,"style":5,"label":"Lien","url":"https://discord.com"}]}]}}""",
    ).jsonObject
}

@Composable
fun ThemeEditorScreen(vm: AppViewModel, id: String, onBack: () -> Unit) {
    val palette = vm.palettes.firstOrNull { it.id == id }
    if (palette == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var editing by remember { mutableStateOf<Token?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    SubScreen(palette.name, onBack, actions = {
        IconAction(Icons.Rounded.Delete, "Supprimer le thème", { confirmDelete = true }, tint = Dc.c.danger)
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                // Live preview rendered with the palette being edited
                DiscordTheme(palette, 1f, vm.settings.saturation) {
                    Box(Modifier.fillMaxWidth().clip(Shapes.lg).background(Dc.c.bgPrimary).border(1.dp, Dc.c.border, Shapes.lg).padding(bottom = 14.dp)) {
                        MessagePreview(sampleMessage, null, null, MessageDisplay.COZY, false)
                    }
                }
            }
            item {
                SettingsGroup(null) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DField(palette.name, { n -> vm.updateCustomTheme(palette.copy(name = n)) }, "Nom du thème")
                        DSwitch("Thème sombre", palette.dark, { d -> vm.updateCustomTheme(palette.copy(dark = d)) }, subtitle = "Couleur des icônes système")
                    }
                }
            }
            item {
                SettingsGroup("Couleurs") {
                    tokens.forEachIndexed { i, t ->
                        if (i > 0) MenuDivider()
                        val value = t.get(palette.colors)
                        SettingsRow(t.label, onClick = { editing = t }, trailing = {
                            Text("#%08X".format(value.toLong()), color = Dc.c.muted, fontSize = 12.sp)
                            Spacer(Modifier.width(10.dp))
                            Box(Modifier.size(28.dp).clip(Shapes.sm).background(argb(value)).border(1.dp, Dc.c.border, Shapes.sm))
                        })
                    }
                }
            }
        }
    }
    editing?.let { t ->
        ColorPickerDialog(
            t.get(palette.colors).toLong(), withAlpha = true,
            onDismiss = { editing = null },
            onPick = { v -> if (v != null) vm.updateCustomTheme(palette.copy(colors = t.set(palette.colors, v.toUInt()))); editing = null },
        )
    }
    if (confirmDelete) {
        ConfirmDialog("Supprimer le thème ?", "« ${palette.name} » sera supprimé.", onConfirm = { vm.deleteCustomTheme(id); onBack() }, onDismiss = { confirmDelete = false })
    }
}
