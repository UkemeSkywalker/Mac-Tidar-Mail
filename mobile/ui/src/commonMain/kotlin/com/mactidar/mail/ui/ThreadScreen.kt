package com.mactidar.mail.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.HtmlMail
import com.mactidar.mail.core.Mail
import com.mactidar.mail.core.MailBody
import com.mactidar.mail.core.MailState
import com.mactidar.mail.core.Rules
import com.mactidar.mail.core.Signature
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.io.encoding.Base64

internal fun firstName(name: String) = if ('@' in name) name.substringBefore('@') else name.substringBefore(' ')

private fun listWords(names: List<String>) = when (names.size) { 0 -> ""; 1 -> names[0]; 2 -> "${names[0]} and ${names[1]}"; else -> "${names[0]} and ${names.size - 1} others" }

@Composable
internal fun ThreadScreen(home: Home, at: Screen.Thread) {
    val state by home.store.state.collectAsState()
    val me = home.store.address
    val messages = remember(state.messages, at) { state.thread(at.id).filter { at.folder == Folders.TRASH || it.folder != Folders.TRASH } }
    val rows = remember { Folders.rows(state.messages, home.folder, home.category).map { it.thread } }
    val latest = messages.lastOrNull()
    val open = remember(at.id) { mutableStateListOf<String>() }
    var sheet by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<Mail?>(null) }
    LaunchedEffect(at.id) {
        // Unread messages and the newest one start open.
        open += messages.filter { !it.read }.map { it.id }; latest?.let { if (it.id !in open) open += it.id }
        home.store.markRead(listOf(at.id), true, quiet = true)
    }
    if (messages.isEmpty() || latest == null) { LaunchedEffect(Unit) { home.back() }; return }
    BackGesture(home::back)
    StatusBar(darkIcons = !colors.dark)
    val threads = listOf(at.id)
    fun leave(block: () -> Unit) { home.leaveThread(at.id, rows); block() }

    Box(Modifier.fillMaxSize().background(colors.surface)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp, 6.dp, 2.dp)) {
                IconButton("arrow_back", "Back", colors.text, onClick = home::back)
                Spacer(Modifier.weight(1f))
                val away = at.folder in setOf(Folders.ARCHIVE, Folders.TRASH, Folders.SPAM)
                IconButton(if (away) "inbox" else "archive", if (away) "Move to Inbox" else "Archive") { leave { home.store.move(threads, if (away) Folders.INBOX else Folders.ARCHIVE) } }
                IconButton(if (at.folder == Folders.TRASH) "delete_forever" else "delete", "Delete") { leave { if (at.folder == Folders.TRASH) home.store.deleteForever(threads) else home.store.move(threads, Folders.TRASH) } }
                IconButton("mark_email_unread", "Mark as unread") { home.back(); home.store.markRead(threads, false) }
                IconButton("more_vert", "More actions") { target = latest; sheet = "actions" }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                Row(Modifier.padding(20.dp, 8.dp, 6.dp, 14.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(messages.first().subject, 23, 29, 600, heading = true, spacing = -.022, modifier = Modifier.semantics { heading() })
                        val labels = messages.flatMap { it.labels }.distinct().mapNotNull { id -> state.labels.find { it.id == id } }
                        if (labels.isNotEmpty()) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(6.dp)) { labels.take(4).forEach { Chip(it.name, it.tone) } }
                    }
                    val starred = messages.any { it.starred }
                    IconButton("star", if (starred) "Remove star" else "Add star", if (starred) colors.star else colors.outline) { home.store.toggleStar(at.id) }
                }
                messages.forEach { m ->
                    Rule()
                    if (m.id in open) Message(home, state, m, onClose = { if (messages.size > 1) open -= m.id }) { target = m; sheet = "actions" }
                    else ClosedMessage(m, me) { open += m.id }
                }
                Spacer(Modifier.height(24.dp))
            }
            Rule()
            val risky = latest.hiddenName != null
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
                if (risky) {
                    Button("Report spam", Look.Danger, "report", height = 50, modifier = Modifier.weight(1f)) { leave { home.store.move(threads, Folders.SPAM) } }
                    Button("Reply", Look.Soft, "reply", height = 50, modifier = Modifier.weight(1f)) { home.go(Screen.Write(replyTo(latest, state, me, all = false))) }
                } else {
                    val all = everyone(latest, me)
                    Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(PillShape).background(colors.mid).tap { home.go(Screen.Write(replyTo(latest, state, me, all = true))) }.padding(horizontal = 18.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Icon(if (all.size > 1) "reply_all" else "reply", 21, colors.primary); Text("Reply to ${listWords(all.map { firstName(state.nameOf(it.email) ?: it.name) })}", 15.5, 21, lines = 1)
                    }
                    if (all.size > 1) IconButton("reply", "Reply to sender only", colors.text, 23, 48, colors.mid) { home.go(Screen.Write(replyTo(latest, state, me, all = false))) }
                    IconButton("forward", "Forward", colors.text, 23, 48, colors.mid) { home.go(Screen.Write(forward(latest))) }
                }
            }
        }
        val m = target ?: latest
        ActionsSheet(sheet == "actions", home, state, m, { sheet = "" }, { sheet = it }) { leave { home.store.move(threads, Folders.SPAM) } }
        SnoozeSheets(sheet == "snooze", { sheet = "" }) { t -> leave { home.store.snooze(threads, t, untilWords(t)) } }
        LabelSheets(sheet == "labels", threads, home, state) { sheet = "" }
        MoveSheet(sheet == "move", home, threads, { sheet = "" }) { home.back() }
    }
}

@Composable
private fun ClosedMessage(m: Mail, me: String, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().tap("Expand", onClick = onClick).padding(20.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Avatar(m.from.name, m.from.email, 36, me = m.from.email == me)
    Column(Modifier.weight(1f)) {
        Text(if (m.from.email == me) "Me" else m.from.name, 15, 20, 500, heading = true, lines = 1)
        Text(m.preview, 14, 19, color = colors.muted, lines = 1)
    }
    if (m.attachments.isNotEmpty()) Icon("attach_file", 15, label = "Has attachments")
    Text(listDate(m.date), 12.5, 18, color = colors.muted)
}

@Composable
private fun Message(home: Home, state: MailState, m: Mail, onClose: () -> Unit, onMore: () -> Unit) {
    val me = home.store.address
    var body by remember(m.id) { mutableStateOf<MailBody?>(null) }
    var problem by remember(m.id) { mutableStateOf<String?>(null) }
    var tries by remember(m.id) { mutableIntStateOf(0) }
    LaunchedEffect(m.id, tries, state.offline) {
        if (body != null || m.locked) return@LaunchedEffect
        problem = null
        try { body = home.store.body(m) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = if (state.offline) "This message isn’t saved on this phone yet. It opens when you’re back online." else "Couldn’t open this message." }
    }
    var people by remember { mutableStateOf(false) }
    val trusted = m.from.email == me || home.store.isFamiliar(m)
    var links by remember(m.id) { mutableStateOf(false) }
    var images by remember(m.id) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(20.dp, 16.dp, 20.dp, 20.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (m.hiddenName != null) Box(Modifier.size(44.dp).background(colors.errorSoft, CircleShape), Alignment.Center) { Icon("warning", 23, colors.onErrorSoft) }
            else Avatar(m.from.name, m.from.email, 44, me = m.from.email == me, modifier = Modifier.clip(CircleShape).tap("Collapse", onClick = onClose))
            Column(Modifier.weight(1f).tap("Show addresses") { people = !people }) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (m.from.email == me) "Me" else m.from.name, 16, 21, 600, heading = true, lines = 1, modifier = Modifier.weight(1f, false)); Text(fullDate(m.date), 12.5, 18, color = colors.muted, lines = 1)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("to " + listWords((m.to + m.cc).map { if (it.email == me) "me" else firstName(state.nameOf(it.email) ?: it.name) }), 13.5, 20, color = colors.muted, lines = 1, modifier = Modifier.weight(1f, false)); Icon(if (people) "expand_less" else "expand_more", 17)
                }
            }
            IconButton("more_vert", "Message options", modifier = Modifier.offset(x = 12.dp), onClick = onMore)
        }
        if (people) SelectionContainer(Modifier.padding(top = 10.dp)) { Column(Modifier.fillMaxWidth().background(colors.low, RoundedCornerShape(14.dp)).padding(14.dp, 10.dp), Arrangement.spacedBy(4.dp)) {
            Hint("From: ${m.from.email}"); Hint("To: ${m.to.joinToString { it.email }}"); if (m.cc.isNotEmpty()) Hint("Cc: ${m.cc.joinToString { it.email }}"); Hint("Date: ${fullDate(m.date)}")
        } }
        SecurityLine(m, body, me)
        if (m.deliveryStatus == "bounced") Warning("This message wasn’t delivered", "The other mail server refused it. Check the address and try again.")
        if (m.hiddenName != null) Warning("Name hidden: it looked like someone else", "They called themselves “${m.hiddenName}”. We’re showing their real address instead.")

        val b = body
        when {
            m.locked -> Note("key", "This message is locked", "It was encrypted with an older key. Recover your old keys to read it.", Modifier.padding(top = 14.dp), "Recover older mail") { home.settings(SettingPage.Recover) }
            problem != null -> Note("cloud_off", null, problem!!, Modifier.padding(top = 14.dp), "Try again") { tries++ }
            b == null -> Box(Modifier.fillMaxWidth().padding(30.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), colors.primary, 2.5.dp) }
            else -> Content(home, m, b, trusted || links, trusted || images, trusted, { links = true }, { images = true })
        }
        Files(home, m)
    }
}

