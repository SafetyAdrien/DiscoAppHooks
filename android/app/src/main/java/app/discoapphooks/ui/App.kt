@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package app.discoapphooks.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.shadow
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Person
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
import app.discoapphooks.str
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.themeBackground
import app.discoapphooks.ui.theme.DiscordTheme
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    EDITOR("Éditeur", Icons.Outlined.ChatBubbleOutline, Icons.Rounded.ChatBubble),
    // Backups live in the profile ("Vous" › Sauvegardes), not in a tab of their own
    YOU("Vous", Icons.Outlined.Person, Icons.Rounded.Person),
}

@Composable
fun DiscoAppRoot(vm: AppViewModel, onThemeApplied: (dark: Boolean, barColor: Int) -> Unit) {
    val palette = vm.palette(isSystemInDarkTheme())
    DiscordTheme(palette, vm.settings.fontScale, vm.settings.saturation) {
        val dc = Dc.c
        LaunchedEffect(palette, vm.settings.saturation) {
            val c = dc.flat
            onThemeApplied(palette.dark, android.graphics.Color.rgb((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt()))
        }
        CompositionLocalProvider(LocalIssues provides vm.issues, LocalAppVm provides vm, LocalGuild provides vm.guild) {
            var themeEditing by remember { mutableStateOf<String?>(null) }
            Box(
                Modifier
                    .fillMaxSize()
                    .themeBackground(dc)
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
    // Android 13+: the "bot online" notification needs the permission (asked once the bot is online)
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(vm.hasBot && vm.settings.botOnline) {
        if (vm.hasBot && vm.settings.botOnline && android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val pending = vm.pendingImport
    LaunchedEffect(pending) { if (pending != null) { importing = pending; vm.pendingImport = null } }

    // ⋯ › Partager
    var sharing by remember { mutableStateOf(false) }

    // editor and preview side by side on tablets only (never on a phone, even in landscape)
    val wide = LocalConfiguration.current.let { it.screenWidthDp >= 840 && it.smallestScreenWidthDp >= 600 }
    var section by remember { mutableStateOf(Tab.EDITOR) }
    // "Vous" = profile; its gear opens the settings
    var settingsOpen by remember { mutableStateOf(false) }
    // Paramètres › Thèmes, a page of its own
    var themesOpen by remember { mutableStateOf(false) }
    // Paramètres › Icône d'App
    var iconOpen by remember { mutableStateOf(false) }
    // Paramètres › Développeur › Expériences
    var experimentsOpen by remember { mutableStateOf(false) }
    LaunchedEffect(settingsOpen) { if (!settingsOpen) { themesOpen = false; iconOpen = false; experimentsOpen = false } }
    // Éditeur › ⋯ › Historique, a page of its own
    var historyOpen by remember { mutableStateOf(false) }
    LaunchedEffect(vm.openProfile) { if (vm.openProfile) { section = Tab.YOU; settingsOpen = false; vm.openProfile = false } }
    val current = section
    // The preview opens from a floating bubble (or sits beside the editor on wide screens)
    var previewOpen by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    var importFor by remember { mutableStateOf<ActiveField?>(null) }
    var mentionFor by remember { mutableStateOf<ActiveField?>(null) }
    var emojiFor by remember { mutableStateOf<ActiveField?>(null) }
    // Jump to a section of the "Vous" tab: (section id, request counter)
    var settingsJump by remember { mutableStateOf<Pair<String, Int>?>(null) }
    // a jump is used once: reopening the settings later starts at the top
    LaunchedEffect(settingsOpen) { if (!settingsOpen) settingsJump = null }
    val jumpTo = { target: String ->
        section = Tab.YOU; settingsOpen = true; themesOpen = false; iconOpen = false; experimentsOpen = false
        settingsJump = target to ((settingsJump?.second ?: 0) + 1)
    }
    val goToAbout = { jumpTo("about") }
    // "Connecter un bot" → Éditeur › Intégrations › Bot, unfolded
    var revealBots by remember { mutableIntStateOf(0) }
    val goToBots = {
        section = Tab.EDITOR
        openBoxes("connections", "bots")
        revealBots += 1
    }
    val richActions = remember {
        object : RichActions {
            override fun openImport(field: ActiveField) { focusManager.clearFocus(); importFor = field }
            override fun openMentions(field: ActiveField) { focusManager.clearFocus(); mentionFor = field }
            override fun openEmojis(field: ActiveField) { focusManager.clearFocus(); emojiFor = field }
        }
    }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(current) { if (current != Tab.EDITOR) focusManager.clearFocus() }

    BackHandler(enabled = section != Tab.EDITOR || settingsOpen || historyOpen) {
        when {
            historyOpen && section == Tab.EDITOR -> historyOpen = false
            themesOpen -> themesOpen = false
            iconOpen -> iconOpen = false
            experimentsOpen -> experimentsOpen = false
            settingsOpen -> settingsOpen = false
            else -> section = Tab.EDITOR
        }
    }

    CompositionLocalProvider(
        LocalDialogs provides { dialog = it }, LocalRichActions provides richActions, LocalConnectBot provides goToBots,
        LocalToolsLeft provides vm.settings.inputToolsLeft,
    ) {
      // The tab bar floats over the content: lists scroll behind it and pad
      // their end with LocalBottomInset (toasts sit above it too).
      val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
      val bottomInset = navInset + if (imeVisible) 0.dp else 84.dp
      Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = dc.bgPrimary,
            snackbarHost = {
                SnackbarHost(snackbar, Modifier.padding(bottom = if (imeVisible) 0.dp else 84.dp)) { Snackbar(it, containerColor = dc.bgFloating, contentColor = dc.header, shape = app.discoapphooks.ui.theme.Shapes.md) }
            },
            topBar = {
                // the profile page runs edge to edge (banner at the top), like Discord
                if (section == Tab.EDITOR && historyOpen) Header(current, vm, onBack = { historyOpen = false }, title = "Historique", editorTools = false, onMenu = {}, onSend = {})
                else if (!(section == Tab.YOU && !settingsOpen)) Header(
                    current, vm,
                    onBack = if (section == Tab.YOU && settingsOpen) ({
                        when {
                            themesOpen -> themesOpen = false
                            iconOpen -> iconOpen = false
                            experimentsOpen -> experimentsOpen = false
                            else -> settingsOpen = false
                        }
                    }) else null,
                    title = when {
                        section != Tab.YOU -> null
                        themesOpen -> "Thèmes"
                        iconOpen -> "Icône d'App"
                        experimentsOpen -> "Expériences"
                        else -> null
                    },
                    onMenu = { menu = true },
                    // going to send: every error and warning shows
                    onSend = { focusManager.clearFocus(); vm.revealIssues(); showSend = true },
                )
            },
        ) { pad ->
            CompositionLocalProvider(LocalBottomInset provides bottomInset) {
            Box(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
                when (section) {
                    Tab.YOU -> if (settingsOpen && themesOpen) ThemesScreen(vm, onEditTheme)
                        else if (settingsOpen && iconOpen) AppIconScreen()
                        else if (settingsOpen && experimentsOpen) ExperimentsScreen(vm)
                        else if (settingsOpen) SettingsScreen(vm, onOpenThemes = { themesOpen = true }, onOpenIcon = { iconOpen = true }, onOpenExperiments = { experimentsOpen = true }, jump = settingsJump)
                        else ProfileScreen(vm, onOpenSettings = { settingsOpen = true }, onConnectBot = goToBots, onBackupLoaded = { section = Tab.EDITOR })
                    else -> if (historyOpen) {
                        HistoryScreen(vm, onRestored = { historyOpen = false })
                    } else if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            EditorPane(vm, Modifier.weight(1f), revealBots)
                            VerticalDivider(color = dc.divider)
                            PreviewPane(vm, Modifier.weight(1f))
                        }
                    } else {
                        EditorPane(vm, revealConnections = revealBots)
                        // the bubble stays above the floating tab bar (a little lower
                        // than before, without touching it)
                        Box(Modifier.fillMaxSize().padding(bottom = (bottomInset - 20.dp).coerceAtLeast(0.dp))) {
                            PreviewBubble(onOpen = { focusManager.clearFocus(); previewOpen = true })
                        }
                    }
                }
            }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            !imeVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
        ) {
            FloatingTabBar(
                current, vm.errorCount, vm.account?.avatarUrl,
                Modifier.navigationBarsPadding().padding(bottom = 12.dp),
            ) { section = it; settingsOpen = false; historyOpen = false }
        }
        UpdateBanner(vm, onOpen = goToAbout, modifier = Modifier.align(Alignment.TopCenter))
      }
    }

    if (previewOpen) PreviewSheet(vm) { previewOpen = false }
    importFor?.let { ImportSheet(vm, it) { importFor = null } }
    mentionFor?.let { MentionSheet(vm, it, onDismiss = { mentionFor = null }, onConnectBot = { mentionFor = null; goToBots() }) }
    emojiFor?.let { EmojiSheet(vm, it, onConnectBot = goToBots) { emojiFor = null } }
    // A bottom sheet shown in the very first frame never animates in (its
    // window isn't laid out yet): wait for the screen to settle.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(700); settled = true }
    if (settled) vm.whatsNew?.let { WhatsNewSheet(it) { vm.whatsNew = null } }

    DMenu(menu, { menu = false }) {
        // every box of the editor: Intégrations, messages, embeds, options…
        // one toggle: everything open → "Tout replier", otherwise "Tout déplier"
        val allKeys = allEditorBoxes(vm.doc, vm.targets.isNotEmpty())
        val allOpen = allBoxesOpen(allKeys)
        DMenuItem(
            if (allOpen) "Tout replier" else "Tout déplier", if (allOpen) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
            { menu = false; setBoxesOpen(allKeys, !allOpen) },
        )
        MenuDivider()
        // every kept version of the editor: restore, rename, pin, delete…
        DMenuItem("Historique", Icons.Rounded.History, { menu = false; historyOpen = true })
        MenuDivider()
        DMenuItem("Importer un lien ou du JSON", Icons.Rounded.Download, { menu = false; importing = "" })
        MenuDivider()
        // links, JSON file, copy, save: all in one sheet
        DMenuItem("Partager", Icons.Rounded.Share, { menu = false; sharing = true })
        MenuDivider()
        DMenuItem("Réinitialiser l'éditeur", Icons.Rounded.RestartAlt, { menu = false; confirmReset = true }, danger = true)
    }

    when (val d = dialog) {
        null -> {}
        EditorDialog.AddTarget -> AddTargetDialog(vm) { dialog = null }
        is EditorDialog.EditTarget -> EditTargetDialog(vm, d.target, onDismiss = { dialog = null }, onConnectBot = { goToBots() })
        is EditorDialog.Json -> JsonEditorDialog(vm, d.messageIndex) { dialog = null }
        is EditorDialog.ElementJson -> ElementJsonDialog(vm, d.path, d.title) { dialog = null }
        is EditorDialog.RenameMessage -> RenameMessageDialog(vm, d.messageIndex) { dialog = null }
        is EditorDialog.RenameElement -> RenameDialog(vm, d.path, d.defaultName) { dialog = null }
        is EditorDialog.Restore -> RestoreDialog(vm, d.messageIndex) { dialog = null }
        EditorDialog.AddMessage -> AddMessageDialog(vm) { dialog = null }
        is EditorDialog.Confirm -> ConfirmDialog(d.title, d.text, onConfirm = d.action, onDismiss = { dialog = null })
    }
    if (showSend) SendSheet(vm, { showSend = false }, onAddTarget = { showSend = false; dialog = EditorDialog.AddTarget })
    importing?.let { ImportDialog(vm, it) { importing = null } }
    if (sharing) ShareSheet(vm) { sharing = false }
    if (confirmReset) {
        ConfirmDialog(
            "Réinitialiser l'éditeur ?", "Tous les messages seront remplacés par un message vide. Annulable avec ↶.",
            confirm = "Réinitialiser", onConfirm = { vm.reset() }, onDismiss = { confirmReset = false },
        )
    }
}

/** Discord mobile header: big bold title, round actions on the right. */
@Composable
private fun Header(tab: Tab, vm: AppViewModel, onBack: (() -> Unit)? = null, onMenu: () -> Unit, onSend: () -> Unit, title: String? = null, editorTools: Boolean = true) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().background(dc.bgPrimary)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Retour", onBack)
                Spacer(Modifier.width(4.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title ?: when (tab) {
                        Tab.EDITOR -> "Éditeur"
                        Tab.YOU -> "Paramètres"
                    },
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            when (tab) {
                Tab.EDITOR -> if (editorTools) {
                    IconAction(Icons.AutoMirrored.Rounded.Undo, "Annuler", { vm.undo() }, enabled = vm.snapshot.canUndo)
                    IconAction(Icons.AutoMirrored.Rounded.Redo, "Rétablir", { vm.redo() }, enabled = vm.snapshot.canRedo)
                    IconAction(Icons.Rounded.MoreHoriz, "Plus", onMenu, background = dc.bgSecondary)
                    Spacer(Modifier.width(8.dp))
                    if (vm.sending) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(dc.brand), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = dc.brandText, strokeWidth = 2.dp)
                        }
                    } else {
                        // a message link / ID everywhere: sending edits those messages → pencil
                        val editsOnly = vm.messages.isNotEmpty() && vm.messages.all { !it.str("reference").isNullOrBlank() }
                        IconAction(
                            if (editsOnly) Icons.Rounded.Edit else Icons.AutoMirrored.Rounded.Send,
                            if (editsOnly) "Modifier les messages" else "Envoyer", onSend, tint = dc.brandText, background = dc.brand,
                        )
                    }
                }
                Tab.YOU -> {}
            }
        }
    }
}

