@file:OptIn(ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.discoapphooks.*
import app.discoapphooks.ui.theme.Dc
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private fun typeInfo(t: Int?): Pair<String, ImageVector> = when (t) {
    CT.CONTAINER -> "Conteneur" to Icons.Rounded.Dashboard
    CT.TEXT_DISPLAY -> "Texte" to Icons.Rounded.TextFields
    CT.SECTION, CT.SECTION_V2 -> "Section" to Icons.Rounded.ViewAgenda
    CT.COLLAPSIBLE -> "Repliable" to Icons.Rounded.UnfoldMore
    CT.MEDIA_GALLERY -> "Galerie" to Icons.Rounded.PhotoLibrary
    CT.SEPARATOR -> "Séparateur" to Icons.Rounded.HorizontalRule
    CT.FILE -> "Fichier" to Icons.AutoMirrored.Rounded.InsertDriveFile
    CT.ACTION_ROW -> "Rangée d'actions" to Icons.Rounded.SmartButton
    else -> "Composant $t" to Icons.Rounded.Widgets
}

private fun summary(c: JsonObject): String? = when (c.int("type")) {
    CT.TEXT_DISPLAY -> c.str("content")?.lineSequence()?.firstOrNull()
    CT.SECTION, CT.SECTION_V2 -> c.arr("components").firstOrNull()?.str("content")?.lineSequence()?.firstOrNull()
    CT.COLLAPSIBLE -> c.arr("items").mapNotNull { it.str("label")?.takeIf(String::isNotBlank) }.joinToString(" · ")
        .ifEmpty { "${c.arr("items").size} groupe(s)" }
    CT.CONTAINER -> "${c.arr("components").size} élément(s)"
    CT.MEDIA_GALLERY -> "${c.arr("items").size} média(s)"
    CT.FILE -> c.child("file")?.str("url")?.removePrefix("attachment://")
    CT.ACTION_ROW -> c.arr("components").joinToString { it.str("label") ?: it.str("placeholder") ?: "menu" }
    CT.SEPARATOR -> if (c.bool("divider") == false) "Espace" else "Ligne"
    else -> null
}

// ── V1: action rows only ───────────────────────────────────────────────

@Composable
fun ActionRowsV1Section(vm: AppViewModel, d: String, data: JsonObject) {
    val rows = data.arr("components")
    val max = vm.limits.v1Rows.toInt()
    SectionTitle("Composants · ${rows.size}/$max rangées")
    ReorderBoxes(rows, { it.key }, "$d/components", vm) { i, r, handle, dragging ->
        ActionRowEditor(vm, "$d/components", i, r, rows.size, data, null, handle, dragging)
    }
    AddRow {
        DButton("Rangée de boutons", { vm.insertTemplate("$d/components", "action_row") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY, small = true, enabled = rows.size < max)
        DButton("Menu déroulant", { vm.insertTemplate("$d/components", "select_row") }, icon = Icons.Rounded.Add, kind = BtnKind.SECONDARY, small = true, enabled = rows.size < max)
    }
}

// ── V2: component tree ─────────────────────────────────────────────────

@Composable
fun ComponentsV2Section(vm: AppViewModel, d: String, data: JsonObject) {
    val items = data.arr("components")
    val total = remember(items) { uniffi.discohook_core.countComponents(JsonArray(items).toString()).toInt() }
    SectionTitle("Components V2 · $total/${vm.limits.v2TotalComponents}")
    ComponentList(vm, "$d/components", items, data, parent = null)
}

/** Where a nested component lives: a container, or a group of a collapsible. */
private data class ParentContainer(val arrayPath: String, val index: Int, val collapsible: Boolean = false) {
    val leaveLabel get() = if (collapsible) "Sortir du repliable" else "Sortir du conteneur"
}

@Composable
private fun ComponentList(vm: AppViewModel, arrPath: String, items: List<JsonObject>, data: JsonObject, parent: ParentContainer?) {
    ReorderBoxes(items, { it.key }, arrPath, vm) { i, c, handle, dragging ->
        ComponentItem(vm, arrPath, i, c, items, data, parent, handle, dragging)
    }
    AddComponentMenu(vm, arrPath, inContainer = parent != null, inCollapsible = parent?.collapsible == true)
}

@Composable
private fun AddComponentMenu(vm: AppViewModel, arrPath: String, inContainer: Boolean, inCollapsible: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        DButton(
            if (inContainer) "Ajouter" else "Ajouter un composant", { open = true },
            icon = Icons.Rounded.Add, kind = if (inContainer) BtnKind.GHOST else BtnKind.SECONDARY,
            small = inContainer, modifier = if (inContainer) Modifier else Modifier.fillMaxWidth(),
        )
        DMenu(open, { open = false }, containerColor = Dc.c.bgFloating) {
            val entries = buildList {
                if (!inContainer) add(Triple("Conteneur", Icons.Rounded.Dashboard, "container"))
                add(Triple("Texte", Icons.Rounded.TextFields, "text_display"))
                add(Triple("Section (texte + accessoire)", Icons.Rounded.ViewAgenda, "section"))
                // Expériences › Sections repliables, variante 2: a component of its own
                if (!inCollapsible && vm.variant(Exp.COLLAPSIBLE_SECTIONS) == 2) add(Triple("Repliable", Icons.Rounded.UnfoldMore, "collapsible"))
                add(Triple("Galerie de médias", Icons.Rounded.PhotoLibrary, "media_gallery"))
                add(Triple("Séparateur", Icons.Rounded.HorizontalRule, "separator"))
                add(Triple("Fichier", Icons.AutoMirrored.Rounded.InsertDriveFile, "file"))
                add(Triple("Rangée de boutons", Icons.Rounded.SmartButton, "action_row"))
                add(Triple("Menu déroulant", Icons.AutoMirrored.Rounded.List, "select_row"))
            }
            for ((label, icon, kind) in entries) {
                DMenuItem(label, icon, { open = false; vm.insertTemplate(arrPath, kind) })
            }
        }
    }
}

@Composable
private fun ComponentItem(
    vm: AppViewModel, arrPath: String, i: Int, c: JsonObject, siblings: List<JsonObject>, data: JsonObject, parent: ParentContainer?,
    handle: Modifier? = null, dragging: Boolean = false,
) {
    val dc = Dc.c
    val p = "$arrPath/$i"
    val type = c.int("type")
    if (type == CT.ACTION_ROW) {
        ActionRowEditor(vm, arrPath, i, c, siblings.size, data, parent, handle, dragging)
        return
    }
    // a collapsible holding a single section shows as that section, folded
    // (Expériences › Sections repliables, variante 1); variante 2 edits the groups
    val folded = if (type == CT.COLLAPSIBLE && vm.variant(Exp.COLLAPSIBLE_SECTIONS) != 2) foldedSection(c) else null
    val label = if (folded != null) "Section" else typeInfo(type).first
    val accent = if (type == CT.CONTAINER) c.long("accent_color")?.let { Color(0xFF000000 or it) } else null
    DBox(
        c.key, c.named(label), subtitle = summary(folded ?: c), accent = accent, issuePath = p,
        dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(i, siblings.size, { a, b -> vm.move(arrPath, a, b) }, { vm.remove(p) }, { vm.duplicate(p) }, jsonPath = p, jsonTitle = "JSON · $label", renameDefault = label) { dismiss ->
                MoveMenuEntries(vm, arrPath, i, c, siblings, parent, dismiss)
            }
        },
    ) {
        when (type) {
            CT.TEXT_DISPLAY -> PathField(
                vm, "$p/content", c.str("content"), "Contenu", singleLine = false, minLines = 3,
                maxLength = vm.limits.v2TotalText.toInt(), tools = true, markdown = MdLevel.FULL, resizable = true,
            )
            CT.CONTAINER -> {
                ColorField("Couleur d'accent", c.long("accent_color")) { vm.setNumber("$p/accent_color", it) }
                DSwitch("Spoiler", c.bool("spoiler") == true, { vm.setBool("$p/spoiler", it) }, subtitle = "Floute tout le conteneur")
                ComponentList(vm, "$p/components", c.arr("components"), data, ParentContainer(arrPath, i))
            }
            CT.SECTION, CT.SECTION_V2 -> {
                if (vm.variant(Exp.COLLAPSIBLE_SECTIONS) == 1) {
                    DSwitch("Repliable", false, { vm.setJson(p, foldSection(c).toString()) }, subtitle = "Un titre au-dessus, et la section se plie / se déplie")
                }
                SectionEditor(vm, p, c, data)
            }
            CT.COLLAPSIBLE -> if (folded != null) {
                val ip = "$p/items/0"
                val item = c.arr("items")[0]
                DSwitch("Repliable", true, { vm.setJson(p, unfoldSection(c, folded).toString()) }, subtitle = "Un titre au-dessus, et la section se plie / se déplie")
                PathField(vm, "$ip/label", item.str("label"), "Titre", placeholder = "Avatar Decorations")
                PathField(vm, "$ip/description", item.str("description"), "Description", placeholder = "Facultatif")
                DSwitch("Déplié par défaut", item.bool("expanded") == true, { vm.setBool("$ip/expanded", it) })
                SectionEditor(vm, "$ip/components/0", folded, data)
            } else CollapsibleEditor(vm, arrPath, i, c, data)
            CT.MEDIA_GALLERY -> GalleryEditor(vm, p, c, data)
            CT.SEPARATOR -> {
                DSwitch("Ligne visible", c.bool("divider") != false, { vm.setBool("$p/divider", it) })
                Segmented(listOf(1 to "Petit espace", 2 to "Grand espace"), c.int("spacing") ?: 1, { vm.setJson("$p/spacing", it.toString()) })
            }
            CT.FILE -> FileComponentEditor(vm, p, c, data)
            else -> Hint("Ce type de composant n'est pas éditable ici : utilise l'éditeur JSON.", color = dc.warning)
        }
    }
}

