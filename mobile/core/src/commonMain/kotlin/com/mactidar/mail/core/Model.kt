package com.mactidar.mail.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Tolerates fields added by newer servers; never drops defaults the web app expects to see. */
val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }
/** For requests where an absent field and null mean different things. */
internal val sparseJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

// ── Keys, exactly as in services/mail/src/crypto/keyring-types.ts ──

@Serializable
data class StoredKey(val fingerprint: String, val publicKey: String, val privateKey: String, val status: String, val createdAt: String) {
    val active get() = status == "active"
}

@Serializable
data class StoredRecoveryKey(val fingerprint: String, val publicKey: String, val privateKey: String, val copies: Map<String, String>)

@Serializable
data class KeyState(val version: Int = 1, val address: String, val primaryFingerprint: String, val keys: List<StoredKey>, val recovery: StoredRecoveryKey? = null) {
    val lockedKeys get() = keys.count { !it.active }
}

// ── Mail ──

@Serializable
data class AttachmentMeta(val filename: String, val contentType: String, val size: Long, val contentId: String? = null, val inline: Boolean = false)

@Serializable
data class Header(val v: Int = 1, val subject: String, val preview: String, val fromName: String, val attachments: List<AttachmentMeta> = emptyList())

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Body(val v: Int = 1, val text: String, @EncodeDefault(EncodeDefault.Mode.NEVER) val html: String? = null)

@Serializable
data class Brand(val name: String, val logoUrl: String? = null)

@Serializable
data class ServerMailbox(val address: String, val displayName: String, val keyState: KeyState? = null, val keyVersion: Int = 0, val brand: Brand? = null)

@Serializable
data class ServerMessage(
    val id: String, val sk: String, val folder: String, val category: String, val receivedAt: String, val threadId: String,
    val fromAddress: String, val toAddresses: List<String> = emptyList(), val ccAddresses: List<String> = emptyList(), val size: Long = 0,
    val read: Boolean = false, val starred: Boolean = false, val labels: List<String> = emptyList(), val snoozedUntil: String? = null,
    val keyFingerprint: String = "", val header: String, val attachmentCount: Int = 0, val spam: Boolean = false,
    val rfcMessageId: String? = null, val references: List<String> = emptyList(), val bccAddresses: List<String> = emptyList(),
    val deliveryStatus: String? = null, val e2e: Boolean = false,
)

@Serializable
data class MailLabel(val id: String, val name: String, val tone: String = "custom")

/** The encrypted settings blob shared with the web app (`LiveSettings` in components/mail/live/mapping.ts). */
@Serializable
data class MailSettings(
    val v: Int = 1, val labels: List<MailLabel>, val signature: String, val density: String = "comfortable",
    val notifications: Boolean = true, val trustedSenders: List<String> = emptyList(),
) {
    companion object {
        fun default(displayName: String, newId: () -> String) = MailSettings(
            labels = listOf("Engineering", "Product", "Investors", "Design", "Invoices", "Security").map { MailLabel(newId(), it, it.lowercase()) },
            signature = displayName,
        )
    }
}

@Serializable
data class Person(val name: String, val email: String)

/** An encrypted draft, the same shape the web app saves. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftContent(
    val v: Int = 1, val to: List<Person> = emptyList(), val cc: List<Person> = emptyList(), val subject: String = "", val body: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val thread: String? = null,
)
