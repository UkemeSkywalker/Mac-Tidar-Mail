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

/** A port of `buildSend` in components/mail/live/outgoing.ts. */
internal suspend fun buildSend(session: MailboxSession, displayName: String, mail: Outgoing, keyFor: suspend (String) -> DirectoryKey?): SendRequest {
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

    return SendRequest(
        clientId = mail.id, to = to, cc = cc, bcc = emptyList(),
        inReplyTo = mail.replyTo, references = mail.replyTo?.let { (mail.references + it).takeLast(50) },
        // The only readable copy that leaves the phone, and only when someone is outside Mac Tidar.
        external = if (keys.values.any { it == null }) ExternalPart(mail.subject, mail.text, mail.files.map { PlainAttachment(it.name, it.type, it.data) }) else null,
        internal = keys.mapNotNull { (address, key) -> key?.let { encryptFor(it).run { InternalCopy(address, this.header, this.body, attachments, keyFingerprint) } } },
        sentCopy = encryptFor(null),
    )
}
