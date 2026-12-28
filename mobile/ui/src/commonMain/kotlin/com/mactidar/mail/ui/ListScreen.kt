package com.mactidar.mail.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.animation.core.animate
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.AttachmentMeta
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.LocalDraft
import com.mactidar.mail.core.Mail
import com.mactidar.mail.core.MailLabel
import com.mactidar.mail.core.MailState
import com.mactidar.mail.core.ThreadRow
import com.mactidar.mail.core.Waiting
import com.mactidar.mail.ui.res.Res
import com.mactidar.mail.ui.res.empty
import com.mactidar.mail.ui.res.mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs

private val categories = listOf("primary" to "Primary", "updates" to "Updates", "newsletters" to "Newsletters")
internal fun folderName(id: String, labels: List<MailLabel>) = when (id) {
    Folders.INBOX -> "Inbox"; Folders.STARRED -> "Starred"; Folders.SNOOZED -> "Snoozed"; Folders.SENT -> "Sent"; Folders.DRAFTS -> "Drafts"
    Folders.OUTBOX -> "Outbox"; Folders.ARCHIVE -> "Archive"; Folders.SPAM -> "Spam"; Folders.TRASH -> "Trash"
    else -> labels.find { "label:${it.id}" == id }?.name ?: "Label"
}

internal class SwipeKind(val id: String, val name: String, val icon: String)
internal val swipeKinds = listOf(SwipeKind("archive", "Archive", "archive"), SwipeKind("trash", "Delete", "delete"), SwipeKind("snooze", "Snooze", "schedule"), SwipeKind("read", "Mark read or unread", "mark_email_read"), SwipeKind("star", "Star", "star"), SwipeKind("none", "Nothing", "block"))
@Composable internal fun swipeColors(id: String): Pair<Color, Color> = when (id) {
    "trash" -> colors.errorSoft to colors.onErrorSoft
    "snooze", "star" -> colors.tones.getValue("invoices").let { it.background to it.text }
    else -> colors.primary to colors.onBrand
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListScreen(home: Home) {
    val state by home.store.state.collectAsState()
    val prefs by home.client.preferences.collectAsState()
    var drawer by remember { mutableStateOf(false) }
    var accounts by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf("") }
    var targets by remember { mutableStateOf(emptyList<String>()) }
    val inbox = home.folder == Folders.INBOX
    val rows = remember(state.messages, home.folder, home.category) { Folders.rows(state.messages, home.folder, home.category) }
    val picking = home.chosen.isNotEmpty()
    fun act(id: String, threads: List<String>) = swipe(home, id, threads) { targets = threads; sheet = "snooze" }

    StatusBar(darkIcons = colors.lightBar)
    if (picking) BackGesture { home.chosen.clear() } else if (!inbox) BackGesture { home.show(Folders.INBOX) }

    Box(Modifier.fillMaxSize().background(colors.sb)) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(top = 4.dp, bottom = 8.dp)) {
                if (picking) SelectBar(home, rows, state) { kind -> targets = home.chosen.toList(); sheet = kind }
                else {
                    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton("menu", "Open menu", colors.sbStrong) { drawer = true }
                        if (inbox) {
                            Row(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(colors.sbTrack).tap { home.go(Screen.Search) }.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                                Icon("search", 20, colors.sbText); Text("Search your mail", 15.5, 21, color = colors.sbText, lines = 1)
                            }
                            Box(Modifier.size(48.dp, 44.dp).tap { accounts = true }.semantics { contentDescription = "Account: ${home.store.mailbox.displayName}" }, Alignment.Center) {
                                Box(Modifier.size(34.dp).background(colors.sbBadge, CircleShape), Alignment.Center) { Text(initials(home.store.mailbox.displayName), 12, 16, 600, colors.sbBadgeText, heading = true) }
                            }
                        } else {
                            Text(folderName(home.folder, state.labels), 19, 26, 600, colors.sbStrong, heading = true, spacing = -.015, lines = 1, modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading() })
                            IconButton("search", "Search your mail", colors.sbStrong) { home.go(Screen.Search) }
                        }
                    }
                    if (inbox) Tabs(home, state)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(colors.surface)) {
                val list = home.list(home.folder + if (inbox) home.category else "")
                val top = when (home.folder) {
                    Folders.DRAFTS -> state.drafts.maxByOrNull { it.updatedAt }?.id
                    Folders.OUTBOX -> state.waiting.firstOrNull()?.seq
                    else -> state.waiting.firstOrNull()?.seq.takeIf { inbox && home.category == "primary" } ?: rows.firstOrNull()?.thread
                }
                StayAtTop(list, top)
                val pull = rememberPullToRefreshState()
                var pulled by remember { mutableStateOf(false) }
                LaunchedEffect(pulled) { if (pulled) { home.store.refresh(); delay(700); pulled = false } }
                PullToRefreshBox(pulled, { pulled = true }, Modifier.fillMaxSize(), pull, indicator = {
                    PullToRefreshDefaults.Indicator(pull, pulled, Modifier.align(Alignment.TopCenter), containerColor = colors.card, color = colors.primary)
                }) {
                    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(top = 6.dp, bottom = 130.dp)) {
                        if (state.offline) item("offline") { Offline(state.waiting.size) }
                        if (state.lockedKeys > 0 && inbox) item("locked") {
                            Note("key", "Some older mail is locked", "It was encrypted with a key from before your password reset.", Modifier.padding(16.dp, 8.dp), "Recover older mail") { home.settings(SettingPage.Recover) }
                        }
                        if (state.firstLoad && state.messages.isEmpty()) { item("loading") { Loading() }; return@LazyColumn }
                        when (home.folder) {
                            Folders.DRAFTS -> {
                                val drafts = state.drafts.sortedByDescending { it.updatedAt }
                                if (drafts.isEmpty()) item { Nothing("No drafts", "Messages you start are saved here, encrypted.") }
                                items(drafts, { it.id }) { DraftRow(home, it) }
                            }
                            Folders.OUTBOX -> {
                                if (state.waiting.isEmpty()) item { Nothing("Nothing waiting", "Messages you send while offline wait here.") }
                                items(state.waiting, { it.seq }) { WaitingRow(home, it) }
                            }
                            else -> {
                                if (home.folder == Folders.TRASH || home.folder == Folders.SPAM) if (rows.isNotEmpty()) item("empty") { EmptyFolder(home, rows.sumOf { it.messages.size }) }
                                if (inbox && home.category == "primary") items(state.waiting, { "w${it.seq}" }) { WaitingRow(home, it) }
                                if (rows.isEmpty()) item("none") { NothingIn(home.folder, state.labels) }
                                items(rows, { it.thread }) { row -> SwipeRow(home, row, state, prefs.swipeRight, prefs.swipeLeft, picking, ::act) }
                            }
                        }
                    }
                }
            }
        }
        if (!picking && home.folder != Folders.TRASH) Compose(Modifier.align(Alignment.BottomEnd)) { home.go(Screen.Write(newDraft())) }

        Drawer(drawer, home, state) { drawer = false }
        Accounts(accounts, home) { accounts = false }
        SnoozeSheets(sheet == "snooze", { sheet = "" }) { at -> home.store.snooze(targets, at, untilWords(at)); home.chosen.clear() }
        LabelSheets(sheet == "labels", targets, home, state) { sheet = ""; home.chosen.clear() }
        MoveSheet(sheet == "move", home, targets, { sheet = "" }) { home.chosen.clear() }
    }
}

