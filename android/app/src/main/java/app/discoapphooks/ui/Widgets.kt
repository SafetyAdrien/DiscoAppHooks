@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.discoapphooks.ui

import app.discoapphooks.CT

import app.discoapphooks.isV2

import app.discoapphooks.has

import app.discoapphooks.child

import app.discoapphooks.long

import app.discoapphooks.at
import app.discoapphooks.str
import kotlinx.serialization.json.JsonObject

import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.foundation.gestures.detectVerticalDragGestures

import androidx.compose.ui.layout.onSizeChanged

import androidx.compose.foundation.relocation.bringIntoViewRequester

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.AppViewModel
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import app.discoapphooks.ui.theme.SquircleShape
import coil.compose.AsyncImage
import uniffi.discohook_core.Issue
import uniffi.discohook_core.Severity

val LocalIssues = staticCompositionLocalOf<Map<String, List<Issue>>> { emptyMap() }
private val LocalBoxLevel = compositionLocalOf { 0 }
/** Where a writing field lives, so files / mentions can be placed there. */
data class RichTarget(
    val messageIndex: Int,
    val anchorPath: String,
    /** A media slot (embed image, thumbnail, icon, gallery, file…): files go there. */
    val media: MediaSlot? = null,
)

/**
 * Where the import sheet puts what is imported: [anchorPath] of a
 * [RichTarget] is then the slot's path. [accept]: MIME patterns.
 */
data class MediaSlot(val label: String, val accept: List<String>, val multiple: Boolean)

/** Opens the import sheet for a media slot (same sheet as the writing tools). */
fun RichActions.openMediaImport(messageIndex: Int, path: String, slot: MediaSlot) =
    openImport(ActiveField(-1, slot.label, RichTarget(messageIndex, path, slot), { "" }, {}, {}))

/** A writing field, as seen by the import / mention / emoji sheets. */
class ActiveField(
    val id: Long,
    val label: String?,
    val rich: RichTarget?,
    val text: () -> String,
    /** Inserts at the cursor (replacing the selection). */
    val insert: (String) -> Unit,
    val focus: () -> Unit,
)

/** Opens the rich-input sheets (provided by the main screen). */
interface RichActions {
    fun openImport(field: ActiveField)
    fun openMentions(field: ActiveField)
    fun openEmojis(field: ActiveField)
}

val LocalRichActions = staticCompositionLocalOf<RichActions?> { null }

private var fieldIds = 0L

/**
 * Without a prior touch (non-touch mode, common on old Android), Compose
 * gives the first focusable element the focus at launch, and a focused
 * text field opens the keyboard. Text fields can only take the focus once
 * the user has touched the screen or pressed a key.
 */
/**
 * "Go to a problem": the JSON pointer aimed at. The field with this path
 * takes it (scrolls into view, cursor in it); otherwise the box whose
 * `issuePath` it is (opens and scrolls to its header).
 */
object IssueNav {
    var target by mutableStateOf<String?>(null)
}

object UserInput {
    var started by mutableStateOf(false)
}

/** Inside an action sheet rows are separated by 1 dp gaps instead of dividers. */
private val LocalInMenu = staticCompositionLocalOf { false }

/**
 * Outline of a field: the usual 1 dp border, or, on an error, the eye-catcher:
 * a fine red line (1 px) inside a soft blurred halo that slowly breathes.
 * Goes before the field's `clip` (the halo spills a little outside).
 */
