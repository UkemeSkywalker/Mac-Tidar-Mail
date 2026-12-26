package com.mactidar.mail.core

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

class AndroidCoreProof : CoreProof() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    override fun readFile(path: String) = File(path).readBytes()
    override val vectors get() = AndroidCoreProof::class.java.getResourceAsStream("/web-vectors.json")!!.use { it.readBytes().decodeToString() }
    override val files = DatabaseFiles(instrumentation.targetContext)
}

class AndroidClientProof : ClientProof() {
    override val files = DatabaseFiles(InstrumentationRegistry.getInstrumentation().targetContext)
    override fun readFile(path: String) = File(path).readBytes()
}
