package dev.spendingtracker.mcp

import dev.spendingtracker.shared.ApiJson
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalance
import dev.spendingtracker.shared.api.AccountKind
import dev.spendingtracker.shared.api.AccountStatus
import dev.spendingtracker.shared.api.AccountValue
import dev.spendingtracker.shared.api.AccountValueSource
import dev.spendingtracker.shared.api.BankFeed
import dev.spendingtracker.shared.api.BankInstitution
import dev.spendingtracker.shared.api.FeedBalance
import dev.spendingtracker.shared.api.Forecast
import dev.spendingtracker.shared.api.GoalAccount
import dev.spendingtracker.shared.api.GoalsOverview
import dev.spendingtracker.shared.api.FeedSyncResult
import dev.spendingtracker.shared.api.SyncResult
import dev.spendingtracker.shared.api.Merchant
import dev.spendingtracker.shared.api.OrderMail
import dev.spendingtracker.shared.api.OrderMailStatus
import dev.spendingtracker.shared.api.OrderMailbox
import dev.spendingtracker.shared.api.Trip
import dev.spendingtracker.shared.api.Want
import dev.spendingtracker.shared.api.WantFit
import dev.spendingtracker.shared.api.WantStatus
import dev.spendingtracker.shared.api.WantsOverview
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
import kotlinx.serialization.json.JsonArray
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

private const val H1 = "00000000-0000-0000-0000-0000000000a1"
private const val H2 = "00000000-0000-0000-0000-0000000000a2"
private const val MISSING = "00000000-0000-0000-0000-0000000000ff"
private const val ACCOUNT = "00000000-0000-0000-0000-0000000000c1"
private const val FEED = "00000000-0000-0000-0000-0000000000e1"
private const val TRIP = "00000000-0000-0000-0000-0000000000d1"

class SpendingToolsTest {
    private val today = LocalDate(2026, 11, 29)
    private val requests = mutableListOf<HttpRequestData>()
    private var households = listOf(household(H1, "Home"))
    private var expenses = emptyList<Expense>()

    private var feedsFail = false

    /** Answers like the API: households, expenses, and an empty list for every other GET. */
    private val engine = MockEngine { request ->
        requests += request
        val path = request.url.encodedPath
        when {
            path == "/api/households" -> json(ApiJson.encodeToString(households))
            path.endsWith("/expenses") -> json(ApiJson.encodeToString(expenses))
            path.endsWith("/merchants") -> json(ApiJson.encodeToString(listOf(
                Merchant("m1", "Albert", null, 1, 120_000, 12, LocalDate(2026, 11, 20)),
                Merchant("m2", "Lidl", null, 1, 80_000, 9, LocalDate(2026, 11, 22)),
                Merchant("m3", "Albert Heijn", null, 1, 5_000, 1, LocalDate(2025, 6, 2)),
            )))
            path.endsWith("/order-mail") -> json(ApiJson.encodeToString(OrderMailbox(true, "orders@shop.example", null, "", listOf(
                OrderMail("om1", "imap", "objednavky@shop.example", "Order 1", "2026-11-28T10:00:00Z", OrderMailStatus.IMPORTED, "", "o1", "Shop order 1", emptyList()),
                OrderMail("om2", "imap", "forwarding@mail.example", "Confirm forwarding", "2026-11-27T10:00:00Z", OrderMailStatus.UNRECOGNISED, "", null, null, listOf("Your code is 123456")),
            ))))
            path.endsWith("/sync") ->
                json(ApiJson.encodeToString(SyncResult(listOf(FeedSyncResult(FEED, "Joint", "synced", 1, 23, 0, "1 new row, 23 already here.")))))
            path.endsWith("/bank-feeds") && feedsFail ->
                json(ApiJson.encodeToString(ApiError("internal", "Broken")), HttpStatusCode.InternalServerError)
            path.endsWith("/bank-feeds") -> json(ApiJson.encodeToString(listOf(feed(FEED))))
            path.endsWith("/forecast") -> json(ApiJson.encodeToString(Forecast(500_000, emptyList(), emptyList(), "2027-03", null, 4_000, 6, emptyList(), emptyList())))
            path.endsWith("/wants") -> json(ApiJson.encodeToString(
                WantsOverview(
                    listOf(
                        Want("w1", "Radar", "https://shop.cz/r", "", "Shop", 3_000, null, null, "", WantStatus.WANTED, 1, WantFit.LATER, "2027-06"),
                        Want("w2", "Lamp", "", "", "", 500, null, null, "", WantStatus.BOUGHT, 2, null, null),
                    ),
                    1_000, null, 3_000, WantFit.LATER, "2027-06", true, true,
                ),
            ))
            path.endsWith("/goals") -> json(ApiJson.encodeToString(
                GoalsOverview(emptyList(), 500_000, 300_000, 200_000, 5_900, 40_000, listOf(GoalAccount(ACCOUNT, 500_000, 300_000, 200_000))),
            ))
            path.endsWith("/trips") -> json(ApiJson.encodeToString(listOf(Trip(TRIP, "Alps", LocalDate(2026, 2, 1), LocalDate(2026, 2, 8), "", 1, 0, 0))))
            path.endsWith("/assets/accounts") ->
                json(ApiJson.encodeToString(listOf(AccountValue(ACCOUNT, 123_400, AccountValueSource.BANK, LocalDate(2026, 11, 28)))))
            path.endsWith("/accounts") -> json(ApiJson.encodeToString(listOf(account(ACCOUNT, "Current"))))
            path.endsWith("/balances") ->
                json(ApiJson.encodeToString(listOf(AccountBalance("b1", ACCOUNT, LocalDate(2026, 10, 1), 100_000, "", 1))))
            path.startsWith("/api/households/$MISSING/") ->
                json(ApiJson.encodeToString(ApiError("not_found", "Household not found")), HttpStatusCode.NotFound)
            else -> json("[]")
        }
    }

