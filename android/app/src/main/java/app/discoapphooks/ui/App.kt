@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package app.discoapphooks.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.DiscordTheme
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector) {
    EDITOR("Éditeur", Icons.Rounded.EditNote),
    PREVIEW("Aperçu", Icons.Rounded.Forum),
    BACKUPS("Sauvegardes", Icons.Rounded.Bookmarks),
    YOU("Vous", Icons.Rounded.AccountCircle),
}

@Composable
fun DiscoAppRoot(vm: AppViewModel, onThemeApplied: (dark: Boolean, barColor: Int) -> Unit) {
    val palette = vm.palette(isSystemInDarkTheme())
    DiscordTheme(palette, vm.settings.fontScale, vm.settings.saturation) {
        val dc = Dc.c
        LaunchedEffect(palette, vm.settings.saturation) {
            val c = dc.bgSecondaryAlt
            onThemeApplied(palette.dark, android.graphics.Color.rgb((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt()))
        }
        CompositionLocalProvider(LocalIssues provides vm.issues, LocalAppVm provides vm, LocalGuild provides vm.guild) {
            var themeEditing by remember { mutableStateOf<String?>(null) }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(dc.bgPrimary)
                    .systemBarsPadding()
                    .imePadding()
                    // the first touch / key press unlocks text field focus
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                UserInput.started = true
                            }
                        }
                    }
                    .onPreviewKeyEvent { UserInput.started = true; false },
            ) {
                val editing = themeEditing
                if (editing != null) {
                    BackHandler { themeEditing = null }
                    ThemeEditorScreen(vm, editing) { themeEditing = null }
                } else {
                    MainScreen(vm, onEditTheme = { themeEditing = it })
                }
            }
        }
    }
}

