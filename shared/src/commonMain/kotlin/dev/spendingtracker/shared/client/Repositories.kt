package dev.spendingtracker.shared.client

import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AppLoginPage
import dev.spendingtracker.shared.api.AppTokenRequest
import dev.spendingtracker.shared.api.Asset
import dev.spendingtracker.shared.api.BankConnections
import dev.spendingtracker.shared.api.BankFeed
import dev.spendingtracker.shared.api.BankRow
import dev.spendingtracker.shared.api.BankRowRef
import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.ContributeBankRows
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.Income
import dev.spendingtracker.shared.api.IncomeInput
import dev.spendingtracker.shared.api.LinkBankRows
import dev.spendingtracker.shared.api.LoginRequest
import dev.spendingtracker.shared.api.Me
import dev.spendingtracker.shared.api.Member
import dev.spendingtracker.shared.api.Overview
import dev.spendingtracker.shared.api.SettleBankRows
import dev.spendingtracker.shared.api.SkipBankRows
import dev.spendingtracker.shared.api.TokenResponse
import dev.spendingtracker.shared.api.TransferBankRows
import dev.spendingtracker.shared.api.UndoBankRows
import io.ktor.client.request.HttpRequestBuilder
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

class IncomeRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun create(householdId: String, input: IncomeInput): Income =
        api.post("/api/households/$householdId/income") { jsonBody(input) }
}

class AssetRepository(private val api: ApiClient) {
    @Throws(Exception::class)
    suspend fun list(householdId: String): List<Asset> = api.get("/api/households/$householdId/assets")
}

/**
 * The Inbox: bank rows waiting to be filed, and filing them. A row becomes an expense or income line by creating that
 * with the row in its `bankRows`; everything else is here. Rows are named with the version they were read with (a stale
 * one is a 409), and each call answers the rows as they are after it.
 */
class InboxRepository(private val api: ApiClient) {
    /** The pending rows with their suggestions, newest first. */
    @Throws(Exception::class)
    suspend fun pending(householdId: String): List<BankRow> =
        api.get("/api/households/$householdId/bank-rows") {
            url { parameters.append("status", "pending") }
        }

    /** The rows already decided, with a bank day of [from] or later, newest first. */
    @Throws(Exception::class)
    suspend fun decided(householdId: String, from: LocalDate): List<BankRow> =
        api.get("/api/households/$householdId/bank-rows") {
            url {
                parameters.append("status", "decided")
                parameters.append("from", from.toString())
            }
        }

    /** What the household's banks are read into, so a missing side of a transfer can be told from one that never comes. */
    @Throws(Exception::class)
    suspend fun feeds(householdId: String): List<BankFeed> = api.get("/api/households/$householdId/bank-feeds")

    /** The banks connected, and whether their access still holds. */
    @Throws(Exception::class)
    suspend fun connections(householdId: String): BankConnections = api.get("/api/households/$householdId/bank-connections")

    @Throws(Exception::class)
    suspend fun link(householdId: String, input: LinkBankRows): List<BankRow> = file(householdId, "link") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun transfer(householdId: String, input: TransferBankRows): List<BankRow> =
        file(householdId, "transfer") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun settle(householdId: String, input: SettleBankRows): List<BankRow> = file(householdId, "settle") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun contribute(householdId: String, input: ContributeBankRows): List<BankRow> =
        file(householdId, "contribute") { jsonBody(input) }

    @Throws(Exception::class)
    suspend fun skip(householdId: String, input: SkipBankRows): List<BankRow> = file(householdId, "skip") { jsonBody(input) }

    /** Puts decided rows back; what was made from them goes once none of its rows is left. */
    @Throws(Exception::class)
    suspend fun undo(householdId: String, rows: List<BankRowRef>): List<BankRow> =
        file(householdId, "undo") { jsonBody(UndoBankRows(rows)) }

    private suspend fun file(householdId: String, how: String, body: HttpRequestBuilder.() -> Unit): List<BankRow> =
        api.post("/api/households/$householdId/bank-rows/$how") { body() }
}
