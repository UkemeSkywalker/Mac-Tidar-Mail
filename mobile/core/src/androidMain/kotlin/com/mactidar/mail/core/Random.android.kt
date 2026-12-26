package com.mactidar.mail.core

import java.security.SecureRandom

actual fun secureRandom(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }
