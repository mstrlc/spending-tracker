package dev.spendingtracker.server.auth

import dev.spendingtracker.server.common.ApiException
import dev.spendingtracker.server.common.badRequest
import dev.spendingtracker.server.common.notFound
import dev.spendingtracker.server.db.OAuthClients
import dev.spendingtracker.server.db.OAuthCodes
import dev.spendingtracker.server.db.OAuthGrants
import dev.spendingtracker.server.db.OAuthTokens
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.ConnectedApp
import dev.spendingtracker.shared.api.OAuthAuthorizeRequest
import dev.spendingtracker.shared.api.OAuthConsent
import dev.spendingtracker.shared.api.OAuthDecision
import dev.spendingtracker.shared.api.OAuthRedirect
import io.github.smiley4.ktoropenapi.delete
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.ktor.server.routing.get as rawGet
import io.ktor.server.routing.post as rawPost
import io.ktor.http.ContentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.core.innerJoin
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.jdbc.Query
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/**
 * The OAuth 2.1 authorization server for the remote MCP endpoint, as the MCP authorization spec asks: metadata
 * (RFC 8414, RFC 9728), dynamic client registration (RFC 7591, public clients only), the authorization code flow
 * with PKCE (S256 only) behind the web app's consent page, refresh token rotation, and revocation (RFC 7009).
 *
 * Tokens it issues are read-only: [sessionCookie] accepts them for GET requests only. The one exception is an
 * approval that also allows [SYNC_SCOPE], whose tokens may start a bank feed's sync too.
 * Clients may only send the browser back to this machine (a loopback redirect URI, RFC 8252), so an approval can
 * only ever hand a code to an app running on the computer the user approved it from.
 */