    private val tools = SpendingTools(SpendingApi(ApiClient("http://localhost:8080", FixedTokenStore("tok"), engine))) { today }

    @AfterTest
    fun onlyGetsAndSyncs() {
        // Whatever a test did, nothing but GETs and one feed's sync reached the API.
        val writes = requests.filter { it.method != HttpMethod.Get }.map { "${it.method.value} ${it.url.encodedPath}" }
        assertEquals(emptyList(), writes - "POST /api/households/$H1/bank-feeds/$FEED/sync")
        assertTrue(requests.all { it.headers[HttpHeaders.Authorization] == "Bearer tok" })
    }

    @Test
    fun everyToolButTheSyncIsRegisteredReadOnly() {
        val server = spendingServer(tools)
        assertEquals(tools.all.map { it.name }.toSet(), server.tools.keys)
        for ((name, registered) in server.tools) {
            val annotations = registered.tool.annotations
            assertEquals(name != "sync_bank_feed", annotations?.readOnlyHint, name)
            assertEquals(false, annotations?.destructiveHint, name)
        }
    }

    @Test
    fun householdIdDefaultsToTheOnlyHousehold() = runTest {
        val outcome = tool("list_categories").call(JsonObject(emptyMap()))
        assertFalse(outcome.isError)
        assertEquals("/api/households/$H1/categories", requests.last().url.encodedPath)
    }

    @Test
    fun severalHouseholdsNeedAnId() = runTest {
        households = listOf(household(H1, "Home"), household(H2, "Cottage"))
        val outcome = tool("list_accounts").call(JsonObject(emptyMap()))
        assertTrue(outcome.isError)
        assertTrue("$H2 (Cottage)" in outcome.text, outcome.text)

        tool("list_accounts").call(args("householdId" to H2))
        assertEquals("/api/households/$H2/accounts", requests.last().url.encodedPath)
    }

    @Test
    fun overviewDefaultsToThisMonth() = runTest {
        // The mock's "[]" isn't an Overview, which comes back as a tool error; only the request matters here.
        val outcome = tool("get_overview").call(JsonObject(emptyMap()))
        assertTrue(outcome.isError)
        val request = requests.last()
        assertEquals("/api/households/$H1/overview", request.url.encodedPath)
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
        val outcome = tool("list_members").call(args("householdId" to MISSING))
        assertTrue(outcome.isError)
        assertEquals("The API answered 404 (not_found: Household not found)", outcome.text)
    }

