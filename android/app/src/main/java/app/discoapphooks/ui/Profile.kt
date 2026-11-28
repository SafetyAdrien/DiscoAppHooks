@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc
import coil.compose.AsyncImage
import java.text.DateFormat
import java.util.Date

private val CardShape = RoundedCornerShape(16.dp)

// ── Discord presence vocabulary ────────────────────────────────────────

private val statuses = listOf(
    "online" to "En ligne", "idle" to "Inactif", "dnd" to "Ne pas déranger", "invisible" to "Invisible",
)

private fun statusColor(status: String): Color = when (status) {
    "online" -> Color(0xFF23A55A)
    "idle" -> Color(0xFFF0B232)
    "dnd" -> Color(0xFFF23F43)
    else -> Color(0xFF80848E)
}

/** Activity types a bot can show (Discord's wording). */
private val activityTypes = listOf(4 to "Statut perso", 0 to "Joue à", 2 to "Écoute", 3 to "Regarde", 5 to "Participe à")

private fun activityLine(type: Int, text: String?): String? = text?.takeIf { it.isNotBlank() }?.let {
    when (type) {
        0 -> "Joue à $it"
        2 -> "Écoute $it"
        3 -> "Regarde $it"
        5 -> "Participe à $it"
        else -> it
    }
}

/**
 * "Vous": the profile of the user's Discord account, laid out like
 * Discord's, with the backups. The robot button on the banner opens the
 * bot's view (online status and activity).
 */
@Composable
fun ProfileScreen(vm: AppViewModel, onOpenSettings: () -> Unit, onConnectBot: () -> Unit, onBackupLoaded: () -> Unit) {
    var botView by rememberSaveable { mutableStateOf(false) }
    if (botView) {
        BackHandler { botView = false }
        BotProfileView(vm, onBack = { botView = false }, onConnectBot = onConnectBot)
    } else {
        AccountProfileView(vm, onOpenBot = { botView = true }, onOpenSettings, onConnectBot, onBackupLoaded)
    }
}

// ── shared profile pieces ──────────────────────────────────────────────

/** Banner, avatar (with decoration and status dot) and optional status bubble. */
@Composable
private fun ProfileHeader(
    bannerUrl: String?,
    bannerColor: Color,
    avatarUrl: String?,
    decorationUrl: String? = null,
    dot: Color? = null,
    topStart: (@Composable () -> Unit)? = null,
    topEnd: (@Composable () -> Unit)? = null,
    bubble: (@Composable () -> Unit)? = null,
) {
    val dc = Dc.c
    Box(Modifier.fillMaxWidth().height(190.dp)) {
        Box(Modifier.fillMaxWidth().height(130.dp).background(bannerColor)) {
            bannerUrl?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            topStart?.let { Box(Modifier.align(Alignment.TopStart).padding(12.dp)) { it() } }
            topEnd?.let { Box(Modifier.align(Alignment.TopEnd).padding(12.dp)) { it() } }
        }
        Box(Modifier.padding(start = 12.dp).align(Alignment.BottomStart)) {
            Box(Modifier.size(104.dp).clip(CircleShape).background(dc.bgPrimary), contentAlignment = Alignment.Center) {
                Avatar(avatarUrl, 92.dp)
            }
            // Avatar decoration, drawn over the avatar like Discord
            decorationUrl?.let { AsyncImage(it, null, Modifier.align(Alignment.Center).size(112.dp)) }
            if (dot != null) {
                val c by animateColorAsState(dot, label = "dot")
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 6.dp).size(26.dp)
                        .clip(CircleShape).background(dc.bgPrimary).padding(4.dp).clip(CircleShape).background(c),
                )
            }
        }
        bubble?.let { Box(Modifier.align(Alignment.BottomStart).padding(start = 118.dp, bottom = 52.dp)) { it() } }
    }
}