@Composable
fun Modifier.fieldOutline(error: Boolean, shape: Shape): Modifier {
    val dc = Dc.c
    if (!error) return border(1.dp, dc.border, shape)
    val pulse by rememberInfiniteTransition(label = "error").animateFloat(
        0.3f, 1f, infiniteRepeatable(tween(1000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
    )
    val red = dc.danger
    return drawWithContent {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        // the blur: wider and fainter strokes around the line
        for ((w, a) in HALO) {
            drawOutline(outline, red.copy(alpha = a * pulse), style = androidx.compose.ui.graphics.drawscope.Stroke(w.toPx()))
        }
        drawOutline(outline, red.copy(alpha = 0.45f + 0.55f * pulse), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
    }
}

private val HALO = listOf(7.dp to 0.05f, 5.dp to 0.08f, 3.dp to 0.12f, 1.5.dp to 0.18f)

@Composable
fun issueAt(path: String): Issue? {
    val list = LocalIssues.current[path] ?: return null
    return list.firstOrNull { it.severity == Severity.ERROR } ?: list.firstOrNull()
}

/**
 * Parts of a box that have no field of their own: an issue there (too many
 * components, missing accessory…) is the box's own issue.
 */
private val OWN_PARTS = setOf("data", "data/embeds", "data/components", "components", "options", "answers", "accessory", "leading_accessory", "trailing_accessory", "items", "media")

/**
 * Severity of the issues *on* the element at [path] (not inside its
 * children): only the real place of an error gets the red outline.
 */
@Composable
fun severityAt(path: String): Severity? {
    var result: Severity? = null
    for ((p, list) in LocalIssues.current) {
        if (p != path && !(p.startsWith("$path/") && p.removePrefix("$path/") in OWN_PARTS)) continue
        for (i in list) {
            if (i.severity == Severity.ERROR) return Severity.ERROR
            result = Severity.WARNING
        }
    }
    return result
}

@Composable
fun severityUnder(path: String): Severity? {
    val map = LocalIssues.current
    var result: Severity? = null
    for ((p, list) in map) {
        if (p == path || p.startsWith("$path/")) {
            if (list.any { it.severity == Severity.ERROR }) return Severity.ERROR
            result = Severity.WARNING
        }
    }
    return result
}

/** Character count as Discord sees it (code points, not UTF-16 units). */
fun String.discordLength(): Int = codePointCount(0, length)

// ── buttons ────────────────────────────────────────────────────────────

enum class BtnKind { BRAND, SECONDARY, SUCCESS, DANGER, GHOST }

@Composable
fun DButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.BRAND,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    small: Boolean = false,
    loading: Boolean = false,
) {
    val dc = Dc.c
    val bg = when (kind) {
        BtnKind.BRAND -> dc.brand
        BtnKind.SECONDARY -> dc.btnSecondary
        BtnKind.SUCCESS -> dc.btnSuccess
        BtnKind.DANGER -> dc.btnDanger
        BtnKind.GHOST -> Color.Transparent
    }
    val fg = when (kind) {
        BtnKind.BRAND -> dc.brandText
        BtnKind.SECONDARY, BtnKind.GHOST -> dc.header
        else -> Color.White
    }
    val active = enabled && !loading
    val shape = if (small) Shapes.sm else Shapes.md
    Box(
        modifier
            .heightIn(min = if (small) 36.dp else 44.dp)
            .clip(shape)
            .background(if (active) bg else bg.copy(alpha = 0.5f))
            .then(if (kind == BtnKind.GHOST) Modifier.border(1.dp, dc.border, shape) else Modifier)
            .clickable(enabled = active, onClick = onClick)
            .padding(horizontal = if (small) 14.dp else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            val tint = fg.copy(alpha = if (enabled) 1f else 0.6f)
            if (loading) {
                CircularProgressIndicator(Modifier.size(16.dp), color = fg, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            } else if (icon != null) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(if (small) 18.dp else 20.dp))
                if (text.isNotEmpty()) Spacer(Modifier.width(8.dp))
            }
            if (text.isNotEmpty()) {
                Text(
                    text, color = tint, fontSize = if (small) 14.sp else 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Round icon button (Discord header / chat bar style). */
@Composable
fun IconAction(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = Dc.c.interactive,
    size: Dp = 40.dp,
    background: Color = Color.Transparent,
) {
    Box(
        Modifier.size(size).clip(CircleShape).background(background).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (enabled) tint else tint.copy(alpha = 0.3f), modifier = Modifier.size(if (size < 36.dp) 18.dp else 22.dp))
    }
}

// ── action sheets (Discord mobile menus) ───────────────────────────────

/**
 * Bottom action sheet replacing dropdown menus, like Discord mobile's
 * long-press menus: rows grouped in a rounded card.
 */
@Composable
fun DMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") containerColor: Color = Color.Unspecified,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    val dc = Dc.c
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 36.dp, height = 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f)))
        },
    ) {
        Column(
            modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
        ) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
            }
            CompositionLocalProvider(LocalInMenu provides true) {
                Column(
                    Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.divider),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
fun DMenuItem(text: String, icon: ImageVector?, onClick: () -> Unit, danger: Boolean = false, enabled: Boolean = true) {
    val dc = Dc.c
    val color = (if (danger) dc.danger else dc.header).let { if (enabled) it else it.copy(alpha = 0.4f) }
    Row(
        Modifier
            .fillMaxWidth()
            .background(dc.bgSecondary)
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        if (icon != null) Icon(icon, null, tint = if (danger) color else dc.interactive.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.size(22.dp))
    }
}

@Composable
fun MenuDivider() {
    if (LocalInMenu.current) return
    HorizontalDivider(color = Dc.c.divider, thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))
}

/**
 * Actions of a list element ("box"), inline in its header like Discohook:
 * edit (JSON), duplicate, delete, and ⋯ for moving and extra entries.
 */
