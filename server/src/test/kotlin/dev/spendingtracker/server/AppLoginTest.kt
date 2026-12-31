package dev.spendingtracker.server

import dev.spendingtracker.server.auth.OAuthServer
import dev.spendingtracker.server.db.AppLoginCodes
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.shared.api.AppLoginCode
import dev.spendingtracker.shared.api.AppLoginPage
import dev.spendingtracker.shared.api.AppLoginRequest
import dev.spendingtracker.shared.api.AppTokenRequest
import dev.spendingtracker.shared.api.ChangePasswordRequest
import dev.spendingtracker.shared.api.TokenResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Logging a mobile app in through the web page: the code it hands over, and what the app gets for it. */
class AppLoginTest {
    private val verifier = "v".repeat(43)
    private val challenge = OAuthServer.s256(verifier)

    private suspend fun HttpClient.approve(): String =
        post("/api/auth/app-login") { setBody(AppLoginRequest(challenge)) }.body<AppLoginCode>().code

    private suspend fun HttpClient.exchange(code: String, codeVerifier: String = verifier) =
        post("/api/auth/app-login/token") { setBody(AppTokenRequest(code, codeVerifier)) }

    @Test
    fun theCodeBecomesAFullSessionOnce() = apiTest {
        val browser = newClient().also { it.signup("alice@example.com") }
        val app = newClient()
        assertTrue(app.get("/api/auth/app-login").body<AppLoginPage>().url.endsWith("/app-login"))

        val code = browser.approve()
        val response = app.exchange(code)
        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers["Set-Cookie"])
        val login = response.body<TokenResponse>()
        assertEquals("alice@example.com", login.me.email)
        // Its own session: it can write, and outlives the browser's.
        browser.post("/api/auth/logout")
        val created = app.post("/api/auth/app-login") {
            header("Authorization", "Bearer ${login.token}")
            setBody(AppLoginRequest(challenge))
        }
        assertEquals(HttpStatusCode.OK, created.status)

        app.exchange(code).assertError(HttpStatusCode.BadRequest, "invalid_code")
    }

    @Test
    fun aWrongVerifierSpendsTheCode() = apiTest {
        val browser = newClient().also { it.signup() }
        val app = newClient()
        val code = browser.approve()
        app.exchange(code, "w".repeat(43)).assertError(HttpStatusCode.BadRequest, "invalid_code")
        app.exchange(code).assertError(HttpStatusCode.BadRequest, "invalid_code")
        app.exchange("not a code").assertError(HttpStatusCode.BadRequest, "invalid_code")
    }

    @Test
    fun theCodeExpires() = apiTest {
        val browser = newClient().also { it.signup() }
        val code = browser.approve()
        dbQuery { AppLoginCodes.update { it[expiresAt] = Clock.System.now() - 1.seconds } }
        newClient().exchange(code).assertError(HttpStatusCode.BadRequest, "invalid_code")
    }

    @Test
    fun approvingNeedsALoginAndAChallenge() = apiTest {
        newClient().post("/api/auth/app-login") { setBody(AppLoginRequest(challenge)) }
            .assertError(HttpStatusCode.Unauthorized, "unauthorized")
        newClient().also { it.signup() }.post("/api/auth/app-login") { setBody(AppLoginRequest("short")) }
            .assertError(HttpStatusCode.BadRequest, "invalid_challenge")
    }

    @Test
    fun changingThePasswordCancelsAPendingLogin() = apiTest {
        val browser = newClient().also { it.signup() }
        val code = browser.approve()
        browser.post("/api/auth/password") { setBody(ChangePasswordRequest("correct horse battery", "another long password")) }
            .let { assertEquals(HttpStatusCode.NoContent, it.status) }
        newClient().exchange(code).assertError(HttpStatusCode.BadRequest, "invalid_code")
    }
}
