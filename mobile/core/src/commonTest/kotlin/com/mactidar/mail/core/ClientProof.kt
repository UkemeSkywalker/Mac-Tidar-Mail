package com.mactidar.mail.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private class MemoryStore : SecureStore {
    val values = mutableMapOf<String, ByteArray>()
    override val biometry = Biometry.Face
    override fun get(name: String) = values[name]?.copyOf()
    override fun put(name: String, value: ByteArray) { values[name] = value.copyOf() }
    override fun remove(name: String) { values.remove(name) }
    override suspend fun putProtected(name: String, value: ByteArray): Boolean { values["p:$name"] = value.copyOf(); return true }
    override suspend fun getProtected(name: String, reason: String) = values["p:$name"]?.copyOf()
    override fun hasProtected(name: String) = "p:$name" in values
    override fun removeProtected(name: String) { values.remove("p:$name") }
}

/** The whole mailbox engine against the in-app sample server, on a real phone or simulator. */
abstract class ClientProof {
    abstract val files: DatabaseFiles
    abstract fun readFile(path: String): ByteArray
    /** Saves what the app sent, for the mail service's own checks (services/mail/test/api/mobile-requests.test.ts). */
    open fun keep(name: String, requests: List<Pair<String, String>>) {}

    private class Phone(val server: SampleServer, files: DatabaseFiles) {
        val secure = MemoryStore()
        private val auth = Auth(server)
        val client = MailClient(MailApi("https://sample.invalid", server.http, auth::token), auth, files, secure, "Test phone").apply { start() }
        val store get() = assertNotNull(client.open)
        suspend fun signIn(password: String = SampleServer.PASSWORD): SignInStep = client.signIn(SampleServer.ADDRESS, password)
        suspend fun ready(): MailStore = store.also { s -> withTimeout(40.seconds) { s.state.first { !it.firstLoad && !it.syncing } } }
    }

    private suspend fun until(what: String, check: suspend () -> Boolean) {
        val end = Clock.System.now() + 20.seconds
        while (!check()) { if (Clock.System.now() > end) fail("Timed out: $what"); delay(50) }
    }
    private fun run(block: suspend () -> Unit) = runBlocking { block() }
    private fun Phone.box(id: String = SampleServer.ADDRESS) = files().path("mail-" + id.encodeToByteArray().toHexString() + ".db")
    private fun files() = files

    @Test fun readsSearchesAndWorksOffline() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        assertEquals(SignInStep.Done, phone.signIn())
        val store = phone.ready()
        val inbox = Folders.rows(store.state.value.messages, Folders.INBOX, "primary")
        assertTrue(inbox.any { it.latest.from.name == "Elena Rostova" && it.count == 3 }, "threads")
        val fake = store.state.value.messages.first { it.from.email == "billing@mactidar-pay.example" }
        assertEquals("Mac Tidar Support", fake.hiddenName)
        assertFalse(store.isFamiliar(fake))
        val elena = store.state.value.messages.first { it.from.name == "Elena Rostova" }
        assertEquals(Signature.Verified, store.body(elena).signature)
        until("bodies saved") { store.search("replicas").isNotEmpty() }
        assertTrue(store.attachment(elena, 0).decodeToString().startsWith("%PDF"))

