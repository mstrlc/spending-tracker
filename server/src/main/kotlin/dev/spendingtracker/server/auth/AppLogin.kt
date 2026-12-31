package dev.spendingtracker.server.auth

import dev.spendingtracker.server.common.badRequest
import dev.spendingtracker.server.db.AppLoginCodes
import dev.spendingtracker.server.db.dbQuery
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/**
 * Logging in to a mobile app through the web app's `/app-login` page, so password managers see the server's address.
 * After the user confirms there, the page sends the app a code that lives a minute and works once; the app exchanges it
 * for a full session with the PKCE verifier (S256) whose challenge it opened the page with. Unlike the tokens of
 * [OAuthServer], a session can change data, so the page only ever returns to the app's own URL scheme.
 */
object AppLogin {
    val CODE_LIFETIME = 1.minutes

    /** A code for [userId] that only the holder of [codeChallenge]'s verifier can use. */
    suspend fun createCode(userId: Uuid, codeChallenge: String): String {
        if (!OAuthServer.PKCE.matches(codeChallenge)) throw badRequest("invalid_challenge", "The app must use PKCE with S256.")
        val (code, hash) = Tokens.generate()
        dbQuery {
            AppLoginCodes.insert {
                it[codeHash] = hash
                it[AppLoginCodes.userId] = userId
                it[AppLoginCodes.codeChallenge] = codeChallenge
                it[expiresAt] = Clock.System.now() + CODE_LIFETIME
            }
        }
        return code
    }

    /** Whose login [code] stands for. One answer for every failure, so it says nothing about which check failed. */
    suspend fun useCode(code: String, codeVerifier: String): Uuid {
        val hash = Tokens.hash(code) ?: throw invalidCode()
        val now = Clock.System.now()
        // Gone once looked at, whatever the outcome: the checks run after the delete has committed.
        val row = dbQuery {
            val row = AppLoginCodes.selectAll().where { AppLoginCodes.codeHash eq hash }.forUpdate().singleOrNull()
            AppLoginCodes.deleteWhere { (codeHash eq hash) or (expiresAt lessEq now) }
            row
        }
        if (row == null || row[AppLoginCodes.expiresAt] <= now) throw invalidCode()
        if (!OAuthServer.PKCE.matches(codeVerifier) || OAuthServer.s256(codeVerifier) != row[AppLoginCodes.codeChallenge]) throw invalidCode()
        return row[AppLoginCodes.userId]
    }

    private fun invalidCode() = badRequest("invalid_code", "This login has expired. Try again from the app.")
}
