@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.discoapphooks.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.discoapphooks.ui.theme.Dc
import app.discoapphooks.ui.theme.Shapes
import java.util.Calendar
import java.util.TimeZone

/** Local date + time being edited (month is 0-based, like Calendar). */
private data class Moment(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int) {
    fun toMillis(): Long = Calendar.getInstance().apply {
        set(year, month, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** The Material date picker works with UTC midnights. */
    fun utcDay(): Long = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear(); set(year, month, day)
    }.timeInMillis

    companion object {
        fun of(millis: Long): Moment {
            val c = Calendar.getInstance().apply { timeInMillis = millis }
            return Moment(c[Calendar.YEAR], c[Calendar.MONTH], c[Calendar.DAY_OF_MONTH], c[Calendar.HOUR_OF_DAY], c[Calendar.MINUTE])
        }
    }
}

/**
 * Date & time picker sheet for embed timestamps: live Discord preview,
 * quick presets, a calendar and a clock (24 h or 12 h like the system).
 */
@Composable
fun DateTimePickerSheet(initialMillis: Long, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val dc = Dc.c
    val ctx = LocalContext.current
    val is24h = remember { android.text.format.DateFormat.is24HourFormat(ctx) }
    var moment by remember { mutableStateOf(Moment.of(initialMillis)) }
    // Presets rebuild the pickers with the new value.
    var generation by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) } // 0 = date, 1 = heure

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = dc.solid(dc.bgSecondaryAlt),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(CircleShape).background(dc.interactive.copy(alpha = 0.4f))) },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Horodatage", style = MaterialTheme.typography.titleLarge)
                // ── live preview, as Discord shows it in the footer
                val ms = moment.toMillis()
                Row(
                    Modifier.fillMaxWidth().clip(Shapes.lg).background(dc.bgSecondary).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(40.dp).clip(Shapes.md).background(dc.brand.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Schedule, null, tint = dc.brand, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(formatDiscordTimestamp(ms / 1000, "F"), color = dc.header, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(formatDiscordTimestamp(ms / 1000, "R"), color = dc.muted, fontSize = 13.sp)
                    }
                }
                // ── presets
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun preset(label: String, icon: ImageVector, millis: () -> Long) = label to (icon to millis)
                    val presets = listOf(
                        preset("Maintenant", Icons.Rounded.Bolt) { System.currentTimeMillis() },
                        preset("Dans 1 h", Icons.Rounded.MoreTime) { System.currentTimeMillis() + 3_600_000 },
                        preset("Demain 9:00", Icons.Rounded.WbSunny) {
                            Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0) }.timeInMillis
                        },
                        preset("Dans 1 semaine", Icons.Rounded.DateRange) { System.currentTimeMillis() + 7 * 86_400_000L },
                    )
                    for ((label, pair) in presets) {
                        val (icon, millis) = pair
                        Row(
                            Modifier.clip(CircleShape).background(dc.btnSecondary)
                                .clickable { moment = Moment.of(millis()); generation++ }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, tint = dc.header, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(label, color = dc.header, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                // ── date / time switch
                Row(
                    Modifier.fillMaxWidth().clip(CircleShape).background(dc.bgSecondary).padding(4.dp),
                ) {
                    val timeText = "%02d:%02d".format(
                        if (is24h) moment.hour else (moment.hour % 12).let { if (it == 0) 12 else it }, moment.minute,
                    ) + if (is24h) "" else if (moment.hour < 12) " AM" else " PM"
                    for ((i, item) in listOf(
                        Triple("Date", Icons.Rounded.CalendarMonth, formatDiscordTimestamp(moment.toMillis() / 1000, "d")),
                        Triple("Heure", Icons.Rounded.Schedule, timeText),
                    ).withIndex()) {
                        val sel = tab == i
                        Row(
                            Modifier.weight(1f).clip(CircleShape).background(if (sel) dc.brand else Color.Transparent)
                                .clickable { tab = i }.padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(item.second, null, tint = if (sel) Color.White else dc.interactive, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(item.third, color = if (sel) Color.White else dc.header, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                        }
                    }
                }
            }
            AnimatedContent(
                tab, label = "tab",
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally { it / 4 * dir } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 * dir } + fadeOut())
                },
            ) { t ->
                key(generation) {
                    if (t == 0) DatePane(moment) { y, m, d -> moment = moment.copy(year = y, month = m, day = d) }
                    else TimePane(moment, is24h) { h, mi -> moment = moment.copy(hour = h, minute = mi) }
                }
            }
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DButton("Annuler", onDismiss, kind = BtnKind.SECONDARY, modifier = Modifier.weight(1f))
                DButton("Appliquer", { onPick(moment.toMillis()) }, icon = Icons.Rounded.Check, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun DatePane(moment: Moment, onChange: (Int, Int, Int) -> Unit) {
    val dc = Dc.c
    val state = rememberDatePickerState(initialSelectedDateMillis = moment.utcDay(), initialDisplayMode = DisplayMode.Picker)
    LaunchedEffect(state.selectedDateMillis) {
        val sel = state.selectedDateMillis ?: return@LaunchedEffect
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = sel }
        onChange(c[Calendar.YEAR], c[Calendar.MONTH], c[Calendar.DAY_OF_MONTH])
    }
    DatePicker(
        state,
        modifier = Modifier.fillMaxWidth(),
        title = null,
        headline = null,
        showModeToggle = false,
        colors = DatePickerDefaults.colors(
            containerColor = Color.Transparent,
            weekdayContentColor = dc.muted,
            subheadContentColor = dc.headerSecondary,
            navigationContentColor = dc.interactive,
            yearContentColor = dc.text,
            currentYearContentColor = dc.brand,
            selectedYearContentColor = Color.White,
            selectedYearContainerColor = dc.brand,
            dayContentColor = dc.text,
            disabledDayContentColor = dc.muted,
            selectedDayContentColor = Color.White,
            selectedDayContainerColor = dc.brand,
            todayContentColor = dc.brand,
            todayDateBorderColor = dc.brand,
            dividerColor = dc.divider,
        ),
    )
}

@Composable
private fun TimePane(moment: Moment, is24h: Boolean, onChange: (Int, Int) -> Unit) {
    val dc = Dc.c
    val state = rememberTimePickerState(initialHour = moment.hour, initialMinute = moment.minute, is24Hour = is24h)
    LaunchedEffect(state.hour, state.minute) { onChange(state.hour, state.minute) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        TimePicker(
            state,
            colors = TimePickerDefaults.colors(
                clockDialColor = dc.bgSecondary,
                clockDialSelectedContentColor = Color.White,
                clockDialUnselectedContentColor = dc.text,
                selectorColor = dc.brand,
                containerColor = dc.solid(dc.bgSecondaryAlt),
                periodSelectorBorderColor = dc.border,
                periodSelectorSelectedContainerColor = dc.brand,
                periodSelectorUnselectedContainerColor = Color.Transparent,
                periodSelectorSelectedContentColor = Color.White,
                periodSelectorUnselectedContentColor = dc.text,
                timeSelectorSelectedContainerColor = dc.brand,
                timeSelectorUnselectedContainerColor = dc.bgSecondary,
                timeSelectorSelectedContentColor = Color.White,
                timeSelectorUnselectedContentColor = dc.header,
            ),
        )
    }
}
