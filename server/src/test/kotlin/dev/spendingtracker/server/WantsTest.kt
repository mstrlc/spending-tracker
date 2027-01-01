package dev.spendingtracker.server

import dev.spendingtracker.server.market.CzkRate
import dev.spendingtracker.server.want.Fit
import dev.spendingtracker.server.want.FreeMoney
import dev.spendingtracker.server.want.ProductPages
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalanceInput
import dev.spendingtracker.shared.api.AccountInput
import dev.spendingtracker.shared.api.ActivityPage
import dev.spendingtracker.shared.api.ForecastMonth
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalInput
import dev.spendingtracker.shared.api.PlannedItemInput
import dev.spendingtracker.shared.api.PlannedKind
import dev.spendingtracker.shared.api.Want
import dev.spendingtracker.shared.api.WantFit
import dev.spendingtracker.shared.api.WantInput
import dev.spendingtracker.shared.api.WantPreview
import dev.spendingtracker.shared.api.WantPreviewInput
import dev.spendingtracker.shared.api.WantStatus
import dev.spendingtracker.shared.api.WantsOverview
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class WantsTest {
    private fun months(vararg free: Long) = free.mapIndexed { i, minor ->
        ForecastMonth("2027-0${i + 1}", 0, 0, 0, 0, 0, 0, minor, null, null, 0, minor)
    }

    @Test
    fun somethingFitsOnceEveryLaterMonthAllowsIt() {
        // February dips, so 500 today would leave the goals short then; from March on it's there for good.
        val free = FreeMoney(800, months(700, 300, 500, 900))
        assertEquals(300, free.nowMinor)
        assertEquals("2027-02", free.lowestMonth)
        assertEquals(Fit(WantFit.NOW), free.fits(300))
        assertEquals(Fit(WantFit.LATER, "2027-03"), free.fits(500))
        assertEquals(Fit(WantFit.LATER, "2027-04"), free.fits(501))
        assertEquals(Fit(WantFit.NOT_WITHIN_YEAR), free.fits(901))
    }

    @Test
    fun todayCountsToo() {
        val free = FreeMoney(100, months(600, 700))
        assertEquals(100L to null, free.nowMinor to free.lowestMonth)
        assertEquals(Fit(WantFit.LATER, "2027-01"), free.fits(600))
        // Goals that claim too much leave nothing, not less than nothing.
        assertEquals(0, FreeMoney(-50, months(-20)).nowMinor)
        assertEquals(Fit(WantFit.NOT_WITHIN_YEAR), FreeMoney(-50, months(-20)).fits(1))
    }

    private suspend fun HttpClient.wants(h: String, today: String = "2027-01-10"): WantsOverview = get("/api/households/$h/wants?today=$today").body()

    @Test
    fun wantsAreJudgedAgainstTheGoals() = apiTest {
        val alice = newClient()
        val me = alice.signup("alice@example.com", "Alice")
        val h = alice.createHousehold("Home").id
        suspend fun add(input: WantInput): Want =
            alice.post("/api/households/$h/wants?today=2027-01-10") { setBody(input) }.also { assertEquals(HttpStatusCode.Created, it.status) }.body()

        // No balance: nothing can be said.
        val radar = add(WantInput("  Radar ", url = "https://shop.cz/radar", shop = "Shop", priceMinor = 3_000, ownerUserId = me.id))
        assertEquals("Radar", radar.name)
        assertNull(radar.fit)
        assertNull(alice.wants(h).freeMinor)

        val account: Account = alice.post("/api/households/$h/accounts") { setBody(AccountInput("Current")) }.body()
        alice.post("/api/households/$h/accounts/${account.id}/balances") { setBody(AccountBalanceInput(LocalDate(2027, 1, 1), 10_000)) }
            .also { assertTrue(it.status.value < 300, it.status.toString()) }
        add(WantInput("Espresso machine", priceMinor = 9_000))
        add(WantInput("Something"))
        alice.wants(h).let { all ->
            assertEquals(listOf("Something", "Espresso machine", "Radar"), all.wants.map { it.name })
            assertEquals(listOf(null, WantFit.NOW, WantFit.NOW), all.wants.map { it.fit })
            // Each fits alone, but not all of them.
            assertEquals(12_000L to WantFit.NOT_WITHIN_YEAR, all.totalMinor to all.totalFit)
            assertEquals(false to false, all.hasGoals to all.hasPlannedIncome)
        }

        alice.post("/api/households/$h/goals?today=2027-01-10") {
            setBody(GoalInput("Wedding", targetMinor = 8_000, allocations = listOf(GoalAllocation(null, 8_000))))
        }.also { assertEquals(HttpStatusCode.Created, it.status) }
        alice.post("/api/households/$h/planned-items") {
            setBody(PlannedItemInput(PlannedKind.INCOME, "Salary", 1_000, LocalDate(2027, 2, 5), intervalMonths = 1))
        }.also { assertEquals(HttpStatusCode.Created, it.status) }
        alice.wants(h).let { all ->
            assertEquals(2_000, all.freeMinor)
            val byName = all.wants.associateBy { it.name }
            assertEquals(WantFit.LATER to "2027-02", byName.getValue("Radar").let { it.fit to it.fitMonth })
            assertEquals(WantFit.LATER to "2027-08", byName.getValue("Espresso machine").let { it.fit to it.fitMonth })
            assertEquals(WantFit.LATER to "2027-11", all.totalFit to all.totalFitMonth)
            assertEquals(true to true, all.hasGoals to all.hasPlannedIncome)
        }

        // Bought: it's out of the sums and last in the list.
        val bought: Want = alice.put("/api/households/$h/wants/${radar.id}?today=2027-01-10") {
            setBody(WantInput("Radar", priceMinor = 3_000, status = WantStatus.BOUGHT, version = radar.version))
        }.body()
        assertEquals(Triple(WantStatus.BOUGHT, null, 2), Triple(bought.status, bought.fit, bought.version))
        alice.wants(h).let { assertEquals("Radar" to 9_000L, it.wants.last().name to it.totalMinor) }

        alice.put("/api/households/$h/wants/${radar.id}") { setBody(WantInput("Radar", version = 1)) }.assertError(HttpStatusCode.Conflict, "version_conflict")
        alice.delete("/api/households/$h/wants/${radar.id}?version=1").assertError(HttpStatusCode.Conflict, "version_conflict")
        assertEquals(HttpStatusCode.NoContent, alice.delete("/api/households/$h/wants/${radar.id}?version=2").status)
        val activity: ActivityPage = alice.get("/api/households/$h/activity?entity=want").body()
        assertEquals("Radar", activity.entries.first().label)
    }

    @Test
    fun badWantsAndStrangersAreRefused() = apiTest {
        val alice = newClient()
        alice.signup("alice@example.com", "Alice")
        val h = alice.createHousehold("Home").id
        val bob = newClient()
        val stranger = bob.signup("bob@example.com", "Bob")
        suspend fun post(input: WantInput) = alice.post("/api/households/$h/wants") { setBody(input) }
        post(WantInput(" ")).let { assertEquals(HttpStatusCode.BadRequest, it.status) }
        post(WantInput("A", url = "javascript:alert(1)")).assertError(HttpStatusCode.BadRequest, "invalid_url")
        post(WantInput("A", imageUrl = "data:text/html,x")).assertError(HttpStatusCode.BadRequest, "invalid_url")
        post(WantInput("A", priceMinor = 0)).assertError(HttpStatusCode.BadRequest, "invalid_amount")
        post(WantInput("A", ownerUserId = stranger.id)).assertError(HttpStatusCode.BadRequest, "invalid_member")
        post(WantInput("A", categoryId = stranger.id)).assertError(HttpStatusCode.BadRequest, "invalid_category")
        assertEquals(HttpStatusCode.NotFound, bob.get("/api/households/$h/wants").status)
        assertEquals(HttpStatusCode.NotFound, bob.post("/api/households/$h/wants/preview") { setBody(WantPreviewInput("https://shop.cz")) }.status)
    }

    private val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
    private val shops = ProductPages(MockEngine { request ->
        val html = when (request.url.host) {
            "shop.de" -> """<title>Helmet</title><meta property="product:price:amount" content="100"><meta property="product:price:currency" content="EUR">"""
            "shop.cz" -> """<title>Radar</title><meta property="product:price:amount" content="3 349">"""
            else -> """<title>Lamp</title><meta property="product:price:amount" content="5">"""
        }
        respond(html, headers = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"))
    })

    @Test
    fun aLinkFillsInAWant() = apiTest(market = FakeMarketData(rates = listOf(CzkRate("EUR", today, 25.toBigDecimal()))), productPages = shops) {
        val alice = newClient()
        alice.signup("alice@example.com", "Alice")
        val h = alice.createHousehold("Home").id
        suspend fun preview(url: String): WantPreview = alice.post("/api/households/$h/wants/preview") { setBody(WantPreviewInput(url)) }.body()
        preview("https://shop.cz/radar").let { assertEquals(listOf("Radar", 334_900L, null, null), listOf(it.name, it.priceMinor, it.originalPriceMinor, it.originalCurrency)) }
        preview("https://shop.de/helmet").let { assertEquals(listOf("Helmet", 250_000L, 10_000L, "EUR"), listOf(it.name, it.priceMinor, it.originalPriceMinor, it.originalCurrency)) }
        // Without a currency a price could be anything, so it isn't guessed.
        assertNull(preview("https://shop.com/lamp").priceMinor)
        alice.post("/api/households/$h/wants/preview") { setBody(WantPreviewInput("http://192.168.1.1/")) }.assertError(HttpStatusCode.BadRequest, "unreadable_page")
        assertEquals(0, alice.wants(h).wants.size)
    }
}
