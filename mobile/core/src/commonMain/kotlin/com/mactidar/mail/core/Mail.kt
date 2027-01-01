package com.mactidar.mail.core

import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** One message as the screens show it. */
data class Mail(
    val id: String, val thread: String, val folder: String, val category: String, val from: Person,
    /** The name the sender chose, hidden because it pretends to be someone else. */
    val hiddenName: String? = null,
    val to: List<Person>, val cc: List<Person>, val subject: String, val preview: String, val date: Instant,
    val read: Boolean, val starred: Boolean, val snoozedUntil: Instant? = null, val labels: List<String> = emptyList(),
    val attachments: List<AttachmentMeta> = emptyList(), val locked: Boolean = false, val e2e: Boolean = false, val spam: Boolean = false,
    val rfcMessageId: String? = null, val references: List<String> = emptyList(), val deliveryStatus: String? = null,
)

class MailBody(val text: String, val html: String?, val signature: Signature)

data class LocalDraft(val id: String, val content: DraftContent, val updatedAt: Instant)

/** A message on its way out. [error] is set when the server refused it and the person has to act. */
data class Waiting(val seq: Long, val mail: Outgoing, val error: String?, val sendAt: Instant)

data class MailState(
    val messages: List<Mail> = emptyList(), val drafts: List<LocalDraft> = emptyList(), val waiting: List<Waiting> = emptyList(),
    val settings: MailSettings, val firstLoad: Boolean = true, val syncing: Boolean = false, val offline: Boolean = false, val lastSync: Instant? = null,
    val lockedKeys: Int = 0,
) {
    val labels get() = settings.labels
    fun thread(id: String) = messages.filter { it.thread == id }.sortedBy { it.date }
}

/** One row in a list: a conversation, shown by its newest message in that folder. */
data class ThreadRow(val latest: Mail, val messages: List<Mail>, val count: Int) {
    val thread get() = latest.thread
    val unread get() = messages.any { !it.read }
    val starred get() = messages.any { it.starred }
}

/** Folder ids used by the screens; the last ones are views over the five the server knows. */
object Folders {
    const val INBOX = "inbox"; const val SENT = "sent"; const val ARCHIVE = "archive"; const val SPAM = "spam"; const val TRASH = "trash"
    const val STARRED = "starred"; const val SNOOZED = "snoozed"; const val DRAFTS = "drafts"; const val OUTBOX = "outbox"
    val server = listOf(INBOX, SENT, ARCHIVE, SPAM, TRASH)

    fun contains(folder: String, m: Mail): Boolean = when (folder) {
        INBOX -> m.folder == INBOX && m.snoozedUntil == null
        STARRED -> m.starred && m.folder != TRASH && m.folder != SPAM
        SNOOZED -> m.snoozedUntil != null
        in server -> m.folder == folder
        else -> folder.startsWith("label:") && folder.removePrefix("label:") in m.labels && m.folder != TRASH && m.folder != SPAM
    }

    fun rows(messages: List<Mail>, folder: String, category: String? = null): List<ThreadRow> {
        val counts = messages.groupingBy { it.thread }.eachCount()
        return messages.filter { contains(folder, it) && (category == null || folder != INBOX || it.category == category) }
            .groupBy { it.thread }.values
            .map { ms -> ms.sortedByDescending { it.date }.let { ThreadRow(it.first(), it, counts[it.first().thread] ?: 1) } }
            .sortedByDescending { it.latest.date }
    }
}

internal fun mailOf(item: ServerMessage, header: Header?): Mail {
    fun person(address: String) = Person(address.substringBefore('@'), address)
    val name = header?.fromName?.trim().orEmpty()
    val misleading = name.isNotEmpty() && Rules.misleadingName(name, item.fromAddress)
    return Mail(
        id = item.sk, thread = item.threadId, folder = item.folder, category = item.category,
        from = Person(if (name.isEmpty() || misleading) item.fromAddress else name, item.fromAddress), hiddenName = name.takeIf { misleading },
        to = item.toAddresses.map(::person), cc = item.ccAddresses.map(::person),
        subject = if (header == null) "Locked message" else header.subject.ifBlank { "(no subject)" },
        preview = header?.preview ?: "Encrypted to an older key. Recover your old keys to read it.",
        date = Instant.parse(item.receivedAt), read = item.read, starred = item.starred, snoozedUntil = item.snoozedUntil?.let(Instant::parse),
        labels = item.labels, attachments = header?.attachments.orEmpty(), locked = header == null, e2e = item.e2e, spam = item.spam,
        rfcMessageId = item.rfcMessageId, references = item.references, deliveryStatus = item.deliveryStatus,
    )
}

/** A change waiting for the server. Null fields aren't part of the change. */
@Serializable
internal data class PatchJob(
    val ids: List<String>, val read: Boolean? = null, val starred: Boolean? = null, val folder: String? = null, val labels: List<String>? = null,
    val snooze: Boolean = false, val snoozedUntil: String? = null,
)
