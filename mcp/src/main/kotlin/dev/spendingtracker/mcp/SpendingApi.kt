package dev.spendingtracker.mcp

import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalance
import dev.spendingtracker.shared.api.AccountValue
import dev.spendingtracker.shared.api.Asset
import dev.spendingtracker.shared.api.AssetHistory
import dev.spendingtracker.shared.api.AssetSummary
import dev.spendingtracker.shared.api.BankRow
import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.Income
import dev.spendingtracker.shared.api.Member
import dev.spendingtracker.shared.api.Overview
import dev.spendingtracker.shared.api.Trip
import dev.spendingtracker.shared.api.ActivityPage
import dev.spendingtracker.shared.api.Balances
import dev.spendingtracker.shared.api.BankConnections
import dev.spendingtracker.shared.api.BankFeed
import dev.spendingtracker.shared.api.Contribution
import dev.spendingtracker.shared.api.Fee
import dev.spendingtracker.shared.api.Merchant
import dev.spendingtracker.shared.api.Order
import dev.spendingtracker.shared.api.OrderMailbox
import dev.spendingtracker.shared.api.Forecast
import dev.spendingtracker.shared.api.WantsOverview
import dev.spendingtracker.shared.api.GoalsOverview
import dev.spendingtracker.shared.api.RecurringOverview
import dev.spendingtracker.shared.api.Settlement
import dev.spendingtracker.shared.api.SpendingReport
import dev.spendingtracker.shared.api.SplitRule
import dev.spendingtracker.shared.api.SyncResult
import dev.spendingtracker.shared.api.Transfer
import dev.spendingtracker.shared.api.Valuation
import dev.spendingtracker.shared.client.ApiClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.url
import kotlinx.datetime.LocalDate