/** Height the floating tab bar takes over the content (scroll lists pad their end with it). */
val LocalBottomInset = staticCompositionLocalOf { 0.dp }

/**
 * Floating tab bar: a detached pill over the content (the content scrolls
 * behind it). The selected tab expands into a coloured capsule with its
 * label; "Vous" shows the account's avatar, like Discord.
 */
@Composable
private fun FloatingTabBar(current: Tab, errors: Int, avatarUrl: String?, modifier: Modifier, onSelect: (Tab) -> Unit) {
    val dc = Dc.c
    val shape = RoundedCornerShape(30.dp)
    Row(
        modifier
            .shadow(18.dp, shape, ambientColor = androidx.compose.ui.graphics.Color.Black, spotColor = androidx.compose.ui.graphics.Color.Black)
            .clip(shape)
            .background(dc.solid(dc.bgFloating).copy(alpha = 0.94f))
            .border(1.dp, dc.border, shape)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (tab in Tab.entries) {
            val selected = tab == current
            val bg by androidx.compose.animation.animateColorAsState(if (selected) dc.brand else androidx.compose.ui.graphics.Color.Transparent, label = "tabBg")
            val fg = if (selected) androidx.compose.ui.graphics.Color.White else dc.interactive
            // the error count sits on the right rounded edge of the tab's capsule
            Box {
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(bg)
                    .clickable { onSelect(tab) }
                    .animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 600f))
                    .heightIn(min = 48.dp)
                    .padding(horizontal = if (selected) 18.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (tab == Tab.YOU && avatarUrl != null) {
                    coil.compose.AsyncImage(
                        avatarUrl, tab.label,
                        Modifier.size(28.dp).clip(CircleShape)
                            .border(2.dp, if (selected) androidx.compose.ui.graphics.Color.White else dc.interactive.copy(alpha = 0.5f), CircleShape),
                    )
                } else {
                    Icon(if (selected) tab.selectedIcon else tab.icon, tab.label, tint = fg, modifier = Modifier.size(26.dp))
                }
                if (selected) {
                    Spacer(Modifier.width(10.dp))
                    Text(tab.label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            if (tab == Tab.EDITOR && errors > 0) {
                // a true circle: fixed size, text centred without font padding
                Box(
                    Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp)
                        .size(if (errors > 9) 22.dp else 18.dp).clip(CircleShape).background(dc.danger),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (errors > 99) "99" else "$errors",
                        color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold,
                        style = androidx.compose.ui.text.TextStyle(
                            fontSize = 11.sp, lineHeight = 11.sp,
                            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                            ),
                        ),
                    )
                }
            }
            }
        }
    }
}

