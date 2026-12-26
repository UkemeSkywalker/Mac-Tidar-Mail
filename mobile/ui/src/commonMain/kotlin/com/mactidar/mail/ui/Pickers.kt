package com.mactidar.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

internal val monthNames = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
internal val zone get() = TimeZone.currentSystemDefault()
internal fun nowLocal() = Clock.System.now().toLocalDateTime(zone)

internal fun clock(hour: Int, minute: Int = 0): String {
    val h = if (hour % 12 == 0) 12 else hour % 12
    return (if (minute == 0) "$h" else "$h:${minute.toString().padStart(2, '0')}") + if (hour < 12) " AM" else " PM"
}
private fun fullClock(t: LocalTime) = "${if (t.hour % 12 == 0) 12 else t.hour % 12}:${t.minute.toString().padStart(2, '0')} ${if (t.hour < 12) "AM" else "PM"}"
internal fun longDate(d: LocalDate) = "${d.day} ${monthNames[d.month.number - 1]} ${d.year}"
private fun shortDate(d: LocalDate, today: LocalDate) = monthNames[d.month.number - 1].take(3) + " " + d.day + if (d.year != today.year) ", ${d.year}" else ""

/** "10:42 AM", "Yesterday", "Oct 24", as in the inbox designs. */
internal fun listDate(at: Instant): String {
    val t = at.toLocalDateTime(zone); val today = nowLocal().date
    return when (t.date) { today -> fullClock(t.time); today.minus(1, DateTimeUnit.DAY) -> "Yesterday"; else -> shortDate(t.date, today) }
}
internal fun fullDate(at: Instant): String {
    val t = at.toLocalDateTime(zone); val today = nowLocal().date
    return when (t.date) { today -> fullClock(t.time); today.minus(1, DateTimeUnit.DAY) -> "Yesterday, " + fullClock(t.time); else -> shortDate(t.date, today) + ", " + fullClock(t.time) }
}
internal fun untilWords(at: Instant): String {
    val t = at.toLocalDateTime(zone); val today = nowLocal().date
    val time = clock(t.hour, t.minute)
    return when (t.date) {
        today -> time
        today.plus(1, DateTimeUnit.DAY) -> "tomorrow, $time"
        else -> "${dayNames[t.date.dayOfWeek.ordinal]} ${shortDate(t.date, today)}, $time"
    }
}

/** Three choices from the design, skipping "Later today" once it's evening. */
internal class SnoozeChoice(val name: String, val detail: String, val icon: String, val at: Instant)
internal fun snoozeChoices(now: LocalDateTime = nowLocal()): List<SnoozeChoice> {
    fun at(d: LocalDate, h: Int) = LocalDateTime(d, LocalTime(h, 0)).toInstant(zone)
    val later = when { now.hour < 15 -> 18; now.hour < 19 -> 21; else -> null }
    val monday = now.date.plus(7 - now.date.dayOfWeek.ordinal, DateTimeUnit.DAY)
    return listOfNotNull(
        later?.let { SnoozeChoice("Later today", clock(it), "sunny", at(now.date, it)) },
        SnoozeChoice("Tomorrow", "8 AM", "wb_twilight", at(now.date.plus(1, DateTimeUnit.DAY), 8)),
        SnoozeChoice("Next week", "Mon, 8 AM", "next_week", at(monday, 8)),
    )
}

private const val ROW = 44

/** A list that snaps to the row in the middle, like the phone's own date pickers. */
@Composable
internal fun Wheel(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val state = remember { LazyListState(selected.coerceIn(options.indices)) }
    val half = with(LocalDensity.current) { (ROW / 2).dp.toPx() }
    val scope = rememberCoroutineScope()
    val pick by rememberUpdatedState(onSelect)
    val count by rememberUpdatedState(options.size)
    fun middle() = (state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > half) 1 else 0).coerceIn(0, count - 1)
    var current by remember { mutableIntStateOf(selected) }
    LaunchedEffect(state) { snapshotFlow { middle() to state.isScrollInProgress }.collect { (i, moving) -> current = i; if (!moving) pick(i) } }
    LaunchedEffect(options.size) { if (current >= options.size) state.scrollToItem(options.size - 1) }
    LazyColumn(modifier.height((ROW * 5).dp), state, PaddingValues(vertical = (ROW * 2).dp), flingBehavior = rememberSnapFlingBehavior(state)) {
        items(options.size) { i ->
            Box(Modifier.fillMaxWidth().height(ROW.dp).clickable { scope.launch { state.animateScrollToItem(i) } }.semantics { this.selected = i == current }, Alignment.Center) {
                Text(options[i], if (i == current) 18 else 16, 24, if (i == current) 600 else 400, if (i == current) colors.text else colors.outline, lines = 1)
            }
        }
    }
}