/**
 * A list holds on to the first row you can see, which would leave new mail just above the screen.
 * At the top it follows the new mail instead; further down it stays where you're reading.
 */
@Composable
private fun StayAtTop(list: LazyListState, top: Any?) {
    val shown = remember(list) { arrayOf(top) }
    SideEffect {
        if (shown[0] == top) return@SideEffect
        shown[0] = top
        if (list.firstVisibleItemIndex == 0) list.requestScrollToItem(0)
    }
}

/** Runs a swipe or toolbar action by its saved name. */
internal fun swipe(home: Home, id: String, threads: List<String>, onSnooze: () -> Unit) {
    val s = home.store
    when (id) {
        "archive" -> s.move(threads, if (home.folder in setOf(Folders.ARCHIVE, Folders.TRASH, Folders.SPAM)) Folders.INBOX else Folders.ARCHIVE)
        "trash" -> if (home.folder == Folders.TRASH || home.folder == Folders.SPAM) s.deleteForever(threads) else s.move(threads, Folders.TRASH)
        "snooze" -> onSnooze()
        "read" -> s.markRead(threads, s.state.value.messages.any { it.thread in threads && !it.read })
        "star" -> threads.forEach(s::toggleStar)
    }
}

@Composable
private fun Tabs(home: Home, state: MailState) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(14.dp, 4.dp, 14.dp, 0.dp), Arrangement.spacedBy(4.dp)) {
    categories.forEach { (id, name) ->
        val on = home.category == id
        val unread = remember(state.messages) { Folders.rows(state.messages, Folders.INBOX, id).count { it.unread } }
        Box(Modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).tap(role = androidx.compose.ui.semantics.Role.Tab) { home.category = id }.semantics { selected = on }) {
            Row(Modifier.fillMaxHeight().padding(horizontal = 12.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
                Text(name, 15, 21, if (on) 600 else 500, if (on) colors.sbStrong else colors.sbText, heading = true, lines = 1)
                if (unread > 0) Text("$unread", 12, 20, 600, if (on) colors.sbBadgeText else colors.sbText, align = TextAlign.Center, modifier = Modifier.background(if (on) colors.sbBadge else colors.sbTrack, RoundedCornerShape(10.dp)).widthIn(min = 20.dp).padding(horizontal = 6.dp))
            }
            if (on) Box(Modifier.matchParentSize().padding(12.dp, 0.dp, 12.dp, 4.dp), Alignment.BottomCenter) { Box(Modifier.fillMaxWidth().height(3.dp).background(colors.sbBadge, CircleShape)) }
        }
    }
}