/** Extra menu entries that move a component between nesting levels. */
@Composable
private fun MoveMenuEntries(
    vm: AppViewModel, arrPath: String, i: Int, c: JsonObject, siblings: List<JsonObject>, parent: ParentContainer?, dismiss: () -> Unit,
) {
    val isContainer = c.int("type") == CT.CONTAINER
    if (parent == null && !isContainer) {
        DMenuItem("Envelopper dans un conteneur", Icons.Rounded.Dashboard, { dismiss(); vm.wrapInContainer("$arrPath/$i") })
        if (siblings.getOrNull(i - 1)?.int("type") == CT.CONTAINER) {
            DMenuItem("Entrer dans le conteneur au-dessus", Icons.AutoMirrored.Rounded.Login, {
                dismiss(); vm.relocate("$arrPath/$i", "$arrPath/${i - 1}/components", -1)
            })
        }
        if (siblings.getOrNull(i + 1)?.int("type") == CT.CONTAINER) {
            DMenuItem("Entrer dans le conteneur en dessous", Icons.AutoMirrored.Rounded.Login, {
                dismiss(); vm.relocate("$arrPath/$i", "$arrPath/${i + 1}/components", 0)
            })
        }
    }
    if (parent != null) {
        DMenuItem(parent.leaveLabel, Icons.AutoMirrored.Rounded.Logout, {
            dismiss(); vm.relocate("$arrPath/$i", parent.arrayPath, (parent.index + 1).toLong())
        })
    }
}

