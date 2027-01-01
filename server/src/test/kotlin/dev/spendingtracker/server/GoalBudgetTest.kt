package dev.spendingtracker.server

import dev.spendingtracker.server.goal.GoalPayment
import dev.spendingtracker.server.goal.drawDown
import dev.spendingtracker.server.goal.expectedCost
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalanceInput
import dev.spendingtracker.shared.api.AccountInput
import dev.spendingtracker.shared.api.ActivityPage
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.Forecast
import dev.spendingtracker.shared.api.Goal
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalExpenseInput
import dev.spendingtracker.shared.api.GoalInput
import dev.spendingtracker.shared.api.GoalLine
import dev.spendingtracker.shared.api.GoalLineInput
import dev.spendingtracker.shared.api.GoalsOverview
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class GoalBudgetTest {
    @Test
    fun aLineCostsWhatIsAgreedThenWhatWasPaid() {
        assertEquals(300, expectedCost(300, null, 0, settled = false))
        assertEquals(280, expectedCost(300, 280, 100, settled = false))
        assertEquals(310, expectedCost(300, 280, 310, settled = false))
        assertEquals(250, expectedCost(300, 280, 250, settled = true))
    }

    @Test
    fun paymentsTakeFromTheirOwnAccountFirst() {
        val parts = listOf(GoalAllocation("savings", 70), GoalAllocation(null, 20), GoalAllocation("cash", 10))
        fun left(vararg payments: GoalPayment) = drawDown(parts, payments.toList()).associate { it.accountId to it.amountMinor }
        assertEquals(mapOf("savings" to 40L, null to 20L, "cash" to 10L), left(GoalPayment("savings", 30)))
        // An account nothing was assigned from: money in general, then the largest part.
        assertEquals(mapOf<String?, Long>("savings" to 65L, "cash" to 10L), left(GoalPayment("current", 25)))
        assertEquals(mapOf("savings" to 70L, null to 10L), left(GoalPayment("cash", 10), GoalPayment(null, 10)))
        assertEquals(emptyMap<String?, Long>(), left(GoalPayment("savings", 500)))
        // Refunded to another account: only what was really paid is taken.
        assertEquals(mapOf("savings" to 40L, null to 20L, "cash" to 10L), left(GoalPayment("savings", 30), GoalPayment("current", -10)))
    }

    @Test
    fun paidExpensesComeOffTheMoneyAssigned() = apiTest {
        val client = newClient().also { it.signup() }
        val household = "/api/households/${client.createHousehold(currency = "CZK").id}"
        val at = "today=2027-01-31"
        val account = client.post("$household/accounts") { setBody(AccountInput("Wedding pot")) }.body<Account>()
        client.post("$household/accounts/${account.id}/balances") { setBody(AccountBalanceInput(LocalDate(2027, 1, 31), 50_000)) }
        suspend fun goal() = client.get("$household/goals?$at").body<GoalsOverview>().goals.single()
        val goal = client.post("$household/goals?$at") {
            setBody(GoalInput("Wedding", targetMinor = 200_000, monthlyMinor = 10_000, allocations = listOf(GoalAllocation(account.id, 70_000))))
        }.body<Goal>()

        suspend fun addLine(input: GoalLineInput) = client.post("$household/goals/${goal.id}/lines") { setBody(input) }
        val venue = addLine(GoalLineInput("Venue", 100_000, agreedMinor = 90_000, dueDate = LocalDate(2027, 3, 10)))
            .also { assertEquals(HttpStatusCode.Created, it.status) }.body<GoalLine>()
        val music = addLine(GoalLineInput("Music", 15_000)).body<GoalLine>()

        val deposit = client.post("$household/expenses") {
            setBody(ExpenseInput(LocalDate(2026, 12, 20), 25_000, "Old Mill", accountId = account.id))
        }.body<Expense>()
        val refund = client.post("$household/expenses") {
            setBody(ExpenseInput(LocalDate(2027, 1, 5), -5_000, "Old Mill", accountId = account.id, refundOfId = deposit.id))
        }.body<Expense>()
        suspend fun link(expenseId: String, lineId: String?) =
            client.put("$household/goal-expenses/$expenseId") { setBody(GoalExpenseInput(lineId)) }

        assertEquals(20_000, client.get("$household/forecast?$at").body<Forecast>().otherSpendingMinor)
        link(deposit.id, venue.id).also { assertEquals(HttpStatusCode.NoContent, it.status) }
        link(refund.id, venue.id).assertError(HttpStatusCode.BadRequest, "is_refund")

        val paid = goal()
        val line = paid.lines.first()
        assertEquals(listOf("Venue", "Music"), paid.lines.map { it.name })
        assertEquals(listOf(20_000L, 90_000L), listOf(line.paidMinor, line.expectedMinor))
        assertEquals("Old Mill" to 20_000L, line.expenses.single().let { it.merchant to it.amountMinor })
        // Still 70,000 put towards it, but the account only has to hold the rest.
        assertEquals(listOf(70_000L, 20_000L, 130_000L), listOf(paid.savedMinor, paid.paidMinor, paid.remainingMinor))
        assertEquals(listOf(GoalAllocation(account.id, 50_000)), paid.claims)
        client.get("$household/goals?$at").body<GoalsOverview>().let {
            assertEquals(50_000L to 0L, it.assignedMinor to it.unassignedMinor)
            assertEquals(0, it.accounts.single().freeMinor)
        }

        // The rest of the venue is due in March and comes out of the goal; its deposit isn't everyday spending.
        val forecast = client.get("$household/forecast?$at&months=2").body<Forecast>()
        assertEquals(0, forecast.otherSpendingMinor)
        assertEquals("Venue" to 70_000L, forecast.goalPayments.single().let { it.name to it.amountMinor })
        assertEquals(listOf(0L, 0L, 70_000L), forecast.months.map { it.plannedMinor })
        assertEquals(listOf(50_000L, 60_000L, 0L), forecast.months.map { it.goalsMinor })
        // Overdue by April: it still has to be paid, so it's expected this month.
        assertEquals(70_000, client.get("$household/forecast?today=2027-04-02&months=1").body<Forecast>().months.first().plannedMinor)

        // An expense pays for one line: linking it again moves it.
        link(deposit.id, music.id)
        assertEquals(listOf(0L, 20_000L), goal().lines.map { it.paidMinor })
        val settled = client.put("$household/goals/${goal.id}/lines/${music.id}") {
            setBody(GoalLineInput("Band", 30_000, settled = true, version = 1))
        }.body<GoalLine>()
        assertEquals(20_000, settled.expectedMinor)
        client.put("$household/goals/${goal.id}/lines/${music.id}") { setBody(GoalLineInput("Band", 1, version = 1)) }
            .assertError(HttpStatusCode.Conflict, "version_conflict")
        assertEquals("Band", client.get("$household/activity?entity=goal_line").body<ActivityPage>().entries.first().label)

        client.delete("$household/goals/${goal.id}/lines/${music.id}?version=${settled.version}").also { assertEquals(HttpStatusCode.NoContent, it.status) }
        assertEquals(0, goal().paidMinor)
        link(deposit.id, venue.id)
        link(deposit.id, null)
        assertEquals(0, goal().paidMinor)
        addLine(GoalLineInput("Rings", -1)).assertError(HttpStatusCode.BadRequest, "invalid_amount")

        val eve = newClient().also { it.signup(email = "eve@example.com") }
        val other = "/api/households/${eve.createHousehold().id}"
        eve.put("$other/goal-expenses/${deposit.id}") { setBody(GoalExpenseInput(venue.id)) }.also { assertEquals(HttpStatusCode.NotFound, it.status) }
        eve.post("$other/goals/${goal.id}/lines") { setBody(GoalLineInput("Mine", 1)) }.also { assertEquals(HttpStatusCode.NotFound, it.status) }
    }
}
