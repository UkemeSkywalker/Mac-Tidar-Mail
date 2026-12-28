package com.mactidar.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.DraftContent
import com.mactidar.mail.core.HtmlMail
import com.mactidar.mail.core.LocalDraft
import com.mactidar.mail.core.Mail
import com.mactidar.mail.core.MailState
import com.mactidar.mail.core.MailStore
import com.mactidar.mail.core.Outgoing
import com.mactidar.mail.core.OutgoingFile
import com.mactidar.mail.core.Person
import com.mactidar.mail.core.Rules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.io.encoding.Base64

/** A message being written. Lives in memory; the encrypted draft is the only saved copy. */
internal class DraftState(val id: String = MailStore.newId(), val title: String = "New message", to: List<Person> = emptyList(), cc: List<Person> = emptyList(), subject: String = "", body: String? = null, val replyTo: Mail? = null, val quote: Mail? = null, val forwarding: Boolean = false) {
    val to = mutableStateListOf<Person>().also { it += to }
    val cc = mutableStateListOf<Person>().also { it += cc }
    var subject by mutableStateOf(subject)
    /** Null until the signature has been added. */
    var body by mutableStateOf(body)
    var quoted by mutableStateOf("")
    var quoteReady = false
    val files = mutableStateListOf<OutgoingFile>()
    var changed by mutableStateOf(false)
    var savedAt by mutableStateOf<String?>(null)
    var finished = false
    private var reference: Outgoing? = null

    /** From the send queue, after Undo or to fix a problem. */
    constructor(mail: Outgoing) : this(mail.id, "Edit message", mail.to, mail.cc, mail.subject, mail.text) { files += mail.files; reference = mail; changed = true; quoteReady = true }
    constructor(d: LocalDraft, state: MailState) : this(d.id, "Draft", d.content.to, d.content.cc, d.content.subject, d.content.body, replyTo = d.content.thread?.let { state.thread(it).lastOrNull() }) { quoteReady = true }

    val text get() = body.orEmpty().trimEnd() + if (quoted.isEmpty()) "" else "\n\n$quoted"
    val thread get() = reference?.thread ?: replyTo?.thread?.takeIf { !forwarding }
    fun content() = DraftContent(to = to.toList(), cc = cc.toList(), subject = subject, body = text, thread = thread)
    fun outgoing(archive: Boolean = false) = Outgoing(id, to.toList(), cc.toList(), subject.trim(), text, files.toList(), reference?.replyTo ?: replyTo?.rfcMessageId?.takeIf { !forwarding }, reference?.references ?: replyTo?.references.orEmpty().takeIf { !forwarding }.orEmpty(), thread, archive)
}

internal fun newDraft(to: List<Person> = emptyList()) = DraftState(to = to)
internal fun everyone(m: Mail, me: String): List<Person> = if (m.from.email == me) m.to + m.cc else (listOf(m.from) + m.to + m.cc).filter { it.email != me }.distinctBy { it.email }
private fun again(prefix: String, subject: String) = if (subject.startsWith("$prefix:", true)) subject else "$prefix: $subject"
internal fun replyTo(m: Mail, state: MailState, me: String, all: Boolean): DraftState {
    val names = state.messages.associate { it.from.email to it.from.name }
    fun named(p: Person) = p.copy(name = names[p.email] ?: p.name)
    val to = if (m.from.email == me) m.to.map(::named) else listOf(m.from)
    val cc = if (all) (m.to + m.cc).filter { p -> p.email != me && to.none { it.email == p.email } }.distinctBy { it.email }.map(::named) else emptyList()
    return DraftState(title = "Reply", to = to, cc = cc, subject = again("Re", m.subject), replyTo = m, quote = m)
}
internal fun forward(m: Mail) = DraftState(title = "Forward", subject = again("Fwd", m.subject), quote = m, forwarding = true)

