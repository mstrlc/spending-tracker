package dev.spendingtracker.shared.api

import kotlinx.serialization.Serializable

@Serializable
data class SignupRequest(val email: String, val password: String, val displayName: String)

@Serializable
data class LoginRequest(val email: String, val password: String)

/** Response of `POST /auth/token`: a bearer token for mobile clients, which set no cookie. */
@Serializable
data class TokenResponse(val token: String, val me: Me)

/** `GET /auth/app-login`: the web page where a mobile app sends the user to log in. */
@Serializable
data class AppLoginPage(val url: String)

/** The user's OK on that page, for the app that opened it with this PKCE challenge (S256). */
@Serializable
data class AppLoginRequest(val codeChallenge: String)

/** What the page sends back to the app: works once, within a minute. */
@Serializable
data class AppLoginCode(val code: String)

/** The app's exchange of the code for a [TokenResponse]. */
@Serializable
data class AppTokenRequest(val code: String, val codeVerifier: String)

@Serializable
data class Me(val id: String, val email: String, val displayName: String)

/** Body for changing your own password: the current one proves it's you. */
@Serializable
data class ChangePasswordRequest(val currentPassword: String, val newPassword: String)

/** Body for a household owner setting a member's password. */
@Serializable
data class SetPasswordRequest(val newPassword: String)
