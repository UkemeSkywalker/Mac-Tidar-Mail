package com.mactidar.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.Biometry
import com.mactidar.mail.core.Device as SignedInDevice
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.MailLabel
import com.mactidar.mail.core.Rules
import com.mactidar.mail.core.WrongPassword
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

@Composable
internal fun SettingScreen(home: Home, page: SettingPage) = when (page) {
    SettingPage.Main -> Main(home); SettingPage.Appearance -> Appearance(home); SettingPage.Swipe -> Swipes(home); SettingPage.Notifications -> Notifications(home)
    SettingPage.Signature -> SignatureEditor(home); SettingPage.Security, SettingPage.Devices -> Security(home); SettingPage.LockAfter -> LockAfter(home); SettingPage.Trusted -> Trusted(home)
    SettingPage.Recover -> Recover(home); SettingPage.NewRecovery -> NewRecovery(home); SettingPage.Password -> Password(home); SettingPage.Labels -> Labels(home); SettingPage.About -> About(home); SettingPage.Delete -> Delete(home)
}

private fun lockWords(minutes: Int) = when (minutes) { 0 -> "Straight away"; 1 -> "1 minute"; 60 -> "1 hour"; else -> "$minutes minutes" }

@Composable
private fun Main(home: Home) {
    val state by home.store.state.collectAsState()
    val prefs by home.client.preferences.collectAsState()
    val box = home.store.mailbox
    var leaving by remember { mutableStateOf(false) }; var emptying by remember { mutableStateOf(false) }
    val work = rememberWork()
    Box {
        ListPage("Settings", home::back) {
            Row(Modifier.padding(16.dp, 0.dp, 16.dp, 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.sb).padding(16.dp, 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(colors.sbBadge, CircleShape), Alignment.Center) { Text(initials(box.displayName), 17, 22, 600, colors.sbBadgeText, heading = true) }
                Column(Modifier.weight(1f)) { Text(box.displayName, 17, 23, 600, colors.sbStrong, heading = true, lines = 1); Text(box.address, 14, 20, color = colors.sbText, lines = 1) }
            }
            Group("Mail") {
                Line("Appearance", "palette", value = palettes.first { it.id == prefs.theme }.name.substringAfterLast(' '), arrow = true, onClick = { home.settings(SettingPage.Appearance) })
                Line("Swipe actions", "swipe", arrow = true, onClick = { home.settings(SettingPage.Swipe) })
                Line("Notifications", "notifications", arrow = true, onClick = { home.settings(SettingPage.Notifications) })
                Line("Signature", "signature", arrow = true, onClick = { home.settings(SettingPage.Signature) })
                Line("Labels", "label", value = "${state.labels.size}", arrow = true, onClick = { home.settings(SettingPage.Labels) })
            }
            Group("Security") {
                Line("Privacy and security", "shield", arrow = true, onClick = { home.settings(SettingPage.Security) })
                Line("Recover older mail", "key", value = if (state.lockedKeys > 0) "Locked mail" else null, arrow = true, onClick = { home.settings(SettingPage.Recover) })
            }
            Group {
                val trash = state.messages.count { it.folder == Folders.TRASH }
                Line("Empty Trash", "delete", value = "$trash message${if (trash == 1) "" else "s"}", enabled = trash > 0, onClick = { emptying = true })
                Line("About Mac Tidar Mail", "info", arrow = true, onClick = { home.settings(SettingPage.About) })
                Line("Sign out", "logout", color = colors.error, onClick = { leaving = true })
            }
        }
        Ask(emptying, "Empty Trash?", "Everything in it is deleted for good.", "Empty Trash", danger = true, onClose = { emptying = false }) { emptying = false; home.store.empty(Folders.TRASH) }
        SignOutSheet(leaving, home, work) { leaving = false }
    }
}

@Composable
private fun Appearance(home: Home) {
    val prefs by home.client.preferences.collectAsState()
    val state by home.store.state.collectAsState()
    ListPage("Appearance", home::back) {
        palettes.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 16.dp), Arrangement.spacedBy(12.dp)) {
                row.forEach { p -> Skin(p, p.id == prefs.theme, Modifier.weight(1f)) { home.client.setPreferences { it.copy(theme = p.id) } } }
            }
        }
        Spacer(Modifier.height(8.dp))
        Group {
            Line("Use Cyber Obsidian at night", detail = "Follows your phone’s dark mode") { Toggle(prefs.followSystem, "Use Cyber Obsidian at night") { on -> home.client.setPreferences { it.copy(followSystem = on) } } }
            Line("Compact list", detail = "Fits more mail on screen") { Toggle(state.settings.density == "compact", "Compact list") { on -> home.store.updateSettings { it.copy(density = if (on) "compact" else "comfortable") } } }
        }
    }
}