@Composable
private fun SectionEditor(vm: AppViewModel, p: String, c: JsonObject, data: JsonObject) {
    val texts = c.arr("components")
    val max = vm.limits.sectionTexts.toInt()
    texts.forEachIndexed { ti, t ->
        key(t.key) {
            val tp = "$p/components/$ti"
            Row {
                PathField(vm, "$tp/content", t.str("content"), "Texte ${ti + 1}", singleLine = false, minLines = 2, modifier = Modifier.weight(1f), tools = true, markdown = MdLevel.FULL, resizable = true)
                Column {
                    Spacer(Modifier.height(20.dp))
                    IconAction(Icons.Rounded.Close, "Retirer ce texte", { vm.remove(tp) }, enabled = texts.size > 1, tint = Dc.c.danger)
                }
            }
        }
    }
    if (texts.size < max) {
        DButton("Ajouter un texte", { vm.insertTemplate("$p/components", "text_display") }, icon = Icons.Rounded.Add, kind = BtnKind.GHOST, small = true)
    }
    // Section V2 (type 29) when an image comes before the text, classic section (type 9) otherwise
    val v2 = c.int("type") == CT.SECTION_V2
    val leading = if (v2) c.child("leading_accessory") else null
    val trailingKey = if (v2) "trailing_accessory" else "accessory"
    val trailing = c.child(trailingKey)
    // Expériences › Sections V2 (a section already in V2 stays editable)
    if (v2 || vm.variant(Exp.SECTION_V2) >= 1) {
        SectionTitle("Avant le texte")
        Segmented(
            listOf(0 to "Aucun", CT.THUMBNAIL to "Miniature"), if (leading != null) CT.THUMBNAIL else 0, shape = ComponentShape, onSelect =
            { t -> if ((t == CT.THUMBNAIL) != (leading != null)) vm.setJson(p, sectionWith(c, if (t == CT.THUMBNAIL) template("thumbnail") else null, trailing).toString()) },
        )
        if (leading != null) ThumbnailFields(vm, "$p/leading_accessory", leading, data)
        SectionTitle("Après le texte")
    } else SectionTitle("Accessoire")
    val trailingType = trailing?.int("type") ?: 0
    Segmented(
        buildList {
            if (leading != null) add(0 to "Aucun") // a classic section needs its accessory
            add(CT.THUMBNAIL to "Miniature"); add(CT.BUTTON to "Bouton")
        },
        trailingType, shape = ComponentShape, onSelect = { t ->
            if (t != trailingType) {
                val next = when (t) { CT.THUMBNAIL -> template("thumbnail"); CT.BUTTON -> template("button_link"); else -> null }
                vm.setJson(p, sectionWith(c, leading, next).toString())
            }
        },
    )
    when (trailing?.int("type")) {
        CT.THUMBNAIL -> ThumbnailFields(vm, "$p/$trailingKey", trailing, data)
        CT.BUTTON -> ButtonFields(vm, "$p/$trailingKey", trailing)
        else -> if (leading == null) Hint("Une section doit avoir un accessoire.", color = Dc.c.danger)
    }
}

