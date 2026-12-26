package com.mactidar.mail.core

import com.mactidar.mail.db.MailDb
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.measureTime

/** The same checks on both phones: web-made keys and mail open, and the database is really encrypted. */
abstract class CoreProof {
    abstract val vectors: String
    abstract val files: DatabaseFiles
    abstract fun readFile(path: String): ByteArray

    private val web by lazy { Json.parseToJsonElement(vectors).jsonObject }
    private fun JsonElement.at(vararg path: String): JsonElement = path.fold(this) { e, k -> k.toIntOrNull()?.let { e.jsonArray[it] } ?: e.jsonObject.getValue(k) }
    private fun s(vararg path: String) = web.at(*path).jsonPrimitive.content

    private fun alice() = Pgp.unlock(s("alice", "state", "keys", "0", "privateKey"), Pgp.passphrase(s("alice", "password"), s("alice", "address")))

    @Test fun opensWebKeysAndMail() {
        assertEquals(s("alice", "passphrase"), Pgp.passphrase(s("alice", "password"), " ALICE@example.test"))
        lateinit var key: PrivateKey
        println("UNLOCK_TIME ${measureTime { key = alice() }}")
        val bob = listOf(s("bob", "state", "keys", "0", "publicKey"))
        val header = Pgp.decryptArmored(s("signed", "header"), listOf(key), bob)
        assertEquals(Signature.Verified, header.signature)
        assertEquals("Q3 roadmap: naïve café 🌿", Json.parseToJsonElement(header.data.decodeToString()).at("subject").jsonPrimitive.content)
        assertEquals("hello plan!", Pgp.decrypt(Base64.decode(s("signed", "attachment")), listOf(key), bob).data.decodeToString())
        assertEquals(Signature.Unsigned, Pgp.decrypt(Base64.decode(s("inbound", "body")), listOf(key), bob).signature)
        assertFailsWith<WrongPassphrase> { Pgp.unlock(s("alice", "state", "keys", "0", "privateKey"), "nope") }
        assertFailsWith<CryptoFailure> { Pgp.decryptArmored("not a message", listOf(key)) }
    }

    @Test fun makesKeysAndMail() {
        val key = Pgp.generate("Dana Ünïcode", "dana@example.test")
        val again = Pgp.unlock(key.lock("secret"), "secret")
        assertEquals(key.fingerprint, again.fingerprint)
        assertEquals(key.fingerprint, Pgp.import(key.export()).fingerprint)
        assertEquals(key.fingerprint, Pgp.fingerprint(key.publicKey()))
        val sent = Pgp.encrypt("hi".encodeToByteArray(), listOf(key.publicKey(), s("alice", "state", "keys", "0", "publicKey")), key)
        for (reader in listOf(again, alice())) {
            val got = Pgp.decrypt(sent, listOf(reader), listOf(key.publicKey()))
            assertEquals("hi", got.data.decodeToString())
            assertEquals(Signature.Verified, got.signature)
        }
    }

    @Test fun databaseIsEncryptedAndSearchable() {
        val name = "proof.db"
        files.erase(name)
        val key = Random.nextBytes(32)
        val secret = "PineappleSubmarine"
        var driver = files.open(name, key)
        MailDb(driver).mailQueries.run {
            index("1", "Zoë", "me@example.test", "Lunch", "Meet at the $secret café")
            index("2", "Sam", "me@example.test", "Other", "Nothing here")
            assertEquals(listOf("1"), find("pineapplesub*").executeAsList().map { it.id })
            assertEquals(listOf("1"), find("zoe cafe").executeAsList().map { it.id })
            putSetting("note", secret)
        }
        driver.close()
        for (suffix in listOf("", "-wal")) runCatching { readFile(files.path(name) + suffix) }.getOrNull()?.let { bytes ->
            val text = bytes.decodeToString()
            assertFalse(text.contains(secret, ignoreCase = true), "plaintext in database$suffix")
            assertFalse(text.startsWith("SQLite format 3"), "database$suffix has a plain header")
        }
        assertFails { files.open(name, Random.nextBytes(32)).let { d -> MailDb(d).mailQueries.setting("note").executeAsOneOrNull().also { d.close() } } }
        driver = files.open(name, key)
        assertEquals(secret, MailDb(driver).mailQueries.setting("note").executeAsOne())
        driver.close()
        files.erase(name)
        assertFalse(files.exists(name))
    }
}
