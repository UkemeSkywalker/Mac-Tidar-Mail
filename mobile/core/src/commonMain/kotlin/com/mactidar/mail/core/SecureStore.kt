package com.mactidar.mail.core

enum class Biometry { None, Face, Finger }

/**
 * Small secrets held by the phone itself (iOS Keychain, Android Keystore). Nothing here is backed up or
 * moves to another phone.
 */
interface SecureStore {
    val biometry: Biometry
    fun get(name: String): ByteArray?
    fun put(name: String, value: ByteArray)
    fun remove(name: String)

    /** Readable only after Face ID or a fingerprint, and lost for good if new ones are enrolled. False if declined. */
    suspend fun putProtected(name: String, value: ByteArray): Boolean
    /** Null if the person cancelled or it's gone. */
    suspend fun getProtected(name: String, reason: String): ByteArray?
    fun hasProtected(name: String): Boolean
    fun removeProtected(name: String)
}