/** The section of a collapsible made of one group holding one section, or null. */
private fun foldedSection(c: JsonObject): JsonObject? {
    val item = c.arr("items").singleOrNull() ?: return null
    return item.arr("components").singleOrNull()?.takeIf { CT.isSection(it.int("type")) }
}

/** Wraps a section in a one-group collapsible; the box keeps its key and name. */
private fun foldSection(section: JsonObject): JsonObject {
    val inner = section.toMutableMap().apply { remove("_key"); remove("_name") }
    val outer = mutableMapOf<String, JsonElement>(
        "type" to JsonPrimitive(CT.COLLAPSIBLE),
        "items" to JsonArray(listOf(JsonObject(mapOf(
            "label" to JsonPrimitive(""), "expanded" to JsonPrimitive(true), "components" to JsonArray(listOf(JsonObject(inner))),
        )))),
    )
    section["_key"]?.let { outer["_key"] = it }
    section["_name"]?.let { outer["_name"] = it }
    return JsonObject(outer)
}

/** The section back out of its collapsible, with the box's key and name. */
private fun unfoldSection(collapsible: JsonObject, section: JsonObject): JsonObject {
    val m = section.toMutableMap()
    collapsible["_key"]?.let { m["_key"] = it }
    collapsible["_name"]?.let { m["_name"] = it }
    return JsonObject(m)
}

private fun template(kind: String): JsonElement = Lenient.parseToJsonElement(uniffi.discohook_core.templateJson(kind))

/**
 * The same section with other accessories: type 29 (`leading_accessory` /
 * `trailing_accessory`) as soon as an image precedes the text, type 9
 * (`accessory`) otherwise. Texts, name and key are kept.
 */
private fun sectionWith(c: JsonObject, leading: JsonElement?, trailing: JsonElement?): JsonObject {
    val m = c.toMutableMap()
    m.remove("accessory"); m.remove("leading_accessory"); m.remove("trailing_accessory")
    if (leading != null) {
        m["type"] = JsonPrimitive(CT.SECTION_V2)
        m["leading_accessory"] = leading
        if (trailing != null) m["trailing_accessory"] = trailing
    } else {
        m["type"] = JsonPrimitive(CT.SECTION)
        if (trailing != null) m["accessory"] = trailing
    }
    return JsonObject(m)
}

/** Discord's thumbnail sizes: 0 large responsive, 1 large, 2 medium responsive, 3 medium, 4 small. */
private fun thumbnailSize(dim: Int, responsive: Boolean): Long = when (dim) {
    0 -> 4
    1 -> if (responsive) 2 else 3
    else -> if (responsive) 0 else 1
}

@Composable
private fun ThumbnailFields(vm: AppViewModel, tp: String, t: JsonObject, data: JsonObject) {
    MediaUrlField(vm, "$tp/media/url", t.child("media")?.str("url"), "Image", data)
    PathField(vm, "$tp/description", t.str("description"), "Description", placeholder = "Texte alternatif")
    // Expériences › Tailles des miniatures: 1 fixed sizes, 2 also responsive
    // (a size already set stays editable)
    val sizes = vm.variant(Exp.THUMBNAIL_SIZES)
    val hasSize = t["size"] != null
    if (sizes >= 1 || hasSize) {
        // no size = Discord's default (large, responsive)
        val (dim, responsive) = when (t.int("size")) { 1 -> 2 to false; 2 -> 1 to true; 3 -> 1 to false; 4 -> 0 to false; else -> 2 to true }
        val withResponsive = sizes == 2 || (sizes == 0 && hasSize)
        FieldLabel("Taille")
        Segmented(
            listOf(0 to "Petite", 1 to "Moyenne", 2 to "Grande"), if (hasSize) dim else null, shape = ComponentShape, columns = 3,
            onSelect = { d -> if (!hasSize || d != dim) vm.setNumber("$tp/size", thumbnailSize(d, withResponsive && responsive)) },
        )
        if (withResponsive && dim != 0) DSwitch("Adaptative", responsive, { vm.setNumber("$tp/size", thumbnailSize(dim, it)) }, subtitle = "Se réduit quand la place manque")
    }
    DSwitch("Spoiler", t.bool("spoiler") == true, { vm.setBool("$tp/spoiler", it) })
}

