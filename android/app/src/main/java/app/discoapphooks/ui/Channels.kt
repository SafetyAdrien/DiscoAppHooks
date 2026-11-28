@file:OptIn(ExperimentalMaterial3Api::class)

package app.discoapphooks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.R
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import uniffi.discohook_core.GuildChannel
import uniffi.discohook_core.GuildData

/** Discord's own channel glyph for a channel type, private and NSFW variants included. */
fun channelIconRes(kind: UInt, private: Boolean = false, nsfw: Boolean = false): Int = when (kind) {
    2u -> when { private -> R.drawable.ic_ch_voice_private; nsfw -> R.drawable.ic_ch_voice_nsfw; else -> R.drawable.ic_ch_voice }
    5u -> when { private -> R.drawable.ic_ch_announcement_private; nsfw -> R.drawable.ic_ch_announcement_nsfw; else -> R.drawable.ic_ch_announcement }
    13u -> if (private) R.drawable.ic_ch_stage_private else R.drawable.ic_ch_stage
    15u -> when { private -> R.drawable.ic_ch_forum_private; nsfw -> R.drawable.ic_ch_forum_nsfw; else -> R.drawable.ic_ch_forum }
    16u -> when { private -> R.drawable.ic_ch_media_private; nsfw -> R.drawable.ic_ch_media_nsfw; else -> R.drawable.ic_ch_media }
    else -> when { private -> R.drawable.ic_ch_text_private; nsfw -> R.drawable.ic_ch_text_nsfw; else -> R.drawable.ic_ch_text }
}

@Composable
fun ChannelIcon(c: GuildChannel, size: Dp = 20.dp, tint: Color = Dc.c.interactive) {
    Icon(painterResource(channelIconRes(c.kind, c.private, c.nsfw)), null, tint = tint, modifier = Modifier.size(size))
}

/** Channels that can receive webhook messages, in Discord's order (by category). */
fun sendableChannels(g: GuildData): List<Pair<String?, List<GuildChannel>>> {
    val byParent = g.channels.filter { it.webhookCapable }.groupBy { it.parentId }
    val categories = listOf<Pair<String?, String?>>(null to null) +
        g.channels.filter { it.kind == 4u }.sortedBy { it.position }.map { it.id to it.name }
    return categories.mapNotNull { (id, name) ->
        byParent[id]?.sortedWith(compareBy({ it.kind == 2u || it.kind == 13u }, { it.position }))?.let { name to it }
    }
}

/**
 * Channel field: shows the chosen channel with its icon; opens a sheet
 * listing every channel by category, with search.
 */
@Composable
fun ChannelPicker(
    label: String?,
    guild: GuildData,
    selected: String?,
    onSelect: (GuildChannel) -> Unit,
    placeholder: String = "Choisir un salon",
) {
    val dc = Dc.c
    var open by remember { mutableStateOf(false) }
    val current = guild.channels.firstOrNull { it.id == selected }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) FieldLabel(label)
        Row(
            Modifier.fillMaxWidth().clip(Shapes.md).background(dc.input).border(1.dp, dc.border, Shapes.md)
                .clickable { open = true }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (current != null) {
                ChannelIcon(current, tint = dc.headerSecondary)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                current?.name ?: placeholder, color = if (current == null) dc.muted else dc.text, fontSize = 16.sp,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Rounded.UnfoldMore, null, tint = dc.interactive)
        }
    }
    if (open) ChannelSheet(guild, selected, { open = false }) { onSelect(it); open = false }
}

@Composable
private fun ChannelSheet(guild: GuildData, selected: String?, onDismiss: () -> Unit, onPick: (GuildChannel) -> Unit) {
    val dc = Dc.c
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    val groups = remember(guild, q) {
        sendableChannels(guild).mapNotNull { (cat, list) ->
            list.filter { q.isEmpty() || it.name.lowercase().contains(q) }.takeIf { it.isNotEmpty() }?.let { cat to it }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).padding(horizontal = 16.dp)) {
            Text(guild.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
            DField(
                query, { query = it }, null, placeholder = "Rechercher un salon",
                leading = { Icon(Icons.Rounded.Search, null, tint = dc.muted, modifier = Modifier.size(20.dp)) },
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (groups.isEmpty()) item { Hint("Aucun salon ne correspond.", Modifier.padding(12.dp)) }
                for ((cat, list) in groups) {
                    if (cat != null) item(key = "cat-$cat") {
                        Text(
                            cat.uppercase(), color = dc.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 8.dp, top = 14.dp, bottom = 4.dp),
                        )
                    }
                    items(list, key = { it.id }) { c ->
                        val sel = c.id == selected
                        Row(
                            Modifier.fillMaxWidth().clip(Shapes.md)
                                .background(if (sel) dc.brand.copy(alpha = 0.16f) else Color.Transparent)
                                .clickable { onPick(c) }.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ChannelIcon(c, tint = if (sel) dc.header else dc.interactive)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                c.name, color = if (sel) dc.header else dc.text, fontSize = 16.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (sel) Icon(Icons.Rounded.Check, null, tint = dc.brand, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}