/** Square translucent button on the banner (Discord's top corners). */
@Composable
private fun BannerButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = Color.White, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun StatusBubble(text: String?, placeholder: String, onClick: () -> Unit) {
    val dc = Dc.c
    Box {
        // the two little "thought" dots towards the avatar
        Box(Modifier.offset(x = (-8).dp, y = (-6).dp).size(10.dp).clip(CircleShape).background(dc.bgSecondary))
        Box(Modifier.offset(x = 4.dp, y = (-14).dp).size(16.dp).clip(CircleShape).background(dc.bgSecondary))
        Row(
            Modifier.padding(top = 2.dp).shadow(4.dp, RoundedCornerShape(22.dp)).clip(RoundedCornerShape(22.dp))
                .background(dc.bgSecondary).border(1.dp, dc.border, RoundedCornerShape(22.dp))
                .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (text.isNullOrBlank()) {
                Icon(Icons.Rounded.AddCircle, null, tint = dc.header, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(placeholder, color = dc.text, fontSize = 15.sp, fontStyle = FontStyle.Italic)
            } else {
                Text(text, color = dc.text, fontSize = 15.sp, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
            }
        }
    }
}

@Composable
private fun ProfileButton(text: String, icon: ImageVector, onClick: () -> Unit) {
    val dc = Dc.c
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(12.dp)).background(dc.brand).clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
private fun ProfileTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val dc = Dc.c
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth()) {
            titles.forEachIndexed { i, t ->
                val sel = i == selected
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { onSelect(i) }.padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(t, color = if (sel) dc.brand else dc.muted, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.width(56.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (sel) dc.brand else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color = dc.divider)
    }
}

@Composable
private fun Card(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(Dc.c.bgSecondary)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        content = content,
    )
}

@Composable
private fun RowCard(title: String, value: String?, onClick: () -> Unit) {
    val dc = Dc.c
    Card(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (value != null) Text(value, color = dc.muted, fontSize = 15.sp)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = dc.interactive)
        }
    }
}

@Composable
private fun MemberSince(ms: Long?) {
    val dc = Dc.c
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Membre depuis", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.SportsEsports, null, tint = dc.interactive, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(ms?.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) } ?: "—", color = dc.text, fontSize = 16.sp)
        }
    }
}