    @Test
    fun tripExpensesHaveNoDefaultRange() = runTest {
        val outcome = tool("list_expenses").call(args("tripId" to TRIP))
        assertFalse(outcome.isError, outcome.text)
        val params = requests.last().url.parameters
        assertEquals(TRIP, params["tripId"])
        assertEquals(null, params["from"])
        assertEquals(null, params["to"])
    }

    @Test
    fun incomeDefaultsToThisMonthAndPassesFilters() = runTest {
        val outcome = tool("list_income").call(args("recipientUserId" to "u1"))
        assertFalse(outcome.isError, outcome.text)
        val request = requests.last()
        assertEquals("/api/households/$H1/income", request.url.encodedPath)
        assertEquals("2026-11-01", request.url.parameters["from"])
        assertEquals("2026-11-29", request.url.parameters["to"])
        assertEquals("u1", request.url.parameters["recipientUserId"])
    }

    @Test
    fun balancesNameTheirAccountsAndOneAccountBringsItsChecks() = runTest {
        val all = ApiJson.parseToJsonElement(tool("get_balances").call(JsonObject(emptyMap())).text).jsonObject
        val balance = all["balances"]!!.jsonArray.single().jsonObject
        assertEquals("Current", balance["name"]!!.jsonPrimitive.content)
        assertEquals(123_400, balance["valueMinor"]!!.jsonPrimitive.int)
        assertEquals(null, all["checks"])

        val one = ApiJson.parseToJsonElement(tool("get_balances").call(args("accountId" to ACCOUNT)).text).jsonObject
        assertEquals("/api/households/$H1/accounts/$ACCOUNT/balances", requests.last().url.encodedPath)
        assertEquals(1, one["checks"]!!.jsonArray.size)
    }

    @Test
    fun idsThatGoIntoAPathMustBeIds() = runTest {
        for ((toolName, argument) in listOf("list_members" to "householdId", "get_balances" to "accountId")) {
            val outcome = tool(toolName).call(args(argument to "../../auth/me"))
            assertTrue(outcome.isError, toolName)
            assertEquals("Not an id: ../../auth/me", outcome.text)
        }
        assertTrue(requests.none { "auth" in it.url.encodedPath })
    }

    @Test
    fun inboxDefaultsToPendingRows() = runTest {
        val outcome = tool("list_inbox").call(JsonObject(emptyMap()))
        assertFalse(outcome.isError, outcome.text)
        val request = requests.last()
        assertEquals("/api/households/$H1/bank-rows", request.url.encodedPath)
        assertEquals("pending", request.url.parameters["status"])

        assertTrue(tool("list_inbox").call(args("status" to "everything")).isError)
    }

    @Test
    fun assetsComeWithTheirSummary() = runTest {
        // The mock's "[]" isn't an AssetSummary: a tool error, but both reads are what's asked for.
        tool("list_assets").call(JsonObject(emptyMap()))
        assertEquals("/api/households/$H1/assets/summary", requests.last().url.encodedPath)
    }