/**
 * The API as the MCP tools see it: GET requests, plus [syncBankFeed], the only call that isn't one.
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
        from: LocalDate?,
        to: LocalDate?,
        categoryId: String? = null,
        accountId: String? = null,
        merchantId: String? = null,
        tripId: String? = null,
    ): List<Expense> =
        api.get("/api/households/$householdId/expenses") {
            params("from" to from?.toString(), "to" to to?.toString(), "categoryId" to categoryId,
                "accountId" to accountId, "merchantId" to merchantId, "tripId" to tripId)
        }

    suspend fun categories(householdId: String): List<Category> = api.get("/api/households/$householdId/categories")

    suspend fun accounts(householdId: String): List<Account> = api.get("/api/households/$householdId/accounts")

    /** Income and deductions whose month earned falls in the range. */
    suspend fun income(
        householdId: String,
        from: LocalDate,
        to: LocalDate,
        categoryId: String? = null,
        accountId: String? = null,
        recipientUserId: String? = null,
    ): List<Income> =
        api.get("/api/households/$householdId/income") {
            params("from" to from.toString(), "to" to to.toString(), "categoryId" to categoryId,
                "accountId" to accountId, "recipientUserId" to recipientUserId)
        }

    /** Every account's value today, from the bank or worked out from balance checks. */
    suspend fun accountValues(householdId: String): List<AccountValue> =
        api.get("/api/households/$householdId/assets/accounts")

    /** An account's balance checks, newest first. */
    suspend fun balanceChecks(householdId: String, accountId: String): List<AccountBalance> =
        api.get("/api/households/$householdId/accounts/${requireId(accountId)}/balances")

    suspend fun assets(householdId: String): List<Asset> = api.get("/api/households/$householdId/assets")

    suspend fun assetSummary(householdId: String): AssetSummary = api.get("/api/households/$householdId/assets/summary")

    suspend fun assetHistory(householdId: String, assetId: String?): AssetHistory =
        api.get("/api/households/$householdId/assets/history") { params("assetId" to assetId) }

    suspend fun trips(householdId: String): List<Trip> = api.get("/api/households/$householdId/trips")

    /** Bank rows: pending ones are the Inbox. Foreign pending rows make the server refresh its cached ČNB rates. */
    suspend fun bankRows(householdId: String, status: String, feedId: String?, from: LocalDate?, to: LocalDate?): List<BankRow> =
        api.get("/api/households/$householdId/bank-rows") {
            params("status" to status, "feedId" to feedId, "from" to from?.toString(), "to" to to?.toString())
        }

    suspend fun merchants(householdId: String): List<Merchant> = api.get("/api/households/$householdId/merchants")

    suspend fun spendingReport(
        householdId: String,
        from: LocalDate?,
        to: LocalDate?,
        today: LocalDate,
        categoryId: String?,
        excludeCategoryIds: List<String>,
        merchantId: String?,
        accountId: String?,
        whose: String?,
    ): SpendingReport =
        api.get("/api/households/$householdId/spending-report") {
            params("from" to from?.toString(), "to" to to?.toString(), "today" to today.toString(),
                "categoryId" to categoryId, "merchantId" to merchantId, "accountId" to accountId, "whose" to whose)
            url { excludeCategoryIds.forEach { parameters.append("excludeCategoryId", it) } }
        }

    suspend fun goals(householdId: String, today: LocalDate): GoalsOverview =
        api.get("/api/households/$householdId/goals") { params("today" to today.toString()) }

    suspend fun wants(householdId: String, today: LocalDate): WantsOverview =
        api.get("/api/households/$householdId/wants") { params("today" to today.toString()) }

    suspend fun forecast(householdId: String, today: LocalDate, months: Int): Forecast =
        api.get("/api/households/$householdId/forecast") { params("today" to today.toString(), "months" to months.toString()) }

    suspend fun recurring(householdId: String, today: LocalDate): RecurringOverview =
        api.get("/api/households/$householdId/recurring") { params("today" to today.toString()) }

    /** Who owes whom; what moved the balances between [from] and [to]. */
    suspend fun debts(householdId: String, from: LocalDate?, to: LocalDate?): Balances =
        api.get("/api/households/$householdId/balances") { params("from" to from?.toString(), "to" to to?.toString()) }

    suspend fun settlements(householdId: String, from: LocalDate?, to: LocalDate?): List<Settlement> =
        api.get("/api/households/$householdId/settlements") { params("from" to from?.toString(), "to" to to?.toString()) }

    suspend fun splitRules(householdId: String): List<SplitRule> = api.get("/api/households/$householdId/split-rules")

    suspend fun transfers(householdId: String, from: LocalDate?, to: LocalDate?, accountId: String?): List<Transfer> =
        api.get("/api/households/$householdId/transfers") {
            params("from" to from?.toString(), "to" to to?.toString(), "accountId" to accountId)
        }

    suspend fun orders(householdId: String, unmatched: Boolean, expenseId: String?, bankRowId: String? = null): List<Order> =
        api.get("/api/households/$householdId/orders") {
            params("unmatched" to "true".takeIf { unmatched }, "expenseId" to expenseId, "bankRowId" to bankRowId)
        }

    /** The order mailbox and its 50 newest emails. Only reads what the server stored: it doesn't check the mailbox. */
    suspend fun orderMailbox(householdId: String): OrderMailbox = api.get("/api/households/$householdId/order-mail")

    suspend fun contributions(householdId: String, assetId: String): List<Contribution> =
        api.get("/api/households/$householdId/assets/${requireId(assetId)}/contributions")

    suspend fun valuations(householdId: String, assetId: String): List<Valuation> =
        api.get("/api/households/$householdId/assets/${requireId(assetId)}/valuations")

    suspend fun fees(householdId: String, assetId: String): List<Fee> =
        api.get("/api/households/$householdId/assets/${requireId(assetId)}/fees")

    suspend fun bankFeeds(householdId: String): List<BankFeed> = api.get("/api/households/$householdId/bank-feeds")

    /** Reads the feed's new rows and balance from the bank now; it counts toward the bank's daily limit. */
    suspend fun syncBankFeed(householdId: String, feedId: String): SyncResult =
        api.post("/api/households/$householdId/bank-feeds/${requireId(feedId)}/sync")

    suspend fun bankConnections(householdId: String): BankConnections = api.get("/api/households/$householdId/bank-connections")

    suspend fun activity(householdId: String, limit: Int, before: Long?, entity: String?, entityId: String?): ActivityPage =
        api.get("/api/households/$householdId/activity") {
            params("limit" to limit.toString(), "before" to before?.toString(), "entity" to entity, "entityId" to entityId)
        }
}

private fun HttpRequestBuilder.params(vararg pairs: Pair<String, String?>) {
    url { pairs.forEach { (name, value) -> value?.let { parameters.append(name, it) } } }
}

/**
 * An id that goes into a path. Ids are UUIDs, so anything else is refused rather than letting a model-supplied value
 * such as `../..` change which endpoint is called. (Ids in query parameters are encoded, and the API validates them.)
 */
fun requireId(id: String): String {
    if (!UUID.matches(id)) throw ToolInputException("Not an id: $id")
    return id
}

private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