@Composable
internal fun WriteScreen(home: Home, d: DraftState) {
    val store = home.store
    val state by store.state.collectAsState()
    val keys = remember { mutableStateMapOf<String, Boolean>() }
    var typing by remember { mutableStateOf("") }
    var typingCc by remember { mutableStateOf("") }
    var showCc by remember { mutableStateOf(d.cc.isNotEmpty()) }
    var inTo by remember { mutableStateOf(false) }
    var inCc by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf("") }
    var quoteOpen by remember { mutableStateOf(false) }
    val people = remember(state.messages.size) { store.people() }
    val everyone = d.to + d.cc

    LaunchedEffect(d) {
        if (d.body == null) d.body = state.settings.signature.trim().let { if (it.isEmpty()) "" else "\n\n$it" }
        val q = d.quote
        if (q != null && !d.quoteReady) {
            val body = runCatching { store.body(q) }.getOrNull()
            val text = body?.let { it.text.ifBlank { it.html?.let(HtmlMail::toText).orEmpty() } } ?: q.preview
            d.quoted = if (d.forwarding) "---------- Forwarded message ----------\nFrom: ${q.from.name} <${q.from.email}>\nDate: ${fullDate(q.date)}\nSubject: ${q.subject}\nTo: ${q.to.joinToString { it.email }}\n\n$text"
            else "On ${fullDate(q.date)}, ${q.from.name} <${q.from.email}> wrote:\n" + text.trim().lines().joinToString("\n") { "> $it" }
            d.quoteReady = true
            if (d.forwarding) q.attachments.forEachIndexed { i, a ->
                if (a.inline || Rules.isRiskyFile(a.filename)) return@forEachIndexed
                try {
                    val bytes = store.attachment(q, i)
                    if (d.files.sumOf { it.size } + bytes.size <= Rules.MAX_ATTACHMENTS) d.files += OutgoingFile(a.filename, a.contentType, bytes.size.toLong(), Base64.encode(bytes)) else home.say("“${a.filename}” is too big to forward. The limit is 2 MB.")
                } catch (e: CancellationException) { throw e } catch (_: Exception) { home.say("Couldn’t add “${a.filename}”. You need to be online.") }
            }
        }
    }
    LaunchedEffect(everyone.map { it.email }) { everyone.forEach { p -> if (p.email !in keys) store.hasKey(p.email)?.let { keys[p.email] = it } } }
    fun save() { if (!d.finished && d.changed) store.saveDraft(d.id, d.content()) }
    LaunchedEffect(d.body, d.subject, d.to.size, d.cc.size) { if (d.changed) { delay(1200); save(); val t = nowLocal(); d.savedAt = "${if (t.hour % 12 == 0) 12 else t.hour % 12}:${t.minute.toString().padStart(2, '0')} ${if (t.hour < 12) "AM" else "PM"}" } }
    DisposableEffect(d) { onDispose { save() } }

    fun add(list: MutableList<Person>, text: String): Boolean {
        val email = Regex("<([^>]+)>").find(text)?.groupValues?.get(1) ?: text.trim().trimEnd(',', ';')
        val full = if ('@' in email) email.lowercase() else return false
        if (!Rules.isEmail(full)) return false
        if (list.none { it.email == full }) { list += people.find { it.email == full } ?: Person(full.substringBefore('@'), full); d.changed = true }
        return true
    }
    /** Anything still being typed counts; false if it isn't an address. */
    fun settle(): Boolean {
        if (typing.isNotBlank()) { if (add(d.to, typing)) typing = "" else return false }
        if (typingCc.isNotBlank()) { if (add(d.cc, typingCc)) typingCc = "" else return false }
        return true
    }
    fun leave() { settle(); if (d.changed) { save(); home.say(if (d.files.isNotEmpty()) "Draft saved without its attachments" else "Draft saved") }; hideKeyboard(); home.back() }
    fun send(sure: Boolean = false) {
        if (!settle()) { asking = "address"; return }
        if (everyone.isEmpty() && d.to.isEmpty() && d.cc.isEmpty()) { asking = "nobody"; return }
        if (!sure && d.subject.isBlank()) { asking = "subject"; return }
        d.finished = true
        hideKeyboard()
        store.send(d.outgoing()) { back -> home.go(Screen.Write(DraftState(back))) }
        home.back()
    }
    fun attach() = device.pick(true) { picked ->
        for (f in picked) when {
            Rules.isRiskyFile(f.name) -> home.say("“${f.name}” is a type that can run code, so it can’t be sent.")
            d.files.sumOf { it.size } + f.bytes.size > Rules.MAX_ATTACHMENTS -> home.say("Attachments are limited to 2 MB per message for now.")
            else -> { d.files += OutgoingFile(f.name, f.type, f.bytes.size.toLong(), Base64.encode(f.bytes)); d.changed = true }
        }
    }

    BackGesture(::leave)
    StatusBar(darkIcons = !colors.dark)
    Box(Modifier.fillMaxSize().background(colors.surface)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp, 12.dp, 4.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
                IconButton("close", "Close and save draft", colors.text, onClick = ::leave)
                Text(d.title, 18, 26, 600, heading = true, spacing = -.01, lines = 1, modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
                IconButton("attach_file", "Attach a file", colors.text, onClick = ::attach)
                Row(Modifier.height(44.dp).clip(RoundedCornerShape(22.dp)).background(colors.primary).tap { send() }.padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Icon("send", 18, colors.onBrand); Text("Send", 16, 22, 600, colors.onBrand, heading = true) }
            }
            People("To", d.to, typing, { typing = it }, keys, { inTo = it }, focus = d.to.isEmpty(), onAdd = { add(d.to, it) }, onRemove = { d.to -= it; d.changed = true }) { if (!showCc) IconButton("expand_more", "Show Cc") { showCc = true } }
            if (showCc) People("Cc", d.cc, typingCc, { typingCc = it }, keys, { inCc = it }, onAdd = { add(d.cc, it) }, onRemove = { d.cc -= it; d.changed = true }) {}
            val query = if (inTo) typing else if (inCc) typingCc else ""
            if (query.isNotBlank()) Suggestions(query, people.filter { p -> everyone.none { it.email == p.email } }, keys, store, Modifier.weight(1f)) { text ->
                if (add(if (inTo) d.to else d.cc, text)) { if (inTo) typing = "" else typingCc = "" }
            }
            else {
                if (d.replyTo == null) Label("From") { Text(store.address, 15.5, 22, lines = 1) }
                Label("Subject") {
                    BasicTextField(d.subject, { d.subject = it; d.changed = true }, Modifier.fillMaxWidth().semantics { contentDescription = "Subject" }, textStyle = style(16, 22, 600, heading = true), singleLine = true, cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next))
                }
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    d.body?.let { b -> TextArea(b, { if (it != d.body) { d.body = it; d.changed = true } }, "Message", style(16, 25), colors.primary, d.to.isNotEmpty(), colors.surface, modifier = Modifier.weight(1f).fillMaxWidth().padding(20.dp, 12.dp, 20.dp, 4.dp)) }
                    if (quoteOpen) Text(d.quoted, 13.5, 20, color = colors.muted, modifier = Modifier.weight(.7f).verticalScroll(rememberScrollState()).padding(20.dp, 8.dp))
                    if (d.quoted.isNotEmpty()) Row(Modifier.padding(horizontal = 12.dp)) {
                        Button(if (quoteOpen) "Hide earlier message" else "Show earlier message", Look.Plain, height = 40, size = 14) { quoteOpen = !quoteOpen }
                        Button("Remove it", Look.Plain, height = 40, size = 14) { d.quoted = ""; quoteOpen = false; d.changed = true }
                    }
                    if (d.files.isNotEmpty()) Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(20.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
                        d.files.forEach { f -> FileCard(f.name, f.size, fileIcon(com.mactidar.mail.core.AttachmentMeta(f.name, f.type, f.size))) { IconButton("close", "Remove ${f.name}", colors.text, 21) { d.files -= f } } }
                    }
                    if (d.savedAt != null) Text("Draft saved at ${d.savedAt}, encrypted", 13, 18, color = colors.muted, modifier = Modifier.padding(20.dp, 4.dp, 20.dp, 10.dp))
                }
            }
            Bottom(everyone, keys, onDelete = { asking = "discard" }, onAttach = ::attach) { mark -> d.body = d.body.orEmpty().let { b -> if (b.startsWith("\n")) mark + b else "$b\n$mark" }; d.changed = true }
        }
        Ask(asking == "discard", "Delete this draft?", "It’s removed from all your devices.", "Delete draft", "Keep writing", danger = true, onClose = { asking = "" }) { d.finished = true; store.removeDraft(d.id); home.back(); home.say("Draft deleted") }
        Ask(asking == "subject", "Send without a subject?", "A subject helps people find your message later.", "Send anyway", "Add a subject", onClose = { asking = "" }) { asking = ""; send(sure = true) }
        Ask(asking == "nobody" || asking == "address", if (asking == "nobody") "Who is it for?" else "Check the address", if (asking == "nobody") "Add at least one person before you send." else "“${typing.ifBlank { typingCc }}” isn’t a full address, like name@company.com.", "OK", "Close", onClose = { asking = "" }) { asking = "" }
    }
}