private fun MailState.nameOf(email: String) = messages.firstOrNull { it.from.email == email && it.hiddenName == null }?.from?.name

@Composable
private fun SecurityLine(m: Mail, body: MailBody?, me: String) {
    if (m.hiddenName != null) return
    val (icon, text, color) = when {
        body?.signature == Signature.Invalid -> Triple("gpp_bad", "Encrypted, but the signature doesn’t match. Check with the sender.", colors.error)
        m.e2e && (body?.signature == Signature.Verified) -> Triple("verified_user", "End-to-end encrypted, signature verified", colors.successText)
        m.e2e -> Triple("verified_user", "End-to-end encrypted", colors.successText)
        m.from.email == me -> Triple("lock_open", "Sent as regular email", colors.muted)
        else -> Triple("lock_open", "Regular email, stored encrypted", colors.muted)
    }
    Row(Modifier.padding(top = 12.dp, bottom = 14.dp), Arrangement.spacedBy(6.dp)) { Icon(icon, 16, color); Text(text, 13, 18, 500, color) }
}

@Composable
private fun Warning(title: String, text: String) = Column(Modifier.padding(top = 14.dp).fillMaxWidth().background(colors.errorSoft, RoundedCornerShape(16.dp)).padding(16.dp, 14.dp)) {
    Text(title, 15.5, 21, 600, colors.onErrorSoft, heading = true); Text(text, 14, 20, color = colors.onErrorSoft, modifier = Modifier.padding(top = 4.dp))
}

private fun css(c: Color) = "#" + (c.toArgb() and 0xFFFFFF).toString(16).padStart(6, '0')