@Composable
fun ItemActions(
    index: Int,
    count: Int,
    onMove: (Int, Int) -> Unit,
    onDelete: () -> Unit,
    onDuplicate: (() -> Unit)? = null,
    canDuplicate: Boolean = true,
    /** Pencil: edits this element's JSON (path + dialog title)… */
    jsonPath: String? = null,
    jsonTitle: String = "JSON",
    /** …or a custom edit action, with its accessibility label. */
    onEdit: (() -> Unit)? = null,
    editLabel: String = "Modifier (JSON)",
    /** Element folded / unfolded with everything inside it (menu ⋯); defaults to [jsonPath]. */
    foldPath: String? = jsonPath,
    /** Name shown when the element has none: the pencil renames it, its JSON moves to the menu. */
    renameDefault: String? = null,
    extra: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit = {},
) {
    val dialogs = LocalDialogs.current
    var menu by remember { mutableStateOf(false) }
    // pencil = rename (as for messages); the JSON editor is in the ⋯ menu
    val rename = if (onEdit == null && jsonPath != null && renameDefault != null) ({ dialogs(EditorDialog.RenameElement(jsonPath, renameDefault)) }) else null
    val edit = onEdit ?: rename ?: jsonPath?.let { p -> { dialogs(EditorDialog.ElementJson(p, jsonTitle)) } }
    if (edit != null) HeaderAction(Icons.Outlined.Edit, if (rename != null) "Renommer" else editLabel, edit)
    if (onDuplicate != null) HeaderAction(Icons.Outlined.ContentCopy, "Dupliquer", onDuplicate, enabled = canDuplicate)
    HeaderAction(Icons.Outlined.Delete, "Supprimer", onDelete)
    HeaderAction(Icons.Rounded.MoreHoriz, "Plus d'actions", { menu = true })
    DMenu(menu, { menu = false }) {
        DMenuItem("Monter", Icons.Rounded.ArrowUpward, { menu = false; onMove(index, index - 1) }, enabled = index > 0)
        MenuDivider()
        DMenuItem("Descendre", Icons.Rounded.ArrowDownward, { menu = false; onMove(index, index + 1) }, enabled = index < count - 1)
        val doc = LocalDoc.current
        if (foldPath != null && doc != null) {
            val parentList = foldPath.split('/').dropLast(1).lastOrNull()
            val keys = boxKeysUnder(doc.at(foldPath), parentList)
            if (keys.isNotEmpty()) {
                // one toggle: everything open → fold it all, otherwise unfold it all
                val open = allBoxesOpen(keys)
                MenuDivider()
                DMenuItem(
                    if (open) "Tout replier" else "Tout déplier", if (open) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                    { menu = false; setBoxesOpen(keys, !open) },
                )
            }
        }
        if (rename != null) {
            MenuDivider()
            // titled with the element's name once it has one ("JSON · Trait fin")
            val name = (doc?.at(jsonPath!!) as? JsonObject)?.str("_name")?.takeIf { it.isNotBlank() }
            val title = if (name != null) "JSON · $name" else jsonTitle
            DMenuItem("Éditer le JSON", Icons.Rounded.DataObject, { menu = false; dialogs(EditorDialog.ElementJson(jsonPath!!, title)) })
        }
        extra { menu = false }
    }
}

/** Small icon button of a box header. */
@Composable
fun HeaderAction(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    val tint = Dc.c.interactive
    Box(
        Modifier.size(32.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = if (enabled) tint else tint.copy(alpha = 0.3f), modifier = Modifier.size(18.dp)) }
}

// ── boxes ──────────────────────────────────────────────────────────────

/**
 * Collapsible, nestable box: the building block of the whole editor.
 * Top-level boxes are 16 dp squircle cards; nested ones alternate surface
 * colours so the hierarchy stays readable. Issues tint the border.
 */
@Composable
fun DBox(
    stateKey: String,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    accent: Color? = null,
    /** Every box starts folded, to keep the editor compact. */
    initiallyOpen: Boolean = false,
    issuePath: String? = null,
    badge: String? = null,
    /** Drag & drop: modifier carrying the drag gesture (long press on the header). */
    dragHandle: Modifier? = null,
    dragging: Boolean = false,
    /** Before the title (an icon, a checkbox…). */
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val dc = Dc.c
    val level = LocalBoxLevel.current
    val lift by animateFloatAsState(if (dragging) 1f else 0f, label = "lift")
    // Keyed by the element's stable key, not by position: survives drag & drop.
    val open = boxOpenStates[stateKey] ?: initiallyOpen
    val setOpen = { v: Boolean -> boxOpenStates[stateKey] = v }
    // header icon: something to fix in here (or deeper); outline: only on the box itself
    val severity = issuePath?.let { severityUnder(it) }
    val own = issuePath?.let { severityAt(it) }
    val shape: Shape = if (level == 0) Shapes.lg else Shapes.md
    val bg = if (level % 2 == 0) dc.bgSecondary else dc.bgPrimary
    val rotation by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    val bringBox = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    if (issuePath != null) {
        LaunchedEffect(issuePath) {
            androidx.compose.runtime.snapshotFlow { IssueNav.target }.collect { target ->
                if (target != issuePath) return@collect
                kotlinx.coroutines.delay(450) // a field of this path goes first
                if (IssueNav.target != issuePath) return@collect
                IssueNav.target = null
                setOpen(true)
                bringBox.bringIntoView()
            }
        }
    }
    Column(
        modifier
            .bringIntoViewRequester(bringBox)
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = 1f + 0.02f * lift
                scaleY = 1f + 0.02f * lift
            }
            .shadow((10 * lift).dp, shape, clip = false)
            .then(
                when {
                    dragging -> Modifier.border(2.dp, dc.brand, shape)
                    own == Severity.ERROR -> Modifier.fieldOutline(true, shape)
                    own == Severity.WARNING -> Modifier.border(1.dp, dc.warning.copy(alpha = 0.7f), shape)
                    else -> Modifier.border(1.dp, dc.border, shape)
                },
            )
            .clip(shape)
            .background(bg)
            .then(
                if (accent != null) Modifier.drawBehind {
                    drawRoundRect(accent, size = Size(4.dp.toPx(), size.height), cornerRadius = CornerRadius(2.dp.toPx()))
                } else Modifier,
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                // Long press anywhere on the header drags the element (when reorderable).
                .then(dragHandle ?: Modifier)
                .clickable { setOpen(!open) }
                .padding(start = if (accent != null) 10.dp else 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp)
                .heightIn(min = if (level == 0) 44.dp else 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Open / close arrow, on the left
            Icon(
                Icons.Rounded.ExpandMore, if (open) "Replier" else "Déplier",
                tint = if (dragging) dc.brand else dc.interactive,
                modifier = Modifier.padding(horizontal = 4.dp).size(22.dp).rotate(rotation),
            )
            Spacer(Modifier.width(4.dp))
            if (leading != null) {
                leading()
                Spacer(Modifier.width(10.dp))
            }
            BoxWithConstraints(Modifier.weight(1f)) {
            // the badge (V2, MODIF…) keeps its room: the title ellipsizes first
            val badgeRoom = if (badge != null) (6 + 10 + badge.length * 7).dp else 0.dp
            val titleMax = (maxWidth - badgeRoom).coerceAtLeast(0.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = dc.header,
                    fontSize = if (level == 0) 16.sp else 15.sp,
                    fontWeight = if (level == 0) FontWeight.Bold else FontWeight.SemiBold,
                    // The title has priority; the subtitle takes what is left.
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = titleMax),
                )
                if (badge != null) {
                    Spacer(Modifier.width(6.dp))
                    Badge(badge)
                }
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        subtitle, color = dc.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            }
            if (severity != null) {
                Icon(
                    if (severity == Severity.ERROR) Icons.Rounded.Error else Icons.Rounded.Warning, null,
                    tint = if (severity == Severity.ERROR) dc.danger else dc.warning,
                    modifier = Modifier.padding(horizontal = 4.dp).size(18.dp),
                )
            }
            actions()
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            CompositionLocalProvider(LocalBoxLevel provides level + 1) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
            }
        }
    }
}