/** Floating bottom bar (Discord's "Quests · Shop · Nitro · Settings"). */
@Composable
private fun ProfileBar(modifier: Modifier, items: List<Triple<ImageVector, String, () -> Unit>>) {
    val dc = Dc.c
    Row(
        modifier.fillMaxWidth().shadow(12.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp))
            .background(dc.bgSecondaryAlt).border(1.dp, dc.border, RoundedCornerShape(24.dp)).padding(vertical = 8.dp),
    ) {
        for ((icon, label, action) in items) {
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(onClick = action).padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, label, tint = dc.header, modifier = Modifier.size(26.dp))
                Spacer(Modifier.height(4.dp))
                Text(label, color = dc.header, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

// ── the user's account ─────────────────────────────────────────────────

@Composable
private fun AccountProfileView(
    vm: AppViewModel,
    onOpenBot: () -> Unit,
    onOpenSettings: () -> Unit,
    onConnectBot: () -> Unit,
    onBackupLoaded: () -> Unit,
) {
    val dc = Dc.c
    val account = vm.account
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var login by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(dc.bgPrimary)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 120.dp)) {
            ProfileHeader(
                bannerUrl = account?.bannerUrl,
                bannerColor = account?.accentColor?.let { Color(0xFF000000 or it.toLong()) } ?: dc.brand,
                avatarUrl = account?.avatarUrl,
                decorationUrl = account?.decorationUrl,
                // the bot's view, top right of the banner
                topEnd = { BannerButton(Icons.Rounded.SmartToy, "Mon bot", onOpenBot) },
            )
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = account != null) { menu = true },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(account?.name ?: "Ton profil Discord", color = dc.header, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (account != null) Icon(Icons.Rounded.KeyboardArrowDown, "Compte", tint = dc.header, modifier = Modifier.size(26.dp))
                }
                if (account != null) {
                    FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(account.username, color = dc.text, fontSize = 16.sp, modifier = Modifier.align(Alignment.CenterVertically))
                        if (account.badges.isNotEmpty()) {
                            Row(
                                Modifier.align(Alignment.CenterVertically).clip(RoundedCornerShape(8.dp)).background(dc.bgSecondary).padding(horizontal = 6.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) { for (b in account.badges) AsyncImage(b.iconUrl, b.label, Modifier.size(20.dp)) }
                        }
                    }
                } else {
                    Text("Connecte ton compte pour afficher ton profil", color = dc.text, fontSize = 16.sp)
                }
                vm.accountError?.let { Hint(it, color = dc.danger) }
                Spacer(Modifier.height(12.dp))
                if (account != null) {
                    ProfileButton("Modifier le profil", Icons.Rounded.Edit) {
                        vm.toast("Discord ne laisse pas les applications modifier ton profil : il s'ouvre dans Discord.")
                        vm.openUrl("https://discord.com/users/${account.id}")
                    }
                } else {
                    ProfileButton(if (vm.accountLoading) "Connexion…" else "Se connecter avec Discord", Icons.AutoMirrored.Rounded.Login) { login = true }
                }
            }
            Spacer(Modifier.height(10.dp))
            ProfileTabs(listOf("Principal", "Sauvegardes", "Serveurs"), tab) { tab = it }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (tab) {
                    0 -> AccountMainTab(vm, onBackups = { tab = 1 }, onServers = { tab = 2 }, onLogin = { login = true })
                    1 -> BackupsContent(vm, onBackupLoaded)
                    else -> AccountServersTab(vm, onLogin = { login = true })
                }
            }
        }
        ProfileBar(
            Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 14.dp),
            listOf(
                Triple(Icons.Rounded.Hub, "Intégrations", onConnectBot),
                Triple(Icons.Rounded.Bookmarks, "Sauvegardes") { tab = 1 },
                Triple(Icons.Rounded.SmartToy, "Mon bot", onOpenBot),
                Triple(Icons.Rounded.Settings, "Paramètres", onOpenSettings),
            ),
        )
    }
    if (login) AccountLoginSheet(vm, vm.accountError.takeIf { vm.account == null }, onContinue = { u -> login = false; vm.openUrl(u) }) { login = false }
    DMenu(menu, { menu = false }, title = account?.name) {
        DMenuItem("Actualiser", Icons.Rounded.Refresh, { menu = false; vm.loadAccount() })
        MenuDivider()
        DMenuItem("Se déconnecter", Icons.AutoMirrored.Rounded.Logout, { menu = false; vm.logoutAccount() }, danger = true)
    }
}

