package com.mactidar.mail.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver

/**
 * Opens and erases the encrypted database files. One file per mailbox, and nothing else the app
 * writes holds mail.
 */
expect class DatabaseFiles {
    /** [key] is the 256-bit vault key. Throws if the file was made with a different key. */
    fun open(name: String, key: ByteArray): SqlDriver
    fun exists(name: String): Boolean
    fun erase(name: String)
    fun path(name: String): String
}

/** SQLCipher's raw-key form: the vault key is already random, so no password stretching is needed. */
internal fun rawKey(key: ByteArray): String {
    require(key.size == 32) { "Vault key must be 32 bytes" }
    return "x'" + key.toHexString() + "'"
}

/** Fails if the plain system SQLite was linked by mistake: that would store mail unencrypted. */
internal fun SqlDriver.requireCipher() {
    val version = executeQuery(null, "PRAGMA cipher_version", { c -> QueryResult.Value(if (c.next().value) c.getString(0) else null) }, 0).value
    check(!version.isNullOrEmpty()) { "The database is not encrypted" }
}