/** Open/closed state of every box, by key (process lifetime). */
private val boxOpenStates = androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>()

/** Unfolds boxes from outside (e.g. "Connecter un bot" from a sheet). */
fun openBoxes(vararg keys: String) { for (k in keys) boxOpenStates[k] = true }

/** The document, for menus that fold / unfold an element and everything inside it. */
val LocalDoc = androidx.compose.runtime.staticCompositionLocalOf<kotlinx.serialization.json.JsonElement?> { null }

/**
 * Keys of every foldable box in and under [el]: each element's own box and
 * its sub-boxes (Fil, Fichiers, Options, Sondage for a message; Auteur,
 * Corps, Champs, Images, Pied de page for an embed; Modal for a button).
 * Texts inside a section are not boxes and are left out.
 */
fun boxKeysUnder(el: kotlinx.serialization.json.JsonElement?, listName: String? = null, parentType: Long? = null): List<String> {
    val out = mutableListOf<String>()
    fun keyOf(o: kotlinx.serialization.json.JsonObject) = (o["_key"] ?: o["_id"])?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    fun walk(e: kotlinx.serialization.json.JsonElement?, list: String?, parentT: Long?) {
        when (e) {
            is kotlinx.serialization.json.JsonObject -> {
                val k = keyOf(e)
                val type = e.long("type")
                val isSectionText = list == "components" && (parentT == CT.SECTION.toLong() || parentT == CT.SECTION_V2.toLong())
                if (k != null && !isSectionText && list != "answers") {
                    out += k
                    when (list) {
                        "messages" -> {
                            out += listOf("$k-thread", "$k-files", "$k-options")
                            if (e.child("data")?.isV2() != true) out += "$k-poll"
                        }
                        "embeds" -> out += listOf("$k-author", "$k-body", "$k-fields", "$k-images", "$k-footer")
                    }
                    if (e.has("_modal")) out += "$k-modal"
                }
                for ((name, v) in e) walk(v, name, type ?: parentT)
            }
            is kotlinx.serialization.json.JsonArray -> e.forEach { walk(it, list, parentT) }
            else -> {}
        }
    }
    walk(el, listName, parentType)
    return out
}

/** True when every one of these boxes is open (the toggle then folds them). */
fun allBoxesOpen(keys: Collection<String>): Boolean = keys.isNotEmpty() && keys.all { boxOpenStates[it] == true }

/** Folds or unfolds these boxes at once. */
fun setBoxesOpen(keys: Collection<String>, open: Boolean) { for (k in keys) boxOpenStates[k] = open }

/** Every box of the editor, the Intégrations card included. */
fun allEditorBoxes(doc: kotlinx.serialization.json.JsonElement?, hasWebhooks: Boolean): List<String> =
    listOf("connections", "targets", "bots") + (if (hasWebhooks) listOf("webhook-profile") else emptyList()) + boxKeysUnder(doc)

/** Open state of a foldable element that is not a DBox (same memory, so "Corriger" can open it). */
fun isBoxOpen(key: String): Boolean = boxOpenStates[key] ?: false
fun setBoxOpen(key: String, open: Boolean) { boxOpenStates[key] = open }

/**
 * Drag & drop list of boxes (long press on a header). Each move is applied
 * to the document as one undo step when the item is dropped.
 *
 * Items are keyed by their stable editor key, so after a drop they move to
 * their new place without being recreated: no flash, no image reload.
 */