@Composable
private fun Label(name: String, content: @Composable () -> Unit) = Column {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(20.dp, 0.dp, 8.dp, 0.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Text(name, 15, 20, color = colors.muted, modifier = Modifier.width(labelWidth)); Box(Modifier.weight(1f)) { content() } }
    Rule()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun People(name: String, list: List<Person>, typing: String, onType: (String) -> Unit, keys: Map<String, Boolean>, onFocus: (Boolean) -> Unit, focus: Boolean = false, onAdd: (String) -> Boolean, onRemove: (Person) -> Unit, end: @Composable () -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (focus) { delay(300); runCatching { requester.requestFocus() } } }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(20.dp, 0.dp, 8.dp, 0.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text(name, 15, 20, color = colors.muted, modifier = Modifier.width(labelWidth))
        FlowRow(Modifier.weight(1f).padding(vertical = 8.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
            list.forEach { p ->
                val shape = RoundedCornerShape(16.dp)
                Row(Modifier.height(32.dp).clip(shape).border(1.dp, colors.faint, shape).tap("Remove") { onRemove(p) }.padding(4.dp, 0.dp, 10.dp, 0.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Avatar(p.name, p.email, 24); Text(firstName(p.name), 14.5, 20, 500, lines = 1)
                    if (keys[p.email] == true) Icon("verified_user", 15, colors.successText, "On Mac Tidar Mail") else Icon("close", 14, label = "Remove")
                }
            }
            BasicTextField(typing, { v ->
                if (v.lastOrNull() in setOf(',', ';', ' ') && onAdd(v.dropLast(1))) onType("") else onType(v)
            }, Modifier.heightIn(min = 32.dp).widthIn(min = 90.dp).weight(1f).padding(vertical = 5.dp).focusRequester(requester).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused); if (!it.isFocused && typing.isNotBlank() && onAdd(typing)) onType("") }.semantics { contentDescription = "$name, add people" },
                textStyle = style(15.5, 22), singleLine = true, cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { if (typing.isBlank()) defaultKeyboardAction(ImeAction.Next) else if (onAdd(typing)) onType("") }))
        }
        end()
    }
    Box(Modifier.fillMaxWidth().height(if (focused) 2.dp else 1.dp).background(if (focused) colors.primary else colors.line))
}

