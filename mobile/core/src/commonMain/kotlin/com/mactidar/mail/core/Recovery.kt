package com.mactidar.mail.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** The recovery code and file, the same as components/mail/crypto/recovery.ts. */
object Recovery {
    /** Crockford base32: no I, L, O or U, so codes survive being read aloud or handwritten. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CHARS = 52
    private const val BEGIN = "-----BEGIN MAC TIDAR MAIL RECOVERY-----"
    private const val END = "-----END MAC TIDAR MAIL RECOVERY-----"

    class Invalid(message: String = "That is not a valid recovery code or recovery file") : Exception(message)
    class Input(val code: String, val address: String? = null, val fingerprint: String? = null)

    @Serializable
    private data class File(val type: String, val version: Int, val address: String, val fingerprint: String, val code: String)

    /** 256 random bits as 13 groups of 4 characters. */
    fun newCode(random: ByteArray = secureRandom(32)): String {
        var bits = 0
        var value = 0
        val out = StringBuilder()
        for (byte in random) {
            value = (value shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(value ushr (bits - 5)) and 31])
                bits -= 5
            }
            value = value and ((1 shl bits) - 1)
        }
        if (bits > 0) out.append(ALPHABET[(value shl (5 - bits)) and 31])
        return group(out)
    }

    /** Characters that count towards a code, with look-alikes fixed. Used for the "9 of 13 groups" counter too. */
    fun clean(input: String): String = input.uppercase().filterNot { it.isWhitespace() || it == '-' }.replace('O', '0').replace('I', '1').replace('L', '1')

    fun normalize(input: String): String {
        val chars = clean(input)
        if (chars.length != CHARS || chars.any { it !in ALPHABET }) throw Invalid()
        return group(chars)
    }

    fun file(address: String, code: String, fingerprint: String): String = listOf(
        "Mac Tidar Mail recovery file", "",
        "Mailbox: $address", "Recovery code: $code", "",
        "Keep this file somewhere safe and private (a password manager or printed copy).",
        "If you reset your password, it unlocks the mail encrypted before the reset.",
        "Anyone holding this file AND access to your account can read your mail.",
        "Mac Tidar does not keep a copy and cannot recover your mail without it.", "",
        BEGIN, json.encodeToString(File("mactidar-mail-recovery", 1, address, fingerprint, code)), END, "",
    ).joinToString("\n")

    /** Accepts the whole file or just the code. */
    fun parse(input: String): Input {
        val start = input.indexOf(BEGIN)
        if (start < 0) return Input(normalize(input))
        val end = input.indexOf(END, start)
        if (end < 0) throw Invalid()
        val file = try { json.decodeFromString<File>(input.substring(start + BEGIN.length, end)) } catch (_: Exception) { throw Invalid() }
        if (file.type != "mactidar-mail-recovery" || file.version != 1) throw Invalid()
        return Input(normalize(file.code), file.address, file.fingerprint)
    }

    private fun group(chars: CharSequence) = chars.chunked(4).joinToString("-")
}

/** Random bytes from the operating system's secure generator. */
expect fun secureRandom(size: Int): ByteArray
