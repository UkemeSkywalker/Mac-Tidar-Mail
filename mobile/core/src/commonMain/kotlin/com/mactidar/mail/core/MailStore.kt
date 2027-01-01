package com.mactidar.mail.core

import app.cash.sqldelight.db.SqlDriver
import com.mactidar.mail.db.MailDb
import com.mactidar.mail.db.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A short message for the bottom of the screen, with an optional Undo. */
class Notice(val text: String, val undo: (() -> Unit)? = null)

/**
 * One open mailbox: the encrypted copy on the phone, changes waiting to be sent, and syncing.
 *
 * Every change is applied on the phone first and queued, so everything except opening attachments and
 * mail that was never downloaded works offline.
 */
class MailStore internal constructor(
    val mailbox: ServerMailbox, internal val session: MailboxSession, private val api: MailApi, private val driver: SqlDriver,
    lockedKeys: Int, private val signInAgain: () -> Unit = {},
) {
    val address get() = mailbox.address
    private val data = MailDb(driver)
    private val q = data.mailQueries
    private var closed = false
    /** SQLite and OpenPGP both block; one lane keeps database access in order. */
    private val lane = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val syncing = Mutex()
    private val sending = Mutex()
    private var settingsVersion = 0
    private var flushJob: Job? = null
    private var prefetchJob: Job? = null
    private val now get() = Clock.System.now()

    private val _state = MutableStateFlow(MailState(settings = MailSettings.default(mailbox.displayName, ::newId), lockedKeys = lockedKeys))
    val state: StateFlow<MailState> = _state.asStateFlow()
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 8)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()

    init { driver.execute(null, "PRAGMA foreign_keys = ON", 0) }

    /** Shows what's on the phone straight away, then syncs until closed. */
    fun start() {
        scope.launch {
            db {
                q.setting("settings").executeAsOneOrNull()?.let { saved -> _state.update { it.copy(settings = json.decodeFromString(saved)) } }
                settingsVersion = q.setting("settingsVersion").executeAsOneOrNull()?.toInt() ?: 0
                val last = q.setting("lastSync").executeAsOneOrNull()?.let(Instant::parse)
                _state.update { it.copy(messages = q.allMessages().executeAsList().map(::rowToMail), firstLoad = last == null, lastSync = last) }
                showDrafts(); showWaiting()
            }
            wakeSnoozed()
            sync()
            while (isActive) { delay(30.seconds); wakeSnoozed(); sync() }
        }
    }

    /** Every database call goes through here, one at a time, and none can run after [close]. */
    private suspend fun <T> db(block: suspend () -> T): T = withContext(lane) {
        if (closed) throw CancellationException("Mailbox closed")
        block()
    }

    /** Stops everything, waits for it, then closes the file. Keys leave memory with the session. */
    internal suspend fun close() = withContext(NonCancellable) {
        scope.coroutineContext.job.cancelAndJoin()
        withContext(lane) { if (!closed) { closed = true; session.lock(); runCatching { driver.close() } } }
        Unit
    }

    fun refresh() { scope.launch { sync(manual = true) } }

    // ── Syncing ──

    private suspend fun sync(manual: Boolean = false) = syncing.withLock {
        _state.update { it.copy(syncing = true) }
        try {
            flush()
            loadSettings()
            val cursor = db { q.setting("cursor").executeAsOneOrNull() }
            val changes = if (cursor == null) null else api.changes(address, cursor)
            val before = _state.value.messages.mapTo(HashSet()) { it.id }
            if (changes == null) {
                val at = now
                // Older servers have no "what changed" call: compare all five folders, as the web app does.
                val items = coroutineList(Folders.server) { api.folder(address, it) }.flatten()
                apply(items, removed = before - items.mapTo(HashSet()) { it.sk })
                db { q.putSetting("cursor", (at - 60.seconds).toString()) }
            } else {
                var page: Changes = changes
                while (true) {
                    apply(page.messages, page.deleted.toSet())
                    db { q.putSetting("cursor", page.next) }
                    if (!page.more) break
                    page = api.changes(address, page.next) ?: break
                }
            }
            syncDrafts()
            val at = now
            db { q.putSetting("lastSync", at.toString()) }
            val fresh = _state.value.messages.count { it.id !in before && it.folder == Folders.INBOX && !it.read }
            val first = _state.value.firstLoad
            _state.update { it.copy(offline = false, lastSync = at, firstLoad = false) }
            if (!first && fresh > 0) notice(if (fresh == 1) "1 new message" else "$fresh new messages")
            else if (manual) notice("Mail is up to date")
            prefetch()
        } catch (e: CancellationException) { throw e } catch (e: ApiError) {
            when {
                e.offline -> { _state.update { it.copy(offline = true) }; if (manual) notice("You’re offline. Showing saved mail.") }
                e.status == 401 -> signInAgain()
                manual -> notice("Couldn’t refresh your mail. Try again in a moment.")
            }
        } catch (e: Exception) {
            if (manual) notice("Couldn’t refresh your mail. Try again in a moment.")
        } finally { _state.update { it.copy(syncing = false) } }
    }

    private suspend fun <A, B> coroutineList(items: List<A>, block: suspend (A) -> B): List<B> =
        kotlinx.coroutines.coroutineScope { items.map { async { block(it) } }.awaitAll() }

    private suspend fun apply(items: List<ServerMessage>, removed: Set<String>) = db {
        // Changes made here that the server hasn't seen yet win.
        val pending = q.queued().executeAsList().flatMapTo(HashSet()) { job ->
            when (job.kind) { "patch" -> json.decodeFromString<PatchJob>(job.payload).ids; "delete" -> json.decodeFromString<List<String>>(job.payload); else -> emptyList() }
        }
        val known = _state.value.messages.associateBy { it.id }
        val changed = LinkedHashMap<String, Mail>()
        data.transaction {
            for (item in items) {
                if (item.sk in pending) continue
                val old = known[item.sk]
                val mail = if (old != null && !old.locked) {
                    // Content never changes after delivery, so only the flags are updated.
                    old.copy(folder = item.folder, category = item.category, read = item.read, starred = item.starred, labels = item.labels,
                        snoozedUntil = item.snoozedUntil?.let(Instant::parse), deliveryStatus = item.deliveryStatus)
                } else mailOf(item, openHeader(item))
                if (mail == old) continue
                changed[mail.id] = mail
                store(item, mail)
            }
            for (id in removed - pending) { q.deleteBody(id); q.unindex(id); q.deleteMessage(id) }
        }
        val gone = removed - pending
        if (changed.isNotEmpty() || gone.isNotEmpty()) _state.update { s ->
            val kept = s.messages.filter { it.id !in gone }.map { changed.remove(it.id) ?: it }
            s.copy(messages = (kept + changed.values).sortedByDescending { it.date })
        }
    }

    private fun openHeader(item: ServerMessage): Header? = try { session.header(item.header).first } catch (_: Exception) { null }

    private fun store(item: ServerMessage, mail: Mail) {
        val header = if (mail.locked) null else json.encodeToString(Header(subject = mail.subject, preview = mail.preview, fromName = mail.hiddenName ?: mail.from.name, attachments = mail.attachments))
        q.putMessage(Message(mail.id, mail.thread, mail.folder, mail.category, item.receivedAt, mail.read.long, mail.starred.long, mail.snoozedUntil?.toString(),
            json.encodeToString(mail.labels), json.encodeToString(item), header, ""))
        if (!mail.locked) { q.unindex(mail.id); index(mail, null) }
    }

    private fun index(mail: Mail, content: String?) = q.index(
        mail.id, mail.from.name + " " + mail.from.email, (mail.to + mail.cc).joinToString(" ") { it.name + " " + it.email },
        mail.subject + " " + mail.attachments.joinToString(" ") { it.filename }, content ?: mail.preview,
    )

    private fun rowToMail(row: Message): Mail = mailOf(json.decodeFromString(row.item), row.header_?.let { json.decodeFromString<Header>(it) }).copy(
        folder = row.folder, category = row.category, read = row.isRead != 0L, starred = row.starred != 0L,
        snoozedUntil = row.snoozedUntil?.let(Instant::parse), labels = json.decodeFromString(row.labels),
    )

    private val Boolean.long get() = if (this) 1L else 0L

    // ── Bodies ──

    /** The message text, from the phone if it's there, otherwise downloaded and kept. */
    suspend fun body(mail: Mail): MailBody {
        db {
            q.body(mail.id).executeAsOneOrNull()?.also { q.touchBody(now.epochSeconds, mail.id) }
        }?.let { row -> return json.decodeFromString<Body>(row.content).let { MailBody(it.text, it.html, Signature.valueOf(row.signature)) } }
        return download(mail)
    }

    private suspend fun download(mail: Mail): MailBody {
        val sender = if (mail.e2e && mail.folder != Folders.SENT) runCatching { api.publicKey(mail.from.email) }.getOrNull() else null
        val bytes = api.download(address, mail.id, "body")
        val (body, signature) = withContext(Dispatchers.Default) { session.body(bytes, listOfNotNull(sender?.publicKey)) }
        db {
            data.transaction {
                if (q.message(mail.id).executeAsOneOrNull() == null) return@transaction
                q.putBody(com.mactidar.mail.db.Body(mail.id, json.encodeToString(body), signature.name, now.epochSeconds))
                q.unindex(mail.id)
                index(mail, body.text.ifBlank { body.html?.let(HtmlMail::toText).orEmpty() })
            }
        }
        return MailBody(body.text, body.html, signature)
    }

    /** Keeps the last 90 days readable offline, within 500 MB. */
    private fun prefetch() {
        if (prefetchJob?.isActive == true) return
        prefetchJob = scope.launch {
            while (isActive) {
                val missing = db {
                    if (q.bodySize().executeAsOne() > 500L * 1024 * 1024) { q.oldestBodies(50).executeAsList().forEach(q::deleteBody); return@db emptyList() }
                    q.bodiesMissing((now - 90.days).toString(), 20).executeAsList()
                }
                if (missing.isEmpty()) return@launch
                val byId = _state.value.messages.associateBy { it.id }
                val done = missing.mapNotNull { byId[it] }.chunked(4).sumOf { part ->
                    coroutineList(part) { m -> runCatching { download(m) }.onFailure { if (it is CancellationException) throw it }.isSuccess }.count { it }
                }
                if (done == 0) return@launch // offline or unreadable: try again after the next sync
            }
        }
    }

    /** Opened in memory only; nothing is written to the phone's storage. */
    suspend fun attachment(mail: Mail, index: Int): ByteArray {
        val bytes = api.download(address, mail.id, "attachment", index)
        return withContext(Dispatchers.Default) { Pgp.decrypt(bytes, session.keys()).data }
    }

    // ── Changes ──

    private fun change(ids: List<String>, text: String?, undoable: Boolean = true, edit: (Mail) -> Mail) {
        val before = _state.value.messages.filter { it.id in ids.toSet() }
        val pairs = before.map { it to edit(it) }.filter { (a, b) -> a != b }
        if (pairs.isEmpty()) return
        write(pairs)
        if (text != null) notice(text, if (undoable) ({ write(pairs.map { (a, b) -> b to a }) }) else null)
    }

    private fun write(pairs: List<Pair<Mail, Mail>>) {
        val next = pairs.associate { (_, b) -> b.id to b }
        _state.update { s -> s.copy(messages = s.messages.map { next[it.id] ?: it }) }
        scope.launch {
            db {
                data.transaction {
                    for ((_, m) in pairs) {
                        q.setFolder(m.folder, m.id); q.setRead(m.read.long, m.id); q.setStarred(m.starred.long, m.id)
                        q.setSnoozed(m.snoozedUntil?.toString(), m.id); q.setLabels(json.encodeToString(m.labels), m.id)
                    }
                    pairs.groupBy { (a, b) ->
                        PatchJob(emptyList(), read = b.read.takeIf { it != a.read }, starred = b.starred.takeIf { it != a.starred }, folder = b.folder.takeIf { it != a.folder },
                            labels = b.labels.takeIf { it != a.labels }, snooze = b.snoozedUntil != a.snoozedUntil, snoozedUntil = b.snoozedUntil?.toString()?.takeIf { b.snoozedUntil != a.snoozedUntil })
                    }.forEach { (job, group) -> q.enqueue("patch", json.encodeToString(job.copy(ids = group.map { it.second.id })), 0) }
                }
            }
            flushNow()
        }
    }

    private fun idsIn(threads: Collection<String>) = threads.toSet().let { t -> _state.value.messages.filter { it.thread in t }.map { it.id } }
    private fun count(threads: Collection<String>) = if (threads.size == 1) "Conversation" else "${threads.size} conversations"

    fun move(threads: List<String>, folder: String) {
        val done = when (folder) { "trash" -> "moved to Trash"; "spam" -> "reported as spam"; "archive" -> "archived"; "inbox" -> "moved to Inbox"; else -> "moved" }
        // Sent copies stay in Sent when a conversation is archived.
        val ids = threads.toSet().let { t -> _state.value.messages.filter { it.thread in t && !(it.folder == Folders.SENT && folder in setOf("archive", "inbox", "spam")) }.map { it.id } }
        change(ids, "${count(threads)} $done") { it.copy(folder = folder, snoozedUntil = null) }
    }
    fun markRead(threads: List<String>, read: Boolean, quiet: Boolean = false) =
        change(idsIn(threads), if (quiet) null else if (read) "Marked as read" else "Marked as unread") { it.copy(read = read) }
    fun toggleStar(thread: String) {
        val all = _state.value.thread(thread)
        val starred = all.any { it.starred }
        val latest = all.lastOrNull()?.id
        change(all.map { it.id }, null) { it.copy(starred = !starred && it.id == latest) }
    }
    fun snooze(threads: List<String>, until: Instant, words: String) = change(idsIn(threads), "Snoozed until $words") { it.copy(snoozedUntil = until) }
    fun unsnooze(threads: List<String>) = change(idsIn(threads), "Back in your inbox") { it.copy(snoozedUntil = null) }
    fun setLabel(threads: List<String>, label: String, on: Boolean) =
        change(idsIn(threads), null) { m -> m.copy(labels = if (on) (m.labels + label).distinct() else m.labels - label) }

    fun deleteForever(threads: List<String>) = deleteIds(_state.value.messages.filter { it.thread in threads && (it.folder == Folders.TRASH || it.folder == Folders.SPAM) }.map { it.id }, "${count(threads)} deleted forever")
    fun empty(folder: String) = deleteIds(_state.value.messages.filter { it.folder == folder }.map { it.id }, if (folder == Folders.TRASH) "Trash emptied" else "Spam emptied")

    /** Waits a few seconds before it really happens, so Undo can stop it. */
    private fun deleteIds(ids: List<String>, text: String) {
        if (ids.isEmpty()) return
        val set = ids.toSet()
        val gone = _state.value.messages.filter { it.id in set }
        _state.update { s -> s.copy(messages = s.messages.filter { it.id !in set }) }
        val job = scope.launch {
            delay(6.seconds)
            db { data.transaction { ids.forEach { q.deleteBody(it); q.unindex(it); q.deleteMessage(it) }; q.enqueue("delete", json.encodeToString(ids), 0) } }
            flushNow()
        }
        notice(text) { job.cancel(); _state.update { s -> s.copy(messages = (s.messages + gone).distinctBy { it.id }.sortedByDescending { it.date }) } }
    }

    private fun wakeSnoozed() {
        val due = _state.value.messages.filter { m -> m.snoozedUntil?.let { it <= now } == true }
        if (due.isNotEmpty()) change(due.map { it.id }, null) { it.copy(snoozedUntil = null, read = false) }
    }

    // ── The queue ──

    /** Sends waiting changes in order. A lost connection stops it; the next sync carries on. */
    private suspend fun flush() = sending.withLock {
        while (true) {
            val job = db { q.queued().executeAsList().firstOrNull { it.error == null && it.notBefore <= now.toEpochMilliseconds() } } ?: break
            try {
                when (job.kind) {
                    "patch" -> json.decodeFromString<PatchJob>(job.payload).let { p ->
                        val set = buildList<Pair<String, Any?>> {
                            p.read?.let { add("read" to it) }; p.starred?.let { add("starred" to it) }; p.folder?.let { add("folder" to it) }
                            p.labels?.let { add("labels" to it) }; if (p.snooze) add("snoozedUntil" to p.snoozedUntil)
                        }
                        api.patch(address, p.ids, jsonOf(*set.toTypedArray()))
                    }
                    "delete" -> api.deleteForever(address, json.decodeFromString(job.payload))
                    "draft-delete" -> api.deleteDraft(address, job.payload)
                    "send" -> deliver(json.decodeFromString(job.payload))
                }
                db { q.dequeue(job.seq) }
                if (job.kind == "send") db { showWaiting() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val api = e as? ApiError
                if (api != null && (api.offline || api.status == 401)) { db { showWaiting() }; throw api }
                if (api?.status == 429 || (api?.status ?: 0) >= 500) {
                    val wait = (15L shl minOf(job.attempts.toInt(), 6)) * 1000
                    db { q.failed(null, now.toEpochMilliseconds() + wait, job.seq) }
                    continue
                }
                if (job.kind == "send") {
                    val sent = api?.status == 409 && api.message?.contains("already sent") == true
                    db {
                        if (sent) q.dequeue(job.seq) else q.failed(e.message ?: "This message couldn’t be sent.", 0, job.seq)
                        showWaiting()
                    }
                    if (!sent) notice("A message couldn’t be sent. It’s in your Outbox.")
                } else {
                    // Refused for good (for example, deleted elsewhere): drop it and take the server's version.
                    db { q.dequeue(job.seq); q.deleteSetting("cursor") }
                }
            }
        }
        Unit
    }

    /** For changes made by hand: being offline just means they wait. */
    private suspend fun flushNow() {
        try { flush() } catch (e: CancellationException) { throw e } catch (e: ApiError) {
            if (e.offline) _state.update { it.copy(offline = true) } else if (e.status == 401) signInAgain()
        }
    }

    private fun flushSoon(after: Long = 0) { flushJob = scope.launch { delay(after); flushNow() } }

    private suspend fun deliver(mail: Outgoing) {
        val request = withContext(Dispatchers.Default) { buildSend(session, mailbox.displayName, mail) { api.publicKey(it) } }
        val sent = api.send(address, request)
        apply(listOf(sent), emptySet())
        if (mail.archive && mail.thread != null) change(_state.value.messages.filter { it.thread == mail.thread && it.folder == Folders.INBOX }.map { it.id }, null) { it.copy(folder = Folders.ARCHIVE) }
        notice("Message sent")
    }

    /** Queues a message. It leaves after a few seconds, so Undo can bring it back to the editor. */
    fun send(mail: Outgoing, undone: (Outgoing) -> Unit) {
        val at = now + 5.seconds
        scope.launch {
            val seq = db {
                val id = data.transactionWithResult {
                    q.enqueue("send", json.encodeToString(mail), at.toEpochMilliseconds())
                    q.lastSeq().executeAsOne()
                }
                showWaiting()
                id
            }
            removeDraft(mail.id)
            notice(if (_state.value.offline) "You’re offline. It will send when you reconnect." else "Sending…") {
                scope.launch {
                    val stopped = sending.withLock { db { (q.queued().executeAsList().any { it.seq == seq }).also { if (it) q.dequeue(seq); showWaiting() } } }
                    if (stopped) undone(mail) else notice("Too late to undo. It’s already sent.")
                }
            }
            flushSoon(5_200)
        }
    }

    fun retry(waiting: Waiting) { scope.launch { db { q.retry(waiting.seq); showWaiting() }; flushSoon() } }
    /** Takes a message out of the queue, for editing or to discard it. */
    fun withdraw(waiting: Waiting) { scope.launch { sending.withLock { db { q.dequeue(waiting.seq); showWaiting() } } } }

    private fun showWaiting() {
        val list = q.queued().executeAsList().filter { it.kind == "send" }.map { Waiting(it.seq, json.decodeFromString(it.payload), it.error, Instant.fromEpochMilliseconds(it.notBefore)) }
        _state.update { it.copy(waiting = list) }
    }

    // ── Drafts ──

    fun saveDraft(id: String, content: DraftContent) {
        if (content.to.isEmpty() && content.cc.isEmpty() && content.subject.isBlank() && content.body.isBlank()) return removeDraft(id)
        scope.launch {
            db { q.putDraft(com.mactidar.mail.db.Draft(id, json.encodeToString(content), now.toString(), 1)); showDrafts() }
            runCatching { uploadDrafts() }
        }
    }

    fun removeDraft(id: String) {
        scope.launch {
            val existed = db {
                (q.draft(id).executeAsOneOrNull() != null).also { if (it) { q.deleteDraft(id); q.enqueue("draft-delete", id, 0); showDrafts() } }
            }
            if (existed) flushSoon()
        }
    }

    private val uploading = Mutex()
    private suspend fun uploadDrafts() = uploading.withLock {
        for (d in db { q.drafts().executeAsList().filter { it.dirty != 0L } }) {
            api.saveDraft(address, d.id, withContext(Dispatchers.Default) { session.sealText(d.content) })
            db { if (q.draft(d.id).executeAsOneOrNull()?.updatedAt == d.updatedAt) q.putDraft(d.copy(dirty = 0)) }
        }
    }

    private suspend fun syncDrafts() {
        uploadDrafts()
        val remote = api.drafts(address)
        db {
            val local = q.drafts().executeAsList().associateBy { it.id }
            val deleting = q.queued().executeAsList().filter { it.kind == "draft-delete" }.mapTo(HashSet()) { it.payload }
            data.transaction {
                for (r in remote) {
                    val mine = local[r.id]
                    if (r.id in deleting || mine?.dirty == 1L || (mine != null && mine.updatedAt >= r.updatedAt)) continue
                    val text = runCatching { session.openText(r.blob) }.getOrNull() ?: continue
                    if (runCatching { json.decodeFromString<DraftContent>(text) }.isSuccess) q.putDraft(com.mactidar.mail.db.Draft(r.id, text, r.updatedAt, 0))
                }
                val ids = remote.mapTo(HashSet()) { it.id }
                local.values.filter { it.dirty == 0L && it.id !in ids }.forEach { q.deleteDraft(it.id) }
            }
            showDrafts()
        }
    }

    private fun showDrafts() {
        val list = q.drafts().executeAsList().map { LocalDraft(it.id, json.decodeFromString(it.content), Instant.parse(it.updatedAt)) }
        _state.update { it.copy(drafts = list) }
    }

    // ── Settings and labels ──

    private suspend fun loadSettings() {
        val dirty = db { q.setting("settingsDirty").executeAsOneOrNull() != null }
        val remote = api.settings(address)
        val opened = remote.blob?.let { blob -> runCatching { json.decodeFromString<MailSettings>(session.openText(blob)) }.getOrNull() }
        settingsVersion = remote.version
        if (dirty || (opened == null && (remote.blob == null || _state.value.lockedKeys == 0))) return uploadSettings()
        if (opened != null) db { keepSettings(opened) }
    }

    private fun keepSettings(s: MailSettings) {
        q.putSetting("settings", json.encodeToString(s)); q.putSetting("settingsVersion", settingsVersion.toString())
        _state.update { it.copy(settings = s) }
    }

    private suspend fun uploadSettings() {
        val s = _state.value.settings
        settingsVersion = api.saveSettings(address, withContext(Dispatchers.Default) { session.sealText(json.encodeToString(s)) }, settingsVersion)
        db { if (_state.value.settings == s) q.deleteSetting("settingsDirty"); q.putSetting("settings", json.encodeToString(s)); q.putSetting("settingsVersion", settingsVersion.toString()) }
    }

    private val savingSettings = Mutex()
    fun updateSettings(edit: (MailSettings) -> MailSettings) {
        _state.update { it.copy(settings = edit(it.settings)) }
        scope.launch {
            db { q.putSetting("settings", json.encodeToString(_state.value.settings)); q.putSetting("settingsDirty", "1") }
            savingSettings.withLock {
                try { uploadSettings() } catch (e: ApiError) {
                    // Changed on another device: take its version and apply this change on top.
                    if (e.status == 409) runCatching {
                        val remote = api.settings(address)
                        val theirs = json.decodeFromString<MailSettings>(session.openText(remote.blob!!))
                        settingsVersion = remote.version
                        _state.update { it.copy(settings = edit(theirs)) }
                        uploadSettings()
                    }
                } catch (_: CryptoFailure) {}
            }
        }
    }

    /** False if there's already a label with this name. */
    fun createLabel(name: String, tone: String = "custom"): MailLabel? {
        val clean = name.trim().take(40)
        if (clean.isEmpty() || _state.value.labels.any { it.name.equals(clean, ignoreCase = true) }) return null
        return MailLabel(newId(), clean, tone).also { label -> updateSettings { it.copy(labels = it.labels + label) } }
    }
    fun editLabel(id: String, name: String, tone: String) = updateSettings { s -> s.copy(labels = s.labels.map { if (it.id == id) it.copy(name = name.trim(), tone = tone) else it }) }
    fun deleteLabel(id: String) {
        change(_state.value.messages.filter { id in it.labels }.map { it.id }, null) { it.copy(labels = it.labels - id) }
        updateSettings { s -> s.copy(labels = s.labels.filter { it.id != id }) }
    }

    // ── Search ──

    /** Searches on the phone only. The words never leave it. */
    suspend fun search(text: String): List<Mail> = db {
        val words = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return@db emptyList()
        val byId = _state.value.messages.associateBy { it.id }
        q.find(words.joinToString(" ") { "\"$it\"*" }).executeAsList().mapNotNull { hit -> hit.id?.let(byId::get) }.sortedByDescending { it.date }
    }

    suspend fun recentSearches(): List<String> = db { savedSearches() }
    private fun savedSearches(): List<String> = q.setting("recentSearches").executeAsOneOrNull()?.let { json.decodeFromString<List<String>>(it) }.orEmpty()
    fun rememberSearch(text: String) { val t = text.trim(); if (t.isNotEmpty()) scope.launch { db { q.putSetting("recentSearches", json.encodeToString((listOf(t) + (savedSearches() - t)).take(6))) } } }
    fun forgetSearches() { scope.launch { db { q.deleteSetting("recentSearches") } } }

    /** People from recent mail, most written-to first, for the To box. */
    fun people(): List<Person> {
        val all = _state.value.messages
        val sent = all.filter { it.folder == Folders.SENT }.flatMap { it.to + it.cc }
        val names = all.associate { it.from.email to it.from.name }
        return (sent + all.filter { it.folder != Folders.SPAM && it.hiddenName == null && it.category == "primary" }.map { it.from }).filter { it.email != address }
            .groupBy { it.email }.entries.sortedByDescending { it.value.size }.map { (email, list) -> Person(names[email] ?: list.first().name, email) }
    }

    private val directory = HashMap<String, Boolean>()
    /** Whether mail to this address will be end-to-end encrypted. Null when it can't be checked right now. */
    suspend fun hasKey(email: String): Boolean? = directory[email] ?: try {
        (api.publicKey(email) != null).also { directory[email] = it }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    /** "Unfamiliar" means outside Mac Tidar, never written to, and not marked as trusted. */
    fun isFamiliar(mail: Mail): Boolean = mail.e2e || Rules.isMacTidar(mail.from.email) || mail.from.email in _state.value.settings.trustedSenders ||
        _state.value.messages.any { m -> m.folder == Folders.SENT && (m.to + m.cc).any { it.email == mail.from.email } }
    fun trust(email: String) = updateSettings { it.copy(trustedSenders = (it.trustedSenders + email.lowercase()).distinct().sorted()) }
    fun untrust(email: String) = updateSettings { it.copy(trustedSenders = it.trustedSenders - email) }

    /** Keeps the opened keys inside the encrypted database, for Face ID or fingerprint unlock. */
    internal suspend fun rememberKeysInside() = db {
        q.putSetting("keys", json.encodeToString(session.keys().map { k -> k.export().let { b -> kotlin.io.encoding.Base64.encode(b).also { b.fill(0) } } }))
    }

    /** After old keys come back: opens the messages that were locked. */
    internal suspend fun reopenLocked(lockedKeys: Int) {
        db {
            val opened = LinkedHashMap<String, Mail>()
            data.transaction {
                for (row in q.lockedMessages().executeAsList()) {
                    val item = json.decodeFromString<ServerMessage>(row.item)
                    val header = openHeader(item) ?: continue
                    val mail = mailOf(item, header).copy(folder = row.folder, read = row.isRead != 0L, starred = row.starred != 0L, labels = json.decodeFromString(row.labels), snoozedUntil = row.snoozedUntil?.let(Instant::parse))
                    opened[mail.id] = mail
                    store(item, mail)
                }
            }
            _state.update { s -> s.copy(messages = s.messages.map { opened[it.id] ?: it }, lockedKeys = lockedKeys) }
        }
        refresh()
    }

    private fun notice(text: String, undo: (() -> Unit)? = null) { _notices.tryEmit(Notice(text, undo)) }

    companion object {
        fun newId(): String = "m" + secureRandom(9).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
