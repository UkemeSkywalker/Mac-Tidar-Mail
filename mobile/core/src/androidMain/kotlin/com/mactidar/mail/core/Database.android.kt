package com.mactidar.mail.core

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.mactidar.mail.db.MailDb
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

actual class DatabaseFiles(private val context: Context) {
    init { System.loadLibrary("sqlcipher") }

    actual fun open(name: String, key: ByteArray): SqlDriver {
        val factory = SupportOpenHelperFactory(rawKey(key).encodeToByteArray())
        val driver = AndroidSqliteDriver(MailDb.Schema, context, name, factory)
        try { driver.requireCipher() } catch (e: Exception) { driver.close(); throw e }
        return driver
    }

    actual fun exists(name: String) = context.getDatabasePath(name).exists()
    actual fun erase(name: String) { context.deleteDatabase(name) }
    actual fun path(name: String): String = context.getDatabasePath(name).path
}
