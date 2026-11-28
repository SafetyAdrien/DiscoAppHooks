@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package app.discoapphooks.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.argb
import app.discoapphooks.ui.theme.themeBackground
import uniffi.discohook_core.ThemePalette

private val TileShape = RoundedCornerShape(14.dp)

/** Gradient of a palette's background, at its angle, for a tile of any size. */
private fun Modifier.paletteFill(p: ThemePalette): Modifier = drawBehind {
    val stops = p.background.map { argb(it) }
    if (stops.isEmpty()) {
        drawRect(argb(p.colors.bgPrimary))
        return@drawBehind
    }
    val list = if (stops.size == 1) listOf(stops[0], stops[0]) else stops
    val rad = Math.toRadians(p.gradientAngle.toDouble())
    val dx = (kotlin.math.cos(rad) * size.width / 2).toFloat()
    val dy = (kotlin.math.sin(rad) * size.height / 2).toFloat()
    drawRect(Brush.linearGradient(list, start = Offset(center.x - dx, center.y - dy), end = Offset(center.x + dx, center.y + dy)))
}

/**
 * Theme choice, like Discord's "App Theme": a live preview, then simple
 * colours and gradients as square tiles, the name of the selected theme
 * underneath. "+" opens the theme creator; a custom gradient theme opens
 * it again when tapped once selected (or with a long press).
 */
@Composable
fun ThemePicker(vm: AppViewModel, onCreate: () -> Unit, onEditGradient: (ThemePalette) -> Unit, onEditAdvanced: (String) -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    val all = vm.palettes
    val solids = all.filter { it.background.isEmpty() }
    val gradients = all.filter { it.background.isNotEmpty() }
    val selected = if (s.followSystem) null else all.firstOrNull { it.id == s.themeId }
    var menuFor by remember { mutableStateOf<ThemePalette?>(null) }
    fun choose(p: ThemePalette) {
        if (p.id == s.themeId && !s.followSystem && !p.builtin) {
            if (p.background.isNotEmpty()) onEditGradient(p) else onEditAdvanced(p.id)
        } else vm.updateSettings { it.copy(themeId = p.id, followSystem = false) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ThemePreviewCard(vm)
        TileRow("Couleurs simples") {
            item(key = "auto") {
                Tile(s.followSystem, { vm.updateSettings { it.copy(followSystem = !it.followSystem) } }) {
                    Box(Modifier.fillMaxSize().background(dc.btnSecondary), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Sync, "Automatique", tint = dc.header)
                    }
                }
            }
            items(solids, key = { it.id }) { p ->
                Tile(selected?.id == p.id, { choose(p) }, onLong = if (!p.builtin) ({ menuFor = p }) else null) {
                    Box(Modifier.fillMaxSize().paletteFill(p))
                }
            }
        }
        TileRow("Dégradés") {
            items(gradients, key = { it.id }) { p ->
                Tile(selected?.id == p.id, { choose(p) }, onLong = if (!p.builtin) ({ menuFor = p }) else null) {
                    Box(Modifier.fillMaxSize().paletteFill(p)) {
                        if (!p.builtin) Icon(Icons.Rounded.Brush, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(14.dp))
                    }
                }
            }
            item(key = "create") {
                Tile(false, onCreate) {
                    Box(Modifier.fillMaxSize().background(dc.btnSecondary), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Add, "Créer un thème", tint = dc.header)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (s.followSystem) "Automatique (suit le téléphone)" else selected?.name ?: "",
                color = dc.header, fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center,
            )
            Hint(
                if (selected != null && !selected.builtin) "Touche-le à nouveau pour le modifier." else "Tu pourras toujours le changer plus tard !",
            )
        }
    }
    menuFor?.let { p ->
        DMenu(true, { menuFor = null }, title = p.name) {
            DMenuItem("Modifier", Icons.Rounded.Edit, {
                menuFor = null
                if (p.background.isNotEmpty()) onEditGradient(p) else onEditAdvanced(p.id)
            })
            MenuDivider()
            DMenuItem("Supprimer", Icons.Rounded.Delete, { menuFor = null; vm.deleteCustomTheme(p.id) }, danger = true)
        }
    }
}

@Composable
private fun TileRow(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = Dc.c.headerSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(end = 8.dp), content = content)
    }
}

@Composable
private fun Tile(selected: Boolean, onClick: () -> Unit, onLong: (() -> Unit)? = null, fill: @Composable BoxScope.() -> Unit) {
    val dc = Dc.c
    Box(
        Modifier.size(66.dp).border(2.dp, if (selected) dc.brand else Color.Transparent, RoundedCornerShape(18.dp)).padding(5.dp),
    ) {
        Box(
            Modifier.fillMaxSize().clip(TileShape).border(1.dp, dc.border, TileShape)
                .combinedClickable(onClick = onClick, onLongClick = onLong),
            content = fill,
        )
    }
}

/** Mini "Messages" screen drawn with the current theme (changes live). */
/** Sample message shown by the theme preview (an announcement with an embed and buttons). */
private val PREVIEW_SAMPLE: kotlinx.serialization.json.JsonObject by lazy {
    app.discoapphooks.Lenient.parseToJsonElement(
        """{"_id":"theme-preview","data":{
        "content":"Salut tout le monde ! 👋 Voici à quoi ressemblent tes messages avec ce **thème**.",
        "embeds":[{"title":"Annonce du serveur","description":"Les couleurs de l'aperçu suivent le thème choisi.","color":5793266,
          "fields":[{"name":"Quand","value":"Ce soir","inline":true},{"name":"Où","value":"#général","inline":true}]}],
        "components":[{"type":1,"components":[
          {"type":2,"style":1,"label":"Je participe","custom_id":"a"},
          {"type":2,"style":2,"label":"Plus tard","custom_id":"b"}]}]}}""",
    ) as kotlinx.serialization.json.JsonObject
}

/**
 * Mini "Aperçu" page drawn with the theme: channel header, a real Discord
 * message (the same renderer as the preview) and the message bar.
 */
@Composable
private fun ThemePreviewCard(vm: AppViewModel) {
    val dc = Dc.c
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().clip(shape).themeBackground(dc).border(1.dp, dc.border, shape)) {
        Column(Modifier.fillMaxWidth()) {
            // channel header
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(androidx.compose.ui.res.painterResource(app.discoapphooks.R.drawable.ic_ch_text), null, tint = dc.interactive, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("général", color = dc.header, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Search, null, tint = dc.interactive, modifier = Modifier.size(20.dp))
            }
            HorizontalDivider(color = dc.divider)
            MessagePreview(PREVIEW_SAMPLE, null, vm.previewProfile, vm.settings.messageDisplay, vm.settings.compactAvatars)
            Spacer(Modifier.height(12.dp))
            // message bar
            Row(
                Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp)).background(dc.bgSecondary).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AddCircle, null, tint = dc.interactive, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("Envoyer un message dans #général", color = dc.muted, fontSize = 14.sp, maxLines = 1, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.EmojiEmotions, null, tint = dc.interactive, modifier = Modifier.size(22.dp))
            }
        }
        // a picture of the theme, not a working message: swallow every touch
        Box(
            Modifier.matchParentSize().clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {},
        )
    }
}

/** Paramètres › Apparence: the "Thèmes" entry, with the current theme. */
@Composable
fun ThemesRow(vm: AppViewModel, onOpen: () -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    val current = vm.palette(androidx.compose.foundation.isSystemInDarkTheme())
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).paletteFill(current).border(1.dp, dc.border, RoundedCornerShape(12.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Thèmes", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(
                if (s.followSystem) "Automatique · ${current.name}" else current.name,
                color = dc.muted, fontSize = 13.sp, maxLines = 1,
            )
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = dc.interactive)
    }
}

/**
 * Paramètres › Thèmes: the preview, solid colours and gradients, the
 * device-theme pair, editing / creating a theme (bottom sheet).
 */