@Composable
private fun CollapsibleEditor(vm: AppViewModel, arrPath: String, i: Int, c: JsonObject, data: JsonObject) {
    val p = "$arrPath/$i"
    val items = c.arr("items")
    items.forEachIndexed { gi, item ->
        key(item.key) {
            val ip = "$p/items/$gi"
            val name = item.str("label")?.takeIf(String::isNotBlank) ?: "Groupe ${gi + 1}"
            DBox(
                item.key, name, subtitle = item.str("description"), issuePath = ip,
                actions = {
                    ItemActions(
                        gi, items.size, { a, b -> vm.move("$p/items", a, b) }, { vm.remove(ip) }, { vm.duplicate(ip) },
                        jsonPath = ip, jsonTitle = "JSON du groupe ${gi + 1}",
                    )
                },
            ) {
                PathField(vm, "$ip/label", item.str("label"), "Titre", placeholder = "Avatar Decorations")
                PathField(vm, "$ip/description", item.str("description"), "Description", placeholder = "Facultatif")
                DSwitch("Déplié par défaut", item.bool("expanded") == true, { vm.setBool("$ip/expanded", it) })
                ComponentList(vm, "$ip/components", item.arr("components"), data, ParentContainer(arrPath, i, collapsible = true))
            }
        }
    }
    DButton("Ajouter un groupe", { vm.insertTemplate("$p/items", "collapsible_item") }, icon = Icons.Rounded.Add, kind = BtnKind.GHOST, small = true)
}

@Composable
private fun GalleryEditor(vm: AppViewModel, p: String, c: JsonObject, data: JsonObject) {
    val items = c.arr("items")
    val max = vm.limits.galleryItems.toInt()
    items.forEachIndexed { gi, item ->
        key(item.key) {
            val ip = "$p/items/$gi"
            DBox(
                item.key, item.named("Média ${gi + 1}"), subtitle = item.child("media")?.str("url"), issuePath = ip,
                actions = { ItemActions(gi, items.size, { a, b -> vm.move("$p/items", a, b) }, { vm.remove(ip) }, { vm.duplicate(ip) }, items.size < max, jsonPath = ip, jsonTitle = "JSON du média ${gi + 1}", renameDefault = "Média ${gi + 1}") },
            ) {
                MediaUrlField(vm, "$ip/media/url", item.child("media")?.str("url"), "URL", data)
                PathField(vm, "$ip/description", item.str("description"), "Description", placeholder = "Texte alternatif")
                DSwitch("Spoiler", item.bool("spoiler") == true, { vm.setBool("$ip/spoiler", it) })
            }
        }
    }
    val messageIndex = remember(p) { Regex("^/messages/(\\d+)/").find(p)?.groupValues?.get(1)?.toInt() }
    val actions = LocalRichActions.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // the same import sheet as everywhere (animated zone, file list…)
        if (messageIndex != null && actions != null) DButton(
            "Importer", { actions.openMediaImport(messageIndex, "$p/items", MediaSlot("La galerie", listOf("image/*", "video/*"), multiple = true)) },
            icon = Icons.Rounded.PermMedia, kind = BtnKind.SECONDARY, small = true, enabled = items.size < max,
        )
        DButton(
            "Ajouter un lien · ${items.size}/$max", { vm.insertTemplate("$p/items", "gallery_item") }, icon = Icons.Rounded.Add,
            kind = BtnKind.GHOST, small = true, enabled = items.size < max,
        )
    }
}

@Composable
private fun FileComponentEditor(vm: AppViewModel, p: String, c: JsonObject, data: JsonObject) {
    val names = data.arr("_files").mapNotNull { it.str("filename") } + data.arr("attachments").mapNotNull { it.str("filename") }
    val current = c.child("file")?.str("url")?.removePrefix("attachment://")
    val messageIndex = remember(p) { Regex("^/messages/(\\d+)/").find(p)?.groupValues?.get(1)?.toInt() }
    val actions = LocalRichActions.current
    if (names.isNotEmpty()) {
        DSelect("Fichier joint", names.map { it to it }, current, { vm.setText("$p/file/url", "attachment://$it") }, placeholder = "Choisir un fichier du message")
    }
    if (messageIndex != null && actions != null) DButton(
        if (names.isEmpty()) "Importer un fichier" else "Importer un autre fichier",
        { actions.openMediaImport(messageIndex, "$p/file/url", MediaSlot("Le composant Fichier", listOf("*/*"), multiple = false)) },
        icon = Icons.Rounded.PermMedia, kind = BtnKind.SECONDARY, small = true,
    )
    DSwitch("Spoiler", c.bool("spoiler") == true, { vm.setBool("$p/spoiler", it) })
}