@Composable
private fun SelectBar(home: Home, rows: List<ThreadRow>, state: MailState, open: (String) -> Unit) {
    val all = home.chosen.toList()
    fun act(id: String) { swipe(home, id, all) {}; home.chosen.clear() }
    var more by remember { mutableStateOf(false) }
    val unread = rows.any { it.thread in all && it.unread }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton("close", "Stop selecting", colors.sbStrong) { home.chosen.clear() }
        Text("${all.size} selected", 19, 26, 600, colors.sbStrong, heading = true, lines = 1, modifier = Modifier.weight(1f).padding(start = 6.dp))
        val back = home.folder in setOf(Folders.ARCHIVE, Folders.TRASH, Folders.SPAM)
        IconButton(if (back) "inbox" else "archive", if (back) "Move to Inbox" else "Archive", colors.sbStrong) { act("archive") }
        IconButton(if (home.folder == Folders.TRASH) "delete_forever" else "delete", "Delete", colors.sbStrong) { act("trash") }
        IconButton(if (unread) "mark_email_read" else "mark_email_unread", if (unread) "Mark as read" else "Mark as unread", colors.sbStrong) { act("read") }
        IconButton("more_vert", "More actions", colors.sbStrong) { more = !more }
    }
    if (more) Row(Modifier.fillMaxWidth().padding(14.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        listOf("snooze" to "Snooze", "labels" to "Labels", "move" to "Move").forEach { (id, name) ->
            Box(Modifier.heightIn(min = 40.dp).clip(PillShape).background(colors.sbTrack).tap { more = false; open(id) }.padding(horizontal = 16.dp), Alignment.Center) { Text(name, 15, 20, 500, colors.sbStrong) }
        }
    } else Row(Modifier.padding(start = 6.dp).heightIn(min = 44.dp).tap(role = androidx.compose.ui.semantics.Role.Checkbox) {
        if (all.size == rows.size) home.chosen.clear() else { home.chosen.clear(); home.chosen += rows.map { it.thread } }
    }.padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(if (all.size == rows.size) "check_box" else "check_box_outline_blank", 21, colors.sbText)
        Text("Select all in " + if (home.folder == Folders.INBOX) categories.first { it.first == home.category }.second else folderName(home.folder, state.labels), 15, 21, color = colors.sbText)
    }
}

@Composable
private fun Compose(modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp).shadow(10.dp, RoundedCornerShape(18.dp)).background(colors.sbCta, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).tap(onClick = onClick).height(56.dp).padding(horizontal = 20.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) { Icon("edit_square", 22, colors.sbCtaText); Text("Compose", 16, 22, 600, colors.sbCtaText, heading = true) }

