@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.mactidar.mail.core

import platform.Foundation.NSData
import platform.Foundation.NSProcessInfo
import platform.Foundation.dataWithContentsOfFile

class IosCoreProof : CoreProof() {
    override fun readFile(path: String) = checkNotNull(NSData.dataWithContentsOfFile(path)) { "No file at $path" }.toByteArray()
    override val vectors get() = readFile(NSProcessInfo.processInfo.environment["TESTDATA"] as String + "/web-vectors.json").decodeToString()
    override val files = DatabaseFiles()
}

class IosClientProof : ClientProof() {
    override val files = DatabaseFiles()
    override fun readFile(path: String) = checkNotNull(NSData.dataWithContentsOfFile(path)).toByteArray()
}
