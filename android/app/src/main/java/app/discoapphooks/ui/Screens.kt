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
import kotlinx.coroutines.flow.first
import java.util.Date

@Composable
fun SubScreen(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val dc = Dc.c
    Scaffold(
        containerColor = dc.solid(dc.bgPrimary),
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

// ── "Vous" tab: settings ───────────────────────────────────────────────

/** Round theme swatch, like Discord's Appearance settings. */

@Composable
fun SettingsScreen(vm: AppViewModel, onOpenThemes: () -> Unit, onOpenIcon: () -> Unit, onOpenExperiments: () -> Unit, jump: Pair<String, Int>? = null) {
    val dc = Dc.c
    val s = vm.settings
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // update popup touched → "À propos", then its update card places itself
    var updateFocus by remember { mutableIntStateOf(0) }
    LaunchedEffect(jump) {
        if (jump?.first != "about") return@LaunchedEffect
        val count = androidx.compose.runtime.snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
        listState.animateScrollToItem(count - 2) // "À propos" comes right before the footer
        updateFocus++
    }
    LazyColumn(
        Modifier.fillMaxSize().background(dc.bgPrimary),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = LocalBottomInset.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            SettingsGroup("Apparence") {
                ThemesRow(vm, onOpenThemes)
                MenuDivider()
                AppIconRow(onOpenIcon)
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
                    DSwitch(
                        "Outils d'écriture à gauche", s.inputToolsLeft, { v -> vm.updateSettings { it.copy(inputToolsLeft = v) } },
                        subtitle = "Fichier, mention et emoji au-dessus des champs de texte : à droite par défaut, à gauche pour les gauchers",
                    )
                }
            }
        }
        item {
            SettingsGroup("Développeur") {
                val active = Exp.all.count { (s.experiments[it.id] ?: 0) > 0 }
                SettingsRow(
                    "Expériences", icon = Icons.Rounded.Science, onClick = onOpenExperiments,
                    subtitle = "Fonctionnalités de Discord pas encore sorties",
                    value = if (active > 0) "$active active${if (active > 1) "s" else ""}" else null,
                )
            }
        }
        item(key = "about") { AboutGroup(vm, updateFocus) { listState.layoutInfo.viewportSize.height } }
        item(key = "footer") { AppFooter(vm, full = true) }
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