@Composable
fun <T> ReorderBoxes(
    items: List<T>,
    itemKey: (T) -> String,
    arrayPath: String,
    vm: AppViewModel,
    spacing: Dp = 10.dp,
    content: @Composable (index: Int, item: T, handle: Modifier, dragging: Boolean) -> Unit,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val spacingPx = with(androidx.compose.ui.platform.LocalDensity.current) { spacing.toPx() }
    val keys = items.map(itemKey)
    val latestKeys by rememberUpdatedState(keys)
    // Layout of every item in the column: key → (top, height)
    val bounds = remember { mutableMapOf<String, Pair<Float, Int>>() }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // Dropped item: glides from where it was released to its new slot.
    val settle = remember { androidx.compose.animation.core.Animatable(0f) }
    var settlingKey by remember { mutableStateOf<String?>(null) }

    fun targetIndex(): Int {
        val k = draggingKey ?: return -1
        val from = latestKeys.indexOf(k)
        val (top, height) = bounds[k] ?: return from
        val center = top + dragOffset + height / 2f
        var to = from
        latestKeys.forEachIndexed { i, other ->
            if (other == k) return@forEachIndexed
            val (t, hgt) = bounds[other] ?: return@forEachIndexed
            val mid = t + hgt / 2f
            if (i > from && center > mid) to = maxOf(to, i)
            if (i < from && center < mid) to = minOf(to, i)
        }
        return to
    }

    val from = draggingKey?.let { keys.indexOf(it) } ?: -1
    val to = if (from >= 0) targetIndex() else -1
    val draggedHeight = draggingKey?.let { bounds[it]?.second }?.toFloat() ?: 0f
    var lastTarget by remember { mutableIntStateOf(-1) }
    LaunchedEffect(to) {
        if (to >= 0 && lastTarget >= 0 && to != lastTarget) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        lastTarget = to
    }

    Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
        items.forEachIndexed { index, item ->
            val k = keys[index]
            key(k) {
                val isDragging = k == draggingKey
                // Neighbours make room for the dragged item.
                val shiftTarget = when {
                    from < 0 || isDragging -> 0f
                    index in (from + 1)..to -> -(draggedHeight + spacingPx)
                    index in to until from -> draggedHeight + spacingPx
                    else -> 0f
                }
                val shift by animateFloatAsState(
                    shiftTarget,
                    // back to 0 instantly when the drop reorders the list (the layout moved them)
                    animationSpec = if (from < 0) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(stiffness = 600f),
                    label = "shift",
                )
                val handle = Modifier.pointerInput(k) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            draggingKey = k; dragOffset = 0f
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        },
                        onDragEnd = {
                            val f = latestKeys.indexOf(k)
                            val t = targetIndex()
                            if (f >= 0 && t >= 0 && t != f) {
                                // where the item is now vs. where its slot will be
                                val (top, h) = bounds[k] ?: (0f to 0)
                                val (tTop, tH) = bounds[latestKeys[t]] ?: (0f to 0)
                                val newTop = if (t > f) tTop + tH - h else tTop
                                val start = top + dragOffset - newTop
                                draggingKey = null; dragOffset = 0f
                                settlingKey = k
                                scope.launch { settle.snapTo(start); settle.animateTo(0f, androidx.compose.animation.core.spring(stiffness = 700f)); settlingKey = null }
                                vm.move(arrayPath, f, t)
                            } else {
                                settlingKey = k
                                val start = dragOffset
                                draggingKey = null; dragOffset = 0f
                                scope.launch { settle.snapTo(start); settle.animateTo(0f, androidx.compose.animation.core.spring(stiffness = 700f)); settlingKey = null }
                            }
                        },
                        onDragCancel = { draggingKey = null; dragOffset = 0f },
                    ) { change, amount ->
                        change.consume()
                        dragOffset += amount.y
                    }
                }
                Box(
                    Modifier
                        .onGloballyPositioned { bounds[k] = it.positionInParent().y to it.size.height }
                        .zIndex(if (isDragging || k == settlingKey) 1f else 0f)
                        .graphicsLayer {
                            translationY = when {
                                isDragging -> dragOffset
                                k == settlingKey -> settle.value
                                else -> shift
                            }
                        },
                ) { content(index, item, handle, isDragging) }
            }
        }
    }
}

@Composable
fun Badge(text: String, color: Color = Dc.c.brand) {
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(color).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
    }
}

/** Field caption: sentence case, like Discord's current forms. */
@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier, required: Boolean = false, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Dc.c.headerSecondary)
        if (required) {
            // like Discohook: a small italic mark next to the label
            Spacer(Modifier.width(6.dp))
            Text("requis", fontSize = 12.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = Dc.c.muted)
        }
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

