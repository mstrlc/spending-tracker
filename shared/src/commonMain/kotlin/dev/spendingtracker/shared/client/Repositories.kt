package dev.spendingtracker.shared.client

import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AppLoginPage
import dev.spendingtracker.shared.api.AppTokenRequest
import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.LoginRequest
import dev.spendingtracker.shared.api.Me
import dev.spendingtracker.shared.api.Member
import dev.spendingtracker.shared.api.Overview
import dev.spendingtracker.shared.api.TokenResponse
import io.ktor.client.request.url
import io.ktor.http.parameters
import kotlinx.datetime.LocalDate

/**
 * Thin suspend-function wrappers over [ApiClient], one per area the app uses. (The plan mentioned Flows too;
 * these are all plain request/response calls, so suspend functions suffice — reactive streams come with the UI.)
 *
 * Every method is `@Throws(Exception::class)`: Swift gets a failure as a thrown error only when it's declared, and an
 * undeclared one ends the iOS app.
 */

/** Login, current user, logout. Token login sets no cookie, so it's the one mobile clients use. */
class AuthRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun login(email: String, password: String): TokenResponse =
        api.post("/api/auth/token") { jsonBody(LoginRequest(email, password)) }

    /** The web page to log in on, so password managers match the server's address. Older servers answer 404. */
    @Throws(Exception::class)
    suspend fun appLoginPage(): AppLoginPage = api.get("/api/auth/app-login")

    /** Finishes a login on that page: [codeVerifier] belongs to the challenge the page was opened with. */
    @Throws(Exception::class)
    suspend fun finishAppLogin(code: String, codeVerifier: String): TokenResponse =
        api.post("/api/auth/app-login/token") { jsonBody(AppTokenRequest(code, codeVerifier)) }

    @Throws(Exception::class)
    suspend fun me(): Me = api.get("/api/auth/me")

    /** The server's logout route is POST (it ends cookie sessions too); it answers 204. */
    @Throws(Exception::class)
    suspend fun logout() = api.postNoContent("/api/auth/logout")
}

class HouseholdRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun listHouseholds(): List<Household> = api.get("/api/households")

    @Throws(Exception::class)
    suspend fun listMembers(householdId: String): List<Member> =
        api.get("/api/households/$householdId/members")
}

/** The month at a glance; [month] is YYYY-MM. */
class OverviewRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun get(householdId: String, month: String): Overview =
        api.get("/api/households/$householdId/overview") {
            url { parameters.append("month", month) }
        }
}

/** Expenses of a household; updates and deletes carry the row's [version] (a stale one is a 409). */
class ExpenseRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun list(householdId: String, from: LocalDate, to: LocalDate): List<Expense> =
        api.get("/api/households/$householdId/expenses") {
            url {
                parameters.append("from", from.toString())
                parameters.append("to", to.toString())
            }
        }

    @Throws(Exception::class)
    suspend fun create(householdId: String, input: ExpenseInput): Expense =
        api.post("/api/households/$householdId/expenses") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun update(householdId: String, id: String, input: ExpenseInput): Expense =
        api.put("/api/households/$householdId/expenses/$id") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun delete(householdId: String, id: String, version: Int) =
        api.delete("/api/households/$householdId/expenses/$id") {
            url { parameters.append("version", version.toString()) }
        }
}

class CategoryRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun list(householdId: String): List<Category> = api.get("/api/households/$householdId/categories")
}

class AccountRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun list(householdId: String): List<Account> = api.get("/api/households/$householdId/accounts")
}