class OAuthServer(
    /** Where the web app is served, without a trailing slash: the issuer, and the base of every endpoint URL. */
    val issuer: String,
) {
    val resource = "$issuer/api/mcp"
    val resourceMetadataUrl = "$issuer/.well-known/oauth-protected-resource/api/mcp"

    companion object {
        const val READ_SCOPE = "read"
        /** Starting a bank feed's sync. Reading comes with every approval, so it's never granted alone. */
        const val SYNC_SCOPE = "sync"

        private fun scopeOf(canSync: Boolean) = if (canSync) "$READ_SCOPE $SYNC_SCOPE" else READ_SCOPE

        private fun scopes(request: OAuthAuthorizeRequest) = request.scope.orEmpty().split(' ').filter { it.isNotBlank() }
        val CODE_LIFETIME = 5.minutes
        val ACCESS_LIFETIME = 1.hours
        val REFRESH_LIFETIME = 30.days
        /** Registrations nobody approved within a day are dropped on the next registration. */
        val UNUSED_CLIENT_LIFETIME = 1.days
        const val MAX_CLIENTS = 200
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1")

        /** Why [uri] can't be a redirect URI, or null when it can: http(s) to this machine only, no fragment. */
        fun redirectUriProblem(uri: String): String? {
            val parsed = runCatching { URI(uri) }.getOrNull()
            return when {
                parsed == null || parsed.scheme == null || parsed.host == null -> "isn't an absolute URL"
                parsed.scheme.lowercase() !in setOf("http", "https") -> "must be http or https"
                parsed.host.lowercase() !in LOOPBACK_HOSTS -> "must point at this computer (localhost, 127.0.0.1 or [::1])"
                parsed.rawFragment != null -> "can't have a fragment"
                parsed.rawUserInfo != null -> "can't have credentials"
                else -> null
            }
        }

        /** Whether [requested] is one of [registered]; a loopback URI may use any port (RFC 8252 §7.3). */
        fun redirectUriMatches(registered: List<String>, requested: String): Boolean {
            val req = runCatching { URI(requested) }.getOrNull() ?: return false
            if (redirectUriProblem(requested) != null) return false
            return registered.any { r ->
                val reg = runCatching { URI(r) }.getOrNull() ?: return@any false
                reg.scheme.equals(req.scheme, ignoreCase = true) &&
                    reg.host.equals(req.host, ignoreCase = true) &&
                    reg.rawPath.orEmpty() == req.rawPath.orEmpty() &&
                    reg.rawQuery == req.rawQuery
            }
        }

        fun s256(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        internal val PKCE = Regex("^[A-Za-z0-9._~-]{43,128}$")
    }

    // --- Metadata ---

    fun authorizationServerMetadata(): JsonObject = buildJsonObject {
        put("issuer", issuer)
        // The consent page is the web app's; it calls /api/oauth/authorize itself.
        put("authorization_endpoint", "$issuer/oauth/authorize")
        put("token_endpoint", "$issuer/api/oauth/token")
        put("registration_endpoint", "$issuer/api/oauth/register")
        put("revocation_endpoint", "$issuer/api/oauth/revoke")
        put("response_types_supported", strings("code"))
        put("grant_types_supported", strings("authorization_code", "refresh_token"))
        put("code_challenge_methods_supported", strings("S256"))
        put("token_endpoint_auth_methods_supported", strings("none"))
        put("revocation_endpoint_auth_methods_supported", strings("none"))
        put("scopes_supported", strings(READ_SCOPE, SYNC_SCOPE))
        put("authorization_response_iss_parameter_supported", true)
    }

    fun protectedResourceMetadata(): JsonObject = buildJsonObject {
        put("resource", resource)
        put("authorization_servers", strings(issuer))
        put("scopes_supported", strings(READ_SCOPE, SYNC_SCOPE))
        put("bearer_methods_supported", strings("header"))
        put("resource_name", "Spending Tracker")
    }

    private fun strings(vararg values: String) = JsonArray(values.map(::JsonPrimitive))

    // --- Registration ---

    data class Client(val id: String, val name: String, val redirectUris: List<String>)

    /** RFC 7591 registration; the answer, or an RFC 7591 error. */
    suspend fun register(body: JsonObject): Pair<HttpStatusCode, JsonObject> {
        fun error(code: String, description: String) =
            HttpStatusCode.BadRequest to buildJsonObject { put("error", code); put("error_description", description) }

        val uris = runCatching { body["redirect_uris"]?.jsonArray?.map { it.jsonPrimitive.content } }.getOrNull()
        if (uris.isNullOrEmpty() || uris.size > 10) return error("invalid_redirect_uri", "Give 1 to 10 redirect_uris")
        uris.firstNotNullOfOrNull { uri -> redirectUriProblem(uri)?.let { "$uri $it" } }
            ?.let { return error("invalid_redirect_uri", it) }
        val authMethod = (body["token_endpoint_auth_method"] as? JsonPrimitive)?.contentOrNull ?: "none"
        if (authMethod != "none") {
            return error("invalid_client_metadata", "Only public clients (token_endpoint_auth_method none) are supported")
        }
        val grantTypes = runCatching { body["grant_types"]?.jsonArray?.map { it.jsonPrimitive.content } }.getOrNull()
            ?: listOf("authorization_code")
        if (grantTypes.any { it !in setOf("authorization_code", "refresh_token") }) {
            return error("invalid_client_metadata", "Only the authorization_code and refresh_token grants are supported")
        }
        val name = ((body["client_name"] as? JsonPrimitive)?.contentOrNull ?: "").trim().take(100).ifEmpty { "Unnamed app" }

        val now = Clock.System.now()
        val id = Tokens.generate().first
        val created = dbQuery {
            // Registration is open (that's how MCP clients start), so registrations nobody approved don't pile up.
            OAuthClients.deleteWhere {
                (OAuthClients.createdAt less (now - UNUSED_CLIENT_LIFETIME)) and
                    notExists(OAuthGrants.selectAll().where { OAuthGrants.clientId eq OAuthClients.id })
            }
            if (OAuthClients.selectAll().count() >= MAX_CLIENTS) return@dbQuery false
            OAuthClients.insert {
                it[OAuthClients.id] = id
                it[OAuthClients.name] = name
                it[redirectUris] = uris
            }
            true
        }
        if (!created) return HttpStatusCode.ServiceUnavailable to buildJsonObject {
            put("error", "temporarily_unavailable")
            put("error_description", "Too many registered apps; remove some under Connected apps")
        }
        return HttpStatusCode.Created to buildJsonObject {
            put("client_id", id)
            put("client_id_issued_at", now.epochSeconds)
            put("client_name", name)
            put("redirect_uris", strings(*uris.toTypedArray()))
            put("grant_types", strings("authorization_code", "refresh_token"))
            put("response_types", strings("code"))
            put("token_endpoint_auth_method", "none")
            put("scope", scopeOf(canSync = true))
        }
    }

    private suspend fun client(id: String): Client? = dbQuery {
        OAuthClients.selectAll().where { OAuthClients.id eq id }.singleOrNull()?.let {
            Client(it[OAuthClients.id], it[OAuthClients.name], it[OAuthClients.redirectUris])
        }
    }

    // --- Authorization (the consent page) ---

    /**
     * Checks [request] for the consent page. Every problem is reported to the user rather than sent back to the
     * redirect URI: a page that redirects on bad input would be an open redirector.
     */
    suspend fun validate(request: OAuthAuthorizeRequest): Client {
        val client = client(request.clientId)
            ?: throw badRequest("unknown_client", "This app isn't registered here. Ask it to connect again.")
        if (!redirectUriMatches(client.redirectUris, request.redirectUri)) {
            throw badRequest("invalid_redirect_uri", "This app asked to go back somewhere it didn't register.")
        }
        if (request.responseType != "code") throw badRequest("unsupported_response_type", "Only response_type=code is supported.")
        if (request.codeChallengeMethod != "S256" || !PKCE.matches(request.codeChallenge)) {
            throw badRequest("invalid_request", "The app must use PKCE with S256.")
        }
        val requested = request.resource
        if (requested != null && requested.trimEnd('/') != resource) {
            throw badRequest("invalid_target", "This app asked for a resource this server doesn't have.")
        }
        if (scopes(request).any { it != READ_SCOPE && it != SYNC_SCOPE }) {
            throw badRequest("invalid_scope", "Only reading (scope \"read\") and bank syncs (scope \"sync\") are offered.")
        }
        return client
    }

    suspend fun consent(userId: Uuid, request: OAuthAuthorizeRequest): OAuthConsent {
        val client = validate(request)
        val uri = URI(request.redirectUri)
        val approvedBefore = dbQuery {
            OAuthGrants.selectAll().where { (OAuthGrants.userId eq userId) and (OAuthGrants.clientId eq client.id) }.any()
        }
        return OAuthConsent(
            clientName = client.name,
            redirectTo = if (uri.port == -1) uri.host else "${uri.host}:${uri.port}",
            approvedBefore = approvedBefore,
            asksToSync = SYNC_SCOPE in scopes(request),
        )
    }

    /** The user's answer: a code for the client, or `access_denied`, as the URL to send the browser to. */
    suspend fun decide(userId: Uuid, decision: OAuthDecision): OAuthRedirect {
        val request = decision.request
        val client = validate(request)
        val url = URLBuilder(request.redirectUri)
        if (!decision.approve) {
            url.parameters.append("error", "access_denied")
        } else {
            val (code, hash) = Tokens.generate()
            dbQuery {
                val grantId = Uuid.random()
                OAuthGrants.insert {
                    it[id] = grantId
                    it[OAuthGrants.userId] = userId
                    it[clientId] = client.id
                    it[canSync] = decision.allowSync && SYNC_SCOPE in scopes(request)
                }
                OAuthCodes.insert {
                    it[codeHash] = hash
                    it[OAuthCodes.grantId] = grantId
                    it[redirectUri] = request.redirectUri
                    it[codeChallenge] = request.codeChallenge
                    it[expiresAt] = Clock.System.now() + CODE_LIFETIME
                }
            }
            url.parameters.append("code", code)
        }
        request.state?.let { url.parameters.append("state", it) }
        url.parameters.append("iss", issuer)
        return OAuthRedirect(url.buildString())
    }

    // --- Tokens ---

    class TokenError(val status: HttpStatusCode, val error: String, val description: String) : Exception(description)

    private fun invalidGrant(description: String) = TokenError(HttpStatusCode.BadRequest, "invalid_grant", description)

    /** The token endpoint (`application/x-www-form-urlencoded`), answering with RFC 6749 JSON. */
    suspend fun token(form: Parameters): JsonObject {
        val clientId = form["client_id"] ?: throw TokenError(HttpStatusCode.Unauthorized, "invalid_client", "client_id is required")
        client(clientId) ?: throw TokenError(HttpStatusCode.Unauthorized, "invalid_client", "Unknown client")
        form["resource"]?.let {
            if (it.trimEnd('/') != resource) throw TokenError(HttpStatusCode.BadRequest, "invalid_target", "Unknown resource")
        }
        val grantId = when (form["grant_type"]) {
            "authorization_code" -> exchangeCode(clientId, form)
            "refresh_token" -> useRefreshToken(clientId, form)
            else -> throw TokenError(HttpStatusCode.BadRequest, "unsupported_grant_type", "Use authorization_code or refresh_token")
        }
        return issueTokens(grantId)
    }

    private suspend fun exchangeCode(clientId: String, form: Parameters): Uuid {
        val hash = form["code"]?.let { Tokens.hash(it) } ?: throw invalidGrant("code is required")
        val verifier = form["code_verifier"]?.takeIf { PKCE.matches(it) } ?: throw invalidGrant("code_verifier is required")
        val redirectUri = form["redirect_uri"] ?: throw invalidGrant("redirect_uri is required")
        val now = Clock.System.now()
        // Single use: the code is gone once looked at, whatever the outcome, so the checks run after the delete
        // has committed (throwing inside the transaction would roll it back).
        val row = dbQuery {
            val row = (OAuthCodes innerJoin OAuthGrants).selectAll()
                .where { OAuthCodes.codeHash eq hash }
                .forUpdate()
                .singleOrNull()
            OAuthCodes.deleteWhere { (codeHash eq hash) or (expiresAt lessEq now) }
            row
        }
        if (row == null || row[OAuthCodes.expiresAt] <= now) throw invalidGrant("The code is unknown, used or expired")
        if (row[OAuthGrants.clientId] != clientId) throw invalidGrant("The code was issued to another client")
        if (row[OAuthCodes.redirectUri] != redirectUri) throw invalidGrant("redirect_uri doesn't match")
        if (s256(verifier) != row[OAuthCodes.codeChallenge]) throw invalidGrant("code_verifier doesn't match")
        return row[OAuthGrants.id]
    }

    private suspend fun useRefreshToken(clientId: String, form: Parameters): Uuid {
        val hash = form["refresh_token"]?.let { Tokens.hash(it) } ?: throw invalidGrant("refresh_token is required")
        val now = Clock.System.now()
        return dbQuery {
            val row = (OAuthTokens innerJoin OAuthGrants).selectAll()
                .where { (OAuthTokens.tokenHash eq hash) and (OAuthTokens.kind eq "refresh") }
                .forUpdate()
                .singleOrNull()
            if (row == null || row[OAuthTokens.expiresAt] <= now) throw invalidGrant("The refresh token is unknown or expired")
            if (row[OAuthGrants.clientId] != clientId) throw invalidGrant("The refresh token was issued to another client")
            // Rotation: the old refresh token is spent.
            OAuthTokens.deleteWhere { tokenHash eq hash }
            row[OAuthGrants.id]
        }
    }

    private suspend fun issueTokens(grantId: Uuid): JsonObject {
        val (access, accessHash) = Tokens.generate()
        val (refresh, refreshHash) = Tokens.generate()
        val now = Clock.System.now()
        val canSync = dbQuery {
            OAuthTokens.deleteWhere { (OAuthTokens.grantId eq grantId) and (expiresAt lessEq now) }
            OAuthTokens.insert {
                it[tokenHash] = accessHash
                it[OAuthTokens.grantId] = grantId
                it[kind] = "access"
                it[expiresAt] = now + ACCESS_LIFETIME
            }
            OAuthTokens.insert {
                it[tokenHash] = refreshHash
                it[OAuthTokens.grantId] = grantId
                it[kind] = "refresh"
                it[expiresAt] = now + REFRESH_LIFETIME
            }
            OAuthGrants.update({ OAuthGrants.id eq grantId }) { it[lastUsedAt] = now }
            OAuthGrants.select(OAuthGrants.canSync).where { OAuthGrants.id eq grantId }.single()[OAuthGrants.canSync]
        }
        return buildJsonObject {
            put("access_token", access)
            put("token_type", "Bearer")
            put("expires_in", ACCESS_LIFETIME.inWholeSeconds)
            put("refresh_token", refresh)
            put("scope", scopeOf(canSync))
        }
    }

    /** RFC 7009: ends the token; unknown tokens are not an error. A refresh token takes its grant's access tokens along. */
    suspend fun revoke(token: String?) {
        val hash = token?.let { Tokens.hash(it) } ?: return
        dbQuery {
            val row = OAuthTokens.selectAll().where { OAuthTokens.tokenHash eq hash }.singleOrNull() ?: return@dbQuery
            if (row[OAuthTokens.kind] == "refresh") {
                OAuthGrants.deleteWhere { id eq row[OAuthTokens.grantId] }
            } else {
                OAuthTokens.deleteWhere { tokenHash eq hash }
            }
        }
    }

    // --- Connected apps ---

    suspend fun connectedApps(userId: Uuid): List<ConnectedApp> = dbQuery {
        (OAuthGrants innerJoin OAuthClients).selectAll()
            .where { OAuthGrants.userId eq userId }
            .orderBy(OAuthGrants.createdAt, SortOrder.DESC)
            .map {
                ConnectedApp(
                    id = it[OAuthGrants.id].toString(),
                    clientName = it[OAuthClients.name],
                    createdAt = it[OAuthGrants.createdAt].toString(),
                    lastUsedAt = it[OAuthGrants.lastUsedAt]?.toString(),
                    canSync = it[OAuthGrants.canSync],
                )
            }
    }

    suspend fun disconnect(userId: Uuid, grantId: Uuid) {
        val deleted = dbQuery { OAuthGrants.deleteWhere { (id eq grantId) and (OAuthGrants.userId eq userId) } }
        if (deleted == 0) throw notFound("Connected app")
    }
}

/** Who an OAuth access token acts for, and whether it may start bank syncs besides reading. */
data class AppAccess(val userId: Uuid, val canSync: Boolean)

object OAuthTokenStore {
    /** What [token] gives access to, or null when it isn't a live access token. */
    suspend fun findAccess(token: String): AppAccess? {
        val hash = Tokens.hash(token) ?: return null
        val now = Clock.System.now()
        return dbQuery {
            (OAuthTokens innerJoin OAuthGrants).select(OAuthGrants.userId, OAuthGrants.canSync)
                .where { (OAuthTokens.tokenHash eq hash) and (OAuthTokens.kind eq "access") and (OAuthTokens.expiresAt greater now) }
                .singleOrNull()
                ?.let { AppAccess(it[OAuthGrants.userId], it[OAuthGrants.canSync]) }
        }
    }

    /** Ends every app connection of [userId] (when their password changes). */
    suspend fun revokeAllFor(userId: Uuid) {
        dbQuery { OAuthGrants.deleteWhere { OAuthGrants.userId eq userId } }
    }
}

/** Only a browser session may approve apps or manage them, not an app's own token. */
private fun ApplicationCall.requireFullSession(): Uuid {
    val principal = principal<UserPrincipal>() ?: error("Route is not inside authenticate(SESSION_AUTH)")
    if (principal.readOnly) throw ApiException(HttpStatusCode.Forbidden, "read_only_token", "Log in to the web app to do this.")
    return principal.userId
}

private fun ApplicationCall.authorizeRequest() = request.queryParameters.let { q ->
    OAuthAuthorizeRequest(
        clientId = q["client_id"] ?: throw badRequest("invalid_request", "client_id is missing"),
        redirectUri = q["redirect_uri"] ?: throw badRequest("invalid_request", "redirect_uri is missing"),
        responseType = q["response_type"] ?: throw badRequest("invalid_request", "response_type is missing"),
        codeChallenge = q["code_challenge"] ?: throw badRequest("invalid_request", "code_challenge is missing"),
        codeChallengeMethod = q["code_challenge_method"] ?: throw badRequest("invalid_request", "code_challenge_method is missing"),
        state = q["state"],
        scope = q["scope"],
        resource = q["resource"],
    )
}

private suspend fun ApplicationCall.respondOAuthJson(status: HttpStatusCode, body: JsonObject) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(body.toString(), ContentType.Application.Json, status)
}