@Composable
private fun Content(home: Home, m: Mail, body: MailBody, links: Boolean, images: Boolean, trusted: Boolean, onLinks: () -> Unit, onImages: () -> Unit) {
    val html = body.html
    var inline by remember(m.id) { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(m.id) {
        if (html != null && "cid:" in html) m.attachments.forEachIndexed { i, a ->
            val cid = a.contentId?.trim('<', '>') ?: return@forEachIndexed
            if (a.contentType.startsWith("image/")) runCatching { inline = inline + (cid to "data:${a.contentType};base64," + Base64.encode(home.store.attachment(m, i))) }
        }
    }
    val safe = remember(html, inline, links, images) { html?.let { HtmlMail.sanitize(it, inline, links, images) } }
    val textLinks = remember(body.text) { HtmlMail.splitLinks(body.text).any { it.second } }
    val blockedLinks = !links && ((safe?.links ?: 0) > 0 || (html == null && textLinks))
    val blockedImages = (safe?.blockedImages ?: 0) > 0
    var opening by remember { mutableStateOf<String?>(null) }

    if (!trusted && (blockedLinks || blockedImages)) Row(Modifier.padding(top = 10.dp, bottom = 16.dp).fillMaxWidth().background(colors.low, RoundedCornerShape(16.dp)).padding(16.dp, 14.dp, 10.dp, 6.dp), Arrangement.spacedBy(10.dp)) {
        Icon("visibility_off", 21, colors.text)
        Column {
            Text(if (blockedImages && blockedLinks) "Links and images are off" else if (blockedImages) "Images are off" else "Links are off", 15.5, 21, 600, heading = true)
            Text("This came from outside Mac Tidar." + if (blockedImages) " Images can tell the sender you opened it." else " Only turn links on if you expected this message.", 14, 20, color = colors.muted, modifier = Modifier.padding(top = 3.dp))
            Row(Modifier.offset(x = (-10).dp)) {
                if (blockedImages) Small("Show images", onImages)
                if (blockedLinks) Small("Turn on links", onLinks)
                if (m.hiddenName == null) Small("Always trust") { home.store.trust(m.from.email); home.say("Links and images from ${m.from.email} open from now on") { home.store.untrust(m.from.email) } }
            }
        }
    }
    if ((safe?.suspiciousLinks ?: 0) > 0) Warning("A link isn’t what it says", "The text names one website, but it opens another. Check the address before you go.")

    if (safe != null) {
        val c = colors
        // Mail that sets its own colours expects white paper, so dark looks only apply to plain mail.
        val own = remember(safe.html) { Regex("bgcolor|background|<table", RegexOption.IGNORE_CASE).containsMatchIn(safe.html) }
        val (paper, ink) = if (own && c.dark) Color.White to Color(0xFF191C17) else c.surface to c.text
        val page = remember(safe.html, paper, ink, images) {
            "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"referrer\" content=\"no-referrer\">" +
                "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:${if (images) " https:" else ""}; style-src 'unsafe-inline'\">" +
                "<style>html,body{margin:0;padding:0;background:${css(paper)};color:${css(ink)};font:16px/25px -apple-system,system-ui,Roboto,sans-serif;overflow-wrap:anywhere;-webkit-text-size-adjust:100%}img{max-width:100%;height:auto}table{max-width:100%}pre{white-space:pre-wrap}a{color:${css(c.primary)}}a[data-mt-link=off]{color:inherit;text-decoration:underline dotted}a[data-mt-link=suspicious]{color:${css(c.error)}}blockquote{margin:12px 0;padding-left:12px;border-left:3px solid ${css(c.faint)}}</style></head><body>${safe.html}</body></html>"
        }
        HtmlView(page, images, { opening = it }, Modifier.fillMaxWidth())
    } else SelectionContainer {
        val ink = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)
        val shown = buildAnnotatedString {
            for ((part, isLink) in HtmlMail.splitLinks(body.text.trimEnd())) if (isLink && links) withLink(LinkAnnotation.Clickable("link", TextLinkStyles(ink)) { opening = part }) { append(part) } else append(part)
        }
        Text(shown, style(16, 25))
    }
    LinkSheet(opening) { opening = null }
}

@Composable
private fun Small(text: String, onClick: () -> Unit) = Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).tap(onClick = onClick).padding(horizontal = 10.dp), Alignment.Center) { Text(text, 15, 20, 600, colors.primary, heading = true) }

/** Shows the real address before anything opens in the browser. */
@Composable
private fun LinkSheet(url: String?, onClose: () -> Unit) {
    val shown = remember(url) { url } ?: return
    androidx.compose.ui.window.Dialog(onClose) {
        Column(Modifier.background(colors.card, RoundedCornerShape(24.dp)).padding(22.dp)) {
            val mail = shown.startsWith("mailto:", true)
            Text(if (mail) "Write to this address?" else "Open this link?", 20, 26, 600, heading = true)
            Text(if (mail) shown.drop(7) else HtmlMail.linkHost(shown) ?: shown, 16, 23, 600, modifier = Modifier.padding(top = 10.dp))
            if (!mail) Text(shown, 13.5, 19, color = colors.muted, lines = 5, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(18.dp))
            Button("Open", modifier = Modifier.fillMaxWidth()) { onClose(); device.openLink(shown) }
            Button("Copy address", Look.Plain, modifier = Modifier.fillMaxWidth()) { device.copy(shown); onClose() }
        }
    }
}