@Composable
private fun Skin(p: Palette, on: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(modifier.tap(role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onClick).semantics { selected = on }, Arrangement.spacedBy(9.dp), Alignment.CenterHorizontally) {
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().height(168.dp).border(if (on) 3.dp else 1.dp, if (on) colors.primary else colors.line, shape).padding(if (on) 3.dp else 1.dp).clip(RoundedCornerShape(16.dp)).background(p.sb)) {
        Box(Modifier.padding(10.dp, 12.dp).fillMaxWidth().height(12.dp).background(p.sbTrack, CircleShape))
        Column(Modifier.padding(top = 36.dp).fillMaxSize().background(p.surface, RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)).padding(9.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
            listOf(p.primary to .7f, p.tones.getValue("invoices").background to .55f, p.tones.getValue("product").background to .64f).forEach { (dot, w) ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(18.dp).background(dot, CircleShape))
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { Box(Modifier.fillMaxWidth(w).height(5.dp).background(p.text, CircleShape)); Box(Modifier.fillMaxWidth(w + .24f).height(4.dp).background(p.faint, CircleShape)) }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp, 9.dp).size(32.dp, 17.dp).background(p.sbCta, RoundedCornerShape(6.dp)))
    }
    Text(p.name, 13, 18, if (on) 600 else 500, if (on) colors.primary else colors.text, align = TextAlign.Center)
}

@Composable
private fun Swipes(home: Home) {
    val prefs by home.client.preferences.collectAsState()
    var changing by remember { mutableStateOf("") }
    Box {
        ListPage("Swipe actions", home::back) {
            listOf("Swipe right" to prefs.swipeRight, "Swipe left" to prefs.swipeLeft).forEach { (title, id) ->
                val kind = swipeKinds.first { it.id == id }; val (bg, ink) = swipeColors(id); val right = title == "Swipe right"
                Group(title) {
                    Box(Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp).fillMaxWidth().height(76.dp).clip(RoundedCornerShape(14.dp)).background(bg)) {
                        Box(Modifier.align(if (right) Alignment.CenterStart else Alignment.CenterEnd).size(84.dp, 76.dp), Alignment.Center) { Icon(kind.icon, 24, ink) }
                        Row(Modifier.fillMaxSize().padding(start = if (right) 84.dp else 0.dp, end = if (right) 0.dp else 84.dp).background(colors.low, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Box(Modifier.size(36.dp).background(colors.high, CircleShape))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { Box(Modifier.size(84.dp, 9.dp).background(colors.faint, CircleShape)); Box(Modifier.size(140.dp, 8.dp).background(colors.high, CircleShape)) }
                        }
                    }
                    Line(kind.name, kind.icon, onClick = { changing = title }) { Text("Change", 15, 20, 600, colors.primary, heading = true) }
                }
            }
            Group("After you archive or delete") {
                Choice("Go back to the inbox", prefs.afterArchive != "next") { home.client.setPreferences { it.copy(afterArchive = "inbox") } }
                Choice("Open the next conversation", prefs.afterArchive == "next") { home.client.setPreferences { it.copy(afterArchive = "next") } }
            }
        }
        Sheet(changing != "", changing, { changing = "" }) {
            val right = changing == "Swipe right"
            swipeKinds.forEach { k -> Choice(k.name, k.id == if (right) prefs.swipeRight else prefs.swipeLeft) { home.client.setPreferences { if (right) it.copy(swipeRight = k.id) else it.copy(swipeLeft = k.id) }; changing = "" } }
        }
    }
}