@Composable
private fun MainScreen(vm: AppViewModel, onEditTheme: (String) -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.toasts.collect { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(it) } }

    var dialog by remember { mutableStateOf<EditorDialog?>(null) }
    var showSend by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val pending = vm.pendingImport
    LaunchedEffect(pending) { if (pending != null) { importing = pending; vm.pendingImport = null } }

    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(vm.exportJson().toByteArray()) } }
                .onSuccess { vm.toast("JSON enregistré") }.onFailure { vm.toast("Échec de l'enregistrement : ${it.message}") }
        }
    }

    val wide = LocalConfiguration.current.screenWidthDp >= 840 || vm.settings.dualPane
    val pager = rememberPagerState { 2 }
    var section by remember { mutableStateOf(Tab.EDITOR) } // EDITOR = editor/preview pager
    val current = if (section == Tab.EDITOR) (if (pager.currentPage == 0 || wide) Tab.EDITOR else Tab.PREVIEW) else section

    // The input bar exists only while an editor field is being edited.
    val registry = remember { FieldRegistry() }
    val focusManager = LocalFocusManager.current
    var importFor by remember { mutableStateOf<ActiveField?>(null) }
    var mentionFor by remember { mutableStateOf<ActiveField?>(null) }
    var emojiFor by remember { mutableStateOf<ActiveField?>(null) }
    // Jump to a section of the "Vous" tab: (section id, request counter)
    var settingsJump by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val jumpTo = { target: String -> section = Tab.YOU; settingsJump = target to ((settingsJump?.second ?: 0) + 1) }
    val goToAbout = { jumpTo("about") }
    val richActions = remember {
        object : RichActions {
            override fun openImport(field: ActiveField) { focusManager.clearFocus(); importFor = field }
            override fun openMentions(field: ActiveField) { focusManager.clearFocus(); mentionFor = field }
            override fun openEmojis(field: ActiveField) { focusManager.clearFocus(); emojiFor = field }
        }
    }
    val imeVisible = WindowInsets.isImeVisible
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeWasVisible && !imeVisible) focusManager.clearFocus() // keyboard dismissed → editing ends
        imeWasVisible = imeVisible
    }
    LaunchedEffect(current) { if (current != Tab.EDITOR) focusManager.clearFocus() }

    val activeField = registry.active
    val showInputBar = current == Tab.EDITOR && activeField != null
    BackHandler(enabled = section != Tab.EDITOR || pager.currentPage != 0) {
        if (section != Tab.EDITOR) section = Tab.EDITOR else scope.launch { pager.animateScrollToPage(0) }
    }

    CompositionLocalProvider(LocalDialogs provides { dialog = it }, LocalRichActions provides richActions) {
      Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = dc.bgPrimary,
            snackbarHost = {
                SnackbarHost(snackbar) { Snackbar(it, containerColor = dc.bgFloating, contentColor = dc.header, shape = app.discoapphooks.ui.theme.Shapes.md) }
            },
            topBar = {
                Header(
                    current, vm,
                    onMenu = { menu = true },
                    onSend = { focusManager.clearFocus(); showSend = true },
                    onNewBackup = { vm.saveBackup("Sauvegarde du ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date())}") },
                )
            },
            bottomBar = {
                Column {
                    if (showInputBar && activeField != null) {
                        ChatInputBar(
                            vm, activeField, richActions,
                            Modifier.background(dc.bgPrimary).padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    if (!imeVisible) {
                        TabBar(current, wide, vm.errorCount) { tab ->
                            when (tab) {
                                Tab.EDITOR -> { section = Tab.EDITOR; scope.launch { pager.animateScrollToPage(0) } }
                                Tab.PREVIEW -> { section = Tab.EDITOR; scope.launch { pager.animateScrollToPage(1) } }
                                else -> section = tab
                            }
                        }
                    }
                }
            },
        ) { pad ->
            Box(Modifier.fillMaxSize().padding(pad)) {
                when (section) {
                    Tab.BACKUPS -> BackupsScreen(vm, onLoaded = { section = Tab.EDITOR })
                    Tab.YOU -> SettingsScreen(vm, onEditTheme, settingsJump)
                    else -> if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            CompositionLocalProvider(LocalFieldRegistry provides registry) { EditorPane(vm, Modifier.weight(1f)) }
                            VerticalDivider(color = dc.divider)
                            PreviewPane(vm, Modifier.weight(1f))
                        }
                    } else {
                        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                            if (page == 0) {
                                CompositionLocalProvider(LocalFieldRegistry provides registry) { EditorPane(vm) }
                            } else {
                                PreviewPane(vm)
                            }
                        }
                    }
                }
            }
        }
        UpdateBanner(vm, onOpen = goToAbout, modifier = Modifier.align(Alignment.TopCenter))
      }
    }

    importFor?.let { ImportSheet(vm, it) { importFor = null } }
    mentionFor?.let { MentionSheet(vm, it, onDismiss = { mentionFor = null }, onConnectBot = { mentionFor = null; jumpTo("bot") }) }
    emojiFor?.let { EmojiSheet(vm, it) { emojiFor = null } }
    // A bottom sheet shown in the very first frame never animates in (its
    // window isn't laid out yet): wait for the screen to settle.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(700); settled = true }
    if (settled) vm.whatsNew?.let { WhatsNewSheet(it) { vm.whatsNew = null } }

    DMenu(menu, { menu = false }) {
        DMenuItem("Importer un lien ou du JSON", Icons.Rounded.Download, { menu = false; importing = "" })
        MenuDivider()
        DMenuItem("Copier le lien de partage", Icons.Rounded.Link, {
            menu = false; clipboard.setText(AnnotatedString(vm.shareUrl())); vm.toast("Lien Discohook copié (fichiers locaux exclus)")
        })
        MenuDivider()
        DMenuItem("Partager le JSON", Icons.Rounded.Share, { menu = false; shareText(ctx, vm.exportJson(), "Partager le JSON") })
        MenuDivider()
        DMenuItem("Enregistrer le JSON…", Icons.Rounded.SaveAlt, { menu = false; saveFile.launch("discoapphooks.json") })
        MenuDivider()
        DMenuItem("Réinitialiser l'éditeur", Icons.Rounded.RestartAlt, { menu = false; confirmReset = true }, danger = true)
    }

    when (val d = dialog) {
        null -> {}
        EditorDialog.AddTarget -> AddTargetDialog(vm) { dialog = null }
        is EditorDialog.EditTarget -> EditTargetDialog(vm, d.target, onDismiss = { dialog = null }, onConnectBot = { jumpTo("bot") })
        is EditorDialog.Json -> JsonEditorDialog(vm, d.messageIndex) { dialog = null }
        is EditorDialog.Restore -> RestoreDialog(vm, d.messageIndex) { dialog = null }
        EditorDialog.AddMessage -> AddMessageDialog(vm) { dialog = null }
        is EditorDialog.Confirm -> ConfirmDialog(d.title, d.text, onConfirm = d.action, onDismiss = { dialog = null })
    }
    if (showSend) SendSheet(vm, { showSend = false }, onAddTarget = { showSend = false; dialog = EditorDialog.AddTarget })
    importing?.let { ImportDialog(vm, it) { importing = null } }
    if (confirmReset) {
        ConfirmDialog(
            "Réinitialiser l'éditeur ?", "Tous les messages seront remplacés par un message vide. Annulable avec ↶.",
            confirm = "Réinitialiser", onConfirm = { vm.reset() }, onDismiss = { confirmReset = false },
        )
    }
}