    @Test
    fun merchantsCanBeSearchedByName() = runTest {
        val body = ApiJson.parseToJsonElement(tool("list_merchants").call(args("query" to "albert")).text).jsonObject
        assertEquals(listOf("Albert", "Albert Heijn"), body["merchants"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
    }

    @Test
    fun spendingReportPassesEveryFilterAndToday() = runTest {
        tool("get_spending_report").call(
            JsonObject(
                mapOf(
                    "from" to JsonPrimitive("2026-01-01"),
                    "categoryId" to JsonPrimitive("c1"),
                    "excludeCategoryIds" to JsonArray(listOf(JsonPrimitive("c2"), JsonPrimitive("c3"))),
                    "whose" to JsonPrimitive("joint"),
                ),
            ),
        )
        val request = requests.last()
        assertEquals("/api/households/$H1/spending-report", request.url.encodedPath)
        val params = request.url.parameters
        assertEquals("2026-01-01", params["from"])
        assertEquals(null, params["to"])
        assertEquals("2026-11-29", params["today"])
        assertEquals(listOf("c2", "c3"), params.getAll("excludeCategoryId"))
        assertEquals("joint", params["whose"])
    }

    @Test
    fun recurringIsAsOfToday() = runTest {
        tool("get_recurring").call(JsonObject(emptyMap()))
        assertEquals("2026-11-29", requests.last().url.parameters["today"])
    }

    @Test
    fun goalsAreAsOfTodayWithWhatIsUnassigned() = runTest {
        val outcome = tool("get_goals").call(JsonObject(emptyMap()))
        assertFalse(outcome.isError, outcome.text)
        assertEquals("2026-11-29", requests.last().url.parameters["today"])
        assertTrue("\"unassignedMinor\":200000" in outcome.text, outcome.text)
    }

    @Test
    fun theForecastIsFromTodayAndKeepsToFiveYears() = runTest {
        val outcome = tool("get_forecast").call(args("months" to 500))
        assertFalse(outcome.isError, outcome.text)
        assertEquals("2026-11-29" to "60", requests.last().url.parameters.let { it["today"] to it["months"] })
        assertTrue("\"shortMonth\":\"2027-03\"" in outcome.text, outcome.text)
        tool("get_forecast").call(JsonObject(emptyMap()))
        assertEquals("12", requests.last().url.parameters["months"])
    }

    @Test
    fun wantsAreTheWantedOnesUnlessAsked() = runTest {
        val wanted = tool("list_wants").call(JsonObject(emptyMap()))
        assertFalse(wanted.isError, wanted.text)
        assertEquals("2026-11-29", requests.last().url.parameters["today"])
        assertTrue("Radar" in wanted.text && "\"fitMonth\":\"2027-06\"" in wanted.text && "Lamp" !in wanted.text, wanted.text)
        assertTrue("Lamp" in tool("list_wants").call(args("status" to "bought")).text)
        assertTrue(tool("list_wants").call(args("status" to "maybe")).isError)
    }

    @Test
    fun transfersDefaultToThisMonth() = runTest {
        val outcome = tool("list_transfers").call(args("accountId" to ACCOUNT))
        assertFalse(outcome.isError, outcome.text)
        val params = requests.last().url.parameters
        assertEquals("2026-11-01" to "2026-11-29", params["from"] to params["to"])
        assertEquals(ACCOUNT, params["accountId"])
    }

    @Test
    fun ordersCanBeOnlyTheUnmatchedOnes() = runTest {
        tool("list_orders").call(JsonObject(mapOf("unmatched" to JsonPrimitive(true))))
        assertEquals("true", requests.last().url.parameters["unmatched"])
        tool("list_orders").call(JsonObject(emptyMap()))
        assertEquals(null, requests.last().url.parameters["unmatched"])
        assertTrue(tool("list_orders").call(args("unmatched" to "maybe")).isError)
    }

    @Test
    fun ordersPassTheBankRowFilter() = runTest {
        tool("list_orders").call(args("bankRowId" to "r1"))
        assertEquals("r1", requests.last().url.parameters["bankRowId"])
    }

    @Test
    fun mailboxLeavesEmailTextOutUnlessAsked() = runTest {
        val plain = tool("get_order_mailbox").call(JsonObject(emptyMap()))
        assertFalse(plain.isError, plain.text)
        assertEquals("/api/households/$H1/order-mail", requests.last().url.encodedPath)
        assertFalse("123456" in plain.text)
        val mails = ApiJson.parseToJsonElement(plain.text).jsonObject["mails"]!!.jsonArray
        assertEquals(2, mails.size)

        val withText = tool("get_order_mailbox").call(JsonObject(mapOf("includePreview" to JsonPrimitive(true), "status" to JsonPrimitive("unrecognised"))))
        val only = ApiJson.parseToJsonElement(withText.text).jsonObject["mails"]!!.jsonArray.single().jsonObject
        assertEquals("om2", only["id"]!!.jsonPrimitive.content)
        assertTrue("123456" in withText.text)

        assertTrue(tool("get_order_mailbox").call(args("status" to "spam")).isError)
    }

    @Test
    fun assetDetailsReadAllThreeAndNeedAnId() = runTest {
        val asset = "00000000-0000-0000-0000-0000000000e1"
        val outcome = tool("get_asset_details").call(args("assetId" to asset))
        assertFalse(outcome.isError, outcome.text)
        assertEquals(
            listOf("contributions", "valuations", "fees").map { "/api/households/$H1/assets/$asset/$it" },
            requests.takeLast(3).map { it.url.encodedPath },
        )
        assertTrue(tool("get_asset_details").call(JsonObject(emptyMap())).isError)
        assertEquals("Not an id: ../bank-feeds", tool("get_asset_details").call(args("assetId" to "../bank-feeds")).text)
    }

    @Test
    fun activityChecksItsFilters() = runTest {
        tool("list_activity").call(JsonObject(mapOf("entity" to JsonPrimitive("expense"), "before" to JsonPrimitive(900), "limit" to JsonPrimitive(10))))
        val params = requests.last().url.parameters
        assertEquals(Triple("expense", "900", "10"), Triple(params["entity"], params["before"], params["limit"]))
        assertTrue(tool("list_activity").call(args("entity" to "password")).isError)
        assertTrue(tool("list_activity").call(args("limit" to 500)).isError)
    }

    @Test
    fun syncReadsOneFeedAndSaysWhatIsLeft() = runTest {
        val outcome = tool("sync_bank_feed").call(args("feedId" to FEED))
        assertFalse(outcome.isError, outcome.text)
        assertEquals(1, requests.count { it.method == HttpMethod.Post })
        val answer = ApiJson.parseToJsonElement(outcome.text).jsonObject
        assertEquals("synced", answer["status"]!!.jsonPrimitive.content)
        assertEquals(1, answer["added"]!!.jsonPrimitive.int)
        assertEquals(31_494, answer["balance"]!!.jsonObject["amountMinor"]!!.jsonPrimitive.int)
        assertEquals("2026-11-29", answer["lastDate"]!!.jsonPrimitive.content)
        assertEquals(2, answer["syncsLeftToday"]!!.jsonPrimitive.int)
    }

    @Test
    fun syncNeedsAFeedId() = runTest {
        assertTrue(tool("sync_bank_feed").call(JsonObject(emptyMap())).isError)
        assertEquals("Not an id: ../../inbox-rules", tool("sync_bank_feed").call(args("feedId" to "../../inbox-rules")).text)
        assertTrue(requests.none { it.method == HttpMethod.Post })
    }

    @Test
    fun aSyncThatWorkedIsNotReportedAsFailed() = runTest {
        feedsFail = true
        val outcome = tool("sync_bank_feed").call(args("feedId" to FEED))
        assertFalse(outcome.isError, outcome.text)
        assertTrue("\"synced\"" in outcome.text)
        assertFalse("syncsLeftToday" in outcome.text)
    }

    private fun tool(name: String) = tools.all.single { it.name == name }

    private fun args(vararg pairs: Pair<String, Any>) = JsonObject(
        pairs.associate { (key, value) -> key to if (value is Int) JsonPrimitive(value) else JsonPrimitive(value.toString()) },
    )

    private fun household(id: String, name: String) =
        Household(id, name, "CZK", HouseholdRole.OWNER, debtsFrom = null, jointFunding = JointFunding.POT)

    private fun account(id: String, name: String) = Account(id, name, ownerUserId = null, status = AccountStatus.ACTIVE, version = 1, kind = AccountKind.BANK, iban = null)

    private fun feed(id: String) = BankFeed(
        id = id, accountId = ACCOUNT, name = "Joint", institution = BankInstitution.REVOLUT, source = "gocardless", iban = null,
        currency = "CZK", importFrom = null, version = 1, rowCount = 88, pendingCount = 28, lastDate = LocalDate(2026, 11, 29),
        connectionId = "c1", lastSyncedAt = null, syncsToday = 2,
        balance = FeedBalance(31_494, "CZK", "2026-11-29T17:00:00Z", LocalDate(2026, 11, 29), "interimAvailable"),
    )

    private fun expense(id: String, tripId: String? = null) = Expense(
        id = id, date = LocalDate(2026, 1, 15), amountMinor = 12_300, merchantId = null, merchant = "Shop",
        categoryId = null, accountId = null, paidByUserId = null, notes = "", version = 1, tripId = tripId,
        originalAmountMinor = null, originalCurrency = null, split = null, createsDebt = false, debts = emptyList(),
        lines = emptyList(), refundOfId = null, refundedMinor = 0,
    )
}

private fun io.ktor.client.engine.mock.MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