@Composable
private fun Notifications(home: Home) {
    val prefs by home.client.preferences.collectAsState()
    var hours by remember { mutableStateOf(false) }
    fun set(edit: (com.mactidar.mail.core.Preferences) -> com.mactidar.mail.core.Preferences) = home.client.setPreferences(edit)
    Box {
        ListPage("Notifications", home::back) {
            Note("info", "Not switched on yet", "Phone notifications need an update to the Mac Tidar service. Your choices here are saved for when they start.", Modifier.padding(16.dp, 0.dp, 16.dp, 18.dp))
            Group { Line("New mail") { Toggle(prefs.notify, "New mail") { on -> set { it.copy(notify = on) } } } }
            if (prefs.notify) {
                Group("Notify me about") { listOf("primary" to "Everything in Primary", "starred" to "Starred conversations only", "all" to "All mail").forEach { (id, name) -> Choice(name, prefs.notifyAbout == id) { set { it.copy(notifyAbout = id) } } } }
                Group("Privacy", "When this is on, names and subjects are unlocked on this phone. They’re never sent as readable text.") { Line("Show sender and subject", detail = "Off: notifications say “You have new mail”") { Toggle(prefs.notifyPreview, "Show sender and subject") { on -> set { it.copy(notifyPreview = on) } } } }
                Group("Quiet hours") {
                    Line("Hold notifications") { Toggle(prefs.quietHours, "Hold notifications") { on -> set { it.copy(quietHours = on) } } }
                    if (prefs.quietHours) Line("${clock(prefs.quietFrom)} to ${clock(prefs.quietTo)}", "schedule", arrow = true, onClick = { hours = true })
                }
            }
        }
        HoursSheet(hours, prefs.quietFrom, prefs.quietTo, { hours = false }) { a, b -> hours = false; set { it.copy(quietFrom = a, quietTo = b) } }
    }
}

@Composable
private fun SignatureEditor(home: Home) {
    val state by home.store.state.collectAsState()
    var text by remember { mutableStateOf(state.settings.signature) }
    ListPage("Signature", home::back, action = { Button("Save", height = 44) { home.store.updateSettings { it.copy(signature = text.trimEnd()) }; home.back(); home.say("Signature saved") } }) {
        Text("Added to new messages and replies.", 15, 22, color = colors.muted, modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp))
        val shape = RoundedCornerShape(18.dp)
        TextArea(text, { text = it }, "Signature", style(16, 24), colors.primary, true, colors.card, Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(152.dp).clip(shape).background(colors.card).border(1.5.dp, colors.primary, shape).padding(18.dp, 14.dp))
        Spacer(Modifier.height(24.dp))
        Group("How it looks") { Column(Modifier.padding(18.dp, 12.dp)) { Text("Talk soon,"); Text("\n" + text, color = colors.muted) } }
    }
}

@Composable
private fun Labels(home: Home) {
    val state by home.store.state.collectAsState()
    var editing by remember { mutableStateOf<MailLabel?>(null) }; var adding by remember { mutableStateOf(false) }; var deleting by remember { mutableStateOf<MailLabel?>(null) }
    Box {
        ListPage("Labels", home::back, action = { IconButton("add", "Create label", colors.text) { adding = true } }) {
            Group(note = "Label names are encrypted. Mac Tidar can’t read them.") { state.labels.forEach { l ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap { editing = l }.padding(start = 18.dp, end = 6.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) { ToneDot(l.tone); Text(l.name, 16, 22, modifier = Modifier.weight(1f)); IconButton("delete", "Delete ${l.name}", size = 21) { deleting = l } }
            } }
        }
        NewLabelSheet(adding, home, { adding = false }) {}
        editing?.let { l -> NewLabelSheet(true, home, { editing = null }, l) {} }
        Ask(deleting != null, "Delete “${deleting?.name}”?", "It’s taken off every message. The messages stay.", "Delete label", danger = true, onClose = { deleting = null }) { deleting?.let { home.store.deleteLabel(it.id) }; deleting = null }
    }
}

