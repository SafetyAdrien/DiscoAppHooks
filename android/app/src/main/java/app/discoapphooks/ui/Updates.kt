@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.discoapphooks.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.BuildConfig
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import kotlinx.coroutines.delay
import uniffi.discohook_core.ChangeKind
import uniffi.discohook_core.ChangelogEntry

/**
 * Floating notices (update popup and card) use a dark surface in every
 * theme, lightly tinted with the brand colour, so white text always has a
 * strong contrast — a light grey card in the light themes looked washed out.
 */
@Composable
fun noticeColor(): Color {
    val dc = Dc.c
    val base = if (dc.dark) lerp(dc.bgSecondaryAlt, Color.Black, 0.45f) else Color(0xFF1E1F22)
    return lerp(base, dc.brand, 0.10f)
}

/** Text on [noticeColor]. */
val NoticeText = Color.White

/**
 * Small rounded popup sliding from the top when an update is available
 * (or was just installed). Tap → Vous › À propos. Swipe up or ✕ to close.
 */
@Composable
fun UpdateBanner(vm: AppViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val dc = Dc.c
    val banner = vm.banner
    // keep the last content while the exit animation runs
    var shown by remember { mutableStateOf(banner) }
    if (banner != null) shown = banner
    // "Mis à jour" fades away on its own; "Mise à jour disponible" stays until
    // the user taps or closes it (it is announced only once per version, and
    // may arrive behind a sheet or while the user looks elsewhere).
    LaunchedEffect(banner) {
        if (banner is AppViewModel.Banner.Installed) {
            delay(7000)
            if (vm.banner == banner) vm.banner = null
        }
    }
    AnimatedVisibility(
        visible = banner != null,
        modifier = modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        enter = slideInVertically(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)) { -it * 2 } +
            fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.7f), initialScale = 0.92f),
        exit = slideOutVertically(tween(260, easing = FastOutLinearInEasing)) { -it * 2 } + fadeOut(tween(200)),
    ) {
        val b = shown ?: return@AnimatedVisibility
        val (icon, title, sub) = when (b) {
            is AppViewModel.Banner.Available -> Triple(Icons.Rounded.SystemUpdate, "Mise à jour disponible · ${b.info.version}", b.info.title.ifBlank { "Touche pour voir les nouveautés" })
            is AppViewModel.Banner.Installed -> Triple(Icons.Rounded.AutoAwesome, "Mis à jour en ${b.version}", "Touche pour voir les nouveautés")
        }
        // gentle pulse on the icon
        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
            1f, 1.12f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "s",
        )
        var drag by remember { mutableFloatStateOf(0f) }
        Row(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .graphicsLayer { translationY = drag.coerceAtMost(0f) }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { if (drag < -40f) vm.dismissBanner(); drag = 0f },
                    ) { _, dy -> drag += dy }
                }
                .shadow(16.dp, Shapes.lg)
                .clip(Shapes.lg)
                .background(noticeColor())
                .border(1.dp, Color.White.copy(alpha = 0.10f), Shapes.lg)
                // available → the update card and its button; just installed → its notes
                .clickable { vm.banner = null; if (b is AppViewModel.Banner.Installed) vm.showWhatsNew() else onOpen() }
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(38.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(Shapes.md).background(dc.brand),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = NoticeText, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, color = NoticeText.copy(alpha = 0.78f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconAction(Icons.Rounded.Close, "Fermer", { vm.dismissBanner() }, tint = NoticeText.copy(alpha = 0.85f), size = 36.dp)
        }
    }
}

private fun kindInfo(k: ChangeKind): Triple<String, ImageVector, Long> = when (k) {
    ChangeKind.FEATURE -> Triple("Nouveau", Icons.Rounded.AutoAwesome, 0xFF5865F2)
    ChangeKind.VISUAL -> Triple("Design", Icons.Rounded.Palette, 0xFFEB459E)
    ChangeKind.CHANGE -> Triple("Modifié", Icons.Rounded.Tune, 0xFFF0B232)
    ChangeKind.FIX -> Triple("Corrigé", Icons.Rounded.BugReport, 0xFF23A55A)
    ChangeKind.TECHNICAL -> Triple("Technique", Icons.Rounded.Memory, 0xFF949BA4)
}

/**
 * "À propos" group: app name, update right below it, full changelog.
 * [focusUpdate] changes (update popup touched) → the update card puts itself
 * in sight, its button above the tab bar.
 */
@Composable
fun AboutGroup(vm: AppViewModel, focusUpdate: Int = 0, viewportPx: () -> Int = { 0 }) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth()) {
        SettingsGroup("À propos") {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                ThingIcon(Icons.Rounded.Webhook, 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("DiscoAppHooks", color = dc.header, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                    Text("Version ${BuildConfig.VERSION_NAME}", color = dc.muted, fontSize = 13.sp)
                }
            }
            // ── update, right under the app name
            UpdateCard(vm, focusUpdate, viewportPx)
            MenuDivider()
            SettingsRow("Nouveautés de cette version", Icons.Rounded.NewReleases, subtitle = "Notes de version de la ${BuildConfig.VERSION_NAME}", onClick = { vm.showWhatsNew() })
            MenuDivider()
            ChangelogList(vm.changelog)
            MenuDivider()
            SettingsRow("Recharger l'exemple", Icons.Rounded.AutoAwesome, onClick = { vm.loadExample(); vm.toast("Exemple rechargé dans l'éditeur") })

        }
    }
}