        server.online = false
        assertTrue("replicas" in store.body(elena).text)
        store.toggleStar(inbox.first { it.latest.from.name == "Alex Rivera" }.thread)
        store.move(listOf(elena.thread), Folders.ARCHIVE)
        store.send(Outgoing("offline-send-1", listOf(Person("Tariq", "tariq@northgate-partners.example")), subject = "Cap table", text = "Here it is.")) {}
        until("queued") { store.state.value.waiting.size == 1 }
        delay(6_000)
        assertEquals(1, store.state.value.waiting.size, "kept while offline")
        server.online = true
        store.refresh()
        until("sent after reconnecting") { store.state.value.waiting.isEmpty() && store.state.value.messages.any { it.folder == "sent" && it.subject == "Cap table" } }
        assertTrue(server.received.any { it.first.startsWith("PATCH") && "archive" in it.second })
        // Inside and outside at once, answering a message, with a file whose name and type need tidying.
        store.send(Outgoing("mixed-send-1", listOf(Person("Elena", "elena@mactidar.com")), listOf(Person("Tariq", "tariq@northgate-partners.example")), "Re: Roadmap", "Attached.", listOf(OutgoingFile("Plan \"v2\"/final.txt", "text/plain; charset=utf-8", 5, "aGVsbG8=")), replyTo = "<abc@mactidar.com>", references = listOf("<first@mactidar.com>"))) {}
        store.send(Outgoing("inside-send-2", listOf(Person("Elena", "elena@mactidar.com")), subject = "No files", text = "Just words.")) {}
        until("sent the rest") { listOf("Re: Roadmap", "No files").all { t -> store.state.value.messages.any { it.folder == "sent" && it.subject == t } } }
        phone.client.signOut()
        assertFalse(files.exists(phone.box().substringAfterLast('/')), "erased on sign-out")
        assertTrue(phone.secure.values.keys.none { it != "preferences" }, "nothing left: ${phone.secure.values.keys}")
        keep("readsSearchesAndWorksOffline", server.received)
    }

    @Test fun nothingReadableIsStoredOrSent() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        phone.signIn()
        val store = phone.ready()
        until("bodies saved") { store.search("replicas").isNotEmpty() }
        store.saveDraft("draft-one", DraftContent(to = listOf(Person("Elena", "elena@mactidar.com")), subject = "SecretDraftSubject", body = "SecretDraftBody"))
        store.createLabel("SecretLabelName")
        store.rememberSearch("SecretSearchWords")
        store.send(Outgoing("inside-send-1", listOf(Person("Elena", "elena@mactidar.com")), subject = "SecretMailSubject", text = "SecretMailBody", files = listOf(OutgoingFile("SecretFileName.txt", "text/plain", 5, "aGVsbG8=")))) {}
        until("sent") { store.state.value.messages.any { it.subject == "SecretMailSubject" } && server.received.any { "/drafts/draft-one" in it.first } }
        val secrets = listOf("SecretDraft", "SecretLabel", "SecretSearch", "SecretMail", "SecretFile", SampleServer.PASSWORD, "replicas")
        for ((route, body) in server.received) for (s in secrets) assertFalse(body.contains(s, true), "$s was sent readable in $route")
        val saved = listOf("", "-wal", "-shm", "-journal").mapNotNull { runCatching { readFile(phone.box() + it) }.getOrNull() } + phone.secure.values.values
        assertTrue(saved.isNotEmpty())
        for (bytes in saved) bytes.decodeToString().let { text -> for (s in secrets + "Elena" + "PGP PRIVATE KEY BLOCK SecretNever") assertFalse(text.contains(s), "$s is readable on the phone") }
        phone.client.signOut()
        keep("nothingReadableIsStoredOrSent", server.received)
    }

    @Test fun locksAndUnlocks() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        phone.signIn()
        phone.ready().let { until("bodies saved") { it.search("replicas").isNotEmpty() } }
        assertTrue(phone.client.setBiometrics(true))
        phone.client.lock()
        assertTrue(phone.client.stage.value is Stage.Locked)
        server.online = false
        assertFailsWith<WrongPassword> { phone.client.unlock("not it") }
        phone.client.unlock(SampleServer.PASSWORD)
        until("saved mail shows offline") { phone.store.state.value.messages.isNotEmpty() }
        phone.client.lock()
        assertTrue(phone.client.unlockWithBiometrics())
        val store = phone.store
        until("opens") { store.state.value.messages.isNotEmpty() }
        assertTrue(store.body(store.state.value.messages.first { it.from.name == "Elena Rostova" }).text.isNotEmpty())
        server.online = true
        phone.client.signOut()
    }

    @Test fun signingInWaitsForTheStartupCleanUp() = run {
        val server = SampleServer(); val scope = CoroutineScope(Dispatchers.Default)
        server.call("signIn", mapOf("username" to SampleServer.ADDRESS, "password" to SampleServer.PASSWORD)) { _, _, _ -> } // left over from before
        var held = false
        server.beforeAnswering = { answer -> held = true; scope.launch { delay(1_500); answer() } }
        val phone = Phone(server, files)
        until("clean-up started") { held }
        assertEquals(SignInStep.Done, phone.signIn())
        delay(2_000)
        phone.ready().refresh()
        delay(500)
        assertTrue(phone.client.stage.value is Stage.Open, "still signed in: ${phone.client.stage.value}")
        phone.client.signOut()
    }

    @Test fun aRemovedPhoneErasesItself() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        phone.signIn()
        val store = phone.ready()
        until("device registered") { server.received.any { it.first.endsWith("/key") } }
        server.phoneRemoved = true
        store.refresh()
        until("signed out") { phone.client.stage.value is Stage.SignedOut }
        assertFalse(files.exists(phone.box().substringAfterLast('/')), "saved mail is erased")
        assertTrue(phone.secure.values.keys.none { it != "preferences" }, "nothing left: ${phone.secure.values.keys}")
    }

    @Test fun anExpiredSignInKeepsSavedMail() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        phone.signIn()
        val store = phone.ready()
        until("device registered") { server.received.any { it.first.endsWith("/key") } }
        server.signInExpired = true
        store.refresh()
        until("asked to sign in") { phone.client.stage.value is Stage.SignedOut }
        assertTrue(files.exists(phone.box().substringAfterLast('/')), "saved mail stays")
        server.signInExpired = false
        assertEquals(SignInStep.Done, phone.signIn())
        assertTrue(phone.ready().state.value.messages.isNotEmpty())
        phone.client.signOut()
    }

    @Test fun changesPasswordResetsAndRecovers() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        phone.signIn(); phone.ready()
        val before = phone.store.state.value.messages.size
        phone.client.changePassword(SampleServer.PASSWORD, "Changed-Pass-1!")
        phone.client.lock()
        assertFailsWith<WrongPassword> { phone.client.unlock(SampleServer.PASSWORD) }
        phone.client.unlock("Changed-Pass-1!")
        phone.client.signOut()

        // Forgotten: a new key, older mail locked, then opened with the recovery code.
        phone.client.startReset(SampleServer.ADDRESS)
        phone.client.finishReset(SampleServer.ADDRESS, SampleServer.CODE, "Reset-Pass-2!")
        assertEquals(SignInStep.Done, phone.signIn("Reset-Pass-2!"))
        assertTrue(phone.client.stage.value is Stage.PasswordChanged)
        assertFailsWith<WrongPassword> { phone.client.openWithPrevious("nope") }
        assertFalse(phone.client.openWithNewKey())
        val store = phone.ready()
        assertEquals(1, store.state.value.lockedKeys)
        assertTrue(store.state.value.messages.all { it.locked })
        assertFailsWith<Recovery.Invalid> { phone.client.recover(Recovery.newCode()) }
        assertEquals(1, phone.client.recover(server.recoveryCode!!.lowercase().replace("-", " ")))
        until("older mail opens") { store.state.value.messages.size == before && store.state.value.messages.none { it.locked } && store.state.value.lockedKeys == 0 }

        // Signing out everywhere erases this phone the next time it checks.
        phone.client.lock(); server.call("signOut", emptyMap()) { _, _, _ -> }
        phone.client.signOut()
        keep("changesPasswordResetsAndRecovers", server.received)
    }

    @Test fun signsUp() = run {
        val server = SampleServer(); val phone = Phone(server, files)
        val address = "newperson@mactidar.com"
        phone.client.signUp(SignUpForm(address, "Brand-New-1!", "me@elsewhere.example", "New", "", "Person", "1990-01-01", "+2348000000000", "rather_not_say", "NG"))
        assertFailsWith<AuthError> { phone.client.confirmSignUp(address, "000000") }
        phone.client.confirmSignUp(address, SampleServer.CODE)
        assertEquals(SignInStep.Done, phone.client.signInAfterSignUp(address))
        val save = assertIs<Stage.SaveRecovery>(phone.client.stage.value)
        assertEquals(save.code, Recovery.parse(save.file).code)
        phone.client.recoverySaved()
        assertTrue((phone.client.stage.value as Stage.Open).firstTime)
        phone.ready()
        assertEquals("Welcome to Mac Tidar Mail", phone.store.state.value.messages.single().subject)
        server.longAgo = true // the app has to sign in again by itself
        assertTrue(phone.client.deleteAccount("Brand-New-1!"))
        assertFalse(files.exists(phone.box(address).substringAfterLast('/')))
    }

    @Test fun retiredVersions() {
        assertTrue(isOlder("1.0", "1.1")); assertTrue(isOlder("1.9", "1.10")); assertTrue(isOlder("1.0", "2"))
        assertFalse(isOlder("1.0", "1.0")); assertFalse(isOlder("1.0", "1")); assertFalse(isOlder("1.2.1", "1.2")); assertFalse(isOlder("1.0", "soon"))
    }

    @Test fun undoDraftsLabelsAndSnooze() = run {
        val server = SampleServer(); server.newerCalls = false // the server that is live today
        val phone = Phone(server, files); phone.signIn(); val store = phone.ready()
        val row = Folders.rows(store.state.value.messages, Folders.INBOX, "primary").first()
        var undo: (() -> Unit)? = null
        val listening = CoroutineScope(Dispatchers.Default)
        listening.launch { store.notices.collect { undo = it.undo } }
        delay(100)
        store.move(listOf(row.thread), Folders.TRASH)
        until("undo offered") { undo != null }
        undo!!()
        assertTrue(store.state.value.thread(row.thread).any { it.folder == Folders.INBOX })
        val label = assertNotNull(store.createLabel("Travel"))
        assertNull(store.createLabel(" travel "))
        store.setLabel(listOf(row.thread), label.id, true)
        assertEquals(1, Folders.rows(store.state.value.messages, "label:${label.id}").size)
        store.snooze(listOf(row.thread), Clock.System.now() + 1.hours, "later")
        assertTrue(Folders.rows(store.state.value.messages, Folders.INBOX).none { it.thread == row.thread })
        store.saveDraft("draft-two", DraftContent(subject = "Half written"))
        until("draft saved") { store.state.value.drafts.any { it.id == "draft-two" } }
        store.empty(Folders.TRASH)
        assertTrue(store.state.value.messages.none { it.folder == Folders.TRASH })
        store.send(Outgoing("undo-send-1", listOf(Person("Elena", "elena@mactidar.com")), subject = "Oops", text = "wrong")) { undo = null }
        delay(300)
        assertTrue(store.state.value.waiting.isNotEmpty())
        store.withdraw(store.state.value.waiting.single())
        until("withdrawn") { store.state.value.waiting.isEmpty() }
        store.refresh()
        until("changes reached the server") { server.received.count { it.first.startsWith("PATCH") } >= 4 }
        assertTrue(server.received.none { "/send" in it.first })
        phone.client.signOut()
        keep("undoDraftsLabelsAndSnooze", server.received)
    }
}