// ── action rows, buttons, selects ──────────────────────────────────────

@Composable
fun ActionRowEditor(
    vm: AppViewModel, arrPath: String, i: Int, row: JsonObject, count: Int, data: JsonObject, parent: Any?,
    handle: Modifier? = null, dragging: Boolean = false,
) {
    val p = "$arrPath/$i"
    val children = row.arr("components")
    val hasSelect = children.any { CT.isSelect(it.int("type")) }
    val max = vm.limits.rowWidth.toInt()
    DBox(
        row.key, row.named(if (hasSelect) "Menu déroulant" else "Rangée de boutons"), subtitle = summary(row),
        issuePath = p,
        dragHandle = handle, dragging = dragging,
        actions = {
            ItemActions(i, count, { a, b -> vm.move(arrPath, a, b) }, { vm.remove(p) }, { vm.duplicate(p) }, jsonPath = p, jsonTitle = "JSON de la rangée", renameDefault = if (hasSelect) "Menu déroulant" else "Rangée de boutons") { dismiss ->
                if (parent is ParentContainer) {
                    DMenuItem(parent.leaveLabel, Icons.AutoMirrored.Rounded.Logout, {
                        dismiss(); vm.relocate(p, parent.arrayPath, (parent.index + 1).toLong())
                    })
                }
            }
        },
    ) {
        children.forEachIndexed { ci, child ->
            key(child.key) {
                val cp = "$p/components/$ci"
                if (child.int("type") == CT.BUTTON) {
                    DBox(
                        child.key, child.named(child.str("label") ?: child.child("emoji")?.str("name") ?: "Bouton ${ci + 1}"),
                        subtitle = styleName(child.int("style")), issuePath = cp,
                        actions = { ItemActions(ci, children.size, { a, b -> vm.move("$p/components", a, b) }, { vm.remove(cp) }, { vm.duplicate(cp) }, children.size < max, jsonPath = cp, jsonTitle = "JSON du bouton", renameDefault = child.str("label") ?: "Bouton ${ci + 1}") },
                    ) { ButtonFields(vm, cp, child) }
                } else {
                    SelectFields(vm, cp, child)
                }
            }
        }
        if (!hasSelect) {
            AddRow {
                DButton("Bouton lien", { vm.insertTemplate("$p/components", "button_link") }, icon = Icons.Rounded.Link, kind = BtnKind.GHOST, small = true, enabled = children.size < max)
                DButton("Bouton interactif", { vm.insertTemplate("$p/components", "button") }, icon = Icons.Rounded.TouchApp, kind = BtnKind.GHOST, small = true, enabled = children.size < max)
            }
        }
    }
}

private fun styleName(style: Int?) = when (style) {
    BS.PRIMARY -> "Primaire"; BS.SECONDARY -> "Secondaire"; BS.SUCCESS -> "Succès"; BS.DANGER -> "Danger"
    BS.LINK -> "Lien"; BS.PREMIUM -> "Premium"; else -> "?"
}

private fun withStyle(b: JsonObject, style: Int): JsonObject {
    var o = b.with("style" to jnum(style))
    o = if (style == BS.LINK) {
        o.without("custom_id", "sku_id").let { if (it.has("url")) it else it.with("url" to jstr("")) }
    } else {
        o.without("url", "sku_id").let { if (it.has("custom_id")) it else it.with("custom_id" to jstr("dah_" + System.nanoTime().toString(36))) }
    }
    return o
}

@Composable
fun ButtonFields(vm: AppViewModel, p: String, b: JsonObject) {
    val dc = Dc.c
    val style = b.int("style") ?: BS.SECONDARY
    FieldLabel("Type de bouton")
    ButtonStylePicker(style) { vm.setObject(p, withStyle(b, it)) }
    PathField(vm, "$p/label", b.str("label"), "Libellé", maxLength = vm.limits.buttonLabel.toInt())
    EmojiField(vm, "$p/emoji", b.child("emoji"))
    if (style == BS.LINK) {
        PathField(vm, "$p/url", b.str("url"), "URL", keyboardType = KeyboardType.Uri, placeholder = "https://…")
    } else {
        PathField(vm, "$p/custom_id", b.str("custom_id"), "Custom ID", maxLength = vm.limits.customId.toInt())
        Hint("Nécessite un webhook créé par ton bot, qui recevra l'interaction.", color = dc.warning)
    }
    DSwitch("Désactivé", b.bool("disabled") == true, { vm.setBool("$p/disabled", it) })
    if (style != BS.LINK && style != BS.PREMIUM) ModalSection(vm, p, b)
}

