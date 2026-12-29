package dev.spendingtracker.server.auth

import dev.spendingtracker.shared.api.ApiError
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.http.auth.parseAuthorizationHeader
import io.ktor.http.parsing.ParseException
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.principal
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import kotlin.time.Clock
import kotlin.uuid.Uuid

const val SESSION_AUTH = "session"
private const val COOKIE_NAME = "sid"
private const val CHALLENGE_KEY = "SessionAuth"

/** [readOnly] for an OAuth app's token: it may only make GET requests, and start a bank sync if the user allowed that. */
data class UserPrincipal(val userId: Uuid, val readOnly: Boolean = false)

val ApplicationCall.userId: Uuid
    get() = principal<UserPrincipal>()?.userId ?: error("Route is not inside authenticate(SESSION_AUTH)")

fun AuthenticationConfig.sessionCookie(secureCookies: Boolean) {
    provider(SESSION_AUTH) {
        authenticate { context ->
            // Mobile clients send the session as a bearer token; browsers use the cookie.
            val bearer = context.call.bearerToken()
            val token = bearer ?: context.call.request.cookies[COOKIE_NAME]
            val session = token?.let { SessionStore.find(it) }
            // An OAuth app's token (from /api/oauth/token) reads, and at most starts a bank sync.
            val app = if (session == null && bearer != null) OAuthTokenStore.findAccess(bearer) else null
            when {
                session != null -> {
                    // Keep the cookie's lifetime in step with a renewed session; a bearer token
                    // is held by the client, so renewing must not set a cookie for it.
                    if (bearer == null) {
                        context.call.setSessionCookie(token, secureCookies, (session.expiresAt - Clock.System.now()).inWholeSeconds)
                    }
                    context.principal(UserPrincipal(session.userId))
                }
                app != null -> {
                    val refusal = context.call.refusalFor(app)
                    if (refusal == null) {
                        context.principal(UserPrincipal(app.userId, readOnly = true))
                    } else {
                        context.challenge(CHALLENGE_KEY, AuthenticationFailedCause.Error(refusal.code)) { challenge, call ->
                            call.respond(HttpStatusCode.Forbidden, refusal)
                            challenge.complete()
                        }
                    }
                }
                else -> context.challenge(CHALLENGE_KEY, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                    call.respond(HttpStatusCode.Unauthorized, ApiError("unauthorized", "Log in to continue."))
                    challenge.complete()
                }
            }
        }
    }
}

private val READ_METHODS = setOf(HttpMethod.Get, HttpMethod.Head)

private const val UUID_PATTERN = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"

/** The only thing an app can be allowed to do besides reading: `POST …/bank-feeds/{feedId}/sync`, one feed at a time. */
private val SYNC_PATH = Regex("/api/households/$UUID_PATTERN/bank-feeds/$UUID_PATTERN/sync")

/** Why an OAuth app may not make this request, or null when it may. Matched against the whole path, so anything new stays refused. */
private fun ApplicationCall.refusalFor(app: AppAccess): ApiError? = when {
    request.httpMethod in READ_METHODS -> null
    request.httpMethod != HttpMethod.Post || !SYNC_PATH.matches(request.path()) ->
        ApiError("read_only_token", "This app's access is read-only.")
    app.canSync -> null
    else -> ApiError("sync_not_allowed", "This app may not start bank syncs. Connect it again and allow them on the consent page.")
}

const val MCP_AUTH = "mcp"

/**
 * `/api/mcp` takes OAuth access tokens only. Without one it answers 401 with the RFC 9728 pointer to the
 * resource metadata, which is how an MCP client discovers where to log in.
 */
fun AuthenticationConfig.mcpBearer(resourceMetadataUrl: String) {
    provider(MCP_AUTH) {
        authenticate { context ->
            val bearer = context.call.bearerToken()
            val userId = bearer?.let { OAuthTokenStore.findAccess(it) }?.userId
            if (userId != null) {
                context.principal(UserPrincipal(userId, readOnly = true))
            } else {
                context.challenge("McpBearer", AuthenticationFailedCause.NoCredentials) { challenge, call ->
                    val error = if (bearer != null) ", error=\"invalid_token\"" else ""
                    call.response.header(HttpHeaders.WWWAuthenticate, "Bearer resource_metadata=\"$resourceMetadataUrl\"$error")
                    call.respond(HttpStatusCode.Unauthorized, ApiError("unauthorized", "Connect this app to your account first."))
                    challenge.complete()
                }
            }
        }
    }
}

/** The `Authorization: Bearer <token>` header's token, or null when absent or malformed. The scheme name is case-insensitive per RFC 9110. */
fun ApplicationCall.bearerToken(): String? {
    val raw = request.headers["Authorization"] ?: return null
    // A malformed header must not become a 500; it just carries no credentials.
    val header = try {
        parseAuthorizationHeader(raw)
    } catch (e: ParseException) {
        return null
    } ?: return null
    if (!header.authScheme.equals("Bearer", ignoreCase = true)) return null
    return (header as? HttpAuthHeader.Single)?.blob?.ifBlank { null }
}

/** The session cookie's token, or null when the call carries no cookie. */
fun ApplicationCall.cookieToken(): String? = request.cookies[COOKIE_NAME]

/** The session token of this call, from the bearer header first, else the cookie. */
fun ApplicationCall.sessionToken(): String? = bearerToken() ?: cookieToken()

fun ApplicationCall.setSessionCookie(token: String, secure: Boolean, maxAgeSeconds: Long = SessionStore.LIFETIME.inWholeSeconds) {
    response.cookies.append(
        Cookie(
            name = COOKIE_NAME,
            value = token,
            maxAge = maxAgeSeconds.toInt(),
            path = "/",
            httpOnly = true,
            secure = secure,
            // Lax: the cookie isn't sent on cross-site POSTs, which blocks CSRF on mutating endpoints.
            extensions = mapOf("SameSite" to "Lax"),
        ),
    )
}

fun ApplicationCall.clearSessionCookie(secure: Boolean) = setSessionCookie("", secure, maxAgeSeconds = 0)
