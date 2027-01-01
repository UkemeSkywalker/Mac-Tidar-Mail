package com.mactidar.mail.core

/** Small safety checks, the same as components/mail/live/trust.ts and the sign-up form. */
object Rules {
    const val DOMAIN = "mactidar.com"
    const val MAX_ATTACHMENTS = 2 * 1024 * 1024
    const val PASSWORD_HELP = "At least 8 characters, with upper and lower case letters, a number and a symbol."

    private val risky = Regex("\\.(exe|com|bat|cmd|scr|pif|vbs|vbe|js|jse|wsf|wsh|msi|msp|jar|ps1|psm1|hta|cpl|lnk|reg|dll|iso|img|vhd|vhdx|docm|xlsm|pptm|html?|svg|apk|ipa|mobileconfig)$", RegexOption.IGNORE_CASE)
    private val emailInText = Regex("[^\\s<>\"'(),;:]+@[^\\s<>\"'(),;:]+\\.[a-z]{2,}", RegexOption.IGNORE_CASE)
    private val ours = Regex("(^|\\.)mactidar\\.com$", RegexOption.IGNORE_CASE)
    private val oursInName = Regex("mac\\s*-?\\s*tidar", RegexOption.IGNORE_CASE)
    private val email = Regex("^[A-Za-z0-9._%+'-]{1,64}@[A-Za-z0-9-]{1,63}(\\.[A-Za-z0-9-]{1,63})*\\.[A-Za-z]{2,63}$")
    private val local = Regex("^[a-z0-9](?:[a-z0-9._-]{1,28})[a-z0-9]$")

    fun isRiskyFile(name: String) = risky.containsMatchIn(name.trim())
    fun isEmail(text: String) = text.length <= 254 && email.matches(text)
    fun isMacTidar(address: String) = ours.containsMatchIn(address.substringAfter('@', ""))
    fun isAddressName(text: String) = local.matches(text) && !Regex("[._-]{2}").containsMatchIn(text)

    /** A display name that contains someone else's address, or claims to be Mac Tidar from outside. */
    fun misleadingName(name: String, address: String): Boolean =
        emailInText.findAll(name).any { !it.value.equals(address, ignoreCase = true) } || (!isMacTidar(address) && oursInName.containsMatchIn(name))

    /** What someone typed in the address box, as a full sign-in address. */
    fun username(input: String): String = input.trim().lowercase().let { if ('@' in it) it else "$it@$DOMAIN" }

    class PasswordCheck(val length: Boolean, val number: Boolean, val cases: Boolean, val symbol: Boolean) {
        val ok get() = length && number && cases && symbol
    }
    fun password(p: String) = PasswordCheck(p.length >= 8, p.any(Char::isDigit), p.any(Char::isUpperCase) && p.any(Char::isLowerCase), p.any { !it.isLetterOrDigit() })

    fun e164(dial: String, phone: String): String {
        val digits = phone.filterNot { it.isWhitespace() || it in "().-" }
        return when {
            digits.startsWith("+") -> digits
            digits.startsWith("00") -> "+" + digits.drop(2)
            else -> "+" + dial + digits.trimStart('0')
        }
    }
}