/** Unicode emoji, `<:name:id>` / `<a:name:id>` or a bare id. */
@Composable
fun EmojiField(vm: AppViewModel, path: String, emoji: JsonObject?) {
    val dc = Dc.c
    var picking by remember { mutableStateOf(false) }
    if (emoji != null && (emoji.str("id") != null || !emoji.str("name").isNullOrBlank())) {
        // chosen emoji: shown as a tile, a red cross on its corner removes it
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FieldLabel("Emoji")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(top = 7.dp, end = 7.dp)) {
                    Box(
                        Modifier.size(52.dp).fieldOutline(issueAt(path) != null, RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp)).background(dc.input)
                            .clickable { picking = true },
                        contentAlignment = Alignment.Center,
                    ) { EmojiView(emoji, 30.dp) }
                    // the cross straddles the tile's top-right corner
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-7).dp).size(22.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape).background(dc.danger)
                            .border(2.dp, dc.solid(dc.bgSecondary), androidx.compose.foundation.shape.CircleShape)
                            .clickable { vm.remove(path) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Close, "Retirer l'emoji", tint = Color.White, modifier = Modifier.size(14.dp)) }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        emoji.str("id")?.let { ":${emoji.str("name") ?: "emoji"}:" } ?: "Emoji standard",
                        color = dc.header, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Text(
                        if (emoji.str("id") != null) "Emoji du serveur · touche-le pour le changer" else "Touche-le pour le changer",
                        color = dc.muted, fontSize = 12.sp, maxLines = 1,
                    )
                }
                IconAction(Icons.Rounded.AddReaction, "Changer d'emoji", { picking = true }, size = 36.dp)
            }
            issueAt(path)?.let { Text(it.message, fontSize = 13.sp, color = if (it.severity == uniffi.discohook_core.Severity.ERROR) dc.danger else dc.warning) }
        }
    } else {
        // typed by hand: kept as typed until it is a full emoji (a `<:name:id>`
        // code, an emoji character, or an ID confirmed with the keyboard)
        var draft by remember { mutableStateOf("") }
        val commit = { t: String ->
            val custom = Regex("^<(a)?:(\\w+):(\\d+)>$").find(t)
            when {
                custom != null -> vm.setObject(
                    path,
                    JsonObject(mapOf("id" to jstr(custom.groupValues[3]), "name" to jstr(custom.groupValues[2]), "animated" to jbool(custom.groupValues[1].isNotEmpty()))),
                )
                t.all { it.isDigit() } && t.length >= 15 -> vm.setObject(path, JsonObject(mapOf("id" to jstr(t))))
                t.isNotEmpty() -> vm.setObject(path, JsonObject(mapOf("name" to jstr(t))))
            }
            draft = ""
        }
        DField(
            draft,
            { text ->
                draft = text
                val t = text.trim()
                // code points walked by hand: String.codePoints() is API 24+ (the app supports Android 5)
                var isEmojiChar = false
                var at = 0
                while (at < t.length) {
                    val cp = t.codePointAt(at)
                    val type = Character.getType(cp)
                    if (type == Character.OTHER_SYMBOL.toInt() || type == Character.SURROGATE.toInt()) { isEmojiChar = true; break }
                    at += Character.charCount(cp)
                }
                if (Regex("^<a?:\\w+:\\d+>$").matches(t) || (isEmojiChar && !t.startsWith("<"))) commit(t)
            },
            "Emoji", placeholder = "😀 ou <:nom:id>", error = issueAt(path),
            onDone = { commit(draft.trim()) },
            trailing = { IconAction(Icons.Rounded.AddReaction, "Choisir un emoji", { picking = true }, size = 32.dp) },
        )
    }
    if (picking) {
        EmojiPickerSheet(vm, { picking = false }, onClear = if (emoji != null) ({ vm.remove(path) }) else null) { e ->
            vm.setObject(path, e.toJson()); picking = false
        }
    }
}

private val selectKinds = listOf(
    CT.STRING_SELECT to "Texte", CT.USER_SELECT to "Utilisateurs", CT.ROLE_SELECT to "Rôles",
    CT.MENTIONABLE_SELECT to "Mentionnables", CT.CHANNEL_SELECT to "Salons",
)

