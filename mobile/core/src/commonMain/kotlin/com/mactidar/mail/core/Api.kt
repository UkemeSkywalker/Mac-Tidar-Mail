package com.mactidar.mail.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** [status] 0 means the server couldn't be reached. */
class ApiError(val status: Int, message: String) : Exception(message) {
    val offline get() = status == 0 || status in 502..504
}

@Serializable data class Cipher(val header: String, val body: String, val attachments: List<String>, val keyFingerprint: String)
@Serializable data class InternalCopy(val address: String, val header: String, val body: String, val attachments: List<String>, val keyFingerprint: String)
@Serializable data class PlainAttachment(val filename: String, val contentType: String, val content: String)
@Serializable data class ExternalPart(val subject: String, val text: String, val attachments: List<PlainAttachment>)
@Serializable data class SendRequest(
    val clientId: String, val to: List<String>, val cc: List<String>, val bcc: List<String>, val inReplyTo: String? = null, val references: List<String>? = null,
    val external: ExternalPart? = null, val internal: List<InternalCopy>, val sentCopy: Cipher,
)
@Serializable data class DirectoryKey(val fingerprint: String, val publicKey: String)
@Serializable data class RemoteDraft(val id: String, val blob: String, val updatedAt: String)
@Serializable data class RemoteSettings(val blob: String? = null, val version: Int)
@Serializable data class Device(val id: String, val name: String, val current: Boolean = false, val lastUsedAt: String, val createdAt: String)
@Serializable data class Changes(val messages: List<ServerMessage>, val deleted: List<String> = emptyList(), val next: String, val more: Boolean = false)

class MailApi(baseUrl: String, private val http: HttpClient, private val token: suspend () -> String) {
    private val base = baseUrl.trimEnd('/')

    @Serializable private data class ErrorBody(val error: String? = null)
    @Serializable private data class Mailboxes(val mailboxes: List<ServerMailbox>)
    @Serializable private data class OneMailbox(val mailbox: ServerMailbox)
    @Serializable private data class Page(val messages: List<ServerMessage>, val cursor: String? = null)
    @Serializable private data class Url(val url: String)
    @Serializable private data class Version(val version: Int = 0, val keyVersion: Int = 0)
    @Serializable private data class Sent(val message: ServerMessage)
    @Serializable private data class Drafts(val drafts: List<RemoteDraft>)
    @Serializable private data class SaveKeys(val keyState: KeyState, val expectedVersion: Int)
    @Serializable private data class SaveSettings(val blob: String, val expectedVersion: Int)
    @Serializable private data class Devices(val sessions: List<Device>)
    @Serializable private data class NewSession(val id: String)

    private suspend fun raw(method: String, path: String, body: String? = null, patient: Boolean = false): String {
        val bearer = try { token() } catch (e: AuthError) { throw ApiError(if (e.signedOut) 401 else 0, e.message!!) }
        val (status, text) = try {
            http.prepareRequest {
                this.method = HttpMethod(method)
                url(base + path)
                header("authorization", "Bearer $bearer")
                if (patient) timeout { requestTimeoutMillis = 300_000; socketTimeoutMillis = 300_000 }
                if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
            }.execute { it.status.value to it.bodyAsText() }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { throw ApiError(0, "Couldn’t reach Mac Tidar Mail.") }
        if (status !in 200..299) throw ApiError(status, runCatching { json.decodeFromString<ErrorBody>(text).error }.getOrNull() ?: "Request failed ($status)")
        return text
    }

    private suspend inline fun <reified T> get(path: String): T = json.decodeFromString(raw("GET", path))
    private fun box(address: String) = "/v1/mailboxes/" + address.encodeURLPathPart()

    suspend fun mailboxes() = get<Mailboxes>("/v1/mailboxes").mailboxes
    suspend fun claim() = json.decodeFromString<OneMailbox>(raw("POST", "/v1/mailboxes", "{}")).mailbox
    suspend fun saveKeys(address: String, state: KeyState, expectedVersion: Int) =
        json.decodeFromString<Version>(raw("PUT", box(address) + "/keys", json.encodeToString(SaveKeys(state, expectedVersion)))).keyVersion

    suspend fun folder(address: String, folder: String): List<ServerMessage> {
        val out = mutableListOf<ServerMessage>()
        var cursor: String? = null
        do {
            val page = get<Page>(box(address) + "/messages?folder=$folder&limit=200" + (cursor?.let { "&cursor=" + it.encodeURLParameter() } ?: ""))
            out += page.messages
            cursor = page.cursor
        } while (cursor != null && out.size < 5000)
        return out
    }

    /** What changed since [since], or null while the server doesn't offer it yet. */
    suspend fun changes(address: String, since: String): Changes? = try {
        get<Changes>(box(address) + "/messages/changes?since=" + since.encodeURLParameter())
    } catch (e: ApiError) { if (e.status == 404) null else throw e }

    suspend fun patch(address: String, ids: List<String>, set: JsonObject) {
        ids.chunked(100).forEach { part -> raw("PATCH", box(address) + "/messages", buildJsonObject { put("sks", json.encodeToJsonElement(part)); put("set", set) }.toString()) }
    }
    suspend fun deleteForever(address: String, ids: List<String>) {
        ids.chunked(100).forEach { part -> raw("POST", box(address) + "/messages/delete", buildJsonObject { put("sks", json.encodeToJsonElement(part)) }.toString()) }
    }

    /** Downloads ciphertext from storage; the link is signed and needs no sign-in token. */
    suspend fun download(address: String, id: String, part: String, index: Int = 0): ByteArray {
        val link = get<Url>(box(address) + "/content?sk=${id.encodeURLParameter()}&part=$part&index=$index").url
        return try {
            http.prepareRequest {
                url(link)
                // A big attachment on a weak signal may take minutes. It only fails if nothing arrives for a while.
                timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS; socketTimeoutMillis = 45_000 }
            }.execute { r ->
                if (r.status.value !in 200..299) throw ApiError(r.status.value, "Download failed")
                r.readRawBytes()
            }
        } catch (e: CancellationException) { throw e } catch (e: ApiError) { throw e } catch (e: Exception) { throw ApiError(0, "Couldn’t reach Mac Tidar Mail.") }
    }

