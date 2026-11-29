package dev.spendingtracker.mcp

import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.Member
import dev.spendingtracker.shared.api.Overview
import dev.spendingtracker.shared.client.ApiClient
import io.ktor.client.request.url
import kotlinx.datetime.LocalDate

/**
 * The API as the MCP tools see it: GET requests only, so nothing reachable from a tool can change household data.
 * Every call carries the user's bearer token, and the API's own checks (household membership) apply as for any client.
 */
class SpendingApi(private val api: ApiClient) {
    suspend fun households(): List<Household> = api.get("/api/households")

    suspend fun members(householdId: String): List<Member> = api.get("/api/households/$householdId/members")

    suspend fun overview(householdId: String, month: String, whose: String?): Overview =
        api.get("/api/households/$householdId/overview") {
            url {
                parameters.append("month", month)
                whose?.let { parameters.append("whose", it) }
            }
        }

    suspend fun expenses(
        householdId: String,
        from: LocalDate,
        to: LocalDate,
        categoryId: String? = null,
        accountId: String? = null,
        merchantId: String? = null,
    ): List<Expense> =
        api.get("/api/households/$householdId/expenses") {
            url {
                parameters.append("from", from.toString())
                parameters.append("to", to.toString())
                categoryId?.let { parameters.append("categoryId", it) }
                accountId?.let { parameters.append("accountId", it) }
                merchantId?.let { parameters.append("merchantId", it) }
            }
        }

    suspend fun categories(householdId: String): List<Category> = api.get("/api/households/$householdId/categories")

    suspend fun accounts(householdId: String): List<Account> = api.get("/api/households/$householdId/accounts")
}
