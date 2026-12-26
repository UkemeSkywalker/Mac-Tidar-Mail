@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.mactidar.mail.core

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.serialization.json.*
import platform.Foundation.NSData
import platform.Foundation.NSProcessInfo
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

class IosCoreProof : CoreProof() {
    override fun readFile(path: String) = checkNotNull(NSData.dataWithContentsOfFile(path)) { "No file at $path" }.toByteArray()
    override val vectors get() = readFile(NSProcessInfo.processInfo.environment["TESTDATA"] as String + "/web-vectors.json").decodeToString()
    override val files = DatabaseFiles()
}

class IosClientProof : ClientProof() {
    override val files = DatabaseFiles()
    override fun readFile(path: String) = checkNotNull(NSData.dataWithContentsOfFile(path)).toByteArray()
    override fun keep(name: String, requests: List<Pair<String, String>>) {
        val folder = NSProcessInfo.processInfo.environment["RECORD"] as? String ?: return
        val text = buildJsonArray { requests.filter { it.second.isNotBlank() }.forEach { (route, body) -> addJsonObject { put("route", route); put("body", Json.parseToJsonElement(body)) } } }.toString()
        check(text.encodeToByteArray().let { b -> b.usePinned { NSData.dataWithBytes(it.addressOf(0), b.size.toULong()) } }.writeToFile("$folder/$name.json", true))
    }
}