/** `/.well-known/…` metadata, served at the site's root (the web app's proxy sends these paths to the API). */
fun Route.oauthMetadataRoutes(oauth: OAuthServer) {
    route("/.well-known") {
        rawGet("/oauth-authorization-server") {
            call.respondOAuthJson(HttpStatusCode.OK, oauth.authorizationServerMetadata())
        }
        // RFC 9728: the resource's path is appended; the bare form is there for clients that try it first.
        rawGet("/oauth-protected-resource/api/mcp") {
            call.respondOAuthJson(HttpStatusCode.OK, oauth.protectedResourceMetadata())
        }
        rawGet("/oauth-protected-resource") {
            call.respondOAuthJson(HttpStatusCode.OK, oauth.protectedResourceMetadata())
        }
    }
}

/** `/api/oauth/…`: the RFC endpoints clients call, and the consent page's and Connected apps' own. */
fun Route.oauthRoutes(oauth: OAuthServer) = route("/oauth") {
    rateLimit(AUTH_RATE_LIMIT) {
        rawPost("/register") {
            val body = runCatching { call.receive<JsonObject>() }.getOrNull()
            if (body == null) {
                call.respondOAuthJson(HttpStatusCode.BadRequest, buildJsonObject {
                    put("error", "invalid_client_metadata"); put("error_description", "Send the client metadata as JSON")
                })
                return@rawPost
            }
            val (status, answer) = oauth.register(body)
            call.respondOAuthJson(status, answer)
        }
        rawPost("/token") {
            try {
                call.respondOAuthJson(HttpStatusCode.OK, oauth.token(call.receiveParameters()))
            } catch (e: OAuthServer.TokenError) {
                if (e.status == HttpStatusCode.Unauthorized) call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
                call.respondOAuthJson(e.status, buildJsonObject { put("error", e.error); put("error_description", e.description) })
            }
        }
        rawPost("/revoke") {
            oauth.revoke(call.receiveParameters()["token"])
            call.respond(HttpStatusCode.OK, "")
        }
    }

    authenticate(SESSION_AUTH) {
        get("/authorize", {
            operationId = "getOAuthConsent"
            description = "Checks an OAuth authorization request for the consent page and says who is asking."
            request {
                queryParameter<String>("client_id") { required = true }
                queryParameter<String>("redirect_uri") { required = true }
                queryParameter<String>("response_type") { required = true }
                queryParameter<String>("code_challenge") { required = true }
                queryParameter<String>("code_challenge_method") { required = true }
                queryParameter<String>("state")
                queryParameter<String>("scope")
                queryParameter<String>("resource")
            }
            response {
                code(HttpStatusCode.OK) { body<OAuthConsent>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
            }
        }) {
            val userId = call.requireFullSession()
            call.respond(oauth.consent(userId, call.authorizeRequest()))
        }

        post("/authorize", {
            operationId = "decideOAuth"
            description = "Approves or denies an app's request for access; answers where to send the browser."
            request { body<OAuthDecision>() }
            response {
                code(HttpStatusCode.OK) { body<OAuthRedirect>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
            }
        }) {
            val userId = call.requireFullSession()
            call.respond(oauth.decide(userId, call.receive<OAuthDecision>()))
        }

        get("/grants", {
            operationId = "listConnectedApps"
            response { code(HttpStatusCode.OK) { body<List<ConnectedApp>>() } }
        }) {
            call.respond(oauth.connectedApps(call.requireFullSession()))
        }

        delete("/grants/{grantId}", {
            operationId = "disconnectApp"
            request { pathParameter<String>("grantId") }
            response {
                code(HttpStatusCode.NoContent) {}
                code(HttpStatusCode.NotFound) { body<ApiError>() }
            }
        }) {
            val userId = call.requireFullSession()
            val grantId = call.parameters["grantId"]?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                ?: throw notFound("Connected app")
            oauth.disconnect(userId, grantId)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
