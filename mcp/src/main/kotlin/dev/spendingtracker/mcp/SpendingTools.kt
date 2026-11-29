package dev.spendingtracker.mcp

import dev.spendingtracker.shared.ApiJson
import dev.spendingtracker.shared.client.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.yearMonth
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A tool's input was unusable; the message goes back to the model as the tool's error. */
class ToolInputException(message: String) : Exception(message)

/** One MCP tool: its name, what it's for, its JSON Schema properties, and what it does with the arguments. */
class SpendingTool(
    val name: String,
    val title: String,
    val description: String,
    val properties: JsonObject,
    val required: List<String> = emptyList(),
    val run: suspend (JsonObject) -> String,
)

/** What a tool call answers: the JSON text, or an error the model can read and act on. */
data class ToolOutcome(val text: String, val isError: Boolean)

suspend fun SpendingTool.call(arguments: JsonObject): ToolOutcome = try {
    ToolOutcome(run(arguments), isError = false)
} catch (e: ToolInputException) {
    ToolOutcome(e.message.orEmpty(), isError = true)
} catch (e: ApiException) {
    val message = e.error.message?.let { "${e.error.code}: $it" } ?: e.error.code
    ToolOutcome("The API answered ${e.status} ($message)", isError = true)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // Unreachable server, timeout, an answer that doesn't decode: the model should hear it, not lose the session.
    ToolOutcome("Couldn't reach the spending tracker: ${e.message ?: e::class.simpleName}", isError = true)
}

private const val DEFAULT_EXPENSE_LIMIT = 200
private const val MAX_EXPENSE_LIMIT = 2_000

/**
 * The read-only tools. Amounts are integer minor units of the currency named next to them (the household's
 * currency unless an expense says otherwise), as the API returns them. [today] decides default months and ranges.
 */