@Composable
private fun SelectFields(vm: AppViewModel, p: String, s: JsonObject) {
    val type = s.int("type")
    Segmented(selectKinds, type, shape = ComponentShape, onSelect = { t ->
        if (t != type) {
            var o = s.with("type" to jnum(t)).without("default_values")
            o = if (t == CT.STRING_SELECT) {
                if (o.arr("options").isEmpty()) o.with("options" to JsonArray(listOf(JsonObject(mapOf("label" to jstr("Option 1"), "value" to jstr("option_1")))))) else o
            } else o.without("options")
            vm.setObject(p, o)
        }
    })
    PathField(vm, "$p/custom_id", s.str("custom_id"), "Custom ID", maxLength = vm.limits.customId.toInt())
    PathField(vm, "$p/placeholder", s.str("placeholder"), "Texte indicatif", maxLength = vm.limits.selectPlaceholder.toInt())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField(vm, "$p/min_values", s.long("min_values"), "Min", Modifier.weight(1f))
        NumberField(vm, "$p/max_values", s.long("max_values"), "Max", Modifier.weight(1f))
    }
    DSwitch("Désactivé", s.bool("disabled") == true, { vm.setBool("$p/disabled", it) })
    if (type == CT.STRING_SELECT) {
        val options = s.arr("options")
        val max = vm.limits.selectOptions.toInt()
        SectionTitle("Options · ${options.size}/$max")
        options.forEachIndexed { oi, o ->
            key(o.key) {
                val op = "$p/options/$oi"
                DBox(
                    o.key, o.named(o.str("label") ?: "Option ${oi + 1}"), subtitle = o.str("value"), issuePath = op,
                    actions = { ItemActions(oi, options.size, { a, b -> vm.move("$p/options", a, b) }, { vm.remove(op) }, { vm.duplicate(op) }, options.size < max, jsonPath = op, jsonTitle = "JSON de l'option", renameDefault = o.str("label") ?: "Option ${oi + 1}") },
                ) {
                    PathField(vm, "$op/label", o.str("label"), "Libellé", maxLength = vm.limits.optionText.toInt())
                    PathField(vm, "$op/value", o.str("value"), "Valeur", maxLength = vm.limits.optionText.toInt())
                    PathField(vm, "$op/description", o.str("description"), "Description", maxLength = vm.limits.optionText.toInt())
                    EmojiField(vm, "$op/emoji", o.child("emoji"))
                    DSwitch("Sélectionnée par défaut", o.bool("default") == true, { vm.setBool("$op/default", it) })
                }
            }
        }
        DButton("Ajouter une option", { vm.insertTemplate("$p/options", "select_option") }, icon = Icons.Rounded.Add, kind = BtnKind.GHOST, small = true, enabled = options.size < max)
    }
    Hint("Les menus nécessitent un webhook créé par ton bot.", color = Dc.c.warning)
}

@Composable
private fun NumberField(vm: AppViewModel, path: String, value: Long?, label: String, modifier: Modifier) {
    DField(
        value?.toString() ?: "",
        { t -> vm.setNumber(path, t.filter(Char::isDigit).take(2).toLongOrNull()) },
        label, modifier = modifier, keyboardType = KeyboardType.Number, placeholder = "1", error = issueAt(path),
    )
}

/**
 * Button types shown as the real Discord buttons they produce: same
 * colours, 8 px corners, 32 dp height and light border as in Discord /
 * Discohook. The chosen one is outlined.
 */
@Composable
fun ButtonStylePicker(selected: Int, onSelect: (Int) -> Unit) {
    val dc = Dc.c
    val styles = listOf(BS.PRIMARY to "Primaire", BS.SECONDARY to "Secondaire", BS.SUCCESS to "Succès", BS.DANGER to "Danger", BS.LINK to "Lien")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((style, label) in styles) {
            val sel = style == selected
            val bg = when (style) { BS.PRIMARY -> dc.brand; BS.SUCCESS -> dc.btnSuccess; BS.DANGER -> dc.btnDanger; else -> dc.btnSecondary }
            val fg = if (style == BS.SECONDARY || style == BS.LINK) dc.header else Color.White
            // Selection ring around the button, outside its own 8 px shape
            Box(
                Modifier.border(2.dp, if (sel) dc.header else Color.Transparent, RoundedCornerShape(11.dp)).padding(3.dp),
            ) {
                Row(
                    Modifier.heightIn(min = 32.dp).clip(ComponentShape).background(bg)
                        .border(1.dp, Color.White.copy(alpha = 0.08f), ComponentShape)
                        .clickable { onSelect(style) }.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (sel) { Icon(Icons.Rounded.Check, null, tint = fg, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)) }
                    Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    if (style == BS.LINK) { Spacer(Modifier.width(6.dp)); Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = fg, modifier = Modifier.size(14.dp)) }
                }
            }
        }
    }
}