/** Discord mobile header: big bold title, round actions on the right. */
@Composable
private fun Header(tab: Tab, vm: AppViewModel, onMenu: () -> Unit, onSend: () -> Unit, onNewBackup: () -> Unit) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().background(dc.bgPrimary)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tab == Tab.PREVIEW) {
                Icon(Icons.Rounded.Tag, null, tint = dc.muted, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    when (tab) {
                        Tab.EDITOR -> "Éditeur"
                        Tab.PREVIEW -> "aperçu"
                        Tab.BACKUPS -> "Sauvegardes"
                        Tab.YOU -> "Vous"
                    },
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (tab == Tab.PREVIEW || tab == Tab.EDITOR) {
                    val target = vm.targets.firstOrNull { it.enabled }
                    Text(
                        "${vm.messages.size} message${if (vm.messages.size > 1) "s" else ""}" + (target?.let { " · ${it.name}" } ?: ""),
                        color = dc.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when (tab) {
                Tab.EDITOR, Tab.PREVIEW -> {
                    IconAction(Icons.AutoMirrored.Rounded.Undo, "Annuler", { vm.undo() }, enabled = vm.snapshot.canUndo)
                    IconAction(Icons.AutoMirrored.Rounded.Redo, "Rétablir", { vm.redo() }, enabled = vm.snapshot.canRedo)
                    IconAction(Icons.Rounded.MoreHoriz, "Plus", onMenu, background = dc.bgSecondary)
                    Spacer(Modifier.width(8.dp))
                    if (vm.sending) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(dc.brand), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = dc.brandText, strokeWidth = 2.dp)
                        }
                    } else {
                        IconAction(Icons.AutoMirrored.Rounded.Send, "Envoyer", onSend, tint = dc.brandText, background = dc.brand)
                    }
                }
                Tab.BACKUPS -> IconAction(Icons.Rounded.Add, "Sauvegarder l'éditeur", onNewBackup, background = dc.bgSecondary)
                Tab.YOU -> {}
            }
        }
    }
}

/** Discord mobile bottom tab bar. */
@Composable
private fun TabBar(current: Tab, wide: Boolean, errors: Int, onSelect: (Tab) -> Unit) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().background(dc.bgSecondaryAlt)) {
        HorizontalDivider(color = dc.divider)
        Row(Modifier.fillMaxWidth().height(60.dp)) {
            for (tab in Tab.entries) {
                if (wide && tab == Tab.PREVIEW) continue
                val selected = tab == current
                Column(
                    Modifier.weight(1f).fillMaxHeight().combinedClickable(onClick = { onSelect(tab) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box {
                        Icon(tab.icon, tab.label, tint = if (selected) dc.header else dc.interactive.copy(alpha = 0.75f), modifier = Modifier.size(26.dp))
                        if (tab == Tab.EDITOR && errors > 0) {
                            Box(
                                Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-4).dp)
                                    .clip(CircleShape).background(dc.danger).padding(horizontal = 5.dp, vertical = 1.dp),
                            ) { Text("$errors", color = androidx.compose.ui.graphics.Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        tab.label, fontSize = 11.sp, maxLines = 1,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) dc.header else dc.muted,
                    )
                }
            }
        }
    }
}