    suspend fun settings(address: String) = get<RemoteSettings>(box(address) + "/settings")
    suspend fun saveSettings(address: String, blob: String, expectedVersion: Int) =
        json.decodeFromString<Version>(raw("PUT", box(address) + "/settings", json.encodeToString(SaveSettings(blob, expectedVersion)))).version

    /** Null when the address isn't a Mac Tidar mailbox, so mail to it is regular email. */
    suspend fun publicKey(address: String): DirectoryKey? = try {
        get<DirectoryKey>("/v1/keys?address=" + address.encodeURLParameter())
    } catch (e: ApiError) { if (e.status == 404) null else throw e }

    suspend fun send(address: String, request: SendRequest) = json.decodeFromString<Sent>(raw("POST", box(address) + "/send", sparseJson.encodeToString(request), patient = true)).message
    suspend fun drafts(address: String) = get<Drafts>(box(address) + "/drafts").drafts
    suspend fun saveDraft(address: String, id: String, blob: String) { raw("PUT", box(address) + "/drafts/" + id, buildJsonObject { put("blob", blob) }.toString()) }
    suspend fun deleteDraft(address: String, id: String) { raw("DELETE", box(address) + "/drafts/" + id) }

    /** Registers this phone so it shows under "Your devices" and can be signed out remotely. */
    suspend fun startSession(deviceName: String): String =
        json.decodeFromString<NewSession>(raw("POST", "/v1/sessions", buildJsonObject { put("persistent", true); put("name", deviceName) }.toString())).id
    /** False once this phone has been signed out from another device. */
    suspend fun sessionAlive(id: String): Boolean = try { raw("GET", "/v1/sessions/$id/key"); true } catch (e: ApiError) { if (e.status == 404) false else throw e }
    suspend fun endSession(id: String) { raw("DELETE", "/v1/sessions/$id") }
    suspend fun endAllSessions() { raw("DELETE", "/v1/sessions") }
    /** Null while the server doesn't list devices yet. */
    suspend fun devices(): List<Device>? = try { get<Devices>("/v1/sessions").sessions } catch (e: ApiError) { if (e.status == 404) null else throw e }

    @Serializable private data class Minimum(val minimum: String)
    /** The oldest version still allowed, or null while the server doesn't say. Needs no sign-in. */
    suspend fun minimumVersion(): String? {
        val r = http.prepareRequest { url("$base/v1/app") }.execute { if (it.status.value == 200) it.bodyAsText() else null } ?: return null
        return json.decodeFromString<Minimum>(r).minimum
    }

    /** False while the server doesn't support deleting an account yet. */
    suspend fun deleteAccount(address: String): Boolean = try {
        raw("DELETE", "/v1/account", buildJsonObject { put("address", address) }.toString()); true
    } catch (e: ApiError) { if (e.status == 404) false else throw e }

    companion object {
        fun client(): HttpClient = HttpClient {
            expectSuccess = false
            install(HttpTimeout) { connectTimeoutMillis = 15_000; requestTimeoutMillis = 60_000 }
        }
    }
}

private inline fun <reified T> kotlinx.serialization.json.Json.encodeToJsonElement(value: T): JsonElement =
    encodeToJsonElement(kotlinx.serialization.serializer<T>(), value)

internal fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) ->
    k to when (v) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is List<*> -> kotlinx.serialization.json.JsonArray(v.map { JsonPrimitive(it as String) })
        else -> JsonPrimitive(v.toString())
    }
})
