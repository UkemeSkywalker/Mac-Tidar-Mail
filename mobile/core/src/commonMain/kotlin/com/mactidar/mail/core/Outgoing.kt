package com.mactidar.mail.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.io.encoding.Base64

/** Attachment bytes wait in the encrypted database as base64 until the message is sent. */
@Serializable
data class OutgoingFile(val name: String, val type: String, val size: Long, val data: String)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Outgoing(
    val id: String, val to: List<Person>, val cc: List<Person> = emptyList(), val subject: String, val text: String, val files: List<OutgoingFile> = emptyList(),
    val replyTo: String? = null, val references: List<String> = emptyList(), val thread: String? = null,
    /** Archive this conversation once the reply is on its way ("Send & archive"). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val archive: Boolean = false,
)

class CannotSend(message: String) : Exception(message)

// What the mail service accepts (services/mail/src/api/send-validate.ts). Phones can hand over files named or typed in other ways.
private val MESSAGE_ID = Regex("<[\\x21-\\x3b\\x3d\\x3f-\\x7e]{1,250}@[\\x21-\\x3b\\x3d\\x3f-\\x7e]{1,250}>")
private val TYPE = Regex("[A-Za-z0-9_.+-]{1,64}/[A-Za-z0-9_.+-]{1,64}")
private fun tidyType(type: String) = type.substringBefore(';').trim().takeIf(TYPE::matches) ?: "application/octet-stream"
private fun tidyName(name: String): String {
    val clean = name.map { if (it in "\\/\"" || it < ' ') '_' else it }.joinToString("").trim().ifEmpty { "file" }
    // Shortened from the front of the name, so the ending that says what it is stays.
    return if (clean.length <= 200) clean else clean.substringAfterLast('.', "").take(20).let { end -> if (end.isEmpty()) clean.take(200) else clean.take(199 - end.length) + "." + end }
}

/** A port of `buildSend` in components/mail/live/outgoing.ts. */
internal suspend fun buildSend(session: MailboxSession, displayName: String, message: Outgoing, keyFor: suspend (String) -> DirectoryKey?): SendRequest {
    val mail = message.copy(files = message.files.map { it.copy(name = tidyName(it.name), type = tidyType(it.type)) })
    if (mail.files.sumOf { it.size } > Rules.MAX_ATTACHMENTS) throw CannotSend("Attachments are limited to 2 MB per message for now.")
    mail.files.find { Rules.isRiskyFile(it.name) }?.let { throw CannotSend("“${it.name}” is a file type that can run code, so it can’t be sent. Zip it or share it another way.") }
    val to = mail.to.map { it.email.trim().lowercase() }
    val cc = mail.cc.map { it.email.trim().lowercase() }
    val keys = (to + cc).distinct().associateWith { keyFor(it) }

    val header = json.encodeToString(Header(
        subject = mail.subject, preview = mail.text.replace(Regex("\\s+"), " ").trim().take(160), fromName = displayName,
        attachments = mail.files.map { AttachmentMeta(it.name, it.type, it.size) },
    )).encodeToByteArray()
    val body = json.encodeToString(Body(text = mail.text)).encodeToByteArray()
    val files = mail.files.map { Base64.decode(it.data) }
    val signer = session.signingKey()
    val own = session.publicKey()

    fun encryptFor(key: DirectoryKey?): Cipher {
        if (key != null && Pgp.fingerprint(key.publicKey) != key.fingerprint) throw CannotSend("A recipient’s key doesn’t match. Nothing was sent.")
        val recipients = listOfNotNull(key?.publicKey, own)
        return Cipher(
            header = Pgp.encryptArmored(header, recipients, signer), body = Base64.encode(Pgp.encrypt(body, recipients, signer)),
            attachments = files.map { Base64.encode(Pgp.encrypt(it, recipients, signer)) }, keyFingerprint = key?.fingerprint ?: session.primaryFingerprint,
        )
    }

    val answered = mail.replyTo?.takeIf(MESSAGE_ID::matches)
    return SendRequest(
        clientId = mail.id, to = to, cc = cc, bcc = emptyList(),
        inReplyTo = answered, references = answered?.let { (mail.references.filter(MESSAGE_ID::matches) + it).takeLast(50) },
        // The only readable copy that leaves the phone, and only when someone is outside Mac Tidar.
        external = if (keys.values.any { it == null }) ExternalPart(mail.subject, mail.text, mail.files.map { PlainAttachment(it.name, it.type, it.data) }) else null,
        internal = keys.mapNotNull { (address, key) -> key?.let { encryptFor(it).run { InternalCopy(address, this.header, this.body, attachments, keyFingerprint) } } },
        sentCopy = encryptFor(null),
    )
}
