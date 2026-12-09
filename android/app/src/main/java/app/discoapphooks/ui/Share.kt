@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.arr
import app.discoapphooks.child
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How long a shared link lives. `null` seconds = custom, `0` = unlimited (long link). */
private data class Validity(val label: String, val seconds: Long?)

private val VALIDITIES = listOf(
    Validity("1 h", 3_600), Validity("24 h", 86_400), Validity("7 j", 604_800),
    Validity("4 sem.", 2_419_200), Validity("Perso", null), Validity("Illimité", 0),
)

private const val MIN_TTL = 300L          // Discohook: 5 minutes…
private const val MAX_TTL = 2_419_200L    // …to 4 weeks

/** "12 déc. 2026 à 16:26": the sentences around it are French. */
private fun frDate(ms: Long): String = SimpleDateFormat("d MMM yyyy 'à' HH:mm", Locale.FRANCE).format(Date(ms))

/**
 * "Partager": one choice (how long the link lives), one line of info, the
 * link with Copy / Share / Open, then the other ways (JSON file, copy,
 * save). Timed links are Discohook short links (discohook.app keeps the
 * messages until they expire); "Illimité" is the long link, which holds the
 * messages itself and is stored nowhere.
 */
@Composable
fun ShareSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var validity by remember { mutableStateOf(VALIDITIES[2]) }
    var customValue by remember { mutableStateOf("2") }
    var customUnit by remember { mutableLongStateOf(86_400L) } // seconds per unit
    var link by remember { mutableStateOf<Pair<String, Long?>?>(null) } // url, expires (ms) or null = never
    var error by remember { mutableStateOf<String?>(null) }

    val ttl: Long? = when (val s = validity.seconds) {
        null -> customValue.toLongOrNull()?.let { it * customUnit }
        else -> s
    }
    val ttlValid = ttl == 0L || (ttl != null && ttl in MIN_TTL..MAX_TTL)
    // a new choice means a new link
    LaunchedEffect(validity, customValue, customUnit) { link = null; error = null }

    val messages = vm.messages
    val hasLocalFiles = messages.any { it.child("data")?.arr("_files")?.isNotEmpty() == true }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching { (ctx.contentResolver.openOutputStream(uri) ?: error("Impossible d'écrire ce fichier")).use { it.write(vm.exportJson().toByteArray()) } }
                .onSuccess { vm.toast("JSON enregistré") }.onFailure { vm.toast("Échec de l'enregistrement : ${it.message}") }
        }
    }
    fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        ctx.startActivity(Intent.createChooser(send, "Partager"))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column {
                Text("Partager", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${messages.size} message${if (messages.size > 1) "s" else ""}" + if (hasLocalFiles) " · sans les fichiers importés" else "",
                    color = dc.muted, fontSize = 13.sp,
                )
            }

            // ── how long the link lives
            Segmented(VALIDITIES.map { it to it.label }, validity, { validity = it }, columns = 3)
            AnimatedVisibility(validity.seconds == null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DField(
                        customValue, { customValue = it.filter(Char::isDigit).take(5) }, null, modifier = Modifier.width(96.dp),
                        keyboardType = KeyboardType.Number, placeholder = "2",
                    )
                    Segmented(listOf(60L to "min", 3_600L to "h", 86_400L to "jours"), customUnit, { customUnit = it }, Modifier.weight(1f), columns = 3)
                }
            }
            val current = link
            // one line of info (the link card says it itself once created)
            if (current == null) Text(
                when {
                    ttl == 0L -> "Le message est dans le lien lui-même : rien n'est stocké en ligne."
                    !ttlValid -> "Entre 5 minutes et 4 semaines."
                    else -> "Gardé par discohook.app jusqu'au ${frDate(System.currentTimeMillis() + ttl!! * 1000)}."
                },
                color = if (!ttlValid) dc.danger else dc.muted, fontSize = 13.sp,
            )

            if (current == null) {
                DButton(
                    if (ttl == 0L) "Obtenir le lien" else "Créer le lien",
                    {
                        error = null
                        if (ttl == 0L) link = vm.shareUrl() to null
                        else vm.createShareLink(ttl!!, { error = it }) { l -> link = l.url to l.expiresMs }
                    },
                    icon = Icons.Rounded.Link, modifier = Modifier.fillMaxWidth(), enabled = ttlValid && messages.isNotEmpty(), loading = vm.busy,
                )
                ErrorBox(error)
            } else {
                // the link, ready to go
                Column(
                    Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).border(1.dp, dc.border, Shapes.lg).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Link, null, tint = dc.brand, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            current.first, color = dc.header, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        current.second?.let { "Expire le ${frDate(it)}" } ?: "Sans expiration",
                        color = dc.muted, fontSize = 12.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton("Copier", { clipboard.setText(AnnotatedString(current.first)); vm.toast("Lien copié") }, icon = Icons.Rounded.ContentCopy, modifier = Modifier.weight(1f), small = true)
                        DButton("Partager", { shareText(current.first) }, icon = Icons.Rounded.Share, kind = BtnKind.SECONDARY, modifier = Modifier.weight(1f), small = true)
                        DButton("Ouvrir", { vm.openUrl(current.first) }, icon = Icons.AutoMirrored.Rounded.OpenInNew, kind = BtnKind.SECONDARY, modifier = Modifier.weight(1f), small = true)
                    }
                }
            }

            // ── other ways
            SectionTitle("Autres façons")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ShareTile("Fichier JSON", Icons.Rounded.InsertDriveFile, Modifier.weight(1f)) {
                    runCatching {
                        val file = vm.exportJsonFile()
                        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        ctx.startActivity(Intent.createChooser(send, "Envoyer le fichier JSON"))
                    }.onFailure { vm.toast("Partage impossible : ${it.message}") }
                }
                ShareTile("Copier le JSON", Icons.Rounded.DataObject, Modifier.weight(1f)) {
                    clipboard.setText(AnnotatedString(vm.exportJson())); vm.toast("JSON copié")
                }
                ShareTile("Enregistrer", Icons.Rounded.SaveAlt, Modifier.weight(1f)) { saveFile.launch("dishooks.json") }
            }
        }
    }
}

@Composable
private fun ShareTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val dc = Dc.c
    Column(
        modifier.clip(Shapes.lg).background(dc.bgSecondary).clickable(onClick = onClick).padding(vertical = 14.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(dc.brand.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = dc.brand, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = dc.header, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