/** Error shown inside a dialog (toasts would be hidden behind it). */
@Composable
fun ErrorBox(message: String?) {
    if (message.isNullOrBlank()) return
    val dc = Dc.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.md)
            .background(dc.danger.copy(alpha = 0.12f))
            .border(1.dp, dc.danger.copy(alpha = 0.6f), Shapes.md)
            .padding(12.dp),
    ) {
        Icon(Icons.Rounded.Error, null, tint = dc.danger, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(message, color = dc.text, fontSize = 14.sp, lineHeight = 18.sp)
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Dc.c.muted) {
    Text(text, modifier = modifier, fontSize = 13.sp, lineHeight = 17.sp, color = color)
}

// ── inputs ─────────────────────────────────────────────────────────────

/**
 * Discord-style text input. Keeps its own cursor state so the round-trip
 * through the Rust engine never makes the cursor jump.
 */
@Composable
fun DField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String?,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLength: Int? = null,
    error: Issue? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    monospace: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    onDone: (() -> Unit)? = null,
    /** Message / place this field belongs to. */
    rich: RichTarget? = null,
    /** Message-writing field: shows the media, @ and emoji tools. */
    tools: Boolean = false,
    /** Only the emoji tool (embed titles: no files, no mentions there). */
    emojiTool: Boolean = false,
    secret: Boolean = false,
    /** Discord refuses the message without it: "requis" next to the label, counter always shown. */
    required: Boolean = false,
    /** Text Discord renders as markdown: shown live with its formatting. */
    markdown: MdLevel? = null,
    /** Document path: "go to the problem" lands here and puts the cursor in the field. */
    navPath: String? = null,
    /** Multi-line field with a grip in its bottom-right corner to make it taller (vertical only). */
    resizable: Boolean = false,
) {
    val dc = Dc.c
    // height chosen with the resize grip (dp, 0 = natural), kept per field
    var resizedTo by androidx.compose.runtime.saveable.rememberSaveable(navPath ?: label ?: placeholder) { mutableFloatStateOf(0f) }
    var boxHeightPx by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val mdTransform = remember(markdown, dc) { markdown?.let { MarkdownTransformation(it, dc) } }
    // the text's layout, to draw code blocks, quote bars… behind it
    var textLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    // the field's edges in the text's coordinates: code blocks go edge to
    // edge. Relative, so it doesn't change (nor redraws) while the page scrolls.
    val fieldCoords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    var fieldEdges by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) {
        if (value != tfv.text) tfv = TextFieldValue(value, TextRange(value.length))
    }
    val latestOnChange by rememberUpdatedState(onValueChange)
    val richActions = LocalRichActions.current
    val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    val bringField = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    if (navPath != null) {
        // watches the target without restarting when it is consumed
        LaunchedEffect(navPath) {
            androidx.compose.runtime.snapshotFlow { IssueNav.target }.collect { target ->
                if (target != navPath) return@collect
                IssueNav.target = null
                kotlinx.coroutines.delay(150) // boxes still opening
                bringField.bringIntoView()
                UserInput.started = true
                runCatching { focusRequester.requestFocus() }
                // the boxes finish unfolding and the keyboard shrinks the
                // screen: keep the field in sight through both
                repeat(3) {
                    kotlinx.coroutines.delay(300)
                    bringField.bringIntoView()
                }
            }
        }
    }
    val myId = remember { ++fieldIds }
    val active = remember(rich, label) {
        ActiveField(
            id = myId, label = label, rich = rich,
            text = { tfv.text },
            insert = { t ->
                val sel = tfv.selection
                val start = sel.min.coerceIn(0, tfv.text.length)
                val end = sel.max.coerceIn(0, tfv.text.length)
                val next = tfv.text.replaceRange(start, end, t)
                tfv = TextFieldValue(next, TextRange(start + t.length))
                latestOnChange(next)
            },
            focus = { runCatching { focusRequester.requestFocus() } },
        )
    }
    val count = remember(tfv.text) { tfv.text.discordLength() }
    val over = maxLength != null && count > maxLength
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Without a label, the counter goes inside the field (no empty line above it).
        val showCounter = maxLength != null && (count > maxLength * 0.7 || over)
        if (label != null) {
            FieldLabel(label, required = required) {
                if (maxLength != null && (required || count > maxLength * 0.7 || over)) {
                    Text(
                        "$count/$maxLength", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (over) dc.danger else dc.muted,
                    )
                }
            }
        }
        val isErr = error?.severity == Severity.ERROR
        BasicTextField(
            value = tfv,
            onValueChange = { nv ->
                val changed = nv.text != tfv.text
                tfv = nv
                if (changed) onValueChange(nv.text)
            },
            modifier = Modifier
                .focusProperties { canFocus = UserInput.started }
                .focusRequester(focusRequester)
                .bringIntoViewRequester(bringField),
            singleLine = singleLine,
            minLines = minLines,
            // grows with its text (no inner scrolling: the page scrolls, and what is
            // drawn behind the text — code blocks, quotes — stays aligned)
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Default,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone?.invoke() }),
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = dc.text,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontSize = if (monospace) 13.sp else 16.sp,
            ),
            cursorBrush = SolidColor(dc.brand),
            onTextLayout = { textLayout = it },
            visualTransformation = when {
                secret -> androidx.compose.ui.text.input.PasswordVisualTransformation()
                mdTransform != null -> mdTransform
                else -> androidx.compose.ui.text.input.VisualTransformation.None
            },
            decorationBox = { inner ->
                val showTools = (tools || emojiTool) && rich != null && richActions != null
                val toolsLeft = LocalToolsLeft.current
                // Writing tools: top-right of the field (top-left for left-handed
                // users), on the text's first line, never on a line of their own.
                val toolsRow: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tools) {
                            InputTool(Icons.Rounded.PermMedia, "Importer un fichier ou un média") { richActions?.openImport(active) }
                            InputTool(Icons.Rounded.AlternateEmail, "Mentionner") { richActions?.openMentions(active) }
                        }
                        InputTool(Icons.Rounded.EmojiEmotions, "Emoji") { richActions?.openEmojis(active) }
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .then(if (resizable && resizedTo > 0f) Modifier.heightIn(min = resizedTo.dp) else Modifier)
                        .onSizeChanged { boxHeightPx = it.height }
                        .then(if (mdTransform != null) Modifier.onGloballyPositioned { fieldCoords[0] = it } else Modifier)
                        .fieldOutline(isErr || over, Shapes.md)
                        .clip(Shapes.md)
                        .background(dc.input),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = if (showTools && toolsLeft) 4.dp else 14.dp,
                                end = if (showTools && !toolsLeft) 4.dp else 14.dp,
                                top = if (showTools) 4.dp else 12.dp,
                                bottom = if (resizable) 16.dp else 12.dp,
                            ),
                        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                    ) {
                        if (showTools && toolsLeft) { toolsRow(); Spacer(Modifier.width(6.dp)) }
                        if (leading != null) {
                            leading(); Spacer(Modifier.width(8.dp))
                        }
                        // text: top left, its first line level with the tools
                        Box(
                            Modifier.weight(1f).padding(top = if (showTools) 6.dp else 0.dp).then(
                                if (mdTransform == null || secret) Modifier
                                else Modifier
                                    .onGloballyPositioned { text ->
                                        fieldCoords[0]?.takeIf { it.isAttached }?.let { f ->
                                            val r = text.localBoundingBoxOf(f, clipBounds = false)
                                            fieldEdges = r.left to r.right
                                        }
                                    }
                                    .drawBehind {
                                        textLayout?.let {
                                            val edge = 6.dp.toPx()
                                            val edges = fieldEdges
                                            drawMarkdownDecorations(
                                                it, mdTransform.decorations, dc,
                                                blockLeft = edges?.let { e -> e.first + edge } ?: -7.dp.toPx(),
                                                blockRight = edges?.let { e -> e.second - edge } ?: (size.width + 4.dp.toPx()),
                                            )
                                        }
                                    },
                            ),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            if (tfv.text.isEmpty() && placeholder != null) {
                                Text(placeholder, color = dc.muted, fontSize = 16.sp, maxLines = if (singleLine) 1 else 3)
                            }
                            inner()
                        }
                        if (label == null && showCounter) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "$count/$maxLength", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (over) dc.danger else dc.muted,
                                modifier = Modifier.padding(top = if (showTools) 8.dp else 0.dp),
                            )
                        }
                        if (trailing != null) {
                            Spacer(Modifier.width(4.dp)); trailing()
                        }
                        if (showTools && !toolsLeft) { Spacer(Modifier.width(6.dp)); toolsRow() }
                    }
                    if (resizable) {
                        ResizeGrip(
                            Modifier.align(Alignment.BottomEnd),
                            onDrag = { dy ->
                                // from the height on screen: never shorter than the text
                                // (the box keeps its content height), no lag when it stops
                                val current = maxOf(resizedTo, with(density) { boxHeightPx.toDp().value })
                                resizedTo = (current + with(density) { dy.toDp().value }).coerceAtLeast(1f)
                            },
                            onReset = { resizedTo = 0f },
                        )
                    }
                }
            },
        )
        if (error != null) {
            Text(error.message, fontSize = 13.sp, lineHeight = 16.sp, color = if (isErr) dc.danger else dc.warning)
        }
    }
}