@Composable
private fun Files(home: Home, m: Mail) {
    val files = m.attachments.withIndex().filter { !it.value.inline }
    if (files.isEmpty()) return
    Column(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
        files.forEach { (i, f) ->
            FileCard(f.filename, f.size, fileIcon(f), warn = Rules.isRiskyFile(f.filename), modifier = Modifier.tap { home.go(Screen.File(m, i)) })
        }
    }
}

@Composable
internal fun FileCard(name: String, size: Long, icon: String, warn: Boolean = false, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    val shape = RoundedCornerShape(14.dp); val red = icon == "picture_as_pdf" || warn; val tone = colors.tones.getValue("engineering")
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.card).border(1.dp, colors.line, shape).then(modifier).padding(10.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).background(if (red) colors.errorSoft else tone.background, RoundedCornerShape(10.dp)), Alignment.Center) { Icon(if (warn) "warning" else icon, 21, if (red) colors.onErrorSoft else tone.text) }
        Column(Modifier.weight(1f)) { Text(name, 13.5, 18, 500, lines = 1); Text(if (warn) "${sizeWords(size)}. This type of file can run code." else sizeWords(size), 12.5, 17, color = colors.muted) }
        trailing?.invoke()
    }
}

@Composable
private fun ActionsSheet(open: Boolean, home: Home, state: MailState, m: Mail, onClose: () -> Unit, show: (String) -> Unit, onSpam: () -> Unit) = Sheet(open, "Message actions", onClose, showTitle = false) {
    val me = home.store.address
    fun write(d: DraftState) { onClose(); home.go(Screen.Write(d)) }
    Row(Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Avatar(m.from.name, m.from.email, 40, me = m.from.email == me)
        Column { Text(m.from.name, 16, 21, 600, heading = true, lines = 1); Text(m.from.email, 14, 19, color = colors.muted, lines = 1) }
    }
    Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
        Tile("reply", "Reply", modifier = Modifier.weight(1f)) { write(replyTo(m, state, me, false)) }
        Tile("reply_all", "Reply all", modifier = Modifier.weight(1f)) { write(replyTo(m, state, me, true)) }
        Tile("forward", "Forward", modifier = Modifier.weight(1f)) { write(forward(m)) }
        Tile("schedule", "Snooze", modifier = Modifier.weight(1f)) { show("snooze") }
    }
    Line("Change labels", "label", padding = 20, min = 48, onClick = { show("labels") })
    Line("Move to folder", "drive_file_move", padding = 20, min = 48, onClick = { show("move") })
    Line("Show original", "code", padding = 20, min = 48, enabled = !m.locked, onClick = { onClose(); home.go(Screen.Original(m)) })
    if (m.from.email != me && m.folder != Folders.SPAM) Line("Report spam", "report", color = colors.error, padding = 20, min = 48, onClick = { onClose(); onSpam() })
}

// ── Attachment and original ──