// ── Rows ──

internal fun fileIcon(f: AttachmentMeta) = when {
    f.contentType.startsWith("image/") -> "image"
    f.filename.contains("invoice", true) || f.filename.contains("receipt", true) -> "receipt_long"
    f.filename.endsWith(".pdf", true) -> "picture_as_pdf"
    f.filename.substringAfterLast('.').lowercase() in setOf("csv", "xls", "xlsx") -> "table_chart"
    f.filename.substringAfterLast('.').lowercase() in setOf("json", "xml") -> "data_object"
    f.filename.substringAfterLast('.').lowercase() in setOf("doc", "docx", "txt", "md") -> "description"
    else -> "attach_file"
}
internal fun sizeWords(bytes: Long) = when { bytes >= 1_000_000 -> "${bytes / 100_000 / 10.0} MB"; bytes >= 1000 -> "${bytes / 1000} KB"; else -> "$bytes bytes" }

@Composable
internal fun marked(text: String, words: List<String>): AnnotatedString {
    if (words.isEmpty()) return AnnotatedString(text)
    val mark = SpanStyle(background = colors.sbCta, color = colors.sbCtaText, fontWeight = FontWeight(600))
    return buildAnnotatedString {
        append(text)
        for (w in words) { var i = text.indexOf(w, ignoreCase = true); while (i >= 0) { addStyle(mark, i, i + w.length); i = text.indexOf(w, i + w.length, ignoreCase = true) } }
    }
}

/** Who a row is about: the sender, or "To: …" for mail you sent. */
internal fun rowPeople(m: Mail, me: String): Pair<String, String> =
    if (m.from.email == me) ("To: " + (m.to + m.cc).joinToString { it.name.substringBefore(' ') }) to ((m.to.firstOrNull() ?: m.from).email) else m.from.name to m.from.email

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MailRow(row: ThreadRow, state: MailState, me: String, chosen: Boolean = false, compact: Boolean = false, words: List<String> = emptyList(), background: Color = colors.surface, onStar: () -> Unit, starIcon: String? = null, onLong: () -> Unit, actions: List<CustomAccessibilityAction> = emptyList(), onAvatar: () -> Unit = onLong, onClick: () -> Unit) {
    val m = row.latest; val c = colors
    val (name, email) = rowPeople(m, me)
    val bold = if (row.unread) 600 else 400
    Box(Modifier.fillMaxWidth().background(if (chosen) c.tones.getValue("engineering").background else background).combinedClickable(onLongClickLabel = "Select", onLongClick = onLong, onClick = onClick).semantics { selected = chosen; customActions = actions }) {
        if (row.unread) Box(Modifier.offset(5.dp, if (compact) 24.dp else 29.dp).size(7.dp).background(c.primary, CircleShape).semantics { contentDescription = "Unread" })
        Row(Modifier.padding(16.dp, if (compact) 8.dp else 13.dp, 6.dp, if (compact) 8.dp else 13.dp), Arrangement.spacedBy(12.dp)) {
            if (chosen) Box(Modifier.size(40.dp).background(c.primary, CircleShape).clickable(onClick = onAvatar), Alignment.Center) { Icon("check", 22, c.onBrand, "Selected") }
            else if (m.hiddenName != null) Box(Modifier.size(40.dp).background(c.errorSoft, CircleShape), Alignment.Center) { Icon("warning", 21, c.onErrorSoft, "Careful") }
            else Avatar(name.removePrefix("To: "), email, modifier = Modifier.clip(CircleShape).clickable(onClickLabel = "Select", onClick = onAvatar))
            Column(Modifier.weight(1f)) {
                val ink = if (chosen && !c.dark) c.text else c.text
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                        Text(marked(name, words), style(16, 21, if (row.unread) 600 else 500, ink, true, -.01), 1, Modifier.weight(1f, false))
                        if (row.count > 1) Text("${row.count}", 13, 18, color = c.muted)
                        if (m.e2e) Icon("verified_user", 15, c.successText, "End-to-end encrypted")
                    }
                    Text(m.snoozedUntil?.let(::listDate) ?: listDate(m.date), 12.5, 21, if (row.unread) 600 else 400, if (row.unread) c.primary else c.muted, lines = 1, modifier = Modifier.padding(8.dp, 0.dp, 10.dp, 0.dp))
                }
                Text(marked(m.subject, words), style(14.5, 20, bold, ink), 1, Modifier.padding(end = 42.dp))
                if (!compact) {
                    Text(m.preview, 14, 20, color = c.muted, lines = 1, modifier = Modifier.padding(end = 42.dp))
                    val labels = m.labels.mapNotNull { id -> state.labels.find { it.id == id } }
                    val file = m.attachments.firstOrNull { !it.inline }
                    if (labels.isNotEmpty() || file != null || m.deliveryStatus == "bounced") Row(Modifier.padding(top = 6.dp, end = 42.dp), Arrangement.spacedBy(6.dp)) {
                        if (m.deliveryStatus == "bounced") Chip("Not delivered", "urgent")
                        labels.take(2).forEach { Chip(it.name, it.tone) }
                        if (file != null) Row(Modifier.clip(RoundedCornerShape(12.dp)).background(if (chosen) c.surface else c.low).padding(8.dp, 2.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                            Icon(fileIcon(file), 14); Text(file.filename, 11.5, 16, 500, c.muted, lines = 1)
                        }
                    }
                }
            }
        }
        IconButton(starIcon ?: "star", if (starIcon != null) "Move back to Inbox" else if (row.starred) "Remove star" else "Add star", if (starIcon != null) c.primary else if (row.starred) c.star else c.outline, 21, modifier = Modifier.align(Alignment.TopEnd).offset((-5).dp, if (compact) 14.dp else 32.dp), onClick = onStar)
    }
}

