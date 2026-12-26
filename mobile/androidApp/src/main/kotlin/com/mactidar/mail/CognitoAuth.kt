package com.mactidar.mail

import android.content.Context
import com.amplifyframework.auth.AuthException
import com.amplifyframework.auth.AuthUserAttribute
import com.amplifyframework.auth.AuthUserAttributeKey
import com.amplifyframework.auth.cognito.AWSCognitoAuthPlugin
import com.amplifyframework.auth.cognito.AWSCognitoAuthSession
import com.amplifyframework.auth.exceptions.NotAuthorizedException
import com.amplifyframework.auth.exceptions.SessionExpiredException
import com.amplifyframework.auth.exceptions.SignedOutException
import com.amplifyframework.auth.options.AuthSignOutOptions
import com.amplifyframework.auth.options.AuthSignUpOptions
import com.amplifyframework.auth.result.step.AuthSignInStep
import com.amplifyframework.core.Amplify
import com.amplifyframework.core.AmplifyConfiguration
import com.mactidar.mail.core.NativeAuth
import com.mactidar.mail.core.Service
import org.json.JSONObject
import java.io.IOException

/**
 * Sign-in through Amazon's own library. It uses SRP, so signing in never sends the password.
 * The operations and results are described in core's Auth.kt.
 */
class CognitoAuth(context: Context) : NativeAuth {
    init {
        val pool = JSONObject().put("PoolId", Service.USER_POOL).put("AppClientId", Service.CLIENT).put("Region", Service.REGION)
        val plugin = JSONObject()
            .put("CognitoUserPool", JSONObject().put("Default", pool))
            .put("Auth", JSONObject().put("Default", JSONObject().put("authenticationFlowType", "USER_SRP_AUTH")))
        val config = JSONObject().put("auth", JSONObject().put("plugins", JSONObject().put("awsCognitoAuthPlugin", plugin)))
        Amplify.addPlugin(AWSCognitoAuthPlugin())
        Amplify.configure(AmplifyConfiguration.fromJson(config), context)
    }

    override fun call(operation: String, arguments: Map<String, String>, done: (String?, String?, String?) -> Unit) {
        fun arg(name: String) = arguments[name].orEmpty()
        val ok = { done("", null, null) }
        val fail = { e: AuthException -> describe(e).let { (code, message) -> done(null, code, message) } }
        val auth = Amplify.Auth
        when (operation) {
            "signIn" -> auth.signIn(arg("username"), arg("password"), { done(step(it.nextStep.signInStep), null, null) }, fail)
            "confirmSignIn" -> auth.confirmSignIn(arg("answer"), { done(step(it.nextStep.signInStep), null, null) }, fail)
            "signUp" -> {
                val attributes = arguments.filterKeys { it != "username" && it != "password" }.map { (k, v) -> AuthUserAttribute(key(k), v) }
                auth.signUp(arg("username"), arg("password"), AuthSignUpOptions.builder().userAttributes(attributes).build(), { ok() }, fail)
            }
            "confirmSignUp" -> auth.confirmSignUp(arg("username"), arg("code"), { ok() }, fail)
            "resendCode" -> auth.resendSignUpCode(arg("username"), { ok() }, fail)
            "startReset" -> auth.resetPassword(arg("username"), { ok() }, fail)
            "finishReset" -> auth.confirmResetPassword(arg("username"), arg("password"), arg("code"), { ok() }, fail)
            "changePassword" -> auth.updatePassword(arg("current"), arg("new"), { ok() }, fail)
            "current" -> auth.fetchAuthSession({ session ->
                if (!session.isSignedIn) done("", null, null) else auth.getCurrentUser({ done(it.username, null, null) }, fail)
            }, fail)
            "token" -> auth.fetchAuthSession({ session ->
                val tokens = (session as AWSCognitoAuthSession).userPoolTokensResult
                val token = tokens.value?.accessToken
                if (token != null) done(token, null, null) else tokens.error?.let(fail) ?: done(null, "SignedOut", null)
            }, fail)
            "signOut" -> auth.signOut(AuthSignOutOptions.builder().globalSignOut(arg("global") == "true").build()) { ok() }
            else -> done(null, "Unknown", null)
        }
    }

    private fun step(step: AuthSignInStep) = when (step) {
        AuthSignInStep.DONE -> "Done"
        AuthSignInStep.CONFIRM_SIGN_IN_WITH_NEW_PASSWORD -> "NewPassword"
        AuthSignInStep.CONFIRM_SIGN_IN_WITH_TOTP_CODE -> "Totp"
        AuthSignInStep.CONFIRM_SIGN_UP -> "ConfirmSignUp"
        AuthSignInStep.RESET_PASSWORD -> "ResetPassword"
        else -> "Unsupported"
    }

    private fun key(name: String): AuthUserAttributeKey = when (name) {
        "email" -> AuthUserAttributeKey.email()
        "given_name" -> AuthUserAttributeKey.givenName()
        "family_name" -> AuthUserAttributeKey.familyName()
        "middle_name" -> AuthUserAttributeKey.middleName()
        "birthdate" -> AuthUserAttributeKey.birthdate()
        "phone_number" -> AuthUserAttributeKey.phoneNumber()
        "gender" -> AuthUserAttributeKey.gender()
        else -> AuthUserAttributeKey.custom(name)
    }

    /** Amplify wraps Cognito's exception; its class name is the code Auth.kt expects. */
    private fun describe(e: AuthException): Pair<String, String?> {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(8).toList()
        if (causes.any { it is IOException || it.javaClass.simpleName in setOf("HttpException", "UnknownHostException") }) return "Network" to null
        if (e is SignedOutException || e is SessionExpiredException) return "SignedOut" to null
        if (e is NotAuthorizedException) return "NotAuthorizedException" to null
        val service = causes.firstOrNull { it.javaClass.name.startsWith("aws.sdk.kotlin.services.cognitoidentityprovider.model.") }
        val name = (service ?: e).javaClass.simpleName
        return (NAMES[name] ?: name) to service?.message
    }

    private companion object {
        val NAMES = mapOf("CodeExpiredException" to "ExpiredCodeException", "FailedAttemptsLimitExceededException" to "TooManyFailedAttemptsException")
    }
}