/** Writing tools (file, mention, emoji) on the left of text inputs (setting). */
val LocalToolsLeft = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
private fun InputTool(icon: ImageVector, description: String, onClick: () -> Unit) {
    val dc = Dc.c
    Box(
        Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = dc.interactive, modifier = Modifier.size(20.dp)) }
}

/**
 * Textarea resizer: diagonal grip lines in the bottom-right corner; drag
 * it down (or up) to change the field's height, vertically only. A
 * double tap goes back to the natural height.
 */
@Composable
private fun ResizeGrip(modifier: Modifier, onDrag: (Float) -> Unit, onReset: () -> Unit) {
    val dc = Dc.c
    val color = dc.interactive.copy(alpha = 0.6f)
    Box(
        modifier
            .size(28.dp)
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onReset() }) }
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dy -> change.consume(); onDrag(dy) }
            }
            .drawBehind {
                val inset = 5.dp.toPx()
                val w = 1.5.dp.toPx()
                val right = size.width - inset
                val bottom = size.height - inset
                // two diagonals, like a browser's textarea corner
                for (len in listOf(10.dp.toPx(), 5.5.dp.toPx())) {
                    drawLine(color, androidx.compose.ui.geometry.Offset(right - len, bottom), androidx.compose.ui.geometry.Offset(right, bottom - len), strokeWidth = w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            },
    )
}

/** A [DField] bound to a JSON Pointer of the document. */
@Composable
fun PathField(
    vm: AppViewModel,
    path: String,
    value: String?,
    label: String?,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLength: Int? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    trailing: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    tools: Boolean = false,
    required: Boolean = false,
    markdown: MdLevel? = null,
    resizable: Boolean = false,
    emojiTool: Boolean = false,
) {
    DField(
        rich = Regex("^/messages/(\\d+)/").find(path)?.let { RichTarget(it.groupValues[1].toInt(), path) },
        tools = tools,
        emojiTool = emojiTool,
        required = required,
        markdown = markdown,
        navPath = path,
        resizable = resizable,
        value = value ?: "",
        onValueChange = { vm.setText(path, it) },
        label = label,
        modifier = modifier,
        placeholder = placeholder,
        singleLine = singleLine,
        minLines = minLines,
        maxLength = maxLength,
        error = issueAt(path),
        keyboardType = keyboardType,
        trailing = trailing,
        leading = leading,
    )
}