@Composable
private fun SwipeRow(home: Home, row: ThreadRow, state: MailState, right: String, left: String, picking: Boolean, act: (String, List<String>) -> Unit) {
    // Set directly while the finger moves: queued updates could land after the finger lifts and cancel the action.
    var x by remember(row.thread) { mutableFloatStateOf(0f) }
    suspend fun slide(to: Float, ms: Int) = animate(x, to, animationSpec = tween(ms)) { v, _ -> x = v }
    val chosen = row.thread in home.chosen
    fun toggle() { if (chosen) home.chosen -= row.thread else home.chosen += row.thread }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(0.dp))) {
        val wide = constraints.maxWidth.toFloat()
        val side = if (x > 0) right else left
        if (abs(x) > 1f) {
            val kind = swipeKinds.first { it.id == side }; val (bg, ink) = swipeColors(side)
            Box(Modifier.matchParentSize().background(bg), if (x > 0) Alignment.CenterStart else Alignment.CenterEnd) {
                Column(Modifier.width(96.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) { Icon(kind.icon, 24, ink); Text(if (side == "read") (if (row.unread) "Read" else "Unread") else kind.name, 13, 18, 600, ink) }
            }
        }
        val moved = abs(x) > 1f
        Box(Modifier.offset { IntOffset(x.toInt(), 0) }.then(if (moved) Modifier.shadow(6.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)) else Modifier).draggable(rememberDraggableState { d ->
            val next = x + d
            if ((next > 0 && right != "none") || (next < 0 && left != "none")) x = next
        }, Orientation.Horizontal, enabled = !picking, onDragStopped = { speed ->
            val go = abs(x) > wide * .3f || (abs(speed) > 1800 && abs(x) > wide * .1f && speed * x > 0)
            val id = if (x > 0) right else left
            if (!go || id == "none") { slide(0f, 180); return@draggable }
            if (id in setOf("archive", "trash")) { slide(if (x > 0) wide else -wide, 160); act(id, listOf(row.thread)); delay(250); x = 0f }
            else { act(id, listOf(row.thread)); slide(0f, 180) }
        })) {
            val trash = home.folder == Folders.TRASH
            MailRow(row, state, home.store.address, chosen, state.settings.density == "compact", onStar = { if (trash) home.store.move(listOf(row.thread), Folders.INBOX) else home.store.toggleStar(row.thread) }, starIcon = if (trash) "restore_from_trash" else null,
                onLong = ::toggle, actions = listOf(
                    CustomAccessibilityAction("Archive") { act("archive", listOf(row.thread)); true },
                    CustomAccessibilityAction("Delete") { act("trash", listOf(row.thread)); true },
                    CustomAccessibilityAction("Snooze") { act("snooze", listOf(row.thread)); true },
                )) { if (picking) toggle() else home.go(Screen.Thread(row.thread, home.folder)) }
        }
    }
}

