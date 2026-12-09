package app.discoapphooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes

/**
 * A Discord feature announced but not released yet, tried out from
 * Développeur › Expériences (like Vencord's Experiments). Variant 0 is the
 * control (nothing changes); each higher variant is a version of the feature.
 */
data class Experiment(val id: String, val title: String, val scope: String, val about: String, val variants: List<String>)

object Exp {
    const val SECTION_V2 = "2026-12-section-v2"
    const val THUMBNAIL_SIZES = "2026-12-thumbnail-sizes"
    const val COLLAPSIBLE_SECTIONS = "2026-12-collapsible-sections"

    val all = listOf(
        Experiment(
            SECTION_V2, "Sections V2", "Éditeur",
            "Une miniature avant le texte d'une section (Section V2, type 29), en plus de l'accessoire après. Le texte passe sous le bouton, comme chez Discord.",
            listOf("Contrôle : sections classiques", "Miniature avant le texte"),
        ),
        Experiment(
            THUMBNAIL_SIZES, "Tailles des miniatures", "Éditeur",
            "Les miniatures des sections choisissent leur taille : petite (40), moyenne (64) ou grande (85).",
            listOf("Contrôle : taille de Discord par défaut", "Petite, moyenne ou grande", "Petite, moyenne ou grande, adaptatives (se réduisent quand la place manque)"),
        ),
        Experiment(
            COLLAPSIBLE_SECTIONS, "Sections repliables", "Éditeur",
            "Plier / déplier des sections (Repliable, type 24) : un titre, une description et un chevron ; toucher l'en-tête plie ou déplie.",
            listOf(
                "Contrôle : rien ne se replie",
                "Chaque section peut devenir repliable (interrupteur dans la section)",
                "Composant « Repliable » à part : des groupes de plusieurs composants",
            ),
        ),
    )
}

/** Variant of [id] in use: 0 (control) when not assigned or not eligible. */
fun AppViewModel.variant(id: String): Int = settings.experiments[id]?.takeIf { it > 0 } ?: 0

private fun variantName(v: Int?): String = when (v) {
    null -> "Actuellement non assignée"
    -1 -> "Non éligible"
    else -> "Variante $v"
}

@Composable
fun ExperimentsScreen(vm: AppViewModel) {
    val dc = Dc.c
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    val shown = Exp.all.filter { query.isBlank() || it.id.contains(query.trim(), true) || it.title.contains(query.trim(), true) }
    LazyColumn(
        Modifier.fillMaxSize().background(dc.bgPrimary),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = LocalBottomInset.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(Shapes.md).background(dc.danger.copy(alpha = 0.16f))
                    .border(1.dp, dc.danger, Shapes.md).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Attention !!", color = dc.header, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Les expériences sont des fonctionnalités de Discord pas encore sorties. Elles peuvent ne pas marcher : tant que Discord ne les a pas publiées, il peut refuser le message à l'envoi.",
                    color = dc.text, fontSize = 14.sp, lineHeight = 19.sp,
                )
                Text(
                    "N'active une expérience que si tu sais ce que tu fais. L'aperçu les montre telles qu'annoncées ; leur forme finale peut changer.",
                    color = dc.text, fontSize = 14.sp, lineHeight = 19.sp,
                )
                Text("Tes messages ne changent pas : une expérience ne fait qu'ajouter des options dans l'éditeur.", color = dc.header, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 19.sp)
            }
        }
        item {
            DField(
                query, { query = it }, null, placeholder = "Rechercher des expériences",
                leading = { Icon(Icons.Rounded.Search, null, tint = dc.muted) },
            )
        }
        itemsIndexed(shown, key = { _, e -> e.id }) { i, e ->
            ExperimentRow(vm, e, open == e.id, { open = if (open == e.id) null else e.id })
            if (open == e.id && i < shown.lastIndex) HorizontalDivider(Modifier.padding(top = 12.dp), color = dc.divider)
        }
        if (shown.isEmpty()) item { Hint("Aucune expérience ne correspond.") }
    }
}

@Composable
private fun ExperimentRow(vm: AppViewModel, e: Experiment, expanded: Boolean, onToggle: () -> Unit) {
    val dc = Dc.c
    val clipboard = LocalClipboardManager.current
    val current = vm.settings.experiments[e.id]
    var details by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.title, color = dc.header, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Rounded.Link, "Copier l'identifiant", tint = dc.muted,
                        modifier = Modifier.size(18.dp).clip(Shapes.sm).clickable {
                            clipboard.setText(AnnotatedString(e.id)); vm.toast("Identifiant copié")
                        },
                    )
                }
                Text(e.id, color = dc.muted, fontSize = 13.sp)
            }
            Text(e.scope, color = dc.muted, fontSize = 15.sp)
        }
        if (expanded) {
            Text("Remplacement de variante", color = dc.header, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(if (current == null) variantName(null) else "Actuellement : ${variantName(current)}", color = dc.muted, fontSize = 13.sp)
            DSelect(
                null,
                listOf(-1 to "Non éligible") + e.variants.indices.map { it to "Variante $it" },
                current, { v -> vm.updateSettings { s -> s.copy(experiments = s.experiments + (e.id to v)) } },
                placeholder = "Choisir…",
            )
            if (current != null && current >= 0) Hint(e.variants.getOrNull(current) ?: "")
            Text(
                if (details) "Moins de détails «" else "Plus de détails »", color = dc.header, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(Shapes.sm).clickable { details = !details }.padding(vertical = 4.dp),
            )
            if (details) {
                Hint(e.about)
                e.variants.forEachIndexed { v, text -> Hint("Variante $v · $text") }
            }
        }
    }
}