@Composable
fun ThemesScreen(vm: AppViewModel, onEditAdvanced: (String) -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    // theme creator (bottom sheet): null = new theme
    var creatorOpen by remember { mutableStateOf(false) }
    var creatorFor by remember { mutableStateOf<ThemePalette?>(null) }
    if (creatorOpen) ThemeCreatorSheet(vm, creatorFor) { creatorOpen = false }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = LocalBottomInset.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SettingsGroup(null) {
            Column(Modifier.padding(16.dp)) {
                ThemePicker(vm, onCreate = { creatorFor = null; creatorOpen = true }, onEditGradient = { creatorFor = it; creatorOpen = true }, onEditAdvanced = onEditAdvanced)
            }
            val current = vm.palettes.firstOrNull { it.id == s.themeId }
            if (current != null && !current.builtin && !s.followSystem) {
                MenuDivider()
                SettingsRow("Modifier « ${current.name} »", Icons.Rounded.Palette, onClick = {
                    if (current.background.isNotEmpty()) { creatorFor = current; creatorOpen = true } else onEditAdvanced(current.id)
                })
            }
        }
        if (s.followSystem) {
            SettingsGroup("Selon l'appareil") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DSelect("Thème clair", vm.palettes.filter { !it.dark }.map { it.id to it.name }, s.lightThemeId, { id -> vm.updateSettings { it.copy(lightThemeId = id) } })
                    DSelect("Thème sombre", vm.palettes.filter { it.dark }.map { it.id to it.name }, s.darkThemeId, { id -> vm.updateSettings { it.copy(darkThemeId = id) } })
                }
            }
        }
    }
}

// ── theme creator ──────────────────────────────────────────────────────

private const val MAX_COLORS = 5

private fun hsvOf(c: Long): FloatArray = FloatArray(3).also { android.graphics.Color.colorToHSV((c and 0xFFFFFF).toInt(), it) }
private fun fromHsv(h: Float, s: Float, v: Float): Long = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)).toLong() and 0xFFFFFFFFL

/**
 * "Personnalise ton thème", mobile version of Discord's theme editor:
 * light / dark base, up to 5 gradient colours (colour square, hue, hex),
 * gradient direction, colour intensity, "Surprends-moi !", reset. The
 * whole app shows the result live behind the sheet.
 */