@Composable
private fun PlainRow(name: String, email: String, subject: String, preview: String, time: String, chip: String?, danger: Boolean, action: String, actionIcon: String, onAction: () -> Unit, onClick: () -> Unit) = Box(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
    Row(Modifier.padding(16.dp, 13.dp, 6.dp, 13.dp), Arrangement.spacedBy(12.dp)) {
        Avatar(name.removePrefix("To: "), email)
        Column(Modifier.weight(1f)) {
            Row { Text(name, 16, 21, 500, heading = true, lines = 1, modifier = Modifier.weight(1f)); Text(time, 12.5, 21, color = if (danger) colors.error else colors.muted, modifier = Modifier.padding(8.dp, 0.dp, 10.dp, 0.dp)) }
            Text(subject.ifBlank { "(no subject)" }, 14.5, 20, lines = 1, modifier = Modifier.padding(end = 42.dp))
            Text(preview.replace('\n', ' '), 14, 20, color = if (danger) colors.error else colors.muted, lines = if (danger) 3 else 1, modifier = Modifier.padding(end = 42.dp))
            if (chip != null) Box(Modifier.padding(top = 6.dp)) { Chip(chip) }
        }
    }
    IconButton(actionIcon, action, colors.outline, 21, modifier = Modifier.align(Alignment.TopEnd).offset((-5).dp, 32.dp), onClick = onAction)
}

@Composable
private fun WaitingRow(home: Home, w: Waiting) = PlainRow(
    "To: " + (w.mail.to + w.mail.cc).joinToString { it.name.substringBefore(' ') }, w.mail.to.firstOrNull()?.email ?: "", w.mail.subject, w.error ?: w.mail.text,
    if (w.error != null) "Not sent" else "Waiting", if (w.error == null) "Sends automatically" else null, w.error != null, "Edit", "edit", { home.store.withdraw(w); home.go(Screen.Write(DraftState(w.mail))) },
) { if (w.error != null) home.store.retry(w) else { home.store.withdraw(w); home.go(Screen.Write(DraftState(w.mail))) } }

@Composable
private fun DraftRow(home: Home, d: LocalDraft) = PlainRow(
    d.content.to.joinToString { it.name.ifBlank { it.email } }.ifEmpty { "No one yet" }, d.content.to.firstOrNull()?.email ?: "", d.content.subject, d.content.body, listDate(d.updatedAt), null, false, "Delete draft", "delete",
    { home.store.removeDraft(d.id); home.say("Draft deleted") { home.store.saveDraft(d.id, d.content) } },
) { home.go(Screen.Write(DraftState(d, home.store.state.value))) }

@Composable
private fun Offline(waiting: Int) {
    val t = colors.tones.getValue("invoices")
    Row(Modifier.padding(14.dp, 8.dp).fillMaxWidth().background(t.background, RoundedCornerShape(16.dp)).padding(14.dp, 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon("cloud_off", 22, t.text)
        val rest = when (waiting) { 0 -> "Your saved mail is here, and changes sync when you’re back."; 1 -> "1 message will send when you’re back."; else -> "$waiting messages will send when you’re back." }
        Text(buildAnnotatedString { append("You’re offline. "); addStyle(SpanStyle(fontWeight = FontWeight(600)), 0, 15); append(rest) }, style(14.5, 20, color = t.text))
    }
}

@Composable
private fun EmptyFolder(home: Home, count: Int) {
    var sure by remember { mutableStateOf(false) }
    Row(Modifier.padding(14.dp, 8.dp).fillMaxWidth().background(colors.low, RoundedCornerShape(16.dp)).padding(16.dp, 6.dp, 6.dp, 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(if (sure) "This can’t be undone after a few seconds." else "$count message${if (count == 1) "" else "s"}. Emptying deletes them for good.", 14, 20, color = colors.muted, modifier = Modifier.weight(1f))
        Button(if (sure) "Delete all" else "Empty", Look.Danger, height = 44, size = 15) { if (sure) { home.store.empty(home.folder); sure = false } else sure = true }
    }
}

@Composable
internal fun Loading() = Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
    Row(Modifier.padding(6.dp, 6.dp, 0.dp, 18.dp), Arrangement.spacedBy(12.dp)) { Icon("lock_open", 18); Text("Decrypting your mail on this phone", 14.5, 20, color = colors.muted) }
    listOf(130, 100, 150, 112, 136, 118).forEach { w ->
        Row(Modifier.padding(bottom = 26.dp), Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).background(colors.mid, CircleShape))
            Column(Modifier.padding(top = 4.dp), Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(w.dp, 12.dp).background(colors.high, CircleShape)); Box(Modifier.size((w + 130).dp, 11.dp).background(colors.mid, CircleShape)); Box(Modifier.size((w + 90).dp, 11.dp).background(colors.low, CircleShape))
            }
        }
    }
}

