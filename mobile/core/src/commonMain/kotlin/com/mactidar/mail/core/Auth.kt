package com.mactidar.mail.core

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What sign-in needs next. */
enum class SignInStep { Done, NewPassword, Totp, ConfirmSignUp, ResetPassword, Unsupported }

class AuthError(val code: String, message: String) : Exception(message) {
    val offline get() = code == "Network"
    /** The sign-in is over, rather than something that may work in a minute. */
    val signedOut get() = code in setOf("NotAuthorizedException", "SignedOut", "UserNotFoundException")
}

class SignUpForm(
    val address: String, val password: String, val backupEmail: String, val firstName: String, val middleName: String, val lastName: String,
    val birthdate: String, val phone: String, val gender: String, val country: String,
)

/**
 * Implemented by the Android and iPhone apps with Amazon's own Amplify libraries, which do the SRP
 * sign-in: the password itself is never sent. Deliberately only strings and one callback, so the same
 * code drives both.
 *
 * Calls back with a result, or with an error code (Cognito's exception name) and message.
 */
interface NativeAuth {
    fun call(operation: String, arguments: Map<String, String>, done: (result: String?, errorCode: String?, errorMessage: String?) -> Unit)
}

class Auth(private val native: NativeAuth) {
    private suspend fun call(operation: String, vararg arguments: Pair<String, String>): String = suspendCancellableCoroutine { c ->
        native.call(operation, mapOf(*arguments)) { result, code, message ->
            if (!c.isActive) return@call
            if (code != null) c.resumeWithException(AuthError(code, friendly(code, message))) else c.resume(result.orEmpty())
        }
    }

    suspend fun signIn(address: String, password: String) = step(call("signIn", "username" to address, "password" to password))
    suspend fun confirmSignIn(answer: String) = step(call("confirmSignIn", "answer" to answer))
    suspend fun signUp(f: SignUpForm) {
        call(
            "signUp", "username" to f.address, "password" to f.password, "email" to f.backupEmail, "given_name" to f.firstName, "family_name" to f.lastName,
            "birthdate" to f.birthdate, "phone_number" to f.phone, "gender" to f.gender, "custom:country" to f.country,
            *(if (f.middleName.isBlank()) emptyArray() else arrayOf("middle_name" to f.middleName)),
        )
    }
    suspend fun confirmSignUp(address: String, code: String) { call("confirmSignUp", "username" to address, "code" to code) }
    suspend fun resendCode(address: String) { call("resendCode", "username" to address) }
    suspend fun startReset(address: String) { call("startReset", "username" to address) }
    suspend fun finishReset(address: String, code: String, password: String) { call("finishReset", "username" to address, "code" to code, "password" to password) }
    suspend fun changePassword(current: String, new: String) { call("changePassword", "current" to current, "new" to new) }
    /** The signed-in address, or null. */
    suspend fun current(): String? = call("current").ifEmpty { null }
    suspend fun token(): String = call("token")
    suspend fun signOut(everywhere: Boolean) { call("signOut", "global" to everywhere.toString()) }

    private fun step(name: String) = SignInStep.entries.find { it.name == name } ?: SignInStep.Unsupported

    private fun friendly(code: String, message: String?): String = when (code) {
        "NotAuthorizedException", "UserNotFoundException" -> "Incorrect address or password."
        "UsernameExistsException" -> "That address is taken. Please choose another."
        "CodeMismatchException" -> "That code isn’t right. Check it and try again."
        "ExpiredCodeException" -> "That code has expired. Ask for a new one."
        "LimitExceededException", "TooManyRequestsException", "TooManyFailedAttemptsException" -> "Too many tries. Wait a few minutes, then try again."
        "InvalidPasswordException" -> Rules.PASSWORD_HELP
        "Network" -> "You’re offline. Check your connection and try again."
        // The sign-up check's own messages are written for people.
        "UserLambdaValidationException" -> message?.substringAfter("failed with error ")?.trim() ?: "That didn’t work. Check your details."
        else -> "Something went wrong. Please try again."
    }
}