@Composable
private fun Suggestions(query: String, people: List<Person>, keys: MutableMap<String, Boolean>, store: MailStore, modifier: Modifier, onPick: (String) -> Unit) = Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    val q = query.trim()
    val found = remember(q, people) {
        fun rank(p: Person) = if (p.name.split(' ').any { it.startsWith(q, true) } || p.email.startsWith(q, true)) 0 else if (p.name.contains(q, true) || p.email.substringBefore('@').contains(q, true)) 1 else 2
        people.filter { rank(it) < 2 }.sortedBy(::rank).take(5)
    }
    LaunchedEffect(found) { found.forEach { p -> if (p.email !in keys) store.hasKey(p.email)?.let { keys[p.email] = it } } }
    if (found.isNotEmpty()) Text("People you’ve emailed", 13.5, 18, 500, colors.muted, modifier = Modifier.padding(20.dp, 16.dp, 20.dp, 6.dp))
    found.forEach { p ->
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).tap { onPick(p.email) }.padding(horizontal = 20.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Avatar(p.name, p.email)
            Column(Modifier.weight(1f)) { Text(marked(p.name, listOf(q)), style(16, 22), 1); Text(p.email, 13.5, 18, color = colors.muted, lines = 1) }
            if (keys[p.email] == true) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { Icon("verified_user", 16, colors.successText); Text("Encrypted", 13, 18, 500, colors.successText) }
        }
    }
    val full = Rules.isEmail(q.trimEnd(','))
    if (found.isNotEmpty()) Rule(Modifier.padding(20.dp, 8.dp))
    Line("Use “$q” as an address", "person_add", if (full) null else "Type a full address, like name@company.com", padding = 20, enabled = full, onClick = { onPick(q) })
}

@Composable
private fun Bottom(people: List<Person>, keys: Map<String, Boolean>, onDelete: () -> Unit, onAttach: () -> Unit, onMark: (String) -> Unit) {
    val outside = people.filter { keys[it.email] == false }
    val secure = people.isNotEmpty() && people.all { keys[it.email] == true }
    val tone = colors.tones.getValue(if (secure) "engineering" else "invoices")
    Column(Modifier.fillMaxWidth()) {
        if (secure || outside.isNotEmpty()) Row(Modifier.fillMaxWidth().background(tone.background).padding(20.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(if (secure) "verified_user" else "lock_open", 17, tone.text)
            Text(if (secure) "End-to-end encrypted. Everyone here uses Mac Tidar Mail." else if (outside.size == people.size) "People outside Mac Tidar get your message as regular email." else "${listOf(firstName(outside[0].name)).first()}${if (outside.size > 1) " and ${outside.size - 1} more" else ""} will get this as regular email.", 13, 18, 500, tone.text)
        }
        Row(Modifier.fillMaxWidth().background(colors.low).windowInsetsPadding(sideInsets).padding(8.dp, 4.dp), Arrangement.SpaceBetween) {
            IconButton("attach_file", "Attach a file", onClick = onAttach)
            IconButton("format_list_bulleted", "Add a list") { onMark("• ") }
            IconButton("format_quote", "Add a quote") { onMark("> ") }
            IconButton("keyboard_arrow_down", "Hide keyboard") { hideKeyboard() }
            IconButton("delete", "Delete draft", onClick = onDelete)
        }
    }
}

/** Room for "Subject" on one line. Measured from its own text size, because phones enlarge small text more than large. */
private val labelWidth @Composable get() = with(LocalDensity.current) { 15.sp.toDp() } * (58 / 15f)