class SpendingTools(private val api: SpendingApi, private val today: () -> LocalDate) {
    val all: List<SpendingTool> = listOf(
        SpendingTool(
            name = "list_households",
            title = "List households",
            description = "The households you belong to: id, name, currency and your role. Other tools take a " +
                "householdId; it can be left out when you belong to only one household.",
            properties = JsonObject(emptyMap()),
        ) { ApiJson.encodeToString(api.households()) },
        SpendingTool(
            name = "list_members",
            title = "List members",
            description = "The household's members: user id, display name, role, and whether they have a login. " +
                "Expenses, lines and income name members by user id.",
            properties = props { householdId() },
        ) { args -> ApiJson.encodeToString(api.members(household(args))) },
        SpendingTool(
            name = "get_overview",
            title = "Month overview",
            description = "One month at a glance: cash flow (spending, income, investing) against a typical month, " +
                "the last 12 months' history, spending anomalies, subscriptions, top categories and merchants, " +
                "income sources, net worth and runway at the month's end, and how current the bank data is. " +
                "Amounts are minor units of the household currency.",
            properties = props {
                householdId()
                string("month", "YYYY-MM; defaults to this month")
                string("whose", "Only what's joint (`joint`) or one member's (their user id). Net worth stays the whole household's.")
            },
        ) { args ->
            val month = args.string("month")?.let(::parseMonth) ?: today().yearMonth
            ApiJson.encodeToString(api.overview(household(args), month.toString(), args.string("whose")))
        },
        SpendingTool(
            name = "list_expenses",
            title = "List expenses",
            description = "Expenses newest first within an inclusive date range, optionally in one category " +
                "(subcategories included), account or merchant. Each has its date, amountMinor (household currency; " +
                "negative for a refund, with refundOfId), originalAmountMinor/originalCurrency when paid in another " +
                "currency, merchant, categoryId, accountId, paidByUserId (whose expense it is; null = joint, or " +
                "split lines that differ), lines, refundedMinor and notes. Use list_categories, list_accounts and " +
                "list_members to turn ids into names.",
            properties = props {
                householdId()
                string("from", "Inclusive start date, YYYY-MM-DD; defaults to the first day of this month")
                string("to", "Inclusive end date, YYYY-MM-DD; defaults to today")
                string("categoryId", "Only this category and its subcategories")
                string("accountId", "Only expenses paid from this account")
                string("merchantId", "Only this merchant")
                integer("limit", "At most this many expenses (default $DEFAULT_EXPENSE_LIMIT, max $MAX_EXPENSE_LIMIT)")
            },
        ) { args ->
            val to = args.string("to")?.let { parseDate(it, "to") } ?: today()
            val from = args.string("from")?.let { parseDate(it, "from") } ?: to.yearMonth.firstDay
            if (from > to) throw ToolInputException("from ($from) is after to ($to)")
            val limit = args.int("limit") ?: DEFAULT_EXPENSE_LIMIT
            if (limit !in 1..MAX_EXPENSE_LIMIT) throw ToolInputException("limit must be between 1 and $MAX_EXPENSE_LIMIT")
            val expenses = api.expenses(
                household(args), from, to,
                categoryId = args.string("categoryId"),
                accountId = args.string("accountId"),
                merchantId = args.string("merchantId"),
            )
            val shown = expenses.take(limit)
            buildJsonObject {
                put("from", from.toString())
                put("to", to.toString())
                put("count", shown.size)
                // Says when there's more, so the model narrows the range instead of summing a partial list.
                put("truncated", expenses.size > shown.size)
                put("expenses", ApiJson.encodeToJsonElement(shown))
            }.toString()
        },
        SpendingTool(
            name = "list_categories",
            title = "List categories",
            description = "The household's two-level category tree: id, name, kind (consumption, investment or " +
                "income; subcategories inherit it), parentId for subcategories, and whether archived.",
            properties = props { householdId() },
        ) { args -> ApiJson.encodeToString(api.categories(household(args))) },
        SpendingTool(
            name = "list_accounts",
            title = "List accounts",
            description = "The household's money accounts: id, name, kind (bank, savings, credit_card, cash, other), " +
                "ownerUserId (null = joint), status (active or closed) and IBAN.",
            properties = props { householdId() },
        ) { args -> ApiJson.encodeToString(api.accounts(household(args))) },
    )

    /** The householdId argument, or the only household when it's left out. */
    private suspend fun household(args: JsonObject): String {
        args.string("householdId")?.let { return it }
        val households = api.households()
        return when (households.size) {
            1 -> households.single().id
            0 -> throw ToolInputException("You don't belong to any household yet.")
            else -> throw ToolInputException(
                "You belong to several households; pass householdId, one of: " +
                    households.joinToString { "${it.id} (${it.name})" },
            )
        }
    }
}

private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }

private fun JsonObject.int(name: String): Int? {
    val value = this[name] ?: return null
    return value.jsonPrimitive.intOrNull
        ?: value.jsonPrimitive.contentOrNull?.toIntOrNull()
        ?: throw ToolInputException("$name must be a whole number")
}

private fun parseDate(value: String, name: String): LocalDate =
    runCatching { LocalDate.parse(value) }.getOrElse { throw ToolInputException("$name must be YYYY-MM-DD") }

private fun parseMonth(value: String): YearMonth =
    runCatching { YearMonth.parse(value) }.getOrElse { throw ToolInputException("month must be YYYY-MM") }

/** Builds a tool's JSON Schema `properties`. */
private class PropsBuilder {
    val entries = linkedMapOf<String, JsonObject>()

    fun string(name: String, description: String) {
        entries[name] = buildJsonObject {
            put("type", "string")
            put("description", description)
        }
    }

    fun integer(name: String, description: String) {
        entries[name] = buildJsonObject {
            put("type", "integer")
            put("description", description)
        }
    }

    fun householdId() = string("householdId", "The household's id from list_households; optional when you belong to only one")
}

private fun props(block: PropsBuilder.() -> Unit): JsonObject = JsonObject(PropsBuilder().apply(block).entries)
