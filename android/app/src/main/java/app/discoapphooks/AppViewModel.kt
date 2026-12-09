package app.discoapphooks

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import uniffi.discohook_core.BackupInfo
import uniffi.discohook_core.BackupMeta
import uniffi.discohook_core.HistoryEntry
import uniffi.discohook_core.SaveKind
import uniffi.discohook_core.BotUser
import uniffi.discohook_core.GuildData
import uniffi.discohook_core.UpdateInfo
import uniffi.discohook_core.UploadCheck
import uniffi.discohook_core.changelog
import uniffi.discohook_core.checkForUpdate
import uniffi.discohook_core.latestReleaseTag
import uniffi.discohook_core.checkUpload
import uniffi.discohook_core.downloadUpdate
import uniffi.discohook_core.CoreException
import uniffi.discohook_core.Engine
import uniffi.discohook_core.Issue
import uniffi.discohook_core.Settings
import uniffi.discohook_core.Severity
import uniffi.discohook_core.Snapshot
import uniffi.discohook_core.ThemePalette
import uniffi.discohook_core.WebhookTarget
import uniffi.discohook_core.limits
import java.io.File

enum class SendStatus { PENDING, RUNNING, OK, ERROR }

data class SendRow(
    val messageIndex: Int,
    val targetKey: String,
    val targetName: String,
    val status: SendStatus = SendStatus.PENDING,
    val detail: String? = null,
    val link: String? = null,
    val edited: Boolean = false,
    /** Thread created on the message (or why not) */
    val note: String? = null,
)

/**
 * Thin bridge between Compose and the Rust [Engine]: every edit is a
 * synchronous call returning a new snapshot (microseconds), every network
 * call runs on [Dispatchers.IO].
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    val engine: Engine = (app as DiscoApp).engine
    val limits = limits()

    var snapshot by mutableStateOf(engine.snapshot()); private set
    var doc: JsonObject by mutableStateOf(EmptyObj); private set
    var issues: Map<String, List<Issue>> by mutableStateOf(emptyMap()); private set
    var targets by mutableStateOf(engine.targets()); private set
    var settings by mutableStateOf(engine.settings()); private set
    var palettes by mutableStateOf(engine.palettes()); private set
    var backups by mutableStateOf(listOf<BackupInfo>()); private set
    var busy by mutableStateOf(false); private set
    var sendRows by mutableStateOf(listOf<SendRow>()); private set
    var sending by mutableStateOf(false); private set

    /** Text received from a share intent / deep link, waiting for confirmation. */
    var pendingImport by mutableStateOf<String?>(null)

    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private var flushJob: Job? = null

    /**
     * Errors and warnings show at two moments only: when the app starts (those
     * of the reopened draft) and when the user goes to send. In between, new
     * ones stay hidden; a fixed one goes away, and if it comes back it waits
     * for the next of those moments. Keys: path with element keys instead of
     * indexes (survive moves) + severity. (Declared before the init below.)
     */
    private val revealed = mutableSetOf<String>()

    /** Issues shown in the editor (the revealed ones). */
    var shownIssues: List<Issue> by mutableStateOf(emptyList()); private set

    init {
        applySnapshot(snapshot, schedule = false)
        revealIssues() // the app (re)starts: the draft's errors show
    }

    val messages: List<JsonObject> get() = doc.arr("messages")
    val errorCount: Int get() = shownIssues.count { it.severity == Severity.ERROR }
    val warningCount: Int get() = shownIssues.count { it.severity == Severity.WARNING }

    fun toast(msg: String) {
        toasts.tryEmit(msg)
    }

    private fun applySnapshot(s: Snapshot, schedule: Boolean = true) {
        snapshot = s
        doc = runCatching { Lenient.parseToJsonElement(s.docJson).jsonObject }.getOrDefault(EmptyObj)
        refilterIssues()
        if (schedule) scheduleFlush()
    }

    /** "/messages/1/data/embeds/0/title" → "/#msgKey/data/embeds/#embedKey/title": stable through moves. */
    private fun stableKey(issue: Issue): String {
        var cur: kotlinx.serialization.json.JsonElement? = doc
        val out = StringBuilder()
        for (seg in issue.path.split('/').drop(1)) {
            val node = cur
            cur = when (node) {
                is JsonObject -> node[seg]
                is kotlinx.serialization.json.JsonArray -> seg.toIntOrNull()?.let { node.getOrNull(it) }
                else -> null
            }
            val k = (cur as? JsonObject)?.let { it.str("_key") ?: it.str("_id") }
            out.append('/').append(if (node is kotlinx.serialization.json.JsonArray && k != null) "#$k" else seg)
        }
        return "$out|${issue.severity}"
    }

    /** Shows every current error and warning (app start, going to send). */
    fun revealIssues() {
        revealed += snapshot.issues.map(::stableKey)
        refilterIssues()
    }

    private fun refilterIssues() {
        val keyed = snapshot.issues.associateWith(::stableKey)
        revealed.retainAll(keyed.values.toSet()) // fixed: forgotten
        shownIssues = snapshot.issues.filter { keyed[it] in revealed }
        issues = shownIssues.groupBy { it.path }
    }

    private fun scheduleFlush() {
        flushJob?.cancel()
        flushJob = viewModelScope.launch {
            delay(1200)
            withContext(Dispatchers.IO) { runCatching { engine.flush() } }
        }
    }

    fun flushNow() {
        runCatching { engine.flush() }
    }

    /** Runs a document edit; errors become a toast. */
    fun edit(block: Engine.() -> Snapshot): Boolean = try {
        applySnapshot(engine.block())
        true
    } catch (e: Exception) { // CoreException, or an internal error of the core: a message, never a crash
        toast(e.message ?: "Erreur")
        false
    }

    /** Like [edit] but returns the error message instead of toasting (for dialogs). */
    fun tryEdit(block: Engine.() -> Snapshot): String? = try {
        applySnapshot(engine.block())
        null
    } catch (e: Exception) { // CoreException, or an internal error of the core: a message, never a crash
        e.message ?: "Erreur"
    }

    fun setText(path: String, text: String) = edit { setText(path, text) }
    /** Webhook profile (`username` / `avatar_url`) of every message at once. */
    fun setProfile(key: String, text: String) = edit { setProfileAll(key, text) }
    fun setJson(path: String, json: String) = edit { setJson(path, json) }
    fun setBool(path: String, b: Boolean) = setJson(path, b.toString())
    fun setNumber(path: String, n: Long?) = if (n == null) remove(path) else setJson(path, n.toString())
    fun setObject(path: String, o: JsonObject) = setJson(path, o.toString())
    fun remove(path: String) = edit { remove(path) }
    fun insertTemplate(arrayPath: String, kind: String, index: Long = -1): Boolean = edit { insertTemplate(arrayPath, index, kind) }

    /** Replaces the value at [path] with a blank template (e.g. a section's accessory). */
    fun setTemplate(path: String, kind: String) {
        setJson(path, uniffi.discohook_core.templateJson(kind))
    }
    /** Sets a blank JSON value at [path]. */
    fun setTemplateJson(path: String, json: String) {
        setJson(path, json)
    }
    fun insertJson(arrayPath: String, json: String, index: Long = -1) = edit { insertJson(arrayPath, index, json) }
    fun move(arrayPath: String, from: Int, to: Int) = edit { moveItem(arrayPath, from.toUInt(), to.toUInt()) }
    fun duplicate(itemPath: String) = edit { duplicate(itemPath) }
    fun relocate(from: String, toArray: String, index: Long = -1) = edit { relocate(from, toArray, index) }
    fun wrapInContainer(path: String) = edit { wrapInContainer(path) }
    fun addMessage(v2: Boolean) {
        edit { addMessage(v2) }
    }
    fun convertToV2(i: Int) = edit { convertToComponents(i.toUInt()) }
    fun setFlag(i: Int, flag: Long, on: Boolean) = edit { setFlag(i.toUInt(), flag.toULong(), on) }
    fun undo() = edit { undo() }
    fun redo() = edit { redo() }
    fun reset() = edit { reset() }
    fun loadExample() = edit { loadExample() }
    fun importText(text: String) = edit { importText(text) }
    fun appendText(text: String) = edit { appendText(text) }
    fun replaceMessageJson(i: Int, json: String) = edit { replaceMessageJson(i.toUInt(), json) }
    fun messageJson(i: Int): String = runCatching { engine.messageJson(i.toUInt()) }.getOrDefault("{}")
    fun elementJson(path: String): String = runCatching { engine.elementJson(path) }.getOrDefault("{}")
    fun exportJson(pretty: Boolean = true): String = engine.exportJson(pretty)
    fun shareUrl(): String = engine.shareUrl()

    /** Network. Short Discohook link valid [ttlSeconds] (5 min – 4 weeks). */
    fun createShareLink(ttlSeconds: Long, onError: (String) -> Unit, onDone: (uniffi.discohook_core.ShortLink) -> Unit) =
        io(onDone, onError) { engine.createShareLink(ttlSeconds.toULong()) }

    /** Network. Replaces the document with a short Discohook link's messages. */
    fun importShareLink(link: String, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ s: Snapshot -> applySnapshot(s); onDone() }, onError) { engine.importShareLink(link.trim()) }

    /** The document as a .json file in the cache, ready to send to another app. */
    fun exportJsonFile(): java.io.File {
        val dir = java.io.File(getApplication<Application>().cacheDir, "share").apply { mkdirs() }
        return java.io.File(dir, "dishooks.json").apply { writeText(exportJson()) }
    }

    fun issuesUnder(prefix: String): List<Issue> =
        shownIssues.filter { it.path == prefix || it.path.startsWith("$prefix/") }

    /** JSON a bot sends to open the modal of a button. */
    fun modalResponseJson(buttonPath: String): String = runCatching { engine.modalResponseJson(buttonPath) }.getOrDefault("{}")

    /** Server whose emojis the picker shows: the webhook's (read with the bot), else the bot's. */
    val emojiGuild: GuildData? get() = guild ?: botGuild

    /** Custom emojis already present in the messages (`<:name:id>` or emoji objects). */
    fun documentEmojis(): List<uniffi.discohook_core.GuildEmoji> {
        val out = LinkedHashMap<String, uniffi.discohook_core.GuildEmoji>()
        val re = Regex("<(a)?:(\\w{2,32}):(\\d{15,21})>")
        fun walk(e: kotlinx.serialization.json.JsonElement, key: String?) {
            when (e) {
                is JsonObject -> {
                    if (key == "emoji") e.str("id")?.let { id -> out[id] = uniffi.discohook_core.GuildEmoji(id, e.str("name") ?: "emoji", e.bool("animated") == true) }
                    for ((k, v) in e) walk(v, k)
                }
                is kotlinx.serialization.json.JsonArray -> e.forEach { walk(it, key) }
                is kotlinx.serialization.json.JsonPrimitive -> if (e.isString) re.findAll(e.content).forEach { m ->
                    out[m.groupValues[3]] = uniffi.discohook_core.GuildEmoji(m.groupValues[3], m.groupValues[2], m.groupValues[1].isNotEmpty())
                }
                else -> {}
            }
        }
        walk(doc, null)
        return out.values.toList()
    }

    /** Name and avatar Discord will show: the enabled webhook, else the bot. */
    data class Profile(val name: String, val avatarUrl: String?)
    val previewProfile: Profile
        get() {
            targets.firstOrNull { it.enabled }?.let { return Profile(it.name, it.avatarUrl) }
            botUser?.takeIf { hasBot }?.let { return Profile(it.name, it.avatarUrl.replace("size=64", "size=128")) }
            targets.firstOrNull()?.let { return Profile(it.name, it.avatarUrl) }
            // no webhook yet: Discord's default profile, as a webhook without avatar shows
            return Profile("Wumpus", "https://cdn.discordapp.com/embed/avatars/0.png")
        }

    // ── network helpers ─────────────────────────────────────────────────

    /** Runs [block] on IO. Errors go to [onError] (e.g. shown inside a dialog) or a toast. */
    private fun <T> io(done: (T) -> Unit = {}, onError: ((String) -> Unit)? = null, block: () -> T) {
        viewModelScope.launch {
            busy = true
            try {
                val r = withContext(Dispatchers.IO) { block() }
                done(r)
            } catch (e: Exception) {
                val msg = e.message ?: e.toString()
                if (onError != null) onError(msg) else toast(msg)
            } finally {
                busy = false
            }
        }
    }

    private fun refreshTargets() {
        targets = engine.targets()
        applySnapshot(engine.snapshot(), schedule = false) // app-owned status changes warnings
        loadGuild()
    }

    fun addTarget(url: String, onDone: (WebhookTarget) -> Unit, onError: (String) -> Unit) = io({ t: WebhookTarget ->
        refreshTargets(); onDone(t)
    }, onError) { engine.addTarget(url.trim()) }

    /**
     * Re-reads every webhook's name / avatar / channel from Discord, so a
     * profile changed on Discord shows up here too. Silent: failures (no
     * network, deleted webhook) keep the stored profile.
     */
    private fun refreshAllTargets() {
        val keys = targets.map { it.key }
        if (keys.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { keys.forEach { k -> runCatching { engine.refreshTarget(k) } } }
            refreshTargets()
        }
    }

    fun refreshTarget(key: String) = io({ _: WebhookTarget -> refreshTargets() }) { engine.refreshTarget(key) }

    fun removeTarget(key: String) {
        runCatching { engine.removeTarget(key) }
        refreshTargets()
    }

    fun setTargetEnabled(key: String, enabled: Boolean) {
        runCatching { engine.setTargetEnabled(key, enabled) }
        refreshTargets()
    }

    fun modifyTarget(key: String, name: String?, avatar: Uri?, onError: (String) -> Unit, onDone: () -> Unit) {
        val ctx = getApplication<Application>()
        io({ _: WebhookTarget -> refreshTargets(); toast("Webhook mis à jour"); onDone() }, onError) {
            var path: String? = null
            var mime: String? = null
            if (avatar != null) {
                mime = ctx.contentResolver.getType(avatar) ?: "image/png"
                val f = File(ctx.cacheDir, "avatar-upload")
                (ctx.contentResolver.openInputStream(avatar) ?: error("Impossible de lire ce fichier")).use { input -> f.outputStream().use { input.copyTo(it) } }
                path = f.absolutePath
            }
            engine.modifyTarget(key, name, path, mime)
        }
    }

    fun restoreMessage(i: Int, targetKey: String, link: String, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ s: Snapshot -> applySnapshot(s); toast("Message chargé : « Envoyer » le modifiera"); onDone() }, onError) {
            engine.restoreMessage(i.toUInt(), targetKey, link.trim())
        }

    /** Key standing for "the bot" in the restore dialog. */
    val BOT_KEY = "bot"

    fun restoreMessageViaBot(i: Int, link: String, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ s: Snapshot -> applySnapshot(s); toast("Message du bot chargé : « Envoyer avec le bot » le modifiera"); onDone() }, onError) {
            engine.restoreMessageViaBot(i.toUInt(), link.trim())
        }

    fun deleteRemoteViaBot(link: String, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ _: Unit -> toast("Message supprimé sur Discord"); onDone() }, onError) { engine.deleteRemoteMessageViaBot(link.trim()) }

    fun deleteRemote(targetKey: String, link: String, threadId: String?, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ _: Unit -> toast("Message supprimé sur Discord"); onDone() }, onError) {
            engine.deleteRemoteMessage(targetKey, link.trim(), threadId)
        }

    /** Sends messages in order through each target (sequential: keeps order). */
    /** A channel the bot sends to (through its own webhook there). */
    data class BotDestination(val guildId: String, val channelId: String, val label: String)

    fun send(messageIndexes: List<Int>, targetKeys: List<String>, bot: BotDestination? = null) {
        if (sending) return
        val names = targets.associate { it.key to it.name }
        sendRows = targetKeys.flatMap { k -> messageIndexes.map { SendRow(it, k, names[k] ?: k) } } +
            (bot?.let { b -> messageIndexes.map { SendRow(it, "bot:${b.guildId}:${b.channelId}", b.label) } } ?: emptyList())
        viewModelScope.launch {
            sending = true
            for (idx in sendRows.indices) {
                val row = sendRows[idx]
                update(idx) { it.copy(status = SendStatus.RUNNING) }
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (row.targetKey.startsWith("bot:")) {
                            val (_, gid, cid) = row.targetKey.split(":")
                            engine.sendMessageViaBot(row.messageIndex.toUInt(), gid, cid)
                        } else engine.sendMessage(row.messageIndex.toUInt(), row.targetKey)
                    }
                }
                result.fold(
                    onSuccess = { o -> update(idx) { it.copy(status = SendStatus.OK, link = o.link, edited = o.edited, note = o.note) } },
                    onFailure = { e -> update(idx) { it.copy(status = SendStatus.ERROR, detail = e.message ?: e.toString()) } },
                )
            }
            // history: what was sent, and where
            val sentTo = sendRows.filter { it.status == SendStatus.OK }.map { it.targetName }.distinct()
            if (sentTo.isNotEmpty()) {
                withContext(Dispatchers.IO) { engine.recordSent("Envoyé à " + sentTo.joinToString(", ")) }
                refreshHistory()
            }
            sending = false
        }
    }

    private fun update(i: Int, f: (SendRow) -> SendRow) {
        sendRows = sendRows.toMutableList().also { it[i] = f(it[i]) }
    }

    fun clearSendRows() {
        if (!sending) sendRows = emptyList()
    }

    /** Links a message to an already-sent one so the next send edits it. */
    fun linkMessage(i: Int, link: String) = setText("/messages/$i/reference", link)

    // ── files ───────────────────────────────────────────────────────────

    data class ImportedFile(val path: String, val name: String, val mime: String, val size: Long)

    /** Copies a picked file into the app's storage (keeps working after the picker's grant expires). */
    suspend fun copyIntoApp(uri: Uri): ImportedFile = withContext(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        val cr = ctx.contentResolver
        var name = "fichier"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        name = name.replace(Regex("[^\\w.\\-]+"), "_").take(100).ifBlank { "fichier" }
        // "." and ".." name folders, not files
        if (name.all { it == '.' }) name = "fichier"
        val mime = cr.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val dir = File(ctx.filesDir, "attachments/${System.nanoTime()}").apply { mkdirs() }
        val dest = File(dir, name)
        (cr.openInputStream(uri) ?: error("Impossible de lire ce fichier")).use { input -> dest.outputStream().use { input.copyTo(it) } }
        ImportedFile(dest.absolutePath, name, mime, dest.length()) // real size, measured on disk
    }

    fun uploadCheck(size: Long, filesInMessage: Int): UploadCheck =
        checkUpload(size.toULong(), guild?.premiumTier ?: 0u, filesInMessage.toUInt())

    /** Attaches the file and places it where the user was writing ([anchor] = JSON pointer of the field). */
    fun attachFile(messageIndex: Int, f: ImportedFile, anchor: String?) =
        edit { addFileAt(messageIndex.toUInt(), f.path, f.name, f.mime, f.size.toULong(), anchor) }

    /**
     * Imports picked images / files into message [messageIndex] and uses
     * them at [target] (embed image → gallery for several, thumbnail, icon,
     * media gallery list, file component). One undo step.
     */
    /**
     * Files imported in the sheet of a media slot, put at [target] (embed
     * image → gallery for several, thumbnail, icon, gallery list, file
     * component). One undo step; what doesn't fit is dropped.
     */
    fun attachMediaFiles(messageIndex: Int, picked: List<ImportedFile>, target: String) {
        if (picked.isEmpty()) return
        val before = messages.getOrNull(messageIndex)?.child("data")?.arr("_files")?.size ?: 0
        val ok = edit {
            attachMedia(
                messageIndex.toUInt(),
                picked.map { uniffi.discohook_core.MediaFile(it.path, it.name, it.mime, it.size.toULong()) },
                target,
            )
        }
        val used = if (ok) (messages.getOrNull(messageIndex)?.child("data")?.arr("_files")?.size ?: 0) - before else 0
        // copies that didn't fit (gallery full, 10 files max…)
        picked.drop(used.coerceAtLeast(0)).forEach { File(it.path).parentFile?.deleteRecursively() }
        if (ok && used < picked.size) toast("$used sur ${picked.size} ajouté(s) : plus de place ici")
    }

    /** A file already in the message, used in a media slot. */
    fun useAttachment(target: String, filename: String) {
        val url = "attachment://$filename"
        if (target.endsWith("/items")) insertJson(target, """{"media":{"url":${quote(url)}}}""") else setText(target, url)
    }

    fun reorder(arrayPath: String, keys: List<String>) = edit { reorder(arrayPath, keys) }

    // ── colours ─────────────────────────────────────────────────────────

    fun pushRecentColor(argb: Long) {
        runCatching { settings = engine.pushRecentColor((argb and 0xFFFFFFFFL).toUInt()) }
    }

    fun toggleFavoriteColor(argb: Long) {
        runCatching { settings = engine.toggleFavoriteColor((argb and 0xFFFFFFFFL).toUInt()) }
    }

    // ── optional bot ────────────────────────────────────────────────────

    var hasBot by mutableStateOf(engine.hasBot()); private set
    var botUser by mutableStateOf<BotUser?>(null); private set
    /** Server of the first selected webhook, when a bot is connected. */
    var guild by mutableStateOf<GuildData?>(null); private set
    var guildError by mutableStateOf<String?>(null); private set
    var guildLoading by mutableStateOf(false); private set

    fun connectBot(token: String, onError: (String) -> Unit, onDone: () -> Unit) = io({ u: BotUser ->
        hasBot = true; botUser = u; toast("Bot « ${u.name} » connecté"); loadGuild(); loadBotGuilds()
        // Adding a bot puts it online right away
        setBotOnline(true)
        onDone()
    }, onError) { engine.connectBot(token) }

    fun disconnectBot() {
        runCatching { engine.disconnectBot() }
        BotPresenceService.stop(getApplication())
        refreshPresence()
        hasBot = false; botUser = null; guild = null; guildError = null
        botGuilds = null; botGuild = null; botGuildError = null
    }

    // ── bot online (Discord Gateway) ────────────────────────────────────

    var botPresence by mutableStateOf(uniffi.discohook_core.BotPresence("offline", null, 0u)); private set
    var modalSubmissions by mutableStateOf(listOf<uniffi.discohook_core.ModalSubmission>()); private set

    /** Online = connected to the Gateway, kept alive in the background by a service. */
    fun setBotOnline(on: Boolean) {
        if (settings.botOnline != on) updateSettings { it.copy(botOnline = on) }
        applyBotOnline()
    }

    private fun applyBotOnline() {
        val ctx = getApplication<Application>()
        if (hasBot && settings.botOnline) {
            runCatching { engine.botGoOnline() }.onFailure { toast(it.message ?: "Connexion impossible") }
            runCatching { BotPresenceService.start(ctx) }
        } else {
            engine.botGoOffline()
            BotPresenceService.stop(ctx)
        }
        refreshPresence()
    }

    fun refreshPresence() {
        botPresence = engine.botPresence()
        modalSubmissions = engine.modalSubmissions()
    }

    fun clearModalSubmissions() {
        engine.clearModalSubmissions(); refreshPresence()
    }

    /** Status dot ("online", "idle", "dnd", "invisible") and activity of the bot. */
    fun setBotPresence(status: String, activityType: Int, text: String?) {
        runCatching { settings = engine.setBotPresence(status, activityType.toUInt(), text) }.onFailure { toast(it.message ?: "Erreur") }
    }

    // ── the user's Discord account (OAuth2) ─────────────────────────────

    var account by mutableStateOf<uniffi.discohook_core.DiscordAccount?>(null); private set
    /** Ask the main screen to show "Vous" (after the Discord login). */
    var openProfile by mutableStateOf(false)
    var accountGuilds by mutableStateOf<List<uniffi.discohook_core.AccountGuild>?>(null); private set
    var accountLoading by mutableStateOf(false); private set
    var accountError by mutableStateOf<String?>(null); private set

    fun loadAccount() {
        if (!engine.hasAccount()) { account = null; accountGuilds = null; return }
        viewModelScope.launch {
            accountLoading = true
            val a = withContext(Dispatchers.IO) { runCatching { engine.account() } }
            val g = withContext(Dispatchers.IO) { runCatching { engine.accountGuilds() } }
            accountLoading = false
            a.onSuccess { account = it?.let(::withBoost); accountError = null }.onFailure { accountError = it.message }
            g.onSuccess { accountGuilds = it }
            // Server Booster badge: one request per server, in the background
            val ids = g.getOrNull()?.map { it.id } ?: return@launch
            val badge = withContext(Dispatchers.IO) { runCatching { engine.accountBoostBadge(ids) }.getOrNull() } ?: return@launch
            boostBadge = badge
            account?.let { account = withBoost(it) }
        }
    }

    /** Last known "Server Booster" badge (not part of /users/@me). */
    private var boostBadge: uniffi.discohook_core.AccountBadge? = null

    private fun withBoost(a: uniffi.discohook_core.DiscordAccount): uniffi.discohook_core.DiscordAccount {
        val b = boostBadge ?: return a
        return a.copy(badges = a.badges.filter { it.id != b.id } + b)
    }

    /** Discord's login page for the given application, or null (error toasted). */
    fun accountLoginUrl(clientId: String): String? =
        runCatching { engine.accountLoginUrl(clientId).also { settings = engine.settings() } }
            .onFailure { toast(it.message ?: "Erreur") }.getOrNull()

    fun completeAccountLogin(redirect: String, onError: (String) -> Unit, onDone: () -> Unit) =
        io({ a: uniffi.discohook_core.DiscordAccount -> account = a; accountError = null; toast("Connecté en tant que ${a.name}"); loadAccount(); onDone() }, { e -> accountError = e; onError(e) }) {
            engine.accountCompleteLogin(redirect)
        }

    fun logoutAccount() {
        runCatching { engine.accountLogout() }
        account = null; accountGuilds = null; boostBadge = null
    }

    fun setBotNote(text: String) = updateSettings { it.copy(botNote = text.ifBlank { null }) }

    /** Edits the bot's name, avatar, banner and bio on Discord. */
    fun updateBotProfile(name: String?, avatar: Uri?, banner: Uri?, bio: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        val ctx = getApplication<Application>()
        fun copy(uri: Uri?, file: String): Pair<String?, String?> {
            if (uri == null) return null to null
            val f = File(ctx.cacheDir, file)
            (ctx.contentResolver.openInputStream(uri) ?: error("Impossible de lire ce fichier")).use { input -> f.outputStream().use { input.copyTo(it) } }
            return f.absolutePath to (ctx.contentResolver.getType(uri) ?: "image/png")
        }
        io({ u: BotUser -> botUser = u; toast("Profil du bot mis à jour"); onDone() }, onError) {
            val (ap, am) = copy(avatar, "bot-avatar")
            val (bp, bm) = copy(banner, "bot-banner")
            engine.updateBotProfile(name, ap, am, bp, bm, bio)
        }
    }

    /** Servers the bot is in (send sheet). */
    var botGuilds by mutableStateOf<List<uniffi.discohook_core.BotGuild>?>(null); private set
    var botGuildsError by mutableStateOf<String?>(null); private set

    fun loadBotGuilds() {
        if (!hasBot) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { engine.botGuilds() } }
                .onSuccess { list ->
                    botGuilds = list; botGuildsError = null
                    // Keep the chosen server if the bot is still in it, else the first one.
                    val keep = settings.botGuildId?.takeIf { id -> list.any { it.id == id } }
                    val pick = keep ?: guildIdOfTargets()?.takeIf { id -> list.any { it.id == id } } ?: list.firstOrNull()?.id
                    if (pick != settings.botGuildId) updateSettings { it.copy(botGuildId = pick, botChannelId = null) }
                    loadBotGuild()
                }
                .onFailure { botGuildsError = it.message }
        }
    }

    /** Server where "send with the bot" posts, with its channels. */
    var botGuild by mutableStateOf<GuildData?>(null); private set

    /**
     * Forum / media channel the messages go to, if any (the bot's channel,
     * or an enabled webhook's channel): its post title and tags apply.
     * Null when no destination is a forum, or channels are unknown.
     */
    /** True when every destination's channel is known (bot channel, webhooks' channels). */
    val destinationKnown: Boolean
        get() {
            // every destination resolved to a channel the app has the details of
            val checks = buildList {
                if (hasBot && settings.botChannelId != null) add(botGuild?.channels?.any { it.id == settings.botChannelId } == true)
                for (t in targets.filter { it.enabled }) add(t.channelId != null && guild?.channels?.any { it.id == t.channelId } == true)
            }
            return checks.isNotEmpty() && checks.all { it }
        }

    val forumDestination: uniffi.discohook_core.GuildChannel?
        get() {
            val botCh = settings.botChannelId?.let { id -> botGuild?.channels?.firstOrNull { it.id == id } }
            val hookChs = targets.filter { it.enabled }.mapNotNull { t -> t.channelId?.let { id -> guild?.channels?.firstOrNull { it.id == id } } }
            return (listOfNotNull(botCh) + hookChs).firstOrNull { it.kind == 15u || it.kind == 16u }
        }
    var botGuildLoading by mutableStateOf(false); private set
    var botGuildError by mutableStateOf<String?>(null); private set

    private fun loadBotGuild(refresh: Boolean = false) {
        val id = settings.botGuildId ?: run { botGuild = null; return }
        viewModelScope.launch {
            botGuildLoading = true
            val r = withContext(Dispatchers.IO) { runCatching { engine.guildData(id, refresh) } }
            botGuildLoading = false
            r.onSuccess { g ->
                botGuild = g; botGuildError = null
                // Forget a channel that no longer exists.
                if (settings.botChannelId != null && g.channels.none { it.id == settings.botChannelId }) {
                    updateSettings { it.copy(botChannelId = null) }
                }
            }.onFailure { botGuild = null; botGuildError = it.message }
        }
    }

    fun selectBotGuild(id: String) {
        if (id == settings.botGuildId) return
        updateSettings { it.copy(botGuildId = id, botChannelId = null) }
        botGuild = null
        loadBotGuild()
    }

    fun selectBotChannel(id: String) = updateSettings { it.copy(botChannelId = id) }

    /** The chosen bot channel, ready to send to (null when not set). */
    val botDestination: BotDestination?
        get() {
            val g = botGuild ?: return null
            val c = g.channels.firstOrNull { it.id == settings.botChannelId } ?: return null
            return BotDestination(g.id, c.id, "#${c.name} (bot)")
        }

    /** Reloads the bot's profile, its servers and the channels (bot or server changed). */
    fun refreshBot() {
        if (!hasBot) return
        refreshBotUser()
        loadBotGuilds()
        loadBotGuild(refresh = true)
        loadGuild(refresh = true)
    }

    private fun refreshBotUser() {
        if (!hasBot) return
        viewModelScope.launch {
            botUser = withContext(Dispatchers.IO) { runCatching { engine.botUser() }.getOrNull() }
        }
    }

    fun guildIdOfTargets(): String? =
        (targets.firstOrNull { it.enabled } ?: targets.firstOrNull())?.guildId

    fun loadGuild(refresh: Boolean = false) {
        val gid = guildIdOfTargets()
        if (!hasBot || gid == null) { guild = null; guildError = null; return }
        if (!refresh && guild?.id == gid) return
        viewModelScope.launch {
            guildLoading = true
            val r = withContext(Dispatchers.IO) { runCatching { engine.guildData(gid, refresh) } }
            guildLoading = false
            r.onSuccess { guild = it; guildError = null }.onFailure { guild = null; guildError = it.message }
        }
    }

    /** Server data for any webhook (EditTarget dialog). */
    suspend fun guildFor(guildId: String): Result<GuildData> =
        withContext(Dispatchers.IO) { runCatching { engine.guildData(guildId, false) } }

    fun moveTarget(key: String, channelId: String, onError: (String) -> Unit, onDone: () -> Unit) = io({ t: WebhookTarget ->
        refreshTargets(); toast("Webhook déplacé vers #${guild?.channels?.firstOrNull { it.id == channelId }?.name ?: channelId}"); onDone()
    }, onError) { engine.moveTarget(key, channelId) }

    // ── app updates ─────────────────────────────────────────────────────

    sealed class Banner {
        data class Available(val info: UpdateInfo) : Banner()
        data class Installed(val version: String) : Banner()
    }

    val updateSource: String = BuildConfig.UPDATE_SOURCE
    var update by mutableStateOf<UpdateInfo?>(null); private set
    var updateChecking by mutableStateOf(false); private set
    var updateMessage by mutableStateOf<String?>(null); private set
    /** null = idle, 0..1 = downloading (-1 = size unknown) */
    var downloadProgress by mutableStateOf<Float?>(null); private set
    var downloadedApk by mutableStateOf<File?>(null); private set
    var banner by mutableStateOf<Banner?>(null)
    val changelog by lazy { changelog() }
    /** Versions shown in the "what's new" audit log (once after an update). */
    var whatsNew by mutableStateOf<List<uniffi.discohook_core.ChangelogEntry>?>(null)

    fun showWhatsNew() {
        whatsNew = changelog.take(1)
    }

    private fun startupUpdateLogic() {
        val current = BuildConfig.VERSION_NAME
        val lastSeen = settings.lastSeenVersion
        if (lastSeen != current) {
            if (lastSeen != null) {
                // Updated since the last launch: show what changed, once.
                val fresh = changelog.filter { uniffi.discohook_core.versionIsNewer(it.version, lastSeen) }
                whatsNew = fresh.ifEmpty { changelog.take(1) }
            }
            runCatching { settings = engine.updateSettings(settings.copy(lastSeenVersion = current)) }
        }
        // The first automatic check runs from onForeground(), as soon as the app is on screen.
    }

    fun checkForUpdates(manual: Boolean) {
        if (updateSource.isBlank()) {
            updateMessage = "Aucune source de mises à jour n'est configurée dans cette version."
            return
        }
        viewModelScope.launch { fetchUpdate(manual) }
    }

    /** Full check (release notes + APK). True when the answer is final for this version. */
    private suspend fun fetchUpdate(manual: Boolean): Boolean {
        if (updateChecking) return false
        updateChecking = true
        val r = withContext(Dispatchers.IO) { runCatching { checkForUpdate(updateSource, BuildConfig.VERSION_NAME) } }
        updateChecking = false
        lastUpdateCheck = System.currentTimeMillis()
        val info = r.getOrElse { updateMessage = it.message; return false }
        update = info
        updateMessage = if (info == null) "Dishooks est à jour." else null
        if (info == null) return true
        // A release whose APK is still uploading: ask again at the next poll.
        if (info.apkUrl == null && info.pageUrl == null) return false
        // The popup is shown once per new version (not at every periodic check).
        if (!manual && banner == null && settings.dismissedUpdate != info.version && announced != info.version) {
            announced = info.version
            banner = Banner.Available(info)
        }
        return true
    }

    /**
     * Automatic check while the app is open: probes the (uncached, unlimited)
     * releases feed and only asks for the full release when a new tag shows up.
     */
    private suspend fun pollUpdate() {
        val tag = withContext(Dispatchers.IO) { runCatching { latestReleaseTag(updateSource) } }
        val latest = tag.getOrNull()
        when {
            // not a GitHub source (or feed unreachable): full check, less often
            latest == null -> if (System.currentTimeMillis() - lastUpdateCheck >= UPDATE_FALLBACK_MS) fetchUpdate(manual = false)
            latest == knownTag -> {}
            !uniffi.discohook_core.versionIsNewer(latest, BuildConfig.VERSION_NAME) -> knownTag = latest
            fetchUpdate(manual = false) -> knownTag = latest
        }
    }

    fun dismissBanner() {
        val b = banner
        if (b is Banner.Available) runCatching { settings = engine.updateSettings(settings.copy(dismissedUpdate = b.info.version)) }
        banner = null
    }

    private fun updateDir(): File {
        val ctx = getApplication<Application>()
        // Android < 7: the system installer can't read content:// URIs, so
        // the APK goes to external cache and is shared as a file:// URI.
        val base = if (Build.VERSION.SDK_INT < 24) ctx.externalCacheDir ?: ctx.cacheDir else ctx.cacheDir
        return File(base, "updates").apply { mkdirs() }
    }

    fun downloadUpdate() {
        val info = update ?: return
        val url = info.apkUrl ?: run { info.pageUrl?.let { openUrl(it) }; return }
        if (downloadProgress != null) return
        val dest = File(updateDir(), "Dishooks-${info.version}.apk")
        val part = File(dest.path + ".part")
        viewModelScope.launch {
            downloadProgress = 0f
            downloadedApk = null
            val poll = launch {
                while (true) {
                    val total = info.apkSize.toLong()
                    downloadProgress = if (total > 0) (part.length().toFloat() / total).coerceIn(0f, 1f) else -1f
                    delay(150)
                }
            }
            val r = withContext(Dispatchers.IO) { runCatching { downloadUpdate(url, dest.absolutePath) } }
            poll.cancel()
            downloadProgress = null
            r.onSuccess { downloadedApk = dest; installUpdate() }.onFailure { toast(it.message ?: "Échec du téléchargement") }
        }
    }

    fun installUpdate() {
        val apk = downloadedApk ?: return
        val ctx = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            toast("Autorise l'installation d'applications pour Dishooks, puis appuie à nouveau sur Installer")
            ctx.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        } else {
            Uri.fromFile(apk)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(intent) }.onFailure { toast("Impossible d'ouvrir l'installateur : ${it.message}") }
    }

    fun openUrl(url: String) {
        val ctx = getApplication<Application>()
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // ── backups & templates ─────────────────────────────────────────────

    /** Templates shipped with the app (read-only). */
    val builtinTemplates: List<BackupInfo> by lazy { engine.builtinTemplates() }
    var history by mutableStateOf(listOf<HistoryEntry>()); private set

    /** Read from disk off the main thread (every backup file is opened). */
    fun refreshBackups() {
        viewModelScope.launch { backups = withContext(Dispatchers.IO) { engine.listBackups() } }
    }

    /** Runs a library call: errors become a toast, the lists refresh. */
    private fun <T> lib(done: String? = null, block: Engine.() -> T): T? = try {
        engine.block().also { if (done != null) toast(done) }
    } catch (e: Exception) { // CoreException, or an internal error of the core: a message, never a crash
        toast(e.message ?: "Erreur"); null
    } finally {
        refreshBackups(); refreshHistory()
    }

    /** The editor (or only the messages at [messageIndexes]) saved with [meta]. */
    fun createBackup(meta: BackupMeta, messageIndexes: List<Int> = emptyList()) =
        lib(if (meta.kind == SaveKind.TEMPLATE) "Modèle créé" else "Sauvegardé") { createBackup(meta, messageIndexes.map { it.toUInt() }) }
    fun overwriteBackup(id: String) = lib("Remplacé par l'éditeur") { overwriteBackup(id) }
    fun updateBackup(id: String, meta: BackupMeta) = lib { updateBackup(id, meta) }
    fun duplicateBackup(id: String) = lib("Copie créée") { duplicateBackup(id) }
    fun deleteBackups(ids: Collection<String>) = lib(if (ids.size > 1) "${ids.size} éléments supprimés" else "Supprimé") {
        ids.forEach { deleteBackup(it) }
    }
    /** Replaces the editor (undoable; the editor goes to the history first). */
    fun loadBackup(id: String) = edit { loadBackup(id) }.also { refreshBackups(); refreshHistory() }
    /** Adds its messages after the editor's. */
    fun appendBackup(id: String) = edit { appendBackup(id) }.also { refreshBackups() }
    fun backupDoc(id: String): JsonObject? = runCatching { Lenient.parseToJsonElement(engine.backupJson(id)).jsonObject }.getOrNull()
    fun exportBackup(id: String): String? = runCatching { engine.exportBackup(id) }.getOrNull()
    fun exportBackups(ids: Collection<String>): String? = lib { exportBackups(ids.toList()) }
    /** Error message, or null once imported. */
    fun importBackups(text: String, kind: SaveKind, name: String): String? = try {
        val n = engine.importBackups(text, kind, name)
        toast(if (n > 1u) "$n éléments importés" else "Importé")
        null
    } catch (e: Exception) { // CoreException, or an internal error of the core: a message, never a crash
        e.message ?: "Erreur"
    } finally {
        refreshBackups()
    }

    // ── history ─────────────────────────────────────────────────────────

    /** Read from disk off the main thread. */
    fun refreshHistory() {
        viewModelScope.launch { history = withContext(Dispatchers.IO) { engine.history() } }
    }
    fun historyNow(label: String) = lib("Point de restauration créé") { historyNow(label) }
    fun restoreHistory(id: String) = edit { restoreHistory(id) }.also { refreshHistory() }
    fun appendHistory(id: String) = edit { appendHistory(id) }
    fun historyDoc(id: String): JsonObject? = runCatching { Lenient.parseToJsonElement(engine.historyJson(id)).jsonObject }.getOrNull()
    fun exportHistory(id: String): String? = runCatching { engine.exportHistory(id) }.getOrNull()
    fun updateHistory(id: String, label: String, pinned: Boolean) = lib { updateHistory(id, label, pinned) }
    fun deleteHistory(ids: Collection<String>) = lib(if (ids.size > 1) "${ids.size} versions supprimées" else "Version supprimée") { deleteHistory(ids.toList()) }
    fun clearHistory(keepPinned: Boolean) = lib("Historique effacé") { clearHistory(keepPinned) }
    fun historyToBackup(id: String, meta: BackupMeta) =
        lib(if (meta.kind == SaveKind.TEMPLATE) "Modèle créé" else "Sauvegardé") { historyToBackup(id, meta) }

    // ── settings & themes ───────────────────────────────────────────────

    fun updateSettings(f: (Settings) -> Settings) {
        try {
            settings = engine.updateSettings(f(settings.copy()))
            palettes = engine.palettes()
            applySnapshot(engine.snapshot(), schedule = false)
        } catch (e: CoreException) {
            toast(e.message ?: "Erreur")
        }
    }

    /** "Same as device theme" picks the light or the dark theme chosen by the user. */
    /** Theme being created: shown live in the whole app until applied or dropped. */
    var themeDraft by mutableStateOf<ThemePalette?>(null)

    fun previewGradientTheme(dark: Boolean, colors: List<Long>, angle: Float, intensity: Float) {
        themeDraft = engine.previewGradientTheme(dark, colors.map { it.toUInt() }, angle, intensity)
    }

    fun saveGradientTheme(id: String?, name: String, dark: Boolean, colors: List<Long>, angle: Float, intensity: Float): Boolean = try {
        settings = engine.saveGradientTheme(id, name, dark, colors.map { it.toUInt() }, angle, intensity)
        palettes = engine.palettes()
        themeDraft = null
        true
    } catch (e: CoreException) {
        toast(e.message ?: "Erreur"); false
    }

    fun palette(systemDark: Boolean): ThemePalette {
        themeDraft?.let { return it }
        val id = when {
            !settings.followSystem -> settings.themeId
            systemDark -> settings.darkThemeId
            else -> settings.lightThemeId
        }
        return palettes.firstOrNull { it.id == id }
            ?: palettes.firstOrNull { it.id == (if (systemDark) "dark" else "light") }
            ?: palettes.first()
    }

    fun createCustomTheme(baseId: String, name: String): String? = try {
        settings = engine.createCustomTheme(baseId, name)
        palettes = engine.palettes()
        settings.themeId
    } catch (e: CoreException) {
        toast(e.message ?: "Erreur"); null
    }

    fun updateCustomTheme(p: ThemePalette) {
        try {
            settings = engine.updateCustomTheme(p)
            palettes = engine.palettes()
        } catch (e: CoreException) {
            toast(e.message ?: "Erreur")
        }
    }

    fun deleteCustomTheme(id: String) {
        try {
            settings = engine.deleteCustomTheme(id)
            palettes = engine.palettes()
        } catch (e: CoreException) {
            toast(e.message ?: "Erreur")
        }
    }

    // ── live update checks ─────────────────────────────────────────────
    // While the app is on screen, the releases feed is polled every
    // UPDATE_POLL_MS (and right away when coming back), so the popup shows up
    // within seconds of a release, without restarting the app.
    private var lastUpdateCheck = 0L
    private var announced: String? = null
    private var knownTag: String? = null
    private var updateLoop: kotlinx.coroutines.Job? = null

    private var presenceLoop: kotlinx.coroutines.Job? = null

    fun onForeground() {
        if (presenceLoop?.isActive != true) presenceLoop = viewModelScope.launch {
            while (true) { refreshPresence(); delay(1500) }
        }
        if (updateLoop?.isActive == true) return
        updateLoop = viewModelScope.launch {
            while (true) {
                if (settings.autoUpdateCheck && updateSource.isNotBlank() && downloadProgress == null && banner == null) pollUpdate()
                delay(UPDATE_POLL_MS)
            }
        }
    }

    fun onBackground() {
        presenceLoop?.cancel()
        updateLoop?.cancel()
        updateLoop = null
    }

    /** Name shown for message [i]: its custom name, else "Message N". */
    fun messageLabel(i: Int): String =
        messages.getOrNull(i)?.str("_name")?.takeIf { it.isNotBlank() } ?: "Message ${i + 1}"

    // Must stay after every property declaration (Kotlin initialises in order).
    init {
        refreshBotUser()
        loadBotGuilds()
        if (hasBot && settings.botOnline) applyBotOnline()
        loadAccount()
        refreshAllTargets()
        loadGuild()
        startupUpdateLogic()
    }

    private companion object {
        const val UPDATE_POLL_MS = 30 * 1000L
        const val UPDATE_FALLBACK_MS = 10 * 60 * 1000L
    }

    override fun onCleared() {
        // The engine belongs to the app (it may keep the bot online): only save.
        flushNow()
        super.onCleared()
    }
}
