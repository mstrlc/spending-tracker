package dev.spendingtracker.shared.api

import kotlinx.serialization.Serializable

/**
 * An OAuth authorization request as the consent page passes it on (`GET`/`POST /oauth/authorize`): the query
 * parameters the client sent the browser to `/oauth/authorize` with.
 */
@Serializable
data class OAuthAuthorizeRequest(
    val clientId: String,
    val redirectUri: String,
    val responseType: String,
    val codeChallenge: String,
    val codeChallengeMethod: String,
    val state: String? = null,
    val scope: String? = null,
    val resource: String? = null,
)

/** What the consent page shows about a valid request: who asks, and where the browser goes back to. */
@Serializable
data class OAuthConsent(
    val clientName: String,
    /** The redirect URI's host and port, e.g. `localhost:53682`. */
    val redirectTo: String,
    /** True when this user already approved this client before. */
    val approvedBefore: Boolean,
    /** The app also asks to start bank syncs (scope `sync`), which the user allows or not separately. */
    val asksToSync: Boolean,
)

/** The user's answer on the consent page. [allowSync] only counts when the app asked for it. */
@Serializable
data class OAuthDecision(val request: OAuthAuthorizeRequest, val approve: Boolean, val allowSync: Boolean = false)

/** Where the consent page sends the browser next: back to the client with a code, or with `error=access_denied`. */
@Serializable
data class OAuthRedirect(val redirectUrl: String)

/** An app you let read your data over OAuth (Account → Connected apps). */
@Serializable
data class ConnectedApp(
    val id: String,
    val clientName: String,
    val createdAt: String,
    val lastUsedAt: String?,
    /** It may start bank syncs, besides reading. */
    val canSync: Boolean,
)