@Composable
private fun AccountMainTab(vm: AppViewModel, onBackups: () -> Unit, onServers: () -> Unit, onLogin: () -> Unit) {
    val dc = Dc.c
    val account = vm.account
    if (account == null) {
        Card {
            Text("Ton compte Discord", color = dc.header, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Hint("Connecte-toi avec Discord pour voir ici ton profil : nom, avatar, bannière, badges et serveurs. L'app lit seulement ces informations, elle ne publie rien avec ton compte.")
            Spacer(Modifier.height(10.dp))
            DButton("Se connecter avec Discord", onLogin, icon = Icons.AutoMirrored.Rounded.Login, small = true)
        }
    } else {
        // Nitro card (Discord shows "Orbs" here)
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Abonnement", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Diamond, null, tint = if (account.nitro != null) Color(0xFFFF73FA) else dc.interactive, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(account.nitro ?: "Sans Nitro", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
        }
        MemberSince(account.createdMs)
    }
    RowCard("Sauvegardes", vm.backups.size.takeIf { it > 0 }?.toString(), onBackups)
    if (account != null) RowCard("Serveurs", vm.accountGuilds?.size?.toString(), onServers)
    // Note, only stored on this phone
    Card {
        Text("Note (visible par toi uniquement)", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        var note by remember { mutableStateOf(vm.settings.botNote.orEmpty()) }
        androidx.compose.foundation.text.BasicTextField(
            note, { note = it },
            textStyle = androidx.compose.ui.text.TextStyle(color = dc.text, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(dc.brand),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                .onFocusChanged { if (!it.isFocused && note != vm.settings.botNote.orEmpty()) vm.setBotNote(note) },
            decorationBox = { inner ->
                Box { if (note.isEmpty()) Text("Touche pour ajouter une note", color = dc.muted, fontSize = 15.sp); inner() }
            },
        )
    }
}

@Composable
private fun AccountServersTab(vm: AppViewModel, onLogin: () -> Unit) {
    val dc = Dc.c
    val guilds = vm.accountGuilds
    val botIn = vm.botGuilds.orEmpty().map { it.id }.toSet()
    when {
        vm.account == null -> Card {
            Hint("Connecte-toi avec Discord pour voir tes serveurs.")
            Spacer(Modifier.height(8.dp))
            DButton("Se connecter avec Discord", onLogin, icon = Icons.AutoMirrored.Rounded.Login, small = true)
        }
        guilds == null -> Hint("Chargement des serveurs…")
        guilds.isEmpty() -> Card { Hint("Aucun serveur.") }
        else -> Column(Modifier.clip(CardShape).background(dc.bgSecondary)) {
            guilds.forEachIndexed { i, g ->
                if (i > 0) HorizontalDivider(color = dc.divider, modifier = Modifier.padding(start = 64.dp))
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GuildIcon(g.name, g.iconUrl)
                    Spacer(Modifier.width(12.dp))
                    Text(g.name, color = dc.header, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (g.owner) Icon(Icons.Rounded.WorkspacePremium, "Propriétaire", tint = Color(0xFFF0B232), modifier = Modifier.size(18.dp))
                    if (g.id in botIn) { Spacer(Modifier.width(6.dp)); Badge("BOT") }
                }
            }
        }
    }
}

@Composable
private fun GuildIcon(name: String, url: String?) {
    if (url != null) AsyncImage(url, null, Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)))
    else Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Dc.c.brand), contentAlignment = Alignment.Center) {
        Text(name.take(2), color = Color.White, fontWeight = FontWeight.Bold)
    }
}

/**
 * "Se connecter avec Discord" (OAuth2): the Discord login page opens in
 * the app; the redirect carrying the access token is caught before it
 * loads. Needs the application's id and its redirect URI registered.
 */
@Composable
private fun AccountLoginSheet(vm: AppViewModel, initialError: String?, onContinue: (String) -> Unit, onDismiss: () -> Unit) {
    val dc = Dc.c
    val clipboard = LocalClipboardManager.current
    val redirect = remember { uniffi.discohook_core.accountRedirectUri() }
    var clientId by remember { mutableStateOf(vm.settings.accountClientId ?: vm.botUser?.id.orEmpty()) }
    var error by remember { mutableStateOf(initialError) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.bgPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Se connecter avec Discord", style = MaterialTheme.typography.titleLarge)
            Hint("Discord demande une application pour te connecter : utilise celle de ton bot (ou crée-en une sur le portail développeur).")
            ErrorBox(error)
            Text("1. Application ID", color = dc.header, fontWeight = FontWeight.SemiBold)
            DField(clientId, { clientId = it.filter(Char::isDigit) }, null, placeholder = "123456789012345678", keyboardType = KeyboardType.Number,
                trailing = { PasteButton { clientId = it.filter(Char::isDigit) } })
            Text("2. Ajoute cette adresse dans OAuth2 › Redirects", color = dc.header, fontWeight = FontWeight.SemiBold)
            Row(
                Modifier.fillMaxWidth().clip(app.discoapphooks.ui.theme.Shapes.md).background(dc.input).padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(redirect, color = dc.text, fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.weight(1f))
                IconAction(Icons.Rounded.ContentCopy, "Copier", { clipboard.setText(AnnotatedString(redirect)); vm.toast("Adresse copiée") }, size = 36.dp)
            }
            Hint("Portail développeur Discord › ton application › OAuth2 › Redirects › Add Redirect, puis Save Changes.")
            DButton(
                "Continuer vers Discord", {
                    error = null
                    vm.accountLoginUrl(clientId)?.let(onContinue)
                },
                icon = Icons.AutoMirrored.Rounded.Login, enabled = clientId.length >= 15, loading = vm.busy, modifier = Modifier.fillMaxWidth(),
            )
            Hint("Discord s'ouvre dans ton navigateur ; après « Autoriser », tu reviens automatiquement ici. L'app lit uniquement ton nom, ton avatar, ta bannière, tes badges et la liste de tes serveurs : elle ne voit ni ton mot de passe ni tes messages.")
        }
    }
}