/**
 * Floating preview button: drag it anywhere; dropped against a side it
 * tucks into the edge, leaving a small arrow tab to bring it back.
 */
@Composable
private fun PreviewBubble(onOpen: () -> Unit) {
    val dc = Dc.c
    val density = androidx.compose.ui.platform.LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val size = with(density) { 56.dp.toPx() }
        val margin = with(density) { 14.dp.toPx() }
        val tab = with(density) { 26.dp.toPx() }
        // side: 1 = right, -1 = left ; docked = tucked into that edge
        var side by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(1) }
        var docked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        // bottom right by default, clear of the writing tools (top right of the fields)
        var yFrac by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(1f) }
        val restX = if (side > 0) w - size - margin else margin
        val x = remember { androidx.compose.animation.core.Animatable(restX) }
        val y = remember { androidx.compose.animation.core.Animatable(yFrac * (h - size)) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(w, h) { x.snapTo(if (side > 0) w - size - margin else margin); y.snapTo(yFrac * (h - size)) }
        val spring = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.75f, stiffness = 500f)
        // unused for 10 s → tucked into its edge (arrow tab), to free the screen
        var lastUse by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(docked, lastUse) {
            if (docked) return@LaunchedEffect
            kotlinx.coroutines.delay(10_000)
            x.animateTo(if (side > 0) w else -size, spring)
            docked = true
        }

        androidx.compose.animation.AnimatedVisibility(
            !docked,
            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.6f),
            exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.6f),
            modifier = Modifier.offset { androidx.compose.ui.unit.IntOffset(x.value.toInt(), y.value.toInt()) },
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .shadow(10.dp, CircleShape)
                    .clip(CircleShape)
                    .background(dc.brand)
                    .pointerInput(w, h) {
                        detectDragGestures(
                            onDragStart = { lastUse = System.currentTimeMillis() },
                            onDragEnd = {
                                lastUse = System.currentTimeMillis()
                                yFrac = (y.value / (h - size)).coerceIn(0f, 1f)
                                val left = x.value < (w - size) / 2
                                side = if (left) -1 else 1
                                // pushed past the edge → tucked away
                                val tuck = x.value < -size * 0.25f || x.value > w - size * 0.75f
                                scope.launch {
                                    if (tuck) {
                                        x.animateTo(if (left) -size else w, spring); docked = true
                                    } else {
                                        x.animateTo(if (left) margin else w - size - margin, spring)
                                    }
                                }
                            },
                        ) { change, drag ->
                            change.consume()
                            scope.launch {
                                x.snapTo((x.value + drag.x).coerceIn(-size, w))
                                y.snapTo((y.value + drag.y).coerceIn(0f, h - size))
                            }
                        }
                    }
                    .clickable { lastUse = System.currentTimeMillis(); onOpen() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Visibility, "Aperçu", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(26.dp)) }
        }
        // Tucked: arrow tab on the edge
        androidx.compose.animation.AnimatedVisibility(
            docked,
            enter = androidx.compose.animation.slideInHorizontally { if (side > 0) it else -it },
            exit = androidx.compose.animation.slideOutHorizontally { if (side > 0) it else -it },
            modifier = Modifier.offset {
                androidx.compose.ui.unit.IntOffset((if (side > 0) w - tab else 0f).toInt(), y.value.toInt())
            },
        ) {
            val shape = if (side > 0) androidx.compose.foundation.shape.RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
            else androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            Box(
                Modifier.size(26.dp, 56.dp).shadow(6.dp, shape).clip(shape).background(dc.brand)
                    .clickable {
                        lastUse = System.currentTimeMillis()
                        docked = false
                        scope.launch { x.animateTo(if (side > 0) w - size - margin else margin, spring) }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (side > 0) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    "Afficher le bouton d'aperçu", tint = androidx.compose.ui.graphics.Color.White,
                )
            }
        }
    }
}

/** The preview, full height, opened from the bubble. */
@Composable
private fun PreviewSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val dc = Dc.c
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgPrimary),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f)))
        },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Tag, null, tint = dc.muted, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text("aperçu", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Text(
                        "${vm.messages.size} message${if (vm.messages.size > 1) "s" else ""} · ${vm.previewProfile.name}",
                        color = dc.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconAction(Icons.Rounded.Close, "Fermer l'aperçu", onDismiss)
            }
            HorizontalDivider(color = dc.divider)
            PreviewPane(vm, Modifier.weight(1f))
        }
    }
}

