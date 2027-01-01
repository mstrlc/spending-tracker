package dev.spendingtracker.server

import dev.spendingtracker.server.forecast.Dues
import dev.spendingtracker.server.forecast.ForecastInputs
import dev.spendingtracker.server.forecast.GoalPlan
import dev.spendingtracker.server.forecast.PastRecurring
import dev.spendingtracker.server.forecast.PlannedOut
import dev.spendingtracker.server.forecast.median
import dev.spendingtracker.server.forecast.otherSpending
import dev.spendingtracker.server.forecast.project
import dev.spendingtracker.server.forecast.spread
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalanceInput
import dev.spendingtracker.shared.api.AccountInput
import dev.spendingtracker.shared.api.ActivityPage
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.Forecast
import dev.spendingtracker.shared.api.Goal
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalInput
import dev.spendingtracker.shared.api.PlannedItem
import dev.spendingtracker.shared.api.PlannedItemInput
import dev.spendingtracker.shared.api.PlannedKind
import dev.spendingtracker.shared.api.RecurringPaymentInput
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class ForecastTest {
    private val buffer = Uuid.random()
    private val wedding = Uuid.random()

    @Test
    fun theRunningMonthTakesOnlyWhatIsStillAhead() {
        val months = project(
            ForecastInputs(
                today = LocalDate(2027, 6, 15),
                startMinor = 10_000,
                cardsMinor = 300,
                otherSpendingMinor = 3_000,
                investingMinor = 500,
                investedThisMonthMinor = 400,
                // Paid on the 10th already; the other one comes on the 20th.
                recurring = listOf(Dues(1_000, LocalDate(2027, 1, 10), 1), Dues(200, LocalDate(2027, 1, 20), 1)),
                income = listOf(Dues(8_000, LocalDate(2027, 6, 15), 1)),
            ),
            count = 1,
        ).months
        assertEquals(listOf("2027-06", "2027-07"), months.map { it.month })
        val june = months[0]
        assertEquals(listOf(0L, 200L, 1_500L, 100L, 300L), listOf(june.incomeMinor, june.recurringMinor, june.otherSpendingMinor, june.investedMinor, june.cardsMinor))
        assertEquals(7_900, june.endMinor)
        assertNull(june.lowMinor)
        assertEquals(7_900L + 8_000 - 1_200 - 3_000 - 500, months[1].endMinor)
    }

    @Test
    fun datesStartStopAndRepeat() {
        val support = Dues(1, LocalDate(2027, 1, 31), 1, last = LocalDate(2027, 3, 30))
        assertEquals(LocalDate(2027, 2, 28), support.dateIn(YearMonth(2027, 2)))
        // March's would be the 31st, past the end.
        assertNull(support.dateIn(YearMonth(2027, 3)))
        assertNull(support.dateIn(YearMonth(2026, 12)))
        val yearly = Dues(1, LocalDate(2027, 3, 5), 12)
        assertNull(yearly.dateIn(YearMonth(2028, 2)))
        assertEquals(LocalDate(2028, 3, 5), yearly.dateIn(YearMonth(2028, 3)))
        assertNull(Dues(1, LocalDate(2027, 3, 5), null).dateIn(YearMonth(2028, 3)))
    }

    @Test
    fun goalsClaimByTheirPlansAndTheLastOnesRunShortFirst() {
        val projection = project(
            ForecastInputs(
                today = LocalDate(2027, 1, 31),
                startMinor = 1_000,
                income = listOf(Dues(100, LocalDate(2027, 2, 1), 1)),
                planned = listOf(
                    PlannedOut(Dues(400, LocalDate(2027, 4, 4), null), goalId = wedding),
                    PlannedOut(Dues(500, LocalDate(2027, 6, 1), null)),
                ),
                goals = listOf(GoalPlan(buffer, 600, 600, 50), GoalPlan(wedding, 400, 300, 50)),
            ),
            count = 5,
        )
        // The wedding's plan fills it by March; April's wedding is paid from it, and only its own claim goes.
        assertEquals(listOf(900L, 950L, 1_000L, 600L, 600L, 600L), projection.months.map { it.goalsMinor })
        assertEquals(listOf(1_000L, 1_100L, 1_200L, 900L, 1_000L, 600L), projection.months.map { it.endMinor })
        assertEquals(listOf(YearMonth(2027, 1), YearMonth(2027, 3)), projection.goals.map { it.reachedMonth })
        assertEquals(listOf(null, null), projection.goals.map { it.shortMonth })

        val tight = project(
            ForecastInputs(
                today = LocalDate(2027, 1, 31), startMinor = 700,
                goals = listOf(GoalPlan(buffer, 600, 600, 0), GoalPlan(wedding, 400, 50, 50)),
            ),
            count = 3,
        ).goals
        assertEquals(null to 0L, tight[0].shortMonth to tight[0].shortMinor)
        // 100, 150, then 200 claimed with 100 left after the buffer.
        assertEquals(YearMonth(2027, 3) to 100L, tight[1].shortMonth to tight[1].shortMinor)
    }

    @Test
    fun everydaySpendingLeavesOutRecurringPaymentsOnce() {
        val months = listOf(YearMonth(2026, 10), YearMonth(2026, 11), YearMonth(2026, 12))
        // Rent anchored at its latest charge, a yearly insurance paid in November, and a shop with a subscription beside purchases.
        val recurring = listOf(
            PastRecurring(3_000, 1_000, LocalDate(2026, 12, 1), 1),
            PastRecurring(600, 600, LocalDate(2026, 11, 20), 12),
            PastRecurring(900, 100, LocalDate(2026, 12, 5), 1),
        )
        assertEquals((6_000L - 3_000 - 600 - 300) / 3, otherSpending(6_000, months, recurring))
        assertEquals(0, otherSpending(0, emptyList(), recurring))
        assertEquals(100, spread(listOf(900, 1_000, 1_100)))
        assertNull(spread(listOf(900, 1_000)))
        assertEquals(8, median(listOf(8, 290_000, 8)))
    }

    @Test
    fun forecastsFromTheLedgerAndThePlans() = apiTest {
        val client = newClient().also { it.signup() }
        val household = "/api/households/${client.createHousehold(currency = "CZK").id}"
        val at = "today=2027-01-31"
        assertEquals(Forecast(null, emptyList(), emptyList(), null, null, 0, 0, emptyList(), emptyList()), client.get("$household/forecast?$at").body<Forecast>())

        val account = client.post("$household/accounts") { setBody(AccountInput("Current")) }.body<Account>()
        client.post("$household/accounts/${account.id}/balances") { setBody(AccountBalanceInput(LocalDate(2027, 1, 31), 100_000)) }
        var rent: Expense? = null
        for (month in 10..12) {
            rent = client.post("$household/expenses") { setBody(ExpenseInput(LocalDate(2026, month, 5), 10_000, "Landlord")) }.body<Expense>()
            client.post("$household/expenses") { setBody(ExpenseInput(LocalDate(2026, month, 9), 5_000, "Albert")) }
        }
        client.post("$household/recurring") { setBody(RecurringPaymentInput(rent!!.merchantId!!, 11_000, LocalDate(2026, 12, 5))) }
        val goal = client.post("$household/goals?$at") {
            setBody(GoalInput("Wedding", targetMinor = 40_000, monthlyMinor = 10_000, allocations = listOf(GoalAllocation(account.id, 20_000))))
        }.body<Goal>()

        suspend fun plan(input: PlannedItemInput) = client.post("$household/planned-items") { setBody(input) }
        val salary = plan(PlannedItemInput(PlannedKind.INCOME, "Salary", 20_000, LocalDate(2027, 2, 10), intervalMonths = 1))
            .also { assertEquals(HttpStatusCode.Created, it.status) }.body<PlannedItem>()
        plan(PlannedItemInput(PlannedKind.EXPENSE, "Wedding day", 45_000, LocalDate(2027, 4, 4), goalId = goal.id))

        val forecast = client.get("$household/forecast?$at&months=3").body<Forecast>()
        assertEquals(100_000, forecast.startMinor)
        // Landlord took 10,000 a month of the 15,000; from now on it's expected to take 11,000.
        assertEquals(5_000L to 3, forecast.otherSpendingMinor to forecast.basedOnMonths)
        val february = forecast.months[1]
        assertEquals(listOf(20_000L, 11_000L, 5_000L), listOf(february.incomeMinor, february.recurringMinor, february.otherSpendingMinor))
        // January's rent never came: missed, so not awaited.
        assertEquals(listOf(100_000L, 104_000L, 108_000L, 67_000L), forecast.months.map { it.endMinor })
        assertEquals(listOf(20_000L, 30_000L, 40_000L, 0L), forecast.months.map { it.goalsMinor })
        assertEquals("2027-03", forecast.goals.single().reachedMonth)
        assertNull(forecast.shortMonth)
        assertEquals(listOf("Salary", "Wedding day"), forecast.planned.map { it.name })

        val less = client.put("$household/planned-items/${salary.id}") {
            setBody(PlannedItemInput(PlannedKind.INCOME, "Salary", 1_000, LocalDate(2027, 2, 10), intervalMonths = 1, lastDate = LocalDate(2027, 2, 28), version = 1))
        }.body<PlannedItem>()
        val worse = client.get("$household/forecast?$at&months=12").body<Forecast>()
        // 16,000 a month goes out and April has the wedding: 8,000 left at its end, and May needs more.
        assertEquals("2027-05", worse.emptyMonth)
        client.put("$household/planned-items/${salary.id}") { setBody(PlannedItemInput(PlannedKind.INCOME, "Salary", 1, LocalDate(2027, 2, 10), version = 1)) }
            .assertError(HttpStatusCode.Conflict, "version_conflict")
        assertEquals("Salary", client.get("$household/activity?entity=planned_item").body<ActivityPage>().entries.first().label)

        // Without its goal the expense stays planned.
        client.delete("$household/goals/${goal.id}?version=${goal.version}")
        assertNull(client.get("$household/forecast?$at").body<Forecast>().planned.last().goalId)
        client.delete("$household/planned-items/${less.id}?version=${less.version}").also { assertEquals(HttpStatusCode.NoContent, it.status) }

        plan(PlannedItemInput(PlannedKind.INCOME, "Gift", 0, LocalDate(2027, 2, 1))).assertError(HttpStatusCode.BadRequest, "invalid_amount")
        plan(PlannedItemInput(PlannedKind.INCOME, "Gift", 1, LocalDate(2027, 2, 1), lastDate = LocalDate(2027, 3, 1)))
            .assertError(HttpStatusCode.BadRequest, "invalid_last_date")
        plan(PlannedItemInput(PlannedKind.INCOME, "Gift", 1, LocalDate(2027, 2, 1), goalId = goal.id)).assertError(HttpStatusCode.BadRequest, "invalid_goal")
        client.get("$household/forecast?months=61").assertError(HttpStatusCode.BadRequest, "invalid_months")

        val eve = newClient().also { it.signup(email = "eve@example.com") }
        eve.createHousehold()
        eve.get("$household/forecast").also { assertEquals(HttpStatusCode.NotFound, it.status) }
    }
}