// ── the bot ────────────────────────────────────────────────────────────

/** The bot's view: its profile, online status, activity, modal answers. */
@Composable
private fun BotProfileView(vm: AppViewModel, onBack: () -> Unit, onConnectBot: () -> Unit) {
    val dc = Dc.c
    val user = vm.botUser
    val presence = vm.botPresence
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var presenceEditing by remember { mutableStateOf(false) }
    var stateMenu by remember { mutableStateOf(false) }
    val s = vm.settings
    val online = presence.state == "online"
    val dot = if (online) statusColor(s.botPresenceStatus) else when (presence.state) {
        "connecting" -> Color(0xFFF0B232)
        "error" -> Color(0xFFF23F43)
        else -> Color(0xFF80848E)
    }
    val stateText = when (presence.state) {
        "online" -> statuses.firstOrNull { it.first == s.botPresenceStatus }?.second ?: "En ligne"
        "connecting" -> "Connexion…"
        "error" -> "Erreur"
        else -> "Hors ligne"
    }
    Column(Modifier.fillMaxSize().background(dc.bgPrimary).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        ProfileHeader(
            bannerUrl = user?.bannerUrl,
            bannerColor = user?.accentColor?.let { Color(0xFF000000 or it.toLong()) } ?: dc.brand,
            avatarUrl = user?.avatarUrl,
            dot = if (vm.hasBot) dot else null,
            topStart = { BannerButton(Icons.AutoMirrored.Rounded.ArrowBack, "Retour au profil", onBack) },
            bubble = if (vm.hasBot) ({
                StatusBubble(activityLine(s.botActivityType.toInt(), s.botStatusText), "Définir une activité") { presenceEditing = true }
            }) else null,
        )
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = vm.hasBot) { stateMenu = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(user?.name ?: "Aucun bot", color = dc.header, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (vm.hasBot) Icon(Icons.Rounded.KeyboardArrowDown, "Présence", tint = dc.header, modifier = Modifier.size(26.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (user != null) "${user.username} • $stateText" else "Connecte ton bot pour le mettre en ligne", color = dc.text, fontSize = 16.sp)
                if (user != null) {
                    Spacer(Modifier.width(8.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).background(dc.bgSecondary).padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Verified, null, tint = dc.brand, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("APP", color = dc.header, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            presence.detail?.takeIf { vm.hasBot }?.let { Hint(it, color = if (presence.state == "error") dc.danger else dc.muted) }
            Spacer(Modifier.height(12.dp))
            if (vm.hasBot) ProfileButton("Modifier le profil du bot", Icons.Rounded.Edit) { editing = true }
            else ProfileButton("Connecter un bot", Icons.Rounded.SmartToy, onConnectBot)
        }
        if (vm.hasBot) {
            Spacer(Modifier.height(10.dp))
            ProfileTabs(listOf("Principal", "Activité", "Serveurs"), tab) { tab = it }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (tab) {
                    0 -> BotMainTab(vm, onPresence = { presenceEditing = true }, onServers = { tab = 2 })
                    1 -> BotActivityTab(vm)
                    else -> BotServersTab(vm)
                }
            }
        }
    }
    if (editing) EditBotProfileSheet(vm) { editing = false }
    if (presenceEditing) PresenceSheet(vm) { presenceEditing = false }
    DMenu(stateMenu, { stateMenu = false }, title = "Présence du bot") {
        val on = s.botOnline
        DMenuItem(if (on) "Mettre hors ligne" else "Mettre en ligne", if (on) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Wifi, {
            stateMenu = false; vm.setBotOnline(!on)
        })
        MenuDivider()
        DMenuItem("Statut et activité", Icons.Rounded.Circle, { stateMenu = false; presenceEditing = true })
        MenuDivider()
        DMenuItem("Actualiser le profil", Icons.Rounded.Refresh, { stateMenu = false; vm.refreshBot() })
    }
}

@Composable
private fun BotMainTab(vm: AppViewModel, onPresence: () -> Unit, onServers: () -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    val user = vm.botUser
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("En ligne", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Switch(
                s.botOnline, { vm.setBotOnline(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF23A55A), checkedThumbColor = Color.White, checkedBorderColor = Color(0xFF23A55A)),
            )
        }
        Hint("Connecté à Discord par l'app (même en arrière-plan) : il ouvre les modaux de ses boutons et te transmet les réponses.")
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = dc.divider)
        // status + activity, tap to change
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onPresence).padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(statusColor(s.botPresenceStatus)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(statuses.firstOrNull { it.first == s.botPresenceStatus }?.second ?: "En ligne", color = dc.header, fontWeight = FontWeight.SemiBold)
                Text(activityLine(s.botActivityType.toInt(), s.botStatusText) ?: "Aucune activité", color = dc.muted, fontSize = 13.sp)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = dc.interactive)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Bio", color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Text(user?.bio ?: "Pas encore de bio : ajoute-la avec « Modifier le profil du bot ».", color = if (user?.bio != null) dc.text else dc.muted, fontSize = 16.sp, lineHeight = 22.sp)
    }
    MemberSince(user?.createdMs)
    RowCard("Serveurs", (vm.botGuilds?.size ?: vm.botPresence.guilds.toInt()).takeIf { it > 0 }?.toString(), onServers)
}

