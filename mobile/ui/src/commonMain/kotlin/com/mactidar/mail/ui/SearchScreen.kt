package com.mactidar.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.Mail
import com.mactidar.mail.core.ThreadRow
import kotlinx.coroutines.delay

/** What was typed stays while a result is open. */
private object LastSearch { var store: Any? = null; var text = ""; var filters = emptySet<String>() }

@Composable
internal fun SearchScreen(home: Home) {
    val state by home.store.state.collectAsState()
    if (LastSearch.store !== home.store) { LastSearch.store = home.store; LastSearch.text = ""; LastSearch.filters = emptySet() }
    var text by remember { mutableStateOf(LastSearch.text) }
    var filters by remember { mutableStateOf(LastSearch.filters) }
    var found by remember { mutableStateOf<List<Mail>?>(null) }
    var recent by remember { mutableStateOf(emptyList<String>()) }
    val focus = remember { FocusRequester() }
    fun leave() { LastSearch.text = ""; LastSearch.filters = emptySet(); hideKeyboard(); home.back() }
    fun open(m: Mail) { home.store.rememberSearch(text); hideKeyboard(); home.go(Screen.Thread(m.thread, m.folder)) }
    LaunchedEffect(Unit) { recent = home.store.recentSearches(); if (text.isEmpty()) { delay(250); runCatching { focus.requestFocus() } } }
    LaunchedEffect(text, filters, state.messages) {
        LastSearch.text = text; LastSearch.filters = filters
        if (text.isBlank() && filters.isEmpty()) { found = null; return@LaunchedEffect }
        delay(120)
        // "from Tariq" looks at senders only.
        val from = Regex("^from[: ]\\s*(.+)$", RegexOption.IGNORE_CASE).matchEntire(text.trim())?.groupValues?.get(1)
        val base = when { from != null -> state.messages.filter { it.from.name.contains(from, true) || it.from.email.contains(from, true) }; text.isBlank() -> state.messages; else -> home.store.search(text) }
        found = base.filter { m -> m.folder != Folders.TRASH && m.folder != Folders.SPAM && ("unread" !in filters || !m.read) && ("starred" !in filters || m.starred) && ("files" !in filters || m.attachments.any { !it.inline }) && ("week" !in filters || (kotlin.time.Clock.System.now() - m.date).inWholeDays < 7) }
    }
    BackGesture(::leave)
    StatusBar(darkIcons = !colors.dark)
    Column(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp, 16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton("arrow_back", "Back", colors.text, onClick = ::leave)
            BasicTextField(text, { text = it }, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Search your mail" }, textStyle = style(16, 22), singleLine = true, cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { home.store.rememberSearch(text); hideKeyboard() })) { inner ->
                Row(Modifier.heightIn(min = 48.dp).background(colors.mid, PillShape).padding(20.dp, 0.dp, 4.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { if (text.isEmpty()) Text("Search your mail", 16, 22, color = colors.muted, lines = 1); inner() }
                    if (text.isNotEmpty()) IconButton("close", "Clear search", colors.text) { text = "" }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
            listOf(Triple("unread", "Unread", "mark_email_unread"), Triple("starred", "Starred", "star"), Triple("files", "Has attachment", "attach_file"), Triple("week", "Last 7 days", "calendar_month")).forEach { (id, name, icon) ->
                val on = id in filters
                Row(Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(19.dp)).background(if (on) colors.primary else colors.surface).border(1.dp, if (on) colors.primary else colors.faint, RoundedCornerShape(19.dp)).tap { filters = if (on) filters - id else filters + id }.semantics { selected = on }.padding(horizontal = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Icon(if (on) "check" else icon, 18, if (on) colors.onBrand else colors.text); Text(name, 14.5, 20, 500, if (on) colors.onBrand else colors.text, lines = 1)
                }
            }
        }
        val list = found
        val words = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }
        if (list == null) LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
            val people = home.store.people().take(5)
            if (people.isNotEmpty()) item {
                Text("People", 13.5, 18, 500, colors.muted, modifier = Modifier.padding(20.dp, 14.dp, 20.dp, 10.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp)) {
                    people.forEach { p -> Column(Modifier.width(70.dp).clip(RoundedCornerShape(14.dp)).tap { text = "from ${p.name}" }.padding(vertical = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) { Avatar(p.name, p.email, 54); Text(firstName(p.name), 13.5, 18, lines = 1) } }
                }
            }
            if (recent.isNotEmpty()) {
                item { Row(Modifier.padding(20.dp, 16.dp, 8.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) { Text("Recent searches", 13.5, 18, 500, colors.muted, modifier = Modifier.weight(1f)); Button("Clear", Look.Plain, height = 36, size = 14) { home.store.forgetSearches(); recent = emptyList() } } }
                items(recent) { r -> Line(r, "history", padding = 20, onClick = { text = r }) { Icon("arrow_forward", 21) } }
            }
            item { Note("phonelink_lock", text = "Searches run on this phone. Mac Tidar never sees what you look for.", modifier = Modifier.padding(16.dp, 20.dp)) }
        } else {
            val rows = remember(list) { list.groupBy { it.thread }.values.map { ms -> ThreadRow(ms.maxBy { it.date }, ms, state.messages.count { it.thread == ms[0].thread }) } }
            Text(if (rows.size == 1) "1 conversation" else "${rows.size} conversations", 13.5, 18, color = colors.muted, modifier = Modifier.padding(20.dp, 8.dp, 20.dp, 6.dp))
            LazyColumn(contentPadding = PaddingValues(bottom = 40.dp)) {
                items(rows, { it.thread }) { row -> MailRow(row, state, home.store.address, words = words, onStar = { home.store.toggleStar(row.thread) }, onLong = {}, onAvatar = { open(row.latest) }) { open(row.latest) } }
                item { Text(if (rows.isEmpty()) "Nothing matches. Try fewer words, or part of a name." else "That’s everything we found.", 14.5, 21, color = colors.muted, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(40.dp, 24.dp)) }
            }
        }
    }
}
