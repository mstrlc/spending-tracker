package dev.spendingtracker.server

import dev.spendingtracker.server.asset.Prices
import dev.spendingtracker.server.market.CzkRate
import dev.spendingtracker.server.market.SecurityInfo
import dev.spendingtracker.shared.api.ContributionInput
import dev.spendingtracker.shared.api.FeeInput
import dev.spendingtracker.shared.api.HistoryPoint
import dev.spendingtracker.shared.api.Asset
import dev.spendingtracker.shared.api.AssetHistory
import dev.spendingtracker.shared.api.AssetInput
import dev.spendingtracker.shared.api.AssetKind
import dev.spendingtracker.shared.api.SecurityMatch
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import java.math.BigDecimal
import java.util.TreeMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

class MarketValuationTest {
    private fun market() = FakeMarketData(
        securities = mapOf(
            security(
                "VWCE.DE", "Vanguard FTSE All-World", "EUR",
                LocalDate(2026, 1, 15) to "100", LocalDate(2026, 2, 27) to "110", LocalDate(2026, 3, 31) to "120",
            ),
        ),
        rates = listOf(
            CzkRate("EUR", LocalDate(2026, 1, 2), BigDecimal("25")),
            CzkRate("EUR", LocalDate(2026, 3, 31), BigDecimal("24")),
        ),
    )

    @Test
    fun holdingFollowingASecurityIsValuedAtTheLatestCloseInTheHouseholdCurrency() {
        val market = market()
        apiTest(market) {
            val client = newClient().also { it.signup() }
            val household = "/api/households/${client.createHousehold(currency = "CZK").id}"

            assertEquals(
                listOf("VWCE.DE"),
                client.get("/api/securities/search?q=all-world").body<List<SecurityMatch>>().map { it.symbol },
            )
            client.post("$household/assets") { setBody(AssetInput("Nope", symbol = "NOPE.DE")) }
                .assertError(HttpStatusCode.BadRequest, "invalid_symbol")
            // Only market kinds follow a security.
            client.post("$household/assets") { setBody(AssetInput("Car", kind = AssetKind.VEHICLE, symbol = "VWCE.DE")) }
                .assertError(HttpStatusCode.BadRequest, "symbol_not_market")

            val fund = client.post("$household/assets") { setBody(AssetInput("World", symbol = " vwce.de ")) }.body<Asset>()
            assertEquals("VWCE.DE", fund.security?.symbol)
            assertEquals("EUR", fund.security?.currency)
            assertEquals(120.0, fund.security?.close)

            val contributions = "$household/assets/${fund.id}/contributions"
            // 1 share at €100 when the euro was 25 CZK.
            client.post(contributions) { setBody(ContributionInput(LocalDate(2026, 1, 15), 250_000, quantity = 1.0)) }
            client.post(contributions) { setBody(ContributionInput(LocalDate(2026, 2, 1), 100, quantity = -1.0)) }
                .assertError(HttpStatusCode.BadRequest, "invalid_quantity")

            val held = client.get("$household/assets").body<List<Asset>>().single()
            assertTrue(held.marketValued)
            assertEquals(1.0, held.shares)
            // 1 × €120 × 24 CZK.
            assertEquals(288_000, held.valueMinor)
            assertEquals(38_000, held.gainMinor)
            assertEquals(LocalDate(2026, 3, 31), held.valuedOn)

            // A commission was paid on top of the share: money put in that the worth doesn't hold.
            client.post("$household/assets/${fund.id}/fees") { setBody(FeeInput(LocalDate(2026, 1, 15), 3_100)) }
            val charged = client.get("$household/assets").body<List<Asset>>().single()
            assertEquals(253_100L to 288_000L, charged.contributedMinor to charged.valueMinor)
            assertEquals(34_900L to 3_100L, charged.gainMinor to charged.feesMinor)

            // Money recorded without shares counts at cost on top.
            client.post(contributions) { setBody(ContributionInput(LocalDate(2026, 2, 10), 10_000)) }
            val history = client.get("$household/assets/history").body<AssetHistory>().points
            assertEquals(
                listOf(
                    HistoryPoint(LocalDate(2026, 1, 31), 253_100, 250_000),
                    HistoryPoint(LocalDate(2026, 2, 28), 263_100, 285_000),
                    HistoryPoint(LocalDate(2026, 3, 31), 263_100, 298_000),
                ),
                history.take(3),
            )
            assertEquals(298_000, history.last().valueMinor)

            // Prices fetched once on registration (plus the lookup of NOPE.DE), the fixings once per year from the
            // first contribution to today, and nothing again while fresh.
            assertEquals(2, market.historyCalls)
            val thisYear = Clock.System.todayIn(TimeZone.currentSystemDefault()).year
            assertEquals((2026..thisYear).toList(), market.rateYears.sorted())
        }
    }

    @Test
    fun crossesCurrenciesThroughCzk() {
        val prices = Prices(
            householdCurrency = "EUR",
            securities = mapOf("SPY" to SecurityInfo("SPY", "S&P 500", "NYSE", "USD")),
            closes = mapOf("SPY" to TreeMap(mapOf(LocalDate(2026, 3, 2) to BigDecimal("500")))),
            czk = mapOf(
                "USD" to TreeMap(mapOf(LocalDate(2026, 3, 2) to BigDecimal("20"))),
                "EUR" to TreeMap(mapOf(LocalDate(2026, 3, 2) to BigDecimal("25"))),
            ),
        )
        // 2 × $500 at 0.8 EUR to the dollar, on the Saturday after.
        assertEquals(80_000, prices.value("SPY", BigDecimal(2), LocalDate(2026, 3, 7))?.valueMinor)
        assertEquals(null, prices.value("SPY", BigDecimal(2), LocalDate(2026, 3, 1)))
    }
}