@Composable
private fun UpdateCard(vm: AppViewModel, focus: Int, viewportPx: () -> Int) {
    val dc = Dc.c
    val info = vm.update
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bottomInset = LocalBottomInset.current
    val requester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var cardHeight by remember { mutableIntStateOf(0) }
    // bottom of the update button, from the top of the card (0 = no button)
    var buttonBottom by remember { mutableIntStateOf(0) }
    LaunchedEffect(focus) {
        if (focus == 0) return@LaunchedEffect
        delay(250) // "À propos" just scrolled in: let the card lay out
        with(density) {
            val above = 20.dp.toPx()
            val below = bottomInset.toPx() + 20.dp.toPx() // the floating tab bar covers the bottom
            val room = viewportPx() - above - below
            val end = (if (buttonBottom > 0) buttonBottom else cardHeight).toFloat()
            // the whole card if it fits, otherwise down to its button
            val top = if (cardHeight <= room || room <= 0f) -above else end - room - above
            requester.bringIntoView(androidx.compose.ui.geometry.Rect(0f, top, 1f, end + below))
        }
    }
    val placeButton = Modifier.onGloballyPositioned { buttonBottom = (it.positionInParent().y + it.size.height).toInt() }
    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(requester).padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AnimatedContent(info != null, label = "upd") { available ->
            if (available && info != null) {
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { cardHeight = it.height }.clip(Shapes.lg).background(noticeColor()).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val fg = NoticeText
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.SystemUpdate, null, tint = dc.brand)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Version ${info.version} disponible", color = fg, fontWeight = FontWeight.Bold)
                            val meta = listOfNotNull(info.title.takeIf { it.isNotBlank() }, info.date.takeIf { it.isNotBlank() },
                                info.apkSize.toLong().takeIf { it > 0 }?.let(::humanSize))
                            if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = fg.copy(alpha = 0.7f), fontSize = 13.sp)
                        }
                    }
                    if (info.notes.isNotBlank()) Markdown(info.notes, style = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, lineHeight = 19.sp), color = fg.copy(alpha = 0.9f))
                    val progress = vm.downloadProgress
                    when {
                        progress != null -> {
                            if (progress < 0f) LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape), color = dc.brand, trackColor = NoticeText.copy(alpha = 0.15f))
                            else {
                                val animated by animateFloatAsState(progress, label = "dl")
                                LinearProgressIndicator({ animated }, Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = dc.brand, trackColor = NoticeText.copy(alpha = 0.15f))
                                Text("Téléchargement… ${(progress * 100).toInt()} %", color = fg.copy(alpha = 0.7f), fontSize = 13.sp)
                            }
                        }
                        vm.downloadedApk != null -> DButton("Installer", { vm.installUpdate() }, icon = Icons.Rounded.InstallMobile, modifier = placeButton.fillMaxWidth())
                        info.apkUrl != null -> DButton("Télécharger et installer", { vm.downloadUpdate() }, icon = Icons.Rounded.Download, modifier = placeButton.fillMaxWidth())
                        info.pageUrl != null -> DButton("Ouvrir la page de la version", { vm.openUrl(info.pageUrl!!) }, icon = Icons.Rounded.OpenInBrowser, modifier = placeButton.fillMaxWidth())
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Verified, null, tint = dc.positive, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(vm.updateMessage ?: "Aucune mise à jour connue.", color = dc.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                }
            }
        }
        if (vm.updateSource.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DButton(
                    "Rechercher une mise à jour", { vm.checkForUpdates(manual = true) },
                    kind = BtnKind.SECONDARY, small = true, icon = Icons.Rounded.Refresh, loading = vm.updateChecking,
                )
            }
            DSwitch("Vérifier au démarrage", vm.settings.autoUpdateCheck, { v -> vm.updateSettings { it.copy(autoUpdateCheck = v) } })
        }
    }
}

@Composable
private fun ChangelogList(entries: List<ChangelogEntry>) {
    val dc = Dc.c
    var open by remember { mutableStateOf(false) }
    val rot by animateFloatAsState(if (open) 180f else 0f, label = "rot")
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.History, null, tint = dc.interactive)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Journal des modifications", color = dc.header, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Hint("${entries.size} version(s) · ${entries.sumOf { it.changes.size }} changements")
        }
        Icon(Icons.Rounded.ExpandMore, null, tint = dc.interactive, modifier = Modifier.rotate(rot))
    }
    AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            for (e in entries) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.clip(CircleShape).background(dc.brand).padding(horizontal = 10.dp, vertical = 3.dp)) {
                            Text(e.version, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(e.date, color = dc.muted, fontSize = 13.sp)
                    }
                    if (e.title.isNotBlank()) Text(e.title, color = dc.header, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    // grouped by kind
                    for (kind in ChangeKind.entries) {
                        val items = e.changes.filter { it.kind == kind }
                        if (items.isEmpty()) continue
                        val (label, icon, color) = kindInfo(kind)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, tint = Color(color), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(label, color = Color(color), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        for (c in items) {
                            Row(Modifier.padding(start = 6.dp)) {
                                Text("•", color = dc.muted, modifier = Modifier.width(14.dp))
                                Text(c.text, color = dc.text, fontSize = 14.sp, lineHeight = 19.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
