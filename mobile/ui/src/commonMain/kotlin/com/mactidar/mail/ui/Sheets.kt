package com.mactidar.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.MailLabel
import com.mactidar.mail.core.MailState
import kotlin.time.Instant

@Composable
internal fun Tile(icon: String, name: String, detail: String? = null, height: Int = 76, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(
    modifier.heightIn(min = height.dp).clip(RoundedCornerShape(16.dp)).background(colors.low).tap(onClick = onClick).padding(6.dp, 10.dp), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Icon(icon, if (detail != null) 28 else 23, colors.primary)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, if (detail != null) 14.5 else 13, 18, if (detail != null) 600 else 500, align = TextAlign.Center)
        if (detail != null) Text(detail, 13, 18, color = colors.muted, align = TextAlign.Center)
    }
}

@Composable
internal fun SnoozeSheets(open: Boolean, onClose: () -> Unit, onPick: (Instant) -> Unit) {
    var exact by remember { mutableStateOf(false) }
    Sheet(open, "Snooze until", onClose) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 10.dp), Arrangement.spacedBy(10.dp)) {
            snoozeChoices().forEach { c -> Tile(c.icon, c.name, c.detail, 108, Modifier.weight(1f)) { onClose(); onPick(c.at) } }
        }
        Line("Pick a date and time", "calendar_month", arrow = true, padding = 20, onClick = { onClose(); exact = true })
    }
    MomentSheet(exact, { exact = false }) { exact = false; onPick(it) }
}

@Composable
internal fun LabelSheets(open: Boolean, threads: List<String>, home: Home, state: MailState, onClose: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val inThreads = state.messages.filter { it.thread in threads }
    Sheet(open, "Label as", onClose, action = { Button("Done", Look.Plain, height = 40, onClick = onClose) }) {
        state.labels.forEach { l ->
            val having = inThreads.filter { l.id in it.labels }.map { it.thread }.toSet().size
            val on = having > 0 && having == inThreads.map { it.thread }.toSet().size
            Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).tap(role = androidx.compose.ui.semantics.Role.Checkbox) { home.store.setLabel(threads, l.id, !on) }.padding(horizontal = 24.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                ToneDot(l.tone); Text(l.name, 16, 22, modifier = Modifier.weight(1f))
                if (having > 0 && !on) Text("Some", 13.5, 20, color = colors.muted)
                Icon(if (on) "check_box" else "check_box_outline_blank", 23, if (on) colors.primary else colors.outline, if (on) "On" else "Off")
            }
        }
        Rule(Modifier.padding(top = 4.dp))
        Line("Create a new label", "add", padding = 20, onClick = { creating = true })
    }
    NewLabelSheet(creating, home, { creating = false }) { home.store.setLabel(threads, it.id, true) }
}

private val labelTones = listOf("custom", "product", "engineering", "investors", "design", "invoices", "security", "urgent")

@Composable
internal fun NewLabelSheet(open: Boolean, home: Home, onClose: () -> Unit, edit: MailLabel? = null, onDone: (MailLabel) -> Unit) = Sheet(open, if (edit == null) "New label" else "Edit label", onClose) {
    var name by remember { mutableStateOf(edit?.name.orEmpty()) }
    var tone by remember { mutableStateOf(edit?.tone ?: "engineering") }
    var problem by remember { mutableStateOf<String?>(null) }
    fun done() {
        if (name.isBlank()) { problem = "Give it a name."; return }
        if (edit != null) { home.store.editLabel(edit.id, name, tone); onDone(edit); onClose(); return }
        val made = home.store.createLabel(name, tone)
        if (made == null) problem = "You already have a label called “${name.trim()}”." else { onClose(); onDone(made); home.say("Label “${made.name}” created") }
    }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Field(name, { name = it.take(40); problem = null }, "Label name", caps = true, last = true, problem = problem, onDone = ::done)
        Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(2.dp)) {
            labelTones.forEach { t ->
                Box(Modifier.size(40.dp).clip(CircleShape).then(if (t == tone) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier).tap(role = androidx.compose.ui.semantics.Role.RadioButton) { tone = t }.semantics { contentDescription = "Colour ${labelTones.indexOf(t) + 1}" }, Alignment.Center) { ToneDot(t, 20) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
            Button("Cancel", Look.Soft, modifier = Modifier.weight(1f), onClick = onClose)
            Button(if (edit == null) "Create label" else "Save", modifier = Modifier.weight(1.4f)) { done() }
        }
    }
}

@Composable
internal fun MoveSheet(open: Boolean, home: Home, threads: List<String>, onClose: () -> Unit, onMoved: () -> Unit) = Sheet(open, "Move to", onClose) {
    listOf(Folders.INBOX to "inbox", Folders.ARCHIVE to "archive", Folders.SPAM to "report", Folders.TRASH to "delete").filter { it.first != home.folder }.forEach { (id, icon) ->
        Line(folderName(id, emptyList()), icon, padding = 20, onClick = { onClose(); home.store.move(threads, id); onMoved() })
    }
}