@Composable
fun DSwitch(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    /** Before the title. */
    icon: ImageVector? = null,
    /** Instead of [subtitle], when it needs more than text. */
    subtitleContent: (@Composable () -> Unit)? = null,
) {
    val dc = Dc.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Shapes.sm)
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (checked) dc.header else dc.interactive, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = if (enabled) dc.header else dc.muted)
            if (subtitleContent != null) subtitleContent() else if (subtitle != null) Hint(subtitle)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = dc.brand,
                checkedThumbColor = Color.White,
                checkedBorderColor = dc.brand,
                uncheckedTrackColor = dc.btnSecondary,
                uncheckedThumbColor = Color.White,
                uncheckedBorderColor = dc.btnSecondary,
            ),
        )
    }
}

/** Discord-style slider: round white thumb, rounded track (optional gradient). */
@Composable
fun DSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    trackBrush: androidx.compose.ui.graphics.Brush? = null,
) {
    val dc = Dc.c
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        thumb = {
            Box(
                Modifier.size(22.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(Color.White),
            )
        },
        track = { st ->
            val span = (st.valueRange.endInclusive - st.valueRange.start).takeIf { it > 0f } ?: 1f
            val frac = ((st.value - st.valueRange.start) / span).coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)
                    .then(if (trackBrush != null) Modifier.background(trackBrush) else Modifier.background(dc.btnSecondary)),
            ) {
                if (trackBrush == null) Box(Modifier.fillMaxWidth(frac).fillMaxHeight().clip(CircleShape).background(dc.brand))
            }
        },
    )
}

/** Pill chips (single choice). */
@Composable
fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    colorFor: ((T) -> Color)? = null,
    /** Pills by default; [ComponentShape] for Discord component choices. */
    shape: Shape = CircleShape,
    /** Equal-width grid of this many chips per row, instead of chips that wrap where they fall. */
    columns: Int? = null,
) {
    val dc = Dc.c
    FlowRow(
        modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = columns ?: Int.MAX_VALUE,
    ) {
        for ((value, label) in options) {
            val sel = value == selected
            val active = colorFor?.invoke(value) ?: dc.brand
            Box(
                (if (columns != null) Modifier.weight(1f) else Modifier)
                    .clip(shape)
                    .background(if (sel) active else dc.btnSecondary)
                    .clickable { onSelect(value) }
                    // a grid cell is narrow: less side padding, always one line
                    .padding(horizontal = if (columns != null) 4.dp else 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (sel) Color.White else dc.header, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
fun <T> DSelect(
    label: String?,
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Choisir…",
) {
    val dc = Dc.c
    var open by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) FieldLabel(label)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Shapes.md)
                .background(dc.input)
                .border(1.dp, dc.border, Shapes.md)
                .clickable { open = true }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val text = options.firstOrNull { it.first == selected }?.second
            Text(text ?: placeholder, color = if (text == null) dc.muted else dc.text, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1)
            Icon(Icons.Rounded.UnfoldMore, null, tint = dc.interactive)
        }
    }
    DMenu(open, { open = false }, title = label) {
        options.forEachIndexed { i, (v, l) ->
            if (i > 0) MenuDivider()
            DMenuItem(l, if (v == selected) Icons.Rounded.Check else null, { open = false; onSelect(v) })
        }
    }
}

/** People are circles. */
@Composable
fun Avatar(url: String?, size: Dp, modifier: Modifier = Modifier) {
    AsyncImage(
        model = url?.takeIf { it.isNotBlank() } ?: "https://cdn.discordapp.com/embed/avatars/0.png",
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(CircleShape).background(Dc.c.bgTertiary),
    )
}

/** Things (servers, apps, files) are squircles. */
@Composable
fun ThingIcon(icon: ImageVector, size: Dp = 40.dp, background: Color = Dc.c.brand, tint: Color = Color.White) {
    Box(Modifier.size(size).clip(SquircleShape(size * 0.3f)).background(background), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
fun DDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmKind: BtnKind = BtnKind.BRAND,
    dismissText: String = "Annuler",
    loading: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dc = Dc.c
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = dc.bgFloating,
        titleContentColor = dc.header,
        textContentColor = dc.text,
        shape = Shapes.xl,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        },
        confirmButton = {
            if (confirmText != null && onConfirm != null) {
                DButton(confirmText, onConfirm, kind = confirmKind, enabled = confirmEnabled, loading = loading)
            }
        },
        dismissButton = { DButton(dismissText, onDismiss, kind = BtnKind.SECONDARY) },
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String = "Confirmer",
    danger: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DDialog(
        title = title, onDismiss = onDismiss, confirmText = confirm,
        onConfirm = { onConfirm(); onDismiss() },
        confirmKind = if (danger) BtnKind.DANGER else BtnKind.BRAND,
    ) { Text(text, fontSize = 16.sp) }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 6.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Dc.c.muted, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun AddRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** Grouped settings list (Discord mobile "You" tab style). */
@Composable
fun SettingsGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) SectionTitle(title, Modifier.padding(bottom = 8.dp, start = 4.dp))
        Column(Modifier.fillMaxWidth().clip(Shapes.lg).background(Dc.c.bgSecondary), content = content)
    }
}

@Composable
fun SettingsRow(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    value: String? = null,
    danger: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val dc = Dc.c
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (danger) dc.danger else dc.interactive, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) dc.danger else dc.header, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Hint(subtitle)
        }
        if (value != null) Text(value, color = dc.muted, fontSize = 15.sp)
        if (trailing != null) trailing()
        else if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = dc.interactive)
    }
}