@Composable
private fun NothingIn(folder: String, labels: List<MailLabel>) = when (folder) {
    Folders.INBOX -> Nothing("You’re all caught up", "New mail lands here\nthe moment it arrives.")
    Folders.STARRED -> Nothing("No starred mail", "Tap the star on a message\nto keep it here.")
    Folders.SNOOZED -> Nothing("Nothing snoozed", "Snoozed mail waits here,\nthen comes back to your inbox.")
    Folders.SENT -> Nothing("Nothing sent yet", "Messages you send are kept here.")
    Folders.ARCHIVE -> Nothing("Nothing archived", "Archive mail you’re done with.\nIt stays searchable.")
    Folders.SPAM -> Nothing("No spam", "Junk we catch lands here.")
    Folders.TRASH -> Nothing("Trash is empty", "Deleted mail waits here\nuntil you empty it.")
    else -> Nothing("Nothing labelled ${folderName(folder, labels)}", "Add this label from a conversation’s menu.")
}

@Composable
internal fun Nothing(title: String, text: String) = Column(Modifier.fillMaxWidth().padding(24.dp, 130.dp, 24.dp, 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Image(painterResource(Res.drawable.empty), null, Modifier.size(176.dp, 150.dp))
    Text(title, 23, 29, 600, heading = true, spacing = -.022, align = TextAlign.Center, modifier = Modifier.padding(top = 26.dp))
    Text(text, 15.5, 23, color = colors.muted, align = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
}

// ── Menu ──

@Composable
private fun Drawer(open: Boolean, home: Home, state: MailState, onClose: () -> Unit) {
    if (open) BackGesture(onClose)
    var newLabel by remember { mutableStateOf(false) }
    AnimatedVisibility(open, enter = fadeIn(tween(200)), exit = fadeOut(tween(180))) {
        Box(Modifier.fillMaxSize().background(Color(0x7005140E)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close menu", onClick = onClose))
    }
    AnimatedVisibility(open, enter = slideInHorizontally(tween(240)) { -it }, exit = slideOutHorizontally(tween(200)) { -it }) {
        Column(Modifier.width(318.dp).fillMaxHeight().background(colors.sb).clickable(remember { MutableInteractionSource() }, null) {}.windowInsetsPadding(WindowInsets.statusBars)) {
            val brand = home.client.brand
            Row(Modifier.padding(20.dp, 6.dp, 20.dp, 12.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
                Image(painterResource(Res.drawable.mark), null, Modifier.size(38.dp, 26.dp))
                Text(brand?.name ?: "Mac Tidar Mail", 18, 26, 600, colors.sbStrong, heading = true, spacing = -.015, lines = 1)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
                val unread = Folders.rows(state.messages, Folders.INBOX).count { it.unread }
                fun open(f: String) { home.show(f); onClose() }
                listOfNotNull(
                    Triple(Folders.INBOX, "inbox", unread), Triple(Folders.STARRED, "star", Folders.rows(state.messages, Folders.STARRED).size), Triple(Folders.SNOOZED, "schedule", Folders.rows(state.messages, Folders.SNOOZED).size),
                    Triple(Folders.SENT, "send", 0), Triple(Folders.DRAFTS, "draft", state.drafts.size), if (state.waiting.isNotEmpty()) Triple(Folders.OUTBOX, "outbox", state.waiting.size) else null,
                    Triple(Folders.ARCHIVE, "archive", 0), Triple(Folders.SPAM, "report", Folders.rows(state.messages, Folders.SPAM).count { it.unread }), Triple(Folders.TRASH, "delete", 0),
                ).forEach { (id, icon, n) -> DrawerLine(folderName(id, state.labels), home.folder == id, n, { Icon(icon, 21, if (home.folder == id) colors.sbActiveText else colors.sbText) }) { open(id) } }
                Row(Modifier.fillMaxWidth().padding(14.dp, 8.dp, 0.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Labels", 13, 18, 500, colors.sbMuted, modifier = Modifier.weight(1f).semantics { heading() })
                    IconButton("add", "Create label", colors.sbText, 21) { newLabel = true }
                }
                state.labels.forEach { l ->
                    val id = "label:${l.id}"
                    DrawerLine(l.name, home.folder == id, Folders.rows(state.messages, id).count { it.unread }, { Box(Modifier.width(21.dp), Alignment.Center) { ToneDot(l.tone, 10) } }) { open(id) }
                }
                Spacer(Modifier.height(10.dp))
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.sbTrack))
            Column(Modifier.padding(10.dp, 6.dp)) { DrawerLine("Settings", false, 0, { Icon("settings", 21, colors.sbText) }) { onClose(); home.settings(SettingPage.Main) } }
            Row(Modifier.fillMaxWidth().background(colors.sbFooter).windowInsetsPadding(WindowInsets.navigationBars).padding(24.dp, 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Icon("lock", 17, colors.sbText); Text("Only you hold the key to this mail", 13, 18, color = colors.sbText) }
        }
    }
    NewLabelSheet(newLabel, home, { newLabel = false }) {}
}

@Composable
private fun DrawerLine(name: String, on: Boolean, count: Int, icon: @Composable () -> Unit, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(if (on) colors.sbActive else Color.Transparent).tap(onClick = onClick).semantics { selected = on }.padding(horizontal = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    icon()
    val ink = if (on) colors.sbActiveText else colors.sbText
    Text(name, 15.5, 22, if (on) 600 else 400, ink, lines = 1, modifier = Modifier.weight(1f))
    if (count > 0) Text("$count", 13, 20, 600, if (on) colors.sbBadgeText else ink, modifier = if (on) Modifier.background(colors.sbBadge, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp) else Modifier)
}

@Composable
private fun Accounts(open: Boolean, home: Home, onClose: () -> Unit) {
    var leaving by remember { mutableStateOf(false) }
    val work = rememberWork()
    Sheet(open, "Account", onClose, showTitle = false) {
        val box = home.store.mailbox
        Row(Modifier.fillMaxWidth().padding(20.dp, 6.dp, 20.dp, 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Avatar(box.displayName, box.address, 52, me = true)
            Column(Modifier.weight(1f)) { Text(box.displayName, 18, 24, 600, heading = true); Text(box.address, 14.5, 20, color = colors.muted) }
            Icon("check", 22, colors.primary, "Signed in")
        }
        Rule(Modifier.padding(vertical = 4.dp))
        Line("Lock mailbox now", "lock", padding = 20, onClick = { home.client.lock() })
        Line("Privacy and security", "shield", padding = 20, onClick = { onClose(); home.settings(SettingPage.Security) })
        Line("Settings", "settings", padding = 20, onClick = { onClose(); home.settings(SettingPage.Main) })
        Line("Sign out", "logout", padding = 20, onClick = { onClose(); leaving = true })
    }
    SignOutSheet(leaving, home, work) { leaving = false }
}

@Composable
internal fun SignOutSheet(open: Boolean, home: Home, work: Work, onClose: () -> Unit) {
    val waiting = home.store.state.collectAsState().value.waiting.size
    Ask(open, "Sign out on this phone?", (if (waiting > 0) "$waiting unsent message${if (waiting == 1) "" else "s"} will be lost. " else "") + "Mail saved here is removed. It stays safe in your account, and you’ll need your password to come back.", "Sign out", "Stay signed in", busy = work.busy, onClose = onClose) {
        work.run { if (home.core.sample != null) home.core.closeSample() else home.client.signOut() }
    }
}