@Composable
private fun Security(home: Home) {
    val client = home.client
    val prefs by client.preferences.collectAsState()
    val state by home.store.state.collectAsState()
    val work = rememberWork()
    var bio by remember { mutableStateOf(client.biometricOn) }
    var devices by remember { mutableStateOf<List<SignedInDevice>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var everywhere by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { devices = runCatching { client.devices() }.getOrNull(); loaded = true }
    Box {
        ListPage("Privacy and security", home::back) {
            Group("Lock") {
                if (client.biometry != Biometry.None) Line("Unlock with ${unlockName(client)}", unlockIcon(client)) { Toggle(bio, "Unlock with ${unlockName(client)}", !work.busy) { on -> work.run { if (client.setBiometrics(on)) bio = on } } }
                Line("Lock after", "lock_clock", value = lockWords(prefs.lockAfterMinutes), arrow = true, onClick = { home.settings(SettingPage.LockAfter) })
                Line("Hide mail in app switcher", "visibility_off") { Toggle(prefs.hideInSwitcher, "Hide mail in app switcher") { on -> client.setPreferences { it.copy(hideInSwitcher = on) } } }
            }
            Group("Your devices", if (loaded && devices == null) "The full list appears here after an update to the Mac Tidar service." else null) {
                val others = devices.orEmpty().sortedByDescending { it.current }
                if (others.none { it.current }) Line("This phone", "smartphone", "Active now")
                others.forEach { d ->
                    Line(if (d.current) "This phone" else d.name.ifBlank { "Unnamed device" }, if (d.current) "smartphone" else "public", if (d.current) "Active now" else runCatching { "Last used " + fullDate(Instant.parse(d.lastUsedAt)) }.getOrNull()) {
                        if (!d.current) Box(Modifier.heightIn(min = 44.dp).tap(enabled = !work.busy) { work.run { client.endDevice(d.id); devices = client.devices() } }, Alignment.Center) { Text("Sign out", 15, 20, 600, colors.error, heading = true) }
                    }
                }
                Line("Sign out of all devices", "logout", color = colors.error, onClick = { everywhere = true })
            }
            Problem(work.problem, Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp))
            Group("Links and images", "Mail from outside Mac Tidar opens with links and images off. These senders are the exception.") { Line("Senders you always trust", "verified_user", value = "${state.settings.trustedSenders.size}", arrow = true, onClick = { home.settings(SettingPage.Trusted) }) }
            Group {
                Line("Change password", "password", arrow = true, onClick = { home.settings(SettingPage.Password) })
                Line("Recovery file", "key", prefs.recoverySavedAt?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { "Saved ${longDate(it)}" } ?: "Save a new one", arrow = true, onClick = { home.settings(SettingPage.NewRecovery) })
            }
            Group { Line("Delete account", "delete_forever", color = colors.error, onClick = { home.settings(SettingPage.Delete) }) }
        }
        Ask(everywhere, "Sign out of all devices?", "This phone signs out now. Others erase their saved mail the next time they connect, so one that stays offline keeps it, still locked.", "Sign out everywhere", danger = true, busy = work.busy, onClose = { everywhere = false }) { work.run { client.signOut(everywhere = true) } }
    }
}

@Composable
private fun LockAfter(home: Home) {
    val prefs by home.client.preferences.collectAsState()
    ListPage("Lock after", home::back) { Group(note = "Counted from when you leave the app. Your mailbox also locks when you restart your phone.") { listOf(0, 1, 5, 15, 60).forEach { m -> Choice(lockWords(m), prefs.lockAfterMinutes == m) { home.client.setPreferences { it.copy(lockAfterMinutes = m) } } } } }
}

@Composable
private fun Trusted(home: Home) {
    val state by home.store.state.collectAsState()
    val names = remember(state.messages.size) { state.messages.associate { it.from.email to it.from.name } }
    ListPage("Trusted senders", home::back) {
        val list = state.settings.trustedSenders
        if (list.isEmpty()) Nothing("No one yet", "Add someone from any message they send you.")
        else Group(note = "Links and images in their mail open straight away. Add someone from any message they send you.") { list.forEach { e ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Avatar(names[e] ?: e, e); Column(Modifier.weight(1f)) { Text(names[e] ?: e.substringBefore('@'), 16, 22, lines = 1); Text(e, 13.5, 18, color = colors.muted, lines = 1) }
                Box(Modifier.heightIn(min = 44.dp).tap { home.store.untrust(e) }, Alignment.Center) { Text("Remove", 15, 20, 600, colors.error, heading = true) }
            }
        } }
    }
}

@Composable
private fun Password(home: Home) {
    var current by remember { mutableStateOf("") }; var new by remember { mutableStateOf("") }
    val work = rememberWork()
    ListPage("Change password", home::back, bottom = {
        Button("Change password", busy = work.busy, enabled = current.isNotEmpty() && Rules.password(new).ok && current != new, modifier = Modifier.fillMaxWidth()) { work.run({ if (it is WrongPassword) "Your current password isn’t right." else words(it) }) { home.client.changePassword(current, new); home.back(); home.say("Password changed") } }
    }) {
        Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(18.dp)) {
            Field(current, { current = it; work.problem = null }, "Current password", secret = true, problem = work.problem)
            Field(new, { new = it }, "New password", secret = true, last = true, hint = Rules.PASSWORD_HELP)
            Note("devices", text = "Your other devices will ask for the new password. All your mail stays open here.")
        }
    }
}

