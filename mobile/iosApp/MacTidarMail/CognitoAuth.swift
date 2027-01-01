import Amplify
// MailUI has an AuthError too; naming this one makes it the one meant below.
import enum Amplify.AuthError
import AWSCognitoAuthPlugin
import AWSPluginsCore
import Foundation
import MailUI

/// Sign-in through Amazon's own library. It uses SRP, so signing in never sends the password.
/// The operations and results are described in core's Auth.kt.
final class CognitoAuth: NativeAuth {
    init() {
        let auth = AuthCategoryConfiguration(plugins: [
            "awsCognitoAuthPlugin": [
                "CognitoUserPool": ["Default": [
                    "PoolId": .string(Service.shared.USER_POOL), "AppClientId": .string(Service.shared.CLIENT), "Region": .string(Service.shared.REGION),
                ]],
                "Auth": ["Default": ["authenticationFlowType": "USER_SRP_AUTH"]],
            ],
        ])
        do {
            try Amplify.add(plugin: AWSCognitoAuthPlugin())
            try Amplify.configure(AmplifyConfiguration(auth: auth))
        } catch {
            assertionFailure("Sign-in isn’t set up: \(error)")
        }
    }

    func call(operation: String, arguments: [String: String], done: @escaping (String?, String?, String?) -> Void) {
        Task {
            do {
                let result = try await run(operation, arguments)
                await MainActor.run { done(result, nil, nil) }
            } catch {
                let (code, message) = Self.describe(error)
                await MainActor.run { done(nil, code, message) }
            }
        }
    }

    private func run(_ operation: String, _ a: [String: String]) async throws -> String {
        func arg(_ name: String) -> String { a[name] ?? "" }
        switch operation {
        case "signIn":
            return Self.step(try await Amplify.Auth.signIn(username: arg("username"), password: arg("password")).nextStep)
        case "confirmSignIn":
            return Self.step(try await Amplify.Auth.confirmSignIn(challengeResponse: arg("answer")).nextStep)
        case "signUp":
            let attributes = a.filter { !["username", "password"].contains($0.key) }.map { AuthUserAttribute(Self.attribute($0.key), value: $0.value) }
            _ = try await Amplify.Auth.signUp(username: arg("username"), password: arg("password"), options: .init(userAttributes: attributes))
        case "confirmSignUp":
            _ = try await Amplify.Auth.confirmSignUp(for: arg("username"), confirmationCode: arg("code"))
        case "resendCode":
            _ = try await Amplify.Auth.resendSignUpCode(for: arg("username"))
        case "startReset":
            _ = try await Amplify.Auth.resetPassword(for: arg("username"))
        case "finishReset":
            try await Amplify.Auth.confirmResetPassword(for: arg("username"), with: arg("password"), confirmationCode: arg("code"))
        case "changePassword":
            try await Amplify.Auth.update(oldPassword: arg("current"), to: arg("new"))
        case "current":
            guard try await Amplify.Auth.fetchAuthSession().isSignedIn else { return "" }
            return try await Amplify.Auth.getCurrentUser().username
        case "token":
            guard let session = try await Amplify.Auth.fetchAuthSession() as? AuthCognitoTokensProvider else { throw Failure(code: "SignedOut") }
            return try session.getCognitoTokens().get().accessToken
        case "signOut":
            _ = await Amplify.Auth.signOut(options: .init(globalSignOut: arg("global") == "true"))
        default:
            throw Failure(code: "Unknown")
        }
        return ""
    }

    private struct Failure: Error { let code: String }

    private static func step(_ next: AuthSignInStep) -> String {
        switch next {
        case .done: return "Done"
        case .confirmSignInWithNewPassword: return "NewPassword"
        case .confirmSignInWithTOTPCode: return "Totp"
        case .confirmSignUp: return "ConfirmSignUp"
        case .resetPassword: return "ResetPassword"
        default: return "Unsupported"
        }
    }

    private static func attribute(_ name: String) -> AuthUserAttributeKey {
        switch name {
        case "email": return .email
        case "given_name": return .givenName
        case "family_name": return .familyName
        case "middle_name": return .middleName
        case "birthdate": return .birthDate
        case "phone_number": return .phoneNumber
        case "gender": return .gender
        default: return .unknown(name)
        }
    }

    private static func describe(_ error: Error) -> (String, String?) {
        if let failure = error as? Failure { return (failure.code, nil) }
        guard let auth = error as? AuthError else { return ("Unknown", nil) }
        switch auth {
        case .notAuthorized: return ("NotAuthorizedException", nil)
        case .signedOut, .sessionExpired: return ("SignedOut", nil)
        default: break
        }
        switch auth.underlyingError as? AWSCognitoAuthError {
        case .userNotFound: return ("UserNotFoundException", nil)
        case .usernameExists: return ("UsernameExistsException", nil)
        case .codeMismatch: return ("CodeMismatchException", nil)
        case .codeExpired: return ("ExpiredCodeException", nil)
        case .invalidPassword: return ("InvalidPasswordException", nil)
        case .limitExceeded, .requestLimitExceeded: return ("LimitExceededException", nil)
        case .failedAttemptsLimitExceeded: return ("TooManyFailedAttemptsException", nil)
        case .lambda: return ("UserLambdaValidationException", auth.errorDescription)
        case .network: return ("Network", nil)
        default: return ("Unknown", nil)
        }
    }
}
