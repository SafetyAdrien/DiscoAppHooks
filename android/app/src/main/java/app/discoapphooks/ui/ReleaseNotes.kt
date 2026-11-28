@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.BuildConfig
import app.discoapphooks.ui.theme.Dc
import coil.compose.AsyncImage
import uniffi.discohook_core.ChangeKind
import uniffi.discohook_core.ChangelogEntry

/** Sections of "Changements détaillés", in order. */
private enum class Section(val title: String, val kinds: Set<ChangeKind>) {
    ADDED("Ajouts", setOf(ChangeKind.FEATURE)),
    CHANGED("Modifications", setOf(ChangeKind.CHANGE, ChangeKind.VISUAL, ChangeKind.TECHNICAL)),
    FIXED("Fixes", setOf(ChangeKind.FIX)),
}

private val repo get() = BuildConfig.GITHUB_REPO
private val sha get() = BuildConfig.GIT_SHA
private fun owner() = repo.substringBefore('/', "").ifBlank { "DiscoAppHooks" }

/** Short commit-style subject: first clause, lower-cased first letter. */
private fun subject(text: String): String {
    val cut = text.indexOfAny(charArrayOf(':', ';', '.', '('))
    val s = (if (cut in 12..90) text.substring(0, cut) else text).trim().trimEnd(',', ' ')
    val second = s.getOrNull(1)
    return if (second != null && second.isLowerCase()) s.replaceFirstChar { it.lowercase() } else s
}

private fun prettyDate(iso: String): String = runCatching {
    val (y, m, d) = iso.split("-").map { it.toInt() }
    val months = listOf("janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.")
    "$d ${months[m - 1]} $y"
}.getOrDefault(iso)

private fun isPrerelease(v: String) = Regex("alpha|beta|bêta|rc|pre", RegexOption.IGNORE_CASE).containsMatchIn(v)

/**
 * Release notes shown once after an update, laid out like a GitHub
 * release: title + badge, publisher line, "Quoi de neuf", "Changements
 * détaillés" (Ajouts / Modifications / Fixes) and "Contributeurs".
 */
@Composable
fun WhatsNewSheet(versions: List<ChangelogEntry>, onDismiss: () -> Unit) {
    val dc = Dc.c
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 16.dp)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                for (v in versions) ReleaseBody(v)
                Spacer(Modifier.height(4.dp))
            }
            Spacer(Modifier.height(12.dp))
            DButton("Compris", onDismiss, icon = Icons.Rounded.Check, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ReleaseBody(v: ChangelogEntry) {
    val dc = Dc.c
    val authors = v.authors.ifEmpty { listOf(owner()) }
    val by = authors.first()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // ── title + badge
        FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(v.title.ifBlank { "DiscoAppHooks ${v.version}" }, style = MaterialTheme.typography.headlineSmall)
            val pre = isPrerelease(v.version)
            val badge = if (pre) Color(0xFFD29922) else Color(0xFF3FB950)
            Box(
                Modifier.align(Alignment.CenterVertically).clip(CircleShape).border(1.dp, badge, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 2.dp),
            ) { Text(if (pre) "Pré-version" else "Dernière", color = badge, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        }
        // ── publisher line, tag and commit
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage("https://github.com/$by.png?size=64", by, Modifier.size(20.dp).clip(CircleShape).background(dc.bgTertiary))
                Spacer(Modifier.width(6.dp))
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = dc.header)) { append(by) }
                        append(" a publié cette version le ${prettyDate(v.date)}")
                    },
                    color = dc.muted, fontSize = 13.sp,
                )
            }
            Chip(Icons.Rounded.Sell, v.version)
            if (sha.isNotBlank()) Chip(Icons.Rounded.Commit, sha, mono = true)
        }
        HorizontalDivider(color = dc.divider)

        // ── Quoi de neuf: full sentences credited to their author
        H2("Quoi de neuf")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in v.changes) Bullet {
                Text(
                    buildAnnotatedString {
                        append(c.text.trimEnd('.'))
                        append(", par ")
                        userLink(by)
                    },
                    color = dc.text, fontSize = 15.sp, lineHeight = 21.sp,
                )
            }
        }

        // ── Changements détaillés
        H2("Changements détaillés")
        for (section in Section.entries) {
            val items = v.changes.filter { it.kind in section.kinds }
            if (items.isEmpty()) continue
            H3(section.title)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in items) Bullet {
                    Text(
                        buildAnnotatedString {
                            append(subject(c.text))
                            append(" (")
                            userLink(by)
                            append(")")
                            if (sha.isNotBlank()) {
                                append(" (")
                                val url = if (repo.isNotBlank()) "https://github.com/$repo/commit/$sha" else null
                                if (url != null) withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = dc.link, fontFamily = FontFamily.Monospace)))) { append(sha) }
                                else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(sha) }
                                append(")")
                            }
                        },
                        color = dc.text, fontSize = 14.sp, lineHeight = 20.sp,
                    )
                }
            }
        }
        H3("Contributeurs")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in authors) Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage("https://github.com/$a.png?size=96", a, Modifier.size(32.dp).clip(CircleShape).background(dc.bgTertiary))
                Spacer(Modifier.width(8.dp))
                Text(a, color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

private fun androidx.compose.ui.text.AnnotatedString.Builder.userLink(user: String) {
    withLink(LinkAnnotation.Url("https://github.com/$user", TextLinkStyles(SpanStyle(color = Color(0xFF4493F8), fontWeight = FontWeight.SemiBold)))) {
        append("@$user")
    }
}

@Composable
private fun H2(text: String) {
    val dc = Dc.c
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(text, color = dc.header, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = dc.divider) // GitHub-style underline
    }
}

@Composable
private fun H3(text: String) {
    Text(text, color = Dc.c.header, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun Bullet(content: @Composable () -> Unit) {
    Row {
        Text("•", color = Dc.c.text, fontSize = 15.sp, modifier = Modifier.width(18.dp).padding(start = 4.dp))
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun Chip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, mono: Boolean = false) {
    val dc = Dc.c
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(dc.bgSecondary).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = dc.muted, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = dc.text, fontSize = 12.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}