@Composable
fun ThemeCreatorSheet(vm: AppViewModel, editing: ThemePalette?, onDismiss: () -> Unit) {
    val dc = Dc.c
    val startDark = editing?.dark ?: vm.palette(false).dark
    var dark by remember { mutableStateOf(startDark) }
    var colors by remember { mutableStateOf(editing?.gradient?.map { it.toLong() } ?: listOf(0xFF5865F2L)) }
    var current by remember { mutableIntStateOf(0) }
    var angle by remember { mutableFloatStateOf(editing?.gradientAngle ?: 135f) }
    var intensity by remember { mutableFloatStateOf(editing?.intensity ?: 0.6f) }
    var name by remember { mutableStateOf(editing?.name ?: "Mon thème") }
    // live preview of every change, in the whole app
    LaunchedEffect(dark, colors, angle, intensity) { vm.previewGradientTheme(dark, colors, angle, intensity) }
    val close = { vm.themeDraft = null; onDismiss() }
    val hsv = hsvOf(colors[current.coerceIn(0, colors.lastIndex)])
    fun setCurrent(c: Long) { colors = colors.toMutableList().also { it[current] = c } }

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        // no dark veil: the app behind is the preview
        scrimColor = Color.Transparent,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Personnalise ton thème", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Palette, null, tint = dc.interactive)
            }
            // Appearance: dark / light base
            Section("Apparence") {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(dc.bgTertiary).padding(4.dp)) {
                    for ((isDark, icon) in listOf(true to Icons.Rounded.DarkMode, false to Icons.Rounded.LightMode)) {
                        val sel = dark == isDark
                        Box(
                            Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(9.dp))
                                .background(if (sel) dc.solid(dc.bgSecondary) else Color.Transparent).clickable { dark = isDark },
                            contentAlignment = Alignment.Center,
                        ) { Icon(icon, if (isDark) "Sombre" else "Clair", tint = if (sel) dc.header else dc.muted) }
                    }
                }
            }
            Section("Couleurs") {
                // gradient strip with one square per colour
                Box(
                    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).drawBehind {
                        val list = colors.map { Color(it) }.let { if (it.size == 1) it + it else it }
                        drawRect(Brush.horizontalGradient(list))
                    },
                ) {
                    Row(
                        Modifier.fillMaxSize().padding(horizontal = 10.dp),
                        horizontalArrangement = if (colors.size == 1) Arrangement.Center else Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        colors.forEachIndexed { i, c ->
                            val sel = i == current
                            Box(
                                Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(Color(c))
                                    .border(if (sel) 3.dp else 2.dp, Color.White.copy(alpha = if (sel) 1f else 0.7f), RoundedCornerShape(8.dp))
                                    .clickable { current = i },
                            )
                        }
                    }
                }
                SvSquare(hsv[0], hsv[1] * 100f, hsv[2] * 100f) { s, v -> setCurrent(fromHsv(hsv[0], s / 100f, v / 100f)) }
                HueBar(hsv[0]) { h -> setCurrent(fromHsv(h, hsv[1].coerceAtLeast(0.05f), hsv[2].coerceAtLeast(0.2f))) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var hex by remember(current, colors) { mutableStateOf("#%06X".format(colors[current] and 0xFFFFFF)) }
                    DField(
                        hex, { t ->
                            hex = t
                            Regex("^#?([0-9a-fA-F]{6})$").find(t.trim())?.let { setCurrent(0xFF000000L or it.groupValues[1].toLong(16)) }
                        }, null, Modifier.weight(1f), monospace = true,
                        leading = { Box(Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(Color(colors[current]))) },
                    )
                    if (colors.size > 1) {
                        IconAction(Icons.Rounded.Remove, "Retirer cette couleur", {
                            colors = colors.toMutableList().also { it.removeAt(current) }
                            current = current.coerceAtMost(colors.lastIndex)
                        })
                    }
                }
                if (colors.size < MAX_COLORS) {
                    DButton("Ajouter une couleur", {
                        val h = hsvOf(colors.last())
                        colors = colors + fromHsv((h[0] + 40f) % 360f, h[1].coerceAtLeast(0.5f), h[2].coerceAtLeast(0.5f))
                        current = colors.lastIndex
                    }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY, small = true, modifier = Modifier.fillMaxWidth())
                }
            }
            Section("Contrôles") {
                if (colors.size > 1) {
                    SliderRow("Direction du dégradé", "${angle.toInt()}°") { DSlider(angle, { angle = it }, 0f..360f) }
                }
                SliderRow("Intensité de la couleur", "${(intensity * 100).toInt()} %") { DSlider(intensity, { intensity = it }, 0f..1f) }
            }
            DField(name, { name = it.take(40) }, "Nom du thème", placeholder = "Mon thème")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton("Surprends-moi !", {
                    val base = (0..359).random().toFloat()
                    val n = (2..3).random()
                    colors = List(n) { i -> fromHsv((base + i * (25..70).random()) % 360f, (55..90).random() / 100f, (55..95).random() / 100f) }
                    current = 0
                    angle = (0..359).random().toFloat()
                    intensity = (45..90).random() / 100f
                    dark = listOf(true, true, false).random()
                }, icon = Icons.Rounded.Casino, kind = BtnKind.SECONDARY, small = true, modifier = Modifier.weight(1f))
                DButton("Réinitialiser", {
                    colors = editing?.gradient?.map { it.toLong() } ?: listOf(0xFF5865F2L)
                    current = 0; angle = editing?.gradientAngle ?: 135f; intensity = editing?.intensity ?: 0.6f; dark = startDark
                }, icon = Icons.Rounded.RestartAlt, kind = BtnKind.SECONDARY, small = true, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DButton("Retour", close, kind = BtnKind.SECONDARY, modifier = Modifier.weight(1f))
                DButton("Appliquer", {
                    if (vm.saveGradientTheme(editing?.id, name, dark, colors, angle, intensity)) onDismiss()
                }, icon = Icons.Rounded.Check, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Dc.c.headerSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun SliderRow(label: String, value: String, slider: @Composable () -> Unit) {
    val dc = Dc.c
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = dc.header, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(value, color = dc.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        slider()
    }
}