@Composable
private fun Wheels(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) = Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) {
    Box(Modifier.fillMaxWidth().height(ROW.dp).background(colors.low, RoundedCornerShape(12.dp)))
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), content = content)
}

private fun daysIn(year: Int, month: Int) = LocalDate(year, month, 1).plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY).day

@Composable
internal fun DateSheet(open: Boolean, title: String, start: LocalDate, years: IntRange, onClose: () -> Unit, onDone: (LocalDate) -> Unit) = Sheet(open, title, onClose) {
    var day by remember { mutableIntStateOf(start.day) }
    var month by remember { mutableIntStateOf(start.month.number) }
    var year by remember { mutableIntStateOf(start.year) }
    val days = daysIn(year, month)
    Wheels {
        Wheel((1..days).map(Int::toString), day - 1, Modifier.weight(.7f)) { day = it + 1 }
        Wheel(monthNames, month - 1, Modifier.weight(1.4f)) { month = it + 1 }
        Wheel(years.map(Int::toString), year - years.first, Modifier.weight(1f)) { year = years.first + it }
    }
    Column(Modifier.padding(24.dp, 16.dp, 24.dp, 8.dp)) { Button("Done", modifier = Modifier.fillMaxWidth()) { onDone(LocalDate(year, month, day.coerceAtMost(days))) } }
}

/** Date and time for snoozing: the next 90 days, every 15 minutes. */
@Composable
internal fun MomentSheet(open: Boolean, onClose: () -> Unit, onDone: (Instant) -> Unit) = Sheet(open, "Pick a date and time", onClose) {
    val today = remember { nowLocal().date }
    var day by remember { mutableIntStateOf(1) }
    var slot by remember { mutableIntStateOf(32) }
    val dates = remember { (0..90).map { today.plus(it, DateTimeUnit.DAY) } }
    Wheels {
        Wheel(remember { dates.mapIndexed { i, d -> when (i) { 0 -> "Today"; 1 -> "Tomorrow"; else -> "${dayNames[d.dayOfWeek.ordinal]} ${shortDate(d, today)}" } } }, day, Modifier.weight(1.3f)) { day = it }
        Wheel(remember { (0 until 96).map { fullClock(LocalTime(it / 4, it % 4 * 15)) } }, slot, Modifier.weight(1f)) { slot = it }
    }
    val at = LocalDateTime(dates[day], LocalTime(slot / 4, slot % 4 * 15)).toInstant(zone)
    val past = at <= Clock.System.now()
    Column(Modifier.padding(24.dp, 16.dp, 24.dp, 8.dp)) { Button(if (past) "That time has passed" else "Snooze until ${untilWords(at)}", enabled = !past, modifier = Modifier.fillMaxWidth()) { onDone(at) } }
}

@Composable
internal fun HoursSheet(open: Boolean, from: Int, to: Int, onClose: () -> Unit, onDone: (Int, Int) -> Unit) = Sheet(open, "Quiet hours", onClose) {
    var a by remember { mutableIntStateOf(from) }
    var b by remember { mutableIntStateOf(to) }
    val hours = (0..23).map { clock(it) }
    Wheels {
        Wheel(hours, a, Modifier.weight(1f)) { a = it }
        Box(Modifier.height((ROW * 5).dp), Alignment.Center) { Text("to", 15, 20, color = colors.muted) }
        Wheel(hours, b, Modifier.weight(1f)) { b = it }
    }
    Column(Modifier.padding(24.dp, 16.dp, 24.dp, 8.dp)) { Button("Done", enabled = a != b, modifier = Modifier.fillMaxWidth()) { onDone(a, b) } }
}

@Composable
internal fun CountrySheet(open: Boolean, onClose: () -> Unit, onPick: (Country) -> Unit) {
    var search by remember(open) { mutableStateOf("") }
    Sheet(open, "Country", onClose) {
        Field(search, { search = it }, "Search countries", Modifier.padding(horizontal = 20.dp), last = true)
        val found = countries.filter { search.isBlank() || it.name.contains(search.trim(), ignoreCase = true) || it.dial == search.trim().removePrefix("+") }
        Column(Modifier.padding(top = 8.dp)) {
            found.take(if (search.isBlank()) 199 else 40).forEach { c -> Line(c.name, value = "+${c.dial}", padding = 20, min = 48, onClick = { onPick(c) }) }
            if (found.isEmpty()) Hint("No country matches “$search”.", Modifier.padding(20.dp))
        }
    }
}
