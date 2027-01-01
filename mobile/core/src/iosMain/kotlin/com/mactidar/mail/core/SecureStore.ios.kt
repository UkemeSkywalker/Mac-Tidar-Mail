@file:OptIn(ExperimentalForeignApi::class)

package com.mactidar.mail.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.LocalAuthentication.LABiometryTypeFaceID
import platform.LocalAuthentication.LABiometryTypeTouchID
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.Security.*
import kotlin.coroutines.resume

class KeychainStore : SecureStore {
    private val service = "com.mactidar.mail"

    override val biometry: Biometry
        get() = LAContext().let { c ->
            if (!c.canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, null)) Biometry.None
            else when (c.biometryType) { LABiometryTypeFaceID -> Biometry.Face; LABiometryTypeTouchID -> Biometry.Finger; else -> Biometry.None }
        }

    private inline fun <T> query(name: String, extra: (CFMutableDictionaryRef) -> Unit = {}, use: (CFMutableDictionaryRef) -> T): T {
        val owned = mutableListOf<CFTypeRef?>()
        val d = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)!!
        val text = { key: CFTypeRef?, value: String -> val v = CFBridgingRetain(value); owned += v; CFDictionaryAddValue(d, key, v) }
        try {
            CFDictionaryAddValue(d, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(d, kSecUseDataProtectionKeychain, kCFBooleanTrue)
            text(kSecAttrService, service)
            text(kSecAttrAccount, name)
            extra(d)
            return use(d)
        } finally { owned.forEach { CFRelease(it) }; CFRelease(d) }
    }

    private fun read(name: String, extra: (CFMutableDictionaryRef) -> Unit = {}): ByteArray? = memScoped {
        val out = alloc<CFTypeRefVar>()
        val status = query(name, { CFDictionaryAddValue(it, kSecReturnData, kCFBooleanTrue); extra(it) }) { SecItemCopyMatching(it, out.ptr) }
        if (status != errSecSuccess) null else (CFBridgingRelease(out.value) as NSData).toByteArray()
    }

    override fun get(name: String) = read(name)

    override fun put(name: String, value: ByteArray) {
        remove(name)
        val data = CFBridgingRetain(value.toNSData())
        val status = query(name, {
            CFDictionaryAddValue(it, kSecValueData, data)
            CFDictionaryAddValue(it, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        }) { SecItemAdd(it, null) }
        CFRelease(data)
        check(status == errSecSuccess) { "Keychain write failed ($status)" }
    }

    override fun remove(name: String) { query(name) { SecItemDelete(it) } }

    override suspend fun putProtected(name: String, value: ByteArray): Boolean {
        val context = LAContext()
        // Asked for once here, so the person sees Face ID work before relying on it.
        if (!evaluate(context, "Unlock your mail without typing your password")) return false
        removeProtected(name)
        val access = SecAccessControlCreateWithFlags(null, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, kSecAccessControlBiometryCurrentSet, null) ?: return false
        val data = CFBridgingRetain(value.toNSData())
        val status = query("protected:$name", {
            CFDictionaryAddValue(it, kSecValueData, data)
            CFDictionaryAddValue(it, kSecAttrAccessControl, access)
        }) { SecItemAdd(it, null) }
        CFRelease(data); CFRelease(access)
        if (status == errSecSuccess) put("has-protected:$name", byteArrayOf(1))
        return status == errSecSuccess
    }

    override suspend fun getProtected(name: String, reason: String): ByteArray? {
        val context = LAContext()
        context.localizedFallbackTitle = "Use password"
        if (!evaluate(context, reason)) return null
        return withContext(Dispatchers.IO) {
            val held = CFBridgingRetain(context)
            try { read("protected:$name") { CFDictionaryAddValue(it, kSecUseAuthenticationContext, held) } } finally { CFRelease(held) }
        }
    }

    private suspend fun evaluate(context: LAContext, reason: String): Boolean = suspendCancellableCoroutine { c ->
        context.evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, reason) { ok, _ -> c.resume(ok) }
        c.invokeOnCancellation { context.invalidate() }
    }

    override fun hasProtected(name: String) = get("has-protected:$name") != null
    override fun removeProtected(name: String) { remove("protected:$name"); remove("has-protected:$name") }
}
