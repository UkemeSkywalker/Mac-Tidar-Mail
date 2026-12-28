package com.mactidar.mail.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * A pretend Mac Tidar server that lives inside the app: made-up people and mail, nothing sent anywhere.
 * It powers "Try with sample mail" in test builds and the automated tests. It follows the real server's
 * rules (see services/mail/src/api) and, like it, only ever holds encrypted mail.
 */
class SampleServer(private val seed: Boolean = true) : NativeAuth {
    private class Message(val item: ServerMessage, val body: ByteArray, val attachments: List<ByteArray>, var changed: String)
    private class Login(var password: String, var confirmed: Boolean, val name: String)
    private class Peer(val name: String, val address: String, val key: PrivateKey, val publicKey: String)

    private val lock = Mutex()
    private val logins = mutableMapOf<String, Login>()
    private var signedIn: String? = null
    private var challenge: String? = null
    val boxes = mutableMapOf<String, ServerMailbox>()
    private val mail = mutableMapOf<String, MutableMap<String, Message>>()
    private val removed = mutableMapOf<String, MutableMap<String, String>>()
    private val drafts = mutableMapOf<String, MutableMap<String, RemoteDraft>>()
    private val settings = mutableMapOf<String, RemoteSettings>()
    private val sessions = mutableMapOf<String, Device>()
    private val sentIds = mutableSetOf<String>()
    private val peers = mutableMapOf<String, Peer>()
    /** Turned off to test working without a connection. */
    var online = true
    /** Every request body the "server" received, for tests that check nothing readable leaves the phone. */
    val received = mutableListOf<Pair<String, String>>()
    /** Off: behaves like the server that is live today, without the newer calls. */
    var newerCalls = true
    /** This phone was removed under "Your devices" elsewhere, which cancels its login. */
    var phoneRemoved = false
    /** The sign-in simply ran out; nobody removed this phone. */
    var signInExpired = false
    /** Holds back the first "who is signed in?" answer, as a slow phone does. */
    var beforeAnswering: ((answer: () -> Unit) -> Unit)? = null
    /** Signed in too long ago to delete the account. */
    var longAgo = false

    init {
        logins[ADDRESS] = Login(PASSWORD, true, "Ukeme Eseme")
    }

    // ── Accounts ──

    override fun call(operation: String, arguments: Map<String, String>, done: (String?, String?, String?) -> Unit) {
        val a = arguments
        fun ok(result: String = "") = done(result, null, null)
        fun fail(code: String, message: String = "") = done(null, code, message)
        if (!online && operation !in setOf("current", "signOut")) return fail("Network")
        val user = a["username"]
        when (operation) {
            "current" -> { val was = signedIn.orEmpty(); beforeAnswering?.also { beforeAnswering = null }?.invoke { ok(was) } ?: ok(was) }
            "token" -> signedIn?.let { ok("sample") } ?: fail("NotAuthorizedException")
            "signIn" -> logins[user]?.takeIf { it.password == a["password"] }?.let {
                if (it.confirmed) { signedIn = user; longAgo = false; ok("Done") } else ok("ConfirmSignUp")
            } ?: fail("NotAuthorizedException")
            "confirmSignIn" -> { signedIn = challenge; ok("Done") }
            "signUp" -> when {
                user in logins || user!!.substringBefore('@') in setOf("elena", "alex", "admin") -> fail("UsernameExistsException")
                else -> { logins[user] = Login(a.getValue("password"), false, a["given_name"] + " " + a["family_name"]); ok() }
            }
            "confirmSignUp" -> if (a["code"] == CODE) { logins[user]?.confirmed = true; ok() } else fail("CodeMismatchException")
            "resendCode", "startReset" -> ok()
            "finishReset" -> if (a["code"] == CODE) { logins[user]?.password = a.getValue("password"); ok() } else fail("CodeMismatchException")
            "changePassword" -> logins[signedIn]?.takeIf { it.password == a["current"] }?.let { it.password = a.getValue("new"); ok() } ?: fail("NotAuthorizedException")
            "signOut" -> { signedIn = null; ok() }
            else -> fail("Unknown")
        }
    }

    // ── The API ──

