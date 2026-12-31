package dev.spendingtracker.server

import dev.spendingtracker.server.auth.OAuthServer
import dev.spendingtracker.server.bank.LinkState
import dev.spendingtracker.shared.api.AppLoginRequest
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountInput
import dev.spendingtracker.shared.api.AccountKind
import dev.spendingtracker.shared.api.BankConnectionStarted
import dev.spendingtracker.shared.api.BankFeed
import dev.spendingtracker.shared.api.ChangePasswordRequest
import dev.spendingtracker.shared.api.ConnectedApp
import dev.spendingtracker.shared.api.CreateConnectionFeeds
import dev.spendingtracker.shared.api.CreateHouseholdRequest
import dev.spendingtracker.shared.api.FeedFromAccount
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.OAuthAuthorizeRequest
import dev.spendingtracker.shared.api.OAuthConsent
import dev.spendingtracker.shared.api.OAuthDecision
import dev.spendingtracker.shared.api.OAuthRedirect
import dev.spendingtracker.shared.api.StartBankConnection
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OAuthTest {
    private val issuer = "https://spend.example.com"
    private val redirect = "http://localhost:33418/callback"
    private val verifier = "a".repeat(20) + "-verifier-" + "b".repeat(20)

    @Test
    fun publishesMetadata() = apiTest {
        val client = newClient()
        val asMeta = client.get("/.well-known/oauth-authorization-server").body<JsonObject>()
        assertEquals(issuer, asMeta.string("issuer"))
        assertEquals("$issuer/oauth/authorize", asMeta.string("authorization_endpoint"))
        assertEquals("$issuer/api/oauth/token", asMeta.string("token_endpoint"))
        assertEquals("$issuer/api/oauth/register", asMeta.string("registration_endpoint"))
        assertEquals(listOf("S256"), asMeta["code_challenge_methods_supported"]!!.jsonArray.map { it.jsonPrimitive.content })

        val resource = client.get("/.well-known/oauth-protected-resource/api/mcp").body<JsonObject>()
        assertEquals("$issuer/api/mcp", resource.string("resource"))
        assertEquals(listOf(issuer), resource["authorization_servers"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun mcpWithoutTokenPointsAtTheMetadata() = apiTest {
        val response = newClient().post("/api/mcp") { setBody(initialize()) }
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(
            "Bearer resource_metadata=\"$issuer/.well-known/oauth-protected-resource/api/mcp\"",
            response.headers[HttpHeaders.WWWAuthenticate],
        )
        // A browser session is not an app's token.
        val browser = newClient().also { it.signup() }
        assertEquals(HttpStatusCode.Unauthorized, browser.post("/api/mcp") { setBody(initialize()) }.status)
    }

    @Test
    fun registrationOnlyTakesLoopbackRedirects() = apiTest {
        val client = newClient()
        val rejected = client.post("/api/oauth/register") { setBody(registration("https://evil.example.com/cb")) }
        assertEquals(HttpStatusCode.BadRequest, rejected.status)
        assertEquals("invalid_redirect_uri", rejected.body<JsonObject>().string("error"))

        val confidential = client.post("/api/oauth/register") {
            setBody(buildJsonObject {
                put("redirect_uris", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(redirect)) })
                put("token_endpoint_auth_method", "client_secret_basic")
            })
        }
        assertEquals(HttpStatusCode.BadRequest, confidential.status)

        val ok = client.post("/api/oauth/register") { setBody(registration(redirect)) }
        assertEquals(HttpStatusCode.Created, ok.status)
        assertEquals("none", ok.body<JsonObject>().string("token_endpoint_auth_method"))
    }

    @Test
    fun redirectUriRules() {
        assertNull(OAuthServer.redirectUriProblem("http://127.0.0.1:1234/cb"))
        assertNull(OAuthServer.redirectUriProblem("http://[::1]/cb"))
        assertTrue(OAuthServer.redirectUriProblem("http://localhost.evil.com/cb") != null)
        assertTrue(OAuthServer.redirectUriProblem("javascript:alert(1)") != null)
        assertTrue(OAuthServer.redirectUriProblem("http://localhost/cb#x") != null)
        // Loopback ports may change between runs (RFC 8252), nothing else may.
        val registered = listOf("http://localhost:1111/callback")
        assertTrue(OAuthServer.redirectUriMatches(registered, "http://localhost:2222/callback"))
        assertFalse(OAuthServer.redirectUriMatches(registered, "http://localhost:2222/other"))
        assertFalse(OAuthServer.redirectUriMatches(registered, "http://127.0.0.1:1111/callback"))
    }

    @Test
    fun fullFlowGivesReadOnlyAccessAndMcpTools() = apiTest {
        val browser = newClient()
        browser.signup()
        val household = browser.createHousehold("Home")
        val app = newClient()
        val clientId = app.register()
        val request = authorizeRequest(clientId)

        val consent = browser.get("/api/oauth/authorize") { query(request) }.body<OAuthConsent>()
        assertEquals("Claude Code", consent.clientName)
        assertEquals("localhost:33418", consent.redirectTo)
        assertFalse(consent.approvedBefore)

        val code = browser.approve(request)
        val tokens = app.exchange(clientId, code)
        val access = tokens.string("access_token")
        assertEquals("Bearer", tokens.string("token_type"))
        assertEquals("read", tokens.string("scope"))

        // The token reads the API…
        val households = app.get("/api/households") { bearerAuth(access) }
        assertEquals(HttpStatusCode.OK, households.status)
        assertEquals(listOf(household.id), households.body<List<Household>>().map { it.id })
        // …and writes nothing.
        app.post("/api/households") { bearerAuth(access); setBody(CreateHouseholdRequest("Other", "CZK")) }
            .assertError(HttpStatusCode.Forbidden, "read_only_token")
        // Nor can it approve apps or list them.
        // Approving an app login would turn reading into a full session.
        app.post("/api/auth/app-login") { bearerAuth(access); setBody(AppLoginRequest("v".repeat(43))) }
            .assertError(HttpStatusCode.Forbidden, "read_only_token")
        app.get("/api/oauth/grants") { bearerAuth(access) }.assertError(HttpStatusCode.Forbidden, "read_only_token")

        // MCP: initialize, list the tools, call one; each is its own stateless POST.
        val init = app.mcp(access, initialize())
        assertEquals(HttpStatusCode.OK, init.status)
        assertNull(init.headers["Mcp-Session-Id"])
        // Clients validate the envelope: these defaults must be there.
        val initBody = init.body<JsonObject>()
        assertEquals("2.0", initBody.string("jsonrpc"))
        assertEquals("2025-06-18", initBody["result"]!!.jsonObject.string("protocolVersion"))
        val latest = app.mcp(access, rpc(1, "initialize") {
            put("protocolVersion", "2025-11-25")
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") { put("name", "test"); put("version", "1") }
        }).body<JsonObject>()
        assertTrue(latest["result"]!!.jsonObject.containsKey("protocolVersion"))
        assertEquals("spending-tracker", init.body<JsonObject>()["result"]!!.jsonObject["serverInfo"]!!.jsonObject.string("name"))
        val tools = app.mcp(access, rpc(2, "tools/list")).body<JsonObject>()["result"]!!.jsonObject["tools"]!!.jsonArray
        assertTrue(tools.any { it.jsonObject.string("name") == "list_households" })
        val call = app.mcp(access, rpc(3, "tools/call") { put("name", "list_households"); putJsonObject("arguments") {} })
        val text = call.body<JsonObject>()["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject.string("text")
        assertContains(text, household.id)

        // No event stream: 405 even when the client only accepts one.
        val stream = app.get("/api/mcp") { bearerAuth(access); header(HttpHeaders.Accept, "text/event-stream") }
        assertEquals(HttpStatusCode.MethodNotAllowed, stream.status)

        // A browser page elsewhere can't drive it.
        val foreign = app.post("/api/mcp") {
            bearerAuth(access); mcpHeaders(); header(HttpHeaders.Origin, "https://evil.example.com"); setBody(initialize())
        }
        assertEquals(HttpStatusCode.Forbidden, foreign.status)

        // The browser sees the app and can disconnect it, which ends its tokens.
        val apps = browser.get("/api/oauth/grants").body<List<ConnectedApp>>()
        assertEquals(listOf("Claude Code"), apps.map { it.clientName })
        assertEquals(HttpStatusCode.NoContent, browser.delete("/api/oauth/grants/${apps[0].id}").status)
        assertEquals(HttpStatusCode.Unauthorized, app.get("/api/households") { bearerAuth(access) }.status)
        assertEquals(HttpStatusCode.Unauthorized, app.mcp(access, initialize()).status)
        val refresh = app.refresh(clientId, tokens.string("refresh_token"))
        assertEquals(HttpStatusCode.BadRequest, refresh.status)
    }

    @Test
    fun syncIsGrantedSeparatelyAndAllowsNothingElse() {
        val bank = FakeBankData()
        apiTest(bank = bank) {
            val browser = newClient().also { it.signup() }
            val household = browser.createHousehold("Home")
            val feed = browser.liveFeed(bank, household.id)
            val syncPath = "/api/households/${household.id}/bank-feeds/${feed.id}/sync"
            val app = newClient()
            val clientId = app.register()
            val both = authorizeRequest(clientId).copy(scope = "read sync")
            assertTrue(browser.get("/api/oauth/authorize") { query(both) }.body<OAuthConsent>().asksToSync)
            assertFalse(browser.get("/api/oauth/authorize") { query(authorizeRequest(clientId)) }.body<OAuthConsent>().asksToSync)

            // Asked for but not allowed, or allowed but not asked for: reading only.
            for (code in listOf(browser.approve(both), browser.approve(authorizeRequest(clientId), allowSync = true))) {
                val tokens = app.exchange(clientId, code)
                assertEquals("read", tokens.string("scope"))
                app.post(syncPath) { bearerAuth(tokens.string("access_token")) }
                    .assertError(HttpStatusCode.Forbidden, "sync_not_allowed")
            }
            assertEquals(0, bank.transactionCalls)

            val tokens = app.exchange(clientId, browser.approve(both, allowSync = true))
            assertEquals("read sync", tokens.string("scope"))
            val access = tokens.string("access_token")
            val call = app.mcp(access, rpc(1, "tools/call") {
                put("name", "sync_bank_feed")
                putJsonObject("arguments") { put("feedId", feed.id) }
            }).body<JsonObject>()["result"]!!.jsonObject
            val text = call["content"]!!.jsonArray[0].jsonObject.string("text")
            assertContains(text, "\"status\":\"synced\"")
            assertContains(text, "\"syncsLeftToday\":3")
            assertEquals(1, bank.transactionCalls)

            // Every other write stays refused, near misses of the sync's path included.
            val home = "/api/households/${household.id}"
            for (path in listOf(
                "/api/households", "$home/bank-feeds", "$home/bank-feeds/${feed.id}/statements",
                "$home/bank-connections/${feed.connectionId}/sync", "$home/bank-rows/transfer",
            )) {
                val response = app.post(path) { bearerAuth(access); setBody("{}") }
                assertEquals(HttpStatusCode.Forbidden, response.status, path)
            }
            for (path in listOf("$syncPath/", "$syncPath/x", "$home/bank-feeds/x/../${feed.id}/sync")) {
                assertEquals(HttpStatusCode.NotFound, app.post(path) { bearerAuth(access) }.status, path)
            }
            assertEquals(1, bank.transactionCalls)
            app.delete("$home/bank-feeds/${feed.id}") { bearerAuth(access) }.assertError(HttpStatusCode.Forbidden, "read_only_token")
            assertEquals(HttpStatusCode.NotFound, app.delete(syncPath) { bearerAuth(access) }.status)
            app.get("/api/oauth/grants") { bearerAuth(access) }.assertError(HttpStatusCode.Forbidden, "read_only_token")

            // Another household's feed isn't reachable, and renewing keeps what was allowed.
            val stranger = newClient().also { it.signup("bob@example.com", "Bob") }
            val elsewhere = stranger.createHousehold("Elsewhere")
            assertEquals(
                HttpStatusCode.NotFound,
                app.post("/api/households/${elsewhere.id}/bank-feeds/${feed.id}/sync") { bearerAuth(access) }.status,
            )
            val renewed = app.refresh(clientId, tokens.string("refresh_token")).body<JsonObject>()
            assertEquals("read sync", renewed.string("scope"))
            assertEquals(HttpStatusCode.OK, app.post(syncPath) { bearerAuth(renewed.string("access_token")) }.status)
            assertEquals(1, browser.get("/api/oauth/grants").body<List<ConnectedApp>>().count { it.canSync })
        }
    }

    @Test
    fun refreshTokensRotate() = apiTest {
        val browser = newClient().also { it.signup() }
        val app = newClient()
        val clientId = app.register()
        val tokens = app.exchange(clientId, browser.approve(authorizeRequest(clientId)))
        val first = tokens.string("refresh_token")

        val renewed = app.refresh(clientId, first)
        assertEquals(HttpStatusCode.OK, renewed.status)
        val next = renewed.body<JsonObject>()
        assertNotEquals(tokens.string("access_token"), next.string("access_token"))
        assertEquals(HttpStatusCode.OK, app.get("/api/households") { bearerAuth(next.string("access_token")) }.status)

        assertEquals("invalid_grant", app.refresh(clientId, first).body<JsonObject>().string("error"))
        // Another client can't use it either.
        val other = app.register()
        assertEquals("invalid_grant", app.refresh(other, next.string("refresh_token")).body<JsonObject>().string("error"))
    }

    @Test
    fun codesAreSingleUseAndBoundToPkceAndRedirect() = apiTest {
        val browser = newClient().also { it.signup() }
        val app = newClient()
        val clientId = app.register()

        val code = browser.approve(authorizeRequest(clientId))
        val wrongVerifier = app.submitForm("/api/oauth/token", parameters {
            append("grant_type", "authorization_code"); append("code", code); append("client_id", clientId)
            append("redirect_uri", redirect); append("code_verifier", "z".repeat(43))
        })
        assertEquals("invalid_grant", wrongVerifier.body<JsonObject>().string("error"))
        // The failed attempt spent the code.
        val retry = app.submitForm("/api/oauth/token", tokenForm(clientId, code))
        assertEquals(HttpStatusCode.BadRequest, retry.status)

        val code2 = browser.approve(authorizeRequest(clientId))
        val wrongRedirect = app.submitForm("/api/oauth/token", parameters {
            append("grant_type", "authorization_code"); append("code", code2); append("client_id", clientId)
            append("redirect_uri", "http://localhost:33418/other"); append("code_verifier", verifier)
        })
        assertEquals("invalid_grant", wrongRedirect.body<JsonObject>().string("error"))

        val code3 = browser.approve(authorizeRequest(clientId))
        assertEquals(HttpStatusCode.OK, app.submitForm("/api/oauth/token", tokenForm(clientId, code3)).status)
        assertEquals(HttpStatusCode.BadRequest, app.submitForm("/api/oauth/token", tokenForm(clientId, code3)).status)
    }

    @Test
    fun consentRejectsBadRequestsWithoutRedirecting() = apiTest {
        val browser = newClient().also { it.signup() }
        val clientId = newClient().register()

        browser.get("/api/oauth/authorize") { query(authorizeRequest(clientId).copy(redirectUri = "http://localhost:1/elsewhere")) }
            .assertError(HttpStatusCode.BadRequest, "invalid_redirect_uri")
        browser.get("/api/oauth/authorize") { query(authorizeRequest("nope")) }
            .assertError(HttpStatusCode.BadRequest, "unknown_client")
        browser.get("/api/oauth/authorize") { query(authorizeRequest(clientId).copy(codeChallengeMethod = "plain")) }
            .assertError(HttpStatusCode.BadRequest, "invalid_request")
        browser.get("/api/oauth/authorize") { query(authorizeRequest(clientId).copy(scope = "write")) }
            .assertError(HttpStatusCode.BadRequest, "invalid_scope")
        browser.get("/api/oauth/authorize") { query(authorizeRequest(clientId).copy(resource = "https://other.example.com/mcp")) }
            .assertError(HttpStatusCode.BadRequest, "invalid_target")
        // Not logged in: the consent page sends you to log in first.
        newClient().get("/api/oauth/authorize") { query(authorizeRequest(clientId)) }
            .assertError(HttpStatusCode.Unauthorized, "unauthorized")

        val denied = browser.post("/api/oauth/authorize") {
            setBody(OAuthDecision(authorizeRequest(clientId), approve = false))
        }.body<OAuthRedirect>()
        val url = Url(denied.redirectUrl)
        assertEquals("access_denied", url.parameters["error"])
        assertEquals("xyz", url.parameters["state"])
        assertNull(url.parameters["code"])
    }

    @Test
    fun changingPasswordDisconnectsApps() = apiTest {
        val browser = newClient().also { it.signup() }
        val app = newClient()
        val clientId = app.register()
        val access = app.exchange(clientId, browser.approve(authorizeRequest(clientId))).string("access_token")

        browser.post("/api/auth/password") { setBody(ChangePasswordRequest("correct horse battery", "a new long password")) }
        assertEquals(HttpStatusCode.Unauthorized, app.get("/api/households") { bearerAuth(access) }.status)
    }

    // --- helpers ---

    private fun JsonObject.string(key: String) = this[key]!!.jsonPrimitive.content

    private fun registration(uri: String) = buildJsonObject {
        put("client_name", "Claude Code")
        put("redirect_uris", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(uri)) })
        put("grant_types", buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("authorization_code"))
            add(kotlinx.serialization.json.JsonPrimitive("refresh_token"))
        })
        put("token_endpoint_auth_method", "none")
    }

    private suspend fun HttpClient.register(): String {
        val response = post("/api/oauth/register") { setBody(registration(redirect)) }
        assertEquals(HttpStatusCode.Created, response.status)
        return response.body<JsonObject>().string("client_id")
    }

    private fun authorizeRequest(clientId: String) = OAuthAuthorizeRequest(
        clientId = clientId,
        redirectUri = redirect,
        responseType = "code",
        codeChallenge = OAuthServer.s256(verifier),
        codeChallengeMethod = "S256",
        state = "xyz",
        scope = "read",
        resource = "$issuer/api/mcp",
    )

    private fun io.ktor.client.request.HttpRequestBuilder.query(r: OAuthAuthorizeRequest) {
        parameter("client_id", r.clientId)
        parameter("redirect_uri", r.redirectUri)
        parameter("response_type", r.responseType)
        parameter("code_challenge", r.codeChallenge)
        parameter("code_challenge_method", r.codeChallengeMethod)
        parameter("state", r.state)
        parameter("scope", r.scope)
        parameter("resource", r.resource)
    }

    /** A feed read live from [bank]. */
    private suspend fun HttpClient.liveFeed(bank: FakeBankData, householdId: String): BankFeed {
        val home = "/api/households/$householdId"
        val account = post("$home/accounts") { setBody(AccountInput("Air Bank", kind = AccountKind.BANK)) }.body<Account>()
        val connection = post("$home/bank-connections") { setBody(StartBankConnection("AIRBANK_CZ")) }.body<BankConnectionStarted>().connectionId
        bank.linkState = LinkState.LINKED
        post("$home/bank-connections/$connection/finish")
        return post("$home/bank-connections/$connection/feeds") {
            setBody(CreateConnectionFeeds(listOf(FeedFromAccount(externalId = "ext-acc-1", accountId = account.id, name = "Joint"))))
        }.body<List<BankFeed>>().single()
    }

    private suspend fun HttpClient.approve(request: OAuthAuthorizeRequest, allowSync: Boolean = false): String {
        val response = post("/api/oauth/authorize") { setBody(OAuthDecision(request, approve = true, allowSync = allowSync)) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val url = Url(response.body<OAuthRedirect>().redirectUrl)
        assertEquals("localhost", url.host)
        assertEquals(33418, url.port)
        assertEquals("xyz", url.parameters["state"])
        assertEquals(issuer, url.parameters["iss"])
        return url.parameters["code"]!!
    }

    private fun tokenForm(clientId: String, code: String) = parameters {
        append("grant_type", "authorization_code")
        append("code", code)
        append("client_id", clientId)
        append("redirect_uri", redirect)
        append("code_verifier", verifier)
        append("resource", "$issuer/api/mcp")
    }

    private suspend fun HttpClient.exchange(clientId: String, code: String): JsonObject {
        val response = submitForm("/api/oauth/token", tokenForm(clientId, code))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        return response.body()
    }

    private suspend fun HttpClient.refresh(clientId: String, token: String): HttpResponse =
        submitForm("/api/oauth/token", parameters {
            append("grant_type", "refresh_token"); append("refresh_token", token); append("client_id", clientId)
        })

    private fun io.ktor.client.request.HttpRequestBuilder.mcpHeaders() {
        header(HttpHeaders.Accept, "application/json, text/event-stream")
        contentType(ContentType.Application.Json)
    }

    private suspend fun HttpClient.mcp(token: String, body: JsonObject): HttpResponse =
        post("/api/mcp") { bearerAuth(token); mcpHeaders(); setBody(body) }

    private fun rpc(id: Int, method: String, params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            putJsonObject("params", params)
        }

    private fun initialize() = rpc(1, "initialize") {
        put("protocolVersion", "2025-06-18")
        putJsonObject("capabilities") {}
        putJsonObject("clientInfo") { put("name", "test"); put("version", "1") }
    }
}