/** Asks for the password first when the mailbox was opened with Face ID, since keys can't be saved without it. */
@Composable
private fun NeedPassword(home: Home, title: String, content: @Composable () -> Unit) {
    var ready by remember { mutableStateOf(!home.client.needsPassword) }
    if (ready) return content()
    val work = rememberWork(); var typed by remember { mutableStateOf("") }
    fun go() = work.run { home.client.confirmPassword(typed); ready = true }
    ListPage(title, home::back, bottom = { Button("Continue", busy = work.busy, enabled = typed.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { go() } }) {
        Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(16.dp)) { Text("Enter your password to change how your mailbox is locked.", 16, 24, color = colors.muted); Field(typed, { typed = it; work.problem = null }, "Password", secret = true, last = true, problem = work.problem, onDone = { go() }) }
    }
}

@Composable
private fun NewRecovery(home: Home) = NeedPassword(home, "Recovery file") {
    val work = rememberWork(); var made by remember { mutableStateOf<Pair<String, String>?>(null) }; var saved by remember { mutableStateOf(false) }
    val m = made
    ListPage("Recovery file", home::back, bottom = {
        if (m == null) Button("Make a new recovery file", busy = work.busy, modifier = Modifier.fillMaxWidth()) { work.run { made = home.client.newRecovery() } }
        else Button("Done", enabled = saved, modifier = Modifier.fillMaxWidth()) { home.client.setPreferences { it.copy(recoverySavedAt = nowLocal().date.toString()) }; home.back(); home.say("Recovery file updated") }
    }) {
        Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(14.dp)) {
            if (m == null) { Text("Your recovery file opens your mail if you forget your password. We can’t show the old one again, but you can replace it.", 16, 24, color = colors.muted); Note("info", text = "The new file replaces the old one. The old file stops working.") }
            else { Text("Save this somewhere safe, not in this mailbox.", 16, 24, color = colors.muted); RecoveryCode(m.first); SaveRecoveryButton(home.store.address, m.second) { saved = true }; SavedBox(saved) { saved = it } }
            Problem(work.problem)
        }
    }
}

@Composable
private fun Recover(home: Home) = NeedPassword(home, "Recover older mail") {
    val state by home.store.state.collectAsState()
    var way by remember { mutableStateOf("") }; var text by remember { mutableStateOf("") }; var done by remember { mutableStateOf(false) }
    val work = rememberWork()
    fun finish(count: Int) { if (count > 0) done = true else work.problem = "That didn’t open any locked mail." }
    if (done) {
        val tone = colors.tones.getValue("engineering")
        return@NeedPassword Page(bottom = { Button("Save a new recovery file", modifier = Modifier.fillMaxWidth()) { home.back(); home.settings(SettingPage.NewRecovery) }; Button("Go to inbox", Look.Plain, modifier = Modifier.fillMaxWidth()) { home.show(Folders.INBOX) } }) {
            Badge("lock_open", tone.background, tone.text); Heading("Your older mail is back"); Lead("Everything from before the reset is open again on this phone."); Spacer(Modifier.height(20.dp))
            Note("key", text = "Your old recovery file still opens old mail. Save a new one to cover mail from now on.")
        }
    }
    when (way) {
        "code" -> Page({ way = ""; work.problem = null }, title = "Recovery code", bottom = {
            val n = text.count { it.isLetterOrDigit() } / 4
            Button("Open older mail", busy = work.busy, enabled = n >= 13, modifier = Modifier.fillMaxWidth()) { work.run { finish(home.client.recover(text)) } }
        }) {
            Text("Type or paste all 13 groups. Capitals and spaces don’t matter.", 16, 24, color = colors.muted)
            val shape = RoundedCornerShape(18.dp)
            TextArea(text, { text = it.uppercase() }, "Recovery code", style(18, 30).copy(fontFamily = fonts.code), colors.primary, true, colors.card, Modifier.padding(top = 18.dp).fillMaxWidth().height(184.dp).clip(shape).background(colors.card).border(1.5.dp, colors.primary, shape).padding(16.dp))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) { Text("${text.count { it.isLetterOrDigit() } / 4} of 13 groups", 14, 20, color = colors.muted, modifier = Modifier.weight(1f)); Button("Paste", Look.Plain, height = 44, size = 15) { device.paste()?.let { text = it } } }
            Problem(work.problem)
        }
        "password" -> Page({ way = ""; work.problem = null }, title = "Previous password", bottom = { Button("Open older mail", busy = work.busy, enabled = text.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { work.run { finish(home.client.recoverWithOldPassword(text)) } } }) {
            Text("The one you used before the reset.", 16, 24, color = colors.muted); Spacer(Modifier.height(18.dp)); Field(text, { text = it; work.problem = null }, "Previous password", secret = true, last = true, problem = work.problem)
        }
        else -> Page(home::back, title = "Recover older mail", close = true, bottom = { Button("Do this later", Look.Plain, modifier = Modifier.fillMaxWidth(), onClick = home::back) }) {
            Text(if (state.lockedKeys > 0) "Mail from before your password reset is still locked. Any one of these opens it." else "All your mail is open. If you ever reset your password, these bring back older mail.", 16, 24, color = colors.muted)
            Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(10.dp)) {
                val on = state.lockedKeys > 0 && !work.busy
                Way("Recovery file", "The file you saved when you signed up", "description", true, on) { device.pick(false) { f -> f.firstOrNull()?.let { file -> work.run { finish(home.client.recover(file.bytes.decodeToString().take(20_000))) } } } }
                Way("Recovery code", "Type or paste the 13 groups of characters", "key", false, on) { text = ""; way = "code" }
                Way("Previous password", "The one you used before the reset", "password", false, on) { text = ""; way = "password" }
            }
            Problem(work.problem, Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
private fun Way(title: String, text: String, icon: String, strong: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.card).border(1.dp, colors.line, shape).tap(enabled = enabled, onClick = onClick).padding(14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).background(if (strong && enabled) colors.primary else colors.low, RoundedCornerShape(14.dp)), Alignment.Center) { Icon(icon, 23, if (!enabled) colors.outline else if (strong) colors.onBrand else colors.primary) }
        Column(Modifier.weight(1f)) { Text(title, 16.5, 22, 600, if (enabled) colors.text else colors.muted, heading = true); Text(text, 14, 21, color = colors.muted) }
        if (enabled) Icon("chevron_right", 22, colors.text)
    }
}

