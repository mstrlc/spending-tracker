package dev.spendingtracker.mcp

import dev.spendingtracker.shared.ApiJson
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.HouseholdRole
import dev.spendingtracker.shared.api.JointFunding
import dev.spendingtracker.shared.client.ApiClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpendingToolsTest {
    private val today = LocalDate(2026, 11, 29)
    private val requests = mutableListOf<HttpRequestData>()
    private var households = listOf(household("h1", "Home"))
    private var expenses = emptyList<Expense>()

    /** Answers like the API: households, expenses, and an empty list for every other GET. */
    private val engine = MockEngine { request ->
        requests += request
        val path = request.url.encodedPath
        when {
            path == "/api/households" -> json(ApiJson.encodeToString(households))
            path.endsWith("/expenses") -> json(ApiJson.encodeToString(expenses))
            path.startsWith("/api/households/missing/") ->
                json(ApiJson.encodeToString(ApiError("not_found", "Household not found")), HttpStatusCode.NotFound)
            else -> json("[]")
        }
    }

    private val tools = SpendingTools(SpendingApi(ApiClient("http://localhost:8080", FixedTokenStore("tok"), engine))) { today }

    @AfterTest
    fun onlyGets() {
        // The tools are read-only: whatever a test did, nothing but GETs reached the API.
        assertTrue(requests.all { it.method == HttpMethod.Get }, "non-GET request: ${requests.map { it.method }}")
        assertTrue(requests.all { it.headers[HttpHeaders.Authorization] == "Bearer tok" })
    }

    @Test
    fun everyToolIsRegisteredReadOnly() {
        val server = spendingServer(tools)
        assertEquals(tools.all.map { it.name }.toSet(), server.tools.keys)
        for ((name, registered) in server.tools) {
            val annotations = registered.tool.annotations
            assertEquals(true, annotations?.readOnlyHint, name)
            assertEquals(false, annotations?.destructiveHint, name)
        }
    }

    @Test
    fun householdIdDefaultsToTheOnlyHousehold() = runTest {
        val outcome = tool("list_categories").call(JsonObject(emptyMap()))
        assertFalse(outcome.isError)
        assertEquals("/api/households/h1/categories", requests.last().url.encodedPath)
    }

    @Test
    fun severalHouseholdsNeedAnId() = runTest {
        households = listOf(household("h1", "Home"), household("h2", "Cottage"))
        val outcome = tool("list_accounts").call(JsonObject(emptyMap()))
        assertTrue(outcome.isError)
        assertTrue("h2 (Cottage)" in outcome.text, outcome.text)

        tool("list_accounts").call(args("householdId" to "h2"))
        assertEquals("/api/households/h2/accounts", requests.last().url.encodedPath)
    }

    @Test
    fun overviewDefaultsToThisMonth() = runTest {
        // The mock's "[]" isn't an Overview, which comes back as a tool error; only the request matters here.
        val outcome = tool("get_overview").call(JsonObject(emptyMap()))
        assertTrue(outcome.isError)
        val request = requests.last()
        assertEquals("/api/households/h1/overview", request.url.encodedPath)
        assertEquals("2026-11", request.url.parameters["month"])
    }

    @Test
    fun badMonthIsAToolError() = runTest {
        val outcome = tool("get_overview").call(args("month" to "November"))
        assertTrue(outcome.isError)
        assertEquals("month must be YYYY-MM", outcome.text)
    }

    @Test
    fun expensesDefaultToThisMonthAndPassFilters() = runTest {
        tool("list_expenses").call(args("categoryId" to "c1"))
        val params = requests.last().url.parameters
        assertEquals("2026-11-01", params["from"])
        assertEquals("2026-11-29", params["to"])
        assertEquals("c1", params["categoryId"])
        assertEquals(null, params["accountId"])
    }

    @Test
    fun expensesAreCappedAndSayWhenTruncated() = runTest {
        expenses = (1..5).map { expense("e$it") }
        val outcome = tool("list_expenses").call(args("from" to "2026-01-01", "to" to "2026-01-31", "limit" to 3))
        assertFalse(outcome.isError)
        val body = ApiJson.parseToJsonElement(outcome.text).jsonObject
        assertEquals(3, body["count"]!!.jsonPrimitive.int)
        assertTrue(body["truncated"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("e1", "e2", "e3"), body["expenses"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
    }

    @Test
    fun reversedRangeIsAToolError() = runTest {
        val outcome = tool("list_expenses").call(args("from" to "2026-02-01", "to" to "2026-01-01"))
        assertTrue(outcome.isError)
        assertTrue(requests.none { it.url.encodedPath.endsWith("/expenses") })
    }

    @Test
    fun apiErrorsComeBackAsToolErrors() = runTest {
        val outcome = tool("list_members").call(args("householdId" to "missing"))
        assertTrue(outcome.isError)
        assertEquals("The API answered 404 (not_found: Household not found)", outcome.text)
    }

    private fun tool(name: String) = tools.all.single { it.name == name }

    private fun args(vararg pairs: Pair<String, Any>) = JsonObject(
        pairs.associate { (key, value) -> key to if (value is Int) JsonPrimitive(value) else JsonPrimitive(value.toString()) },
    )

    private fun household(id: String, name: String) =
        Household(id, name, "CZK", HouseholdRole.OWNER, debtsFrom = null, jointFunding = JointFunding.POT)

    private fun expense(id: String) = Expense(
        id = id, date = LocalDate(2026, 1, 15), amountMinor = 12_300, merchantId = null, merchant = "Shop",
        categoryId = null, accountId = null, paidByUserId = null, notes = "", version = 1, tripId = null,
        originalAmountMinor = null, originalCurrency = null, split = null, createsDebt = false, debts = emptyList(),
        lines = emptyList(), refundOfId = null, refundedMinor = 0,
    )
}

private fun io.ktor.client.engine.mock.MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