@Composable
private fun BotActivityTab(vm: AppViewModel) {
    val dc = Dc.c
    val list = vm.modalSubmissions
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Réponses aux modaux", color = dc.header, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (list.isNotEmpty()) DButton("Effacer", { vm.clearModalSubmissions() }, kind = BtnKind.SECONDARY, small = true)
    }
    if (list.isEmpty()) {
        Card {
            Text("Aucune réponse pour l'instant", color = dc.header, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Hint("Ajoute un modal à un bouton, envoie le message avec ton bot, puis laisse-le en ligne : chaque formulaire rempli sur Discord apparaît ici.")
        }
    }
    for (sub in list) {
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(sub.userAvatar, 32.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(sub.user, color = dc.header, fontWeight = FontWeight.SemiBold)
                    Text("${sub.modalTitle} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(sub.atMs))}", color = dc.muted, fontSize = 12.sp)
                }
            }
            for (f in sub.fields) {
                Spacer(Modifier.height(8.dp))
                Text(f.label, color = dc.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(f.value.ifBlank { "—" }, color = dc.text, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun BotServersTab(vm: AppViewModel) {
    val dc = Dc.c
    val guilds = vm.botGuilds
    when {
        guilds == null -> Hint("Chargement des serveurs…")
        guilds.isEmpty() -> Card { Hint("Ton bot n'est membre d'aucun serveur : invite-le depuis le portail développeur Discord.") }
        else -> Column(Modifier.clip(CardShape).background(dc.bgSecondary)) {
            guilds.forEachIndexed { i, g ->
                if (i > 0) HorizontalDivider(color = dc.divider, modifier = Modifier.padding(start = 64.dp))
                Row(Modifier.fillMaxWidth().clickable { vm.selectBotGuild(g.id) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GuildIcon(g.name, g.iconUrl)
                    Spacer(Modifier.width(12.dp))
                    Text(g.name, color = dc.header, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (g.id == vm.settings.botGuildId) Icon(Icons.Rounded.Check, "Serveur d'envoi", tint = dc.brand)
                }
            }
        }
    }
}

/** Online status (dot) and activity of the bot, as in Discord's status picker. */
@Composable
private fun PresenceSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val dc = Dc.c
    val s = vm.settings
    var status by remember { mutableStateOf(s.botPresenceStatus) }
    var type by remember { mutableIntStateOf(s.botActivityType.toInt()) }
    var text by remember { mutableStateOf(s.botStatusText.orEmpty()) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.bgSecondaryAlt,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Statut et activité", style = MaterialTheme.typography.titleLarge)
            FieldLabel("Statut en ligne")
            Column(Modifier.clip(CardShape).background(dc.bgSecondary)) {
                statuses.forEachIndexed { i, (id, label) ->
                    if (i > 0) HorizontalDivider(color = dc.divider, modifier = Modifier.padding(start = 48.dp))
                    Row(Modifier.fillMaxWidth().clickable { status = id }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(statusColor(id)))
                        Spacer(Modifier.width(18.dp))
                        Text(label, color = dc.header, fontWeight = FontWeight.Medium, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (status == id) Icon(Icons.Rounded.Check, null, tint = dc.brand)
                    }
                }
            }
            FieldLabel("Activité")
            Segmented(activityTypes, type, { type = it })
            DField(
                text, { text = it.take(128) }, null,
                placeholder = when (type) { 0 -> "Minecraft"; 2 -> "Spotify"; 3 -> "les nouveaux membres"; 5 -> "un tournoi"; else -> "Prêt à t'aider !" },
                maxLength = 128,
            )
            activityLine(type, text)?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(statusColor(status)))
                    Spacer(Modifier.width(8.dp))
                    Text(it, color = dc.text, fontStyle = FontStyle.Italic)
                }
            }
            Hint(if (vm.settings.botOnline) "Appliqué tout de suite sur Discord." else "Appliqué dès que ton bot sera en ligne.")
            DButton("Enregistrer", { vm.setBotPresence(status, type, text); onDismiss() }, icon = Icons.Rounded.Check, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** "Modifier le profil" of the bot: banner, avatar, name and bio, on Discord. */
@Composable
private fun EditBotProfileSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val dc = Dc.c
    val user = vm.botUser
    var name by remember { mutableStateOf(user?.username.orEmpty()) }
    var bio by remember { mutableStateOf(user?.bio.orEmpty()) }
    var avatar by remember { mutableStateOf<android.net.Uri?>(null) }
    var banner by remember { mutableStateOf<android.net.Uri?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) avatar = it }
    val pickBanner = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) banner = it }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.bgPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Modifier le profil du bot", style = MaterialTheme.typography.titleLarge)
            ErrorBox(error)
            Box(Modifier.fillMaxWidth().height(150.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(12.dp))
                        .background(user?.accentColor?.let { Color(0xFF000000 or it.toLong()) } ?: dc.brand)
                        .clickable { pickBanner.launch("image/*") },
                ) {
                    val model: Any? = banner ?: user?.bannerUrl
                    if (model != null) AsyncImage(model, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    EditChip(Modifier.align(Alignment.TopEnd).padding(8.dp))
                }
                Box(Modifier.align(Alignment.BottomStart).padding(start = 12.dp).clickable { pickAvatar.launch("image/*") }) {
                    Box(Modifier.size(84.dp).clip(CircleShape).background(dc.bgPrimary), contentAlignment = Alignment.Center) {
                        if (avatar != null) AsyncImage(avatar, null, contentScale = ContentScale.Crop, modifier = Modifier.size(74.dp).clip(CircleShape))
                        else Avatar(user?.avatarUrl, 74.dp)
                    }
                    EditChip(Modifier.align(Alignment.BottomEnd))
                }
            }
            DField(name, { name = it }, "Nom d'utilisateur", maxLength = 32)
            Hint("Discord limite le changement de nom d'un bot (environ 2 fois par heure).")
            DField(bio, { bio = it }, "Bio", singleLine = false, minLines = 3, maxLength = 400, placeholder = "Présente ton bot")
            DButton(
                "Enregistrer", {
                    error = null
                    vm.updateBotProfile(
                        name.trim().takeIf { it.isNotEmpty() && it != user?.username },
                        avatar, banner,
                        bio.takeIf { it != user?.bio.orEmpty() },
                        { error = it },
                    ) { onDismiss() }
                },
                icon = Icons.Rounded.Check, loading = vm.busy, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun EditChip(modifier: Modifier, size: Dp = 28.dp) {
    Box(modifier.size(size).clip(CircleShape).background(Dc.c.brand), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Edit, null, tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}