@Composable
private fun About(home: Home) = ListPage("About Mac Tidar Mail", home::back) {
    Group { Line("Version", value = com.mactidar.mail.core.Service.VERSION); Line("Mac Tidar Mail on the web", "public", arrow = true, onClick = { device.openLink(com.mactidar.mail.core.Service.WEB) }) }
    Group("How your mail is protected") { Column(Modifier.padding(16.dp, 10.dp), Arrangement.spacedBy(10.dp)) {
        Text("Your mailbox key is locked with your password and opens only on your devices.", 15, 22); Text("Mail saved on this phone is encrypted. Attachments are opened in memory and not saved.", 15, 22); Text("Mail to and from other providers travels as regular email, then is stored encrypted to your key.", 15, 22)
    } }
    Group("Open source", "Encryption by Proton’s GopenPGP (MIT). Database by SQLCipher (BSD), © Zetetic LLC. Sign-in by AWS Amplify (Apache 2.0). Fonts: Geist, Inter and JetBrains Mono (SIL Open Font License). Icons: Material Symbols (Apache 2.0).") { Line("GopenPGP, SQLCipher, Amplify, Kotlin", "code") }
}

@Composable
private fun Delete(home: Home) {
    var password by remember { mutableStateOf("") }; var sure by remember { mutableStateOf(false) }
    val work = rememberWork()
    ListPage("Delete account", home::back, bottom = {
        Button("Delete my account", Look.Danger, busy = work.busy, enabled = sure && password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            work.run { if (!home.client.deleteAccount(password)) work.problem = "Deleting an account isn’t available yet. It needs an update to the Mac Tidar service." }
        }
    }) {
        Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(16.dp)) {
            Note("warning", "This can’t be undone", "All mail in ${home.store.address} is deleted, on every device. No one can use the address again, including you.")
            Field(password, { password = it; work.problem = null }, "Password", secret = true, last = true, problem = work.problem)
            Row(Modifier.fillMaxWidth().tap(role = androidx.compose.ui.semantics.Role.Checkbox) { sure = !sure }.padding(vertical = 10.dp), Arrangement.spacedBy(12.dp)) { Icon(if (sure) "check_box" else "check_box_outline_blank", 24, if (sure) colors.primary else colors.outline, if (sure) "Ticked" else "Not ticked"); Text("I understand my mail can’t be recovered.", 15, 22) }
        }
    }
}
