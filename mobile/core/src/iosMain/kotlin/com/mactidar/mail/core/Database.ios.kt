@file:OptIn(ExperimentalForeignApi::class)

package com.mactidar.mail.core

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.DatabaseConfiguration
import com.mactidar.mail.db.MailDb
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask

actual class DatabaseFiles {
    private val directory: String = run {
        val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
        val dir = "$support/mail"
        NSFileManager.defaultManager.createDirectoryAtPath(dir, true, mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication), null)
        NSURL.fileURLWithPath(dir).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
        dir
    }

    actual fun open(name: String, key: ByteArray): SqlDriver {
        val driver = NativeSqliteDriver(
            MailDb.Schema, name,
            onConfiguration = {
                it.copy(
                    encryptionConfig = DatabaseConfiguration.Encryption(key = rawKey(key)),
                    extendedConfig = it.extendedConfig.copy(basePath = directory, foreignKeyConstraints = true),
                )
            },
        )
        try { driver.requireCipher() } catch (e: Exception) { driver.close(); throw e }
        return driver
    }

    actual fun exists(name: String) = NSFileManager.defaultManager.fileExistsAtPath(path(name))
    actual fun erase(name: String) {
        listOf("", "-wal", "-shm", "-journal").forEach { NSFileManager.defaultManager.removeItemAtPath(path(name) + it, null) }
    }
    actual fun path(name: String) = "$directory/$name"
}