    val http = HttpClient(MockEngine { request ->
        if (!online) throw IllegalStateException("offline")
        val body = request.body.toByteArray().decodeToString()
        val path = request.url.encodedPath.replace("%40", "@")
        if (path.startsWith("/blob/")) {
            val (_, _, sk, part, index) = path.split("/").map { it.replace("%23", "#").replace("%3A", ":") }
            val m = lock.withLock { mail.values.firstNotNullOfOrNull { it[sk] } }
            val bytes = if (part == "body") m?.body else m?.attachments?.getOrNull(index.toInt())
            return@MockEngine if (bytes == null) respond("", HttpStatusCode.NotFound) else respond(bytes)
        }
        val (status, answer) = lock.withLock {
            received += "${request.method.value} $path" to body
            try { handle(request.method.value, path, request.url.parameters.entries().associate { it.key to it.value.first() }, body) }
            catch (e: ApiError) { e.status to json.encodeToString(mapOf("error" to e.message)) }
        }
        respond(answer, HttpStatusCode.fromValue(status), headersOf("content-type", "application/json"))
    }) { expectSuccess = false }

    private fun handle(method: String, path: String, q: Map<String, String>, text: String): Pair<Int, String> {
        val user = signedIn ?: return 401 to "{}"
        val body = if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
        val parts = path.trim('/').split('/')
        fun ok(vararg p: Pair<String, JsonElement>) = 200 to JsonObject(p.toMap()).toString()
        fun notFound(): Nothing = throw ApiError(404, "Not found")
        if (signInExpired) throw ApiError(401, "Unauthorized")
        if (phoneRemoved) { if (path.endsWith("/key")) notFound(); throw ApiError(401, "This device was signed out. Please sign in again.") }
        when {
            path == "/v1/mailboxes" && method == "GET" -> { seedOnce(); return ok("mailboxes" to encode(listOfNotNull(boxes[user]))) }
            path == "/v1/mailboxes" -> { boxes[user] = ServerMailbox(user, logins.getValue(user).name); return ok("mailbox" to encode(boxes[user])) }
            path == "/v1/keys" -> { val a = q["address"]!!
                val key = peers[a]?.let { DirectoryKey(it.key.fingerprint, it.publicKey) } ?: boxes[a]?.keyState?.let { s -> s.keys.first { it.fingerprint == s.primaryFingerprint }.let { DirectoryKey(it.fingerprint, it.publicKey) } }
                return 200 to json.encodeToString(key ?: notFound()) }
            path == "/v1/sessions" -> return when (method) {
                "POST" -> { val id = "s" + sessions.size + MailStore.newId(); val at = now(); sessions[id] = Device(id, body["name"]?.jsonPrimitive?.contentOrNull ?: "Phone", false, at, at); ok("id" to JsonPrimitive(id)) }
                "DELETE" -> { sessions.clear(); ok() }
                else -> if (newerCalls) ok("sessions" to encode(sessions.values.toList())) else notFound()
            }
            parts[1] == "sessions" -> { if (method == "DELETE") sessions.remove(parts[2]) else sessions[parts[2]] ?: notFound(); return ok() }
            path == "/v1/account" && newerCalls -> { if (longAgo) throw ApiError(403, "Enter your password again first"); boxes.remove(user); mail.remove(user); logins.remove(user); sessions.clear(); signedIn = null; return ok() }
        }
        val address = parts.getOrNull(2) ?: notFound()
        val box = boxes[address]?.takeIf { address == user } ?: notFound()
        val messages = mail.getOrPut(address) { mutableMapOf() }
        return when (parts.drop(3).joinToString("/")) {
            "keys" -> {
                if (body.getValue("expectedVersion").jsonPrimitive.int != box.keyVersion) throw ApiError(409, "Keys changed on another device")
                boxes[address] = box.copy(keyState = json.decodeFromJsonElement(KeyState.serializer(), body.getValue("keyState")), keyVersion = box.keyVersion + 1)
                fill(address)
                ok("keyVersion" to JsonPrimitive(box.keyVersion + 1))
            }
            "messages" -> if (method == "GET") ok("messages" to encode(messages.values.map { it.item }.filter { it.folder == q["folder"] }), "cursor" to JsonNull) else {
                val set = body.getValue("set").jsonObject
                for (sk in body.getValue("sks").jsonArray.map { it.jsonPrimitive.content }) {
                    val m = messages[sk] ?: throw ApiError(404, "Not found")
                    messages[sk] = Message(m.item.copy(
                        read = set["read"]?.jsonPrimitive?.booleanOrNull ?: m.item.read, starred = set["starred"]?.jsonPrimitive?.booleanOrNull ?: m.item.starred,
                        folder = set["folder"]?.jsonPrimitive?.content ?: m.item.folder, labels = set["labels"]?.jsonArray?.map { it.jsonPrimitive.content } ?: m.item.labels,
                        snoozedUntil = if ("snoozedUntil" in set) set.getValue("snoozedUntil").jsonPrimitive.contentOrNull else m.item.snoozedUntil,
                    ), m.body, m.attachments, now())
                }
                ok()
            }
            "messages/changes" -> {
                if (!newerCalls) notFound()
                val since = q.getValue("since")
                ok("messages" to encode(messages.values.filter { it.changed >= since }.map { it.item }), "deleted" to encode(removed[address].orEmpty().filterValues { it >= since }.keys.toList()), "next" to JsonPrimitive(now()), "more" to JsonPrimitive(false))
            }
            "messages/delete" -> { body.getValue("sks").jsonArray.forEach { val sk = it.jsonPrimitive.content; if (messages[sk]?.item?.folder !in setOf("trash", "spam")) throw ApiError(400, "Only messages in Trash or Spam can be deleted forever")
                messages.remove(sk); removed.getOrPut(address) { mutableMapOf() }[sk] = now() }; ok() }
            "content" -> { if (q["sk"] !in messages) notFound(); ok("url" to JsonPrimitive("https://sample.invalid/blob/${q["sk"]!!.replace("#", "%23")}/${q["part"]}/${q["index"] ?: 0}")) }
            "settings" -> { val old = settings[address] ?: RemoteSettings(null, 0)
                if (method == "GET") 200 to json.encodeToString(old) else {
                    if (body.getValue("expectedVersion").jsonPrimitive.int != old.version) throw ApiError(409, "Settings changed on another device; reload and try again")
                    settings[address] = RemoteSettings(body.getValue("blob").jsonPrimitive.content, old.version + 1); ok("version" to JsonPrimitive(old.version + 1)) } }
            "drafts" -> ok("drafts" to encode(drafts[address].orEmpty().values.toList()))
            "send" -> ok("message" to encode(send(address, json.decodeFromJsonElement(SendRequest.serializer(), body))))
            else -> if (parts[3] == "drafts") { val all = drafts.getOrPut(address) { mutableMapOf() }
                if (method == "DELETE") all.remove(parts[4]) else all[parts[4]] = RemoteDraft(parts[4], body.getValue("blob").jsonPrimitive.content, now()); ok() } else notFound()
        }
    }

    private inline fun <reified T> encode(value: T) = json.encodeToJsonElement(kotlinx.serialization.serializer<T>(), value)
    private fun now() = Clock.System.now().toString()

    private fun send(from: String, r: SendRequest): ServerMessage {
        if (!sentIds.add(r.clientId)) throw ApiError(409, "This message was already sent")
        val all = r.to + r.cc
        if (all.size > r.internal.size && r.external == null) throw ApiError(400, "Message content is required for recipients outside Mac Tidar")
        fun put(box: String, folder: String, header: String, body: String, files: List<String>, fingerprint: String): ServerMessage {
            val at = now(); val id = MailStore.newId()
            val item = ServerMessage(id, "MSG#$at#$id", folder, "primary", at, threadOf(box, r.inReplyTo) ?: "t$id", from, r.to, r.cc, body.length.toLong(), folder == "sent", keyFingerprint = fingerprint,
                header = header, attachmentCount = files.size, rfcMessageId = "<$id@sample.invalid>", references = r.references.orEmpty(), deliveryStatus = if (folder == "sent") "sent" else null, e2e = r.external == null)
            mail.getOrPut(box) { mutableMapOf() }[item.sk] = Message(item, Base64.decode(body), files.map { Base64.decode(it) }, at)
            return item
        }
        for (c in r.internal) if (c.address in boxes) put(c.address, "inbox", c.header, c.body, c.attachments, c.keyFingerprint)
        return put(from, "sent", r.sentCopy.header, r.sentCopy.body, r.sentCopy.attachments, r.sentCopy.keyFingerprint)
    }

    private fun threadOf(box: String, replyTo: String?) = mail[box]?.values?.find { replyTo != null && it.item.rfcMessageId == replyTo }?.item?.threadId

    // ── Made-up people and mail ──

    private fun seedOnce() {
        if (!seed || boxes.containsKey(ADDRESS)) return
        val made = Keyring.create(ADDRESS, PASSWORD, "Ukeme Eseme")
        recoveryCode = made.recoveryCode
        boxes[ADDRESS] = ServerMailbox(ADDRESS, "Ukeme Eseme", made.state, 1)
        val at = now()
        for (name in listOf("Chrome on Mac", "iPad Air")) sessions[name] = Device(name.replace(" ", ""), name, false, at, at)
        fill(ADDRESS)
        made.session.lock()
    }
    var recoveryCode: String? = null; private set

    private fun peer(name: String, address: String) = peers.getOrPut(address) { Pgp.generate(name, address).let { Peer(name, address, it, it.publicKey()) } }

    /** Someone writes to the sample mailbox, as if from another phone. */
    suspend fun deliver(to: String, fromName: String, from: String, subject: String, text: String) = lock.withLock { add(to, fromName, from, subject, text, Duration.ZERO); Unit }

    private fun add(
        box: String, name: String, from: String, subject: String, text: String, ago: Duration, folder: String = "inbox", category: String = "primary", labels: List<String> = emptyList(),
        read: Boolean = false, starred: Boolean = false, files: List<Triple<String, String, ByteArray>> = emptyList(), html: String? = null, thread: String? = null, to: List<String> = listOf(box), secure: Boolean = from.endsWith("@mactidar.com"),
        images: Map<String, String> = emptyMap(),
    ) {
        val state = boxes.getValue(box).keyState!!
        val key = state.keys.first { it.fingerprint == state.primaryFingerprint }.publicKey
        val signer = if (secure && from != box) peer(name, from).key else null
        val header = Header(subject = subject, preview = text.replace(Regex("\\s+"), " ").take(160), fromName = name, attachments = files.map { (n, t, b) -> AttachmentMeta(n, t, b.size.toLong(), images[n], n in images) })
        val at = (Clock.System.now() - ago).toString(); val id = MailStore.newId()
        val item = ServerMessage(id, "MSG#$at#$id", folder, category, at, thread ?: "t$id", from, to, emptyList(), text.length.toLong(), read, starred, labels, null, key.take(0),
            Pgp.encryptArmored(json.encodeToString(header).encodeToByteArray(), listOf(key), signer), files.size, folder == "spam", "<$id@sample.invalid>", emptyList(), emptyList(), if (folder == "sent") "delivered" else null, secure)
        mail.getOrPut(box) { mutableMapOf() }[item.sk] = Message(item, Pgp.encrypt(json.encodeToString(Body(text = text, html = html)).encodeToByteArray(), listOf(key), signer), files.map { Pgp.encrypt(it.third, listOf(key), signer) }, now())
    }

    private fun fill(box: String) {
        if (!seed || mail[box]?.isNotEmpty() == true) return
        val me = boxes.getValue(box).displayName.substringBefore(' ')
        if (box != ADDRESS) return add(box, "Mac Tidar Mail", "hello@mactidar.com", "Welcome to Mac Tidar Mail", "Hi $me,\n\nThis is your new mailbox. Mail between Mac Tidar addresses is end-to-end encrypted, and everything else is encrypted the moment it arrives.\n\nKeep your recovery file somewhere safe. It opens your older mail if you ever forget your password.", 1.minutes)

        val q3 = "tq3"
        add(box, "Ukeme Eseme", box, Q3, "Elena, let’s lock in the latency targets before sharing this more widely. Thursday would be ideal.", 2.days, "sent", read = true, thread = q3, to = listOf("elena@mactidar.com", "alex@mactidar.com"), secure = true)
        add(box, "Alex Rivera", "alex@mactidar.com", Q3, "pgvector handled 12k concurrent queries under 35ms on the staging cluster. I’ll send the full numbers separately.", 1.days, read = true, thread = q3)
        add(box, "Elena Rostova", "elena@mactidar.com", Q3, "Hi Ukeme and Alex,\n\nI’ve reviewed the revised feasibility study and Alex’s benchmarks. I’m confident we can commit to these Q3 targets ahead of Thursday’s sync.\n\nLatency dropped by 42% once the read replicas were in place, so the sprint scope below is realistic:\n\n1. Workspace isolation\n2. Instant indexing\n3. Offline first cache\n\nLet me know if you’d change the order.\n\nElena",
            2.hours, labels = listOf("sample-product", "sample-urgent"), starred = true, thread = q3, files = listOf(Triple("roadmap-v3.2.pdf", "application/pdf", SamplePdf.make("Q3 roadmap", listOf("Multi-tenant architecture and search latency", "", "1. Workspace isolation: sprint 42 to 44", "2. Instant indexing: sprint 42 to 45", "3. Offline first cache: sprint 43 to 46", "4. Single sign-on: sprint 44 to 46"))),
                Triple("latency-benchmarks.csv", "text/csv", "query,before_ms,after_ms\nsearch,61,35\nlist,48,27\nopen,33,20\n".encodeToByteArray())), to = listOf(box, "alex@mactidar.com"))
        add(box, "Alex Rivera", "alex@mactidar.com", "pgvector benchmark results", "Benchmarked pgvector against the OpenSearch cluster this morning. It holds up well: 35 ms at the 95th percentile with 12k concurrent queries, on half the machines.\n\nI’d like to switch the search service over next sprint.", 3.hours, labels = listOf("sample-engineering"))
        add(box, "Tariq Al-Mansoor", "tariq@northgate-partners.example", "Follow-up: Series A allocation", "Terrific catching up yesterday, Ukeme. Our partners were impressed by the retention numbers.\n\nCould you share the updated cap table before Friday? Happy to jump on a call if that’s easier.\n\nTariq", 1.days, labels = listOf("sample-investors"))
        add(box, "Amara Nwosu", "amara@mactidar.com", "Design tokens and dark mode specs", "Hey Ukeme, updated the component library with strict contrast ratios. Every pair now passes 4.5 to 1, in all six themes.\n\nThe JSON is attached if you want to try it.", 2.days, labels = listOf("sample-design"), read = true, files = listOf(Triple("design-tokens-v2.json", "application/json", "{\n  \"primary\": \"#216b4d\",\n  \"surface\": \"#fcfdfa\"\n}\n".encodeToByteArray())))
        add(box, "Stripe Billing", "billing@stripe-receipts.example", "Invoice #MT-2024-1082 paid", "Your payment was successful. A receipt has been attached.\n\nAmount: \$480.00\nPaid with: Visa ending 6411", 3.days, category = "updates", labels = listOf("sample-invoices"), read = true,
            html = "<div style=\"font-family:sans-serif;max-width:520px\"><h2 style=\"margin:0 0 8px\">Payment received</h2><p>Your payment was successful. A receipt has been attached.</p><table cellpadding=\"8\" style=\"border-collapse:collapse;width:100%\"><tr><td style=\"border-bottom:1px solid #ddd\">Amount</td><td style=\"border-bottom:1px solid #ddd\" align=\"right\"><b>\$480.00</b></td></tr><tr><td>Paid with</td><td align=\"right\">Visa ending 6411</td></tr></table><p><a href=\"https://receipts.example/1082\">View your receipt</a></p><img src=\"https://tracker.example/open.gif\" width=\"1\" height=\"1\"></div>",
            files = listOf(Triple("invoice-1082.pdf", "application/pdf", SamplePdf.make("Invoice MT-2024-1082", listOf("Paid", "Total: \$480.00")))))
        add(box, "Chidi Okonkwo", "chidi@mactidar.com", "Quarterly audit prep and key rotation", "Reminding all administrators that session tokens will rotate this Sunday at 02:00. You may have to sign in again afterwards.\n\nPlease check that your recovery file is somewhere safe before then.", 4.days, labels = listOf("sample-security"), read = true)
        add(box, "GitHub", "notifications@code-host.example", "Pull request #142 merged", "dev-lead merged commit 88a10c into develop. 14 files changed.", 4.days, category = "updates", labels = listOf("sample-engineering"), read = true)
        add(box, "Mac Tidar Support", "billing@mactidar-pay.example", "Your account statement is ready", "Dear customer,\n\nYour statement for October is ready. Please review it within 24 hours to keep your account active.\n\nhttps://mactidar-pay.example/login", 5.hours,
            html = "<p>Dear customer,</p><p>Your statement for October is ready. Please review it within 24 hours to keep your account active.</p><p><a href=\"https://mactidar-pay.example/login\">mail.mactidar.com/statement</a></p><p><img src=\"https://mactidar-pay.example/banner.png\" width=\"300\" height=\"90\"></p>")
        add(box, "The Weekly Build", "hello@weeklybuild.example", "Small teams, long roadmaps", "This week: why the smallest teams plan the furthest ahead, and three ways to say no to a feature kindly.", 1.days, category = "newsletters")
        add(box, "Amara Nwosu", "amara@mactidar.com", "Roadmap visuals for the investor deck", "Two directions for the timeline slide, both in the new tokens. I prefer the second: it’s calmer.", 9.days, "archive", labels = listOf("sample-design"), read = true)
        add(box, "Alex Rivera", "alex@mactidar.com", "Infra roadmap, first pass", "Rough order of work for the multi-tenant migration. Tear it apart.", 20.days, "archive", labels = listOf("sample-engineering"), read = true)
        add(box, "Lagos Tech Week", "tickets@lagostechweek.example", "Your pass is ready", "Bring this code to the entrance on the first day: LTW-4471.", 6.days, "trash", read = true)
        add(box, "GitHub", "notifications@code-host.example", "Build failed on develop", "1 check was not successful.", 7.days, "trash", read = true)
        add(box, "Tariq Al-Mansoor", "tariq@northgate-partners.example", "Dinner on Friday?", "I land around six. Shall we do the usual place?", 9.days, "trash", read = true)
        add(box, "Prize Centre", "winner@lucky-draw.example", "You have been selected", "Claim your reward today.", 2.days, "spam")
        add(box, "Ukeme Eseme", box, "Re: Follow-up: Series A allocation", "Thanks Tariq. The cap table is on its way, and Thursday afternoon works for a call.", 20.hours, "sent", read = true, to = listOf("tariq@northgate-partners.example"), secure = false)

        val labels = listOf("Product" to "product", "Engineering" to "engineering", "Investors" to "investors", "Design" to "design", "Invoices" to "invoices", "Security" to "security", "Urgent" to "urgent")
        val value = MailSettings(labels = labels.map { (n, t) -> MailLabel("sample-${n.lowercase()}", n, t) }, signature = "Ukeme Eseme\nMac Tidar Technologies", trustedSenders = listOf("notifications@code-host.example"))
        settings[box] = RemoteSettings(Pgp.encryptArmored(json.encodeToString(value).encodeToByteArray(), listOf(boxes.getValue(box).keyState!!.keys.first { it.active }.publicKey)), 1)
    }

    companion object {
        const val ADDRESS = "ukeme@mactidar.com"
        const val PASSWORD = "Sample-Mail-2026!"
        const val CODE = "123456"
        private const val Q3 = "Q3 Product Roadmap: Multi‑tenant Architecture"
    }
}

/** A one-page PDF, so the attachment viewer has something real to show. */
internal object SamplePdf {
    fun make(title: String, lines: List<String>): ByteArray {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        val text = "BT /F1 26 Tf 60 740 Td (${esc(title)}) Tj /F1 13 Tf 0 -40 Td 20 TL " + lines.joinToString(" ") { "(${esc(it)}) Tj T*" } + " ET"
        val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>", "<< /Length ${text.length} >>\nstream\n$text\nendstream", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        val out = StringBuilder("%PDF-1.4\n"); val at = mutableListOf<Int>()
        objects.forEachIndexed { i, o -> at += out.length; out.append("${i + 1} 0 obj\n$o\nendobj\n") }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n"); at.forEach { out.append(it.toString().padStart(10, '0') + " 00000 n \n") }
        out.append("trailer << /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }
}