@Composable
internal fun FileScreen(home: Home, at: Screen.File) {
    val f = at.mail.attachments[at.index]
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    var failed by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(0) }
    val risky = Rules.isRiskyFile(f.filename)
    LaunchedEffect(Unit) { if (!risky) try { bytes = home.store.attachment(at.mail, at.index) } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true } }
    BackGesture(home::back)
    StatusBar(darkIcons = false)
    CompositionPalette(palettes[0]) {
        val dark = Color(0xFF0A1C14); val pale = Color(0xFFB8D9C8)
        Column(Modifier.fillMaxSize().background(dark).windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton("close", "Close", Color.White, onClick = home::back)
                Column(Modifier.weight(1f).padding(start = 4.dp)) { Text(f.filename, 16, 21, 600, Color.White, heading = true, lines = 1); Text(sizeWords(f.size) + if (pages > 0) ", $pages page${if (pages == 1) "" else "s"}" else "", 13, 18, color = pale) }
                val b = bytes
                if (b != null) IconButton(if (device.iphone) "ios_share" else "download", "Save a copy", Color.White) { device.save(PickedFile(f.filename, f.contentType, b)) { if (it) home.say("Saved") } }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                val b = bytes
                when {
                    risky -> Message("warning", "This file can run code", "“${f.filename}” is a type that can harm a device, so the app won’t open it.", pale)
                    failed -> Message("cloud_off", "Couldn’t open this file", "Attachments aren’t saved on this phone, so you need to be online.", pale)
                    b == null -> CircularProgressIndicator(color = pale)
                    f.contentType.startsWith("image/") && f.contentType != "image/svg+xml" -> {
                        val image = remember(b) { runCatching { b.decodeToImageBitmap() }.getOrNull() }
                        if (image == null) Message("image", "Can’t show this picture", "Save a copy to open it in another app.", pale) else Picture(image, f.filename)
                    }
                    f.filename.endsWith(".pdf", true) || f.contentType == "application/pdf" -> PdfView(b, Modifier.fillMaxSize()) { pages = it }
                    f.contentType.startsWith("text/") || f.filename.substringAfterLast('.').lowercase() in setOf("json", "csv", "txt", "md", "log") -> SelectionContainer {
                        Text(androidx.compose.ui.text.AnnotatedString(b.decodeToString().take(200_000)), style(13.5, 20).copy(fontFamily = fonts.code), modifier = Modifier.fillMaxSize().padding(12.dp).background(Color.White, RoundedCornerShape(6.dp)).verticalScroll(rememberScrollState()).padding(16.dp))
                    }
                    else -> Message("description", "No preview for this file", "Save a copy to open it in another app.", pale)
                }
            }
            Row(Modifier.fillMaxWidth().background(palettes[0].sbFooter).windowInsetsPadding(WindowInsets.navigationBars).padding(14.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Icon("lock", 17, pale); Text("Opened on this phone only. Not saved.", 14, 19, color = pale) }
        }
    }
}

@Composable
private fun Picture(image: ImageBitmap, name: String) {
    var zoom by remember { mutableStateOf(1f) }; var move by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val gesture = androidx.compose.foundation.gestures.rememberTransformableState { z, pan, _ -> zoom = (zoom * z).coerceIn(1f, 6f); move = if (zoom == 1f) androidx.compose.ui.geometry.Offset.Zero else move + pan }
    Image(image, name, Modifier.fillMaxSize().padding(12.dp).clip(RoundedCornerShape(6.dp)).graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = move.x, translationY = move.y).transformable(gesture), contentScale = ContentScale.Fit)
}
@Composable
private fun Message(icon: String, title: String, text: String, pale: Color) = Column(Modifier.padding(36.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
    Icon(icon, 40, pale); Text(title, 20, 26, 600, Color.White, heading = true); Text(text, 15, 22, color = pale, align = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
internal fun OriginalScreen(home: Home, m: Mail) {
    var body by remember { mutableStateOf<MailBody?>(null) }
    LaunchedEffect(Unit) { body = runCatching { home.store.body(m) }.getOrNull() }
    ListPage("Original", home::back) {
        SelectionContainer { Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
            Hint("From: ${if (m.hiddenName != null) "“${m.hiddenName}” " else ""}<${m.from.email}>"); Hint("To: ${m.to.joinToString { it.email }}"); if (m.cc.isNotEmpty()) Hint("Cc: ${m.cc.joinToString { it.email }}")
            Hint("Date: ${m.date}"); Hint("Subject: ${m.subject}"); m.rfcMessageId?.let { Hint("Message-ID: $it") }
            Rule(Modifier.padding(vertical = 8.dp))
            Text(androidx.compose.ui.text.AnnotatedString((body?.html ?: body?.text ?: "Loading").take(100_000)), style(13, 19).copy(fontFamily = fonts.code))
        } }
    }
}
