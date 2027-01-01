package dev.spendingtracker.server

import dev.spendingtracker.server.goal.goalProgress
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountBalanceInput
import dev.spendingtracker.shared.api.AccountInput
import dev.spendingtracker.shared.api.AccountKind
import dev.spendingtracker.shared.api.ActivityPage
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.Goal
import dev.spendingtracker.shared.api.GoalAccount
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalHealth
import dev.spendingtracker.shared.api.GoalInput
import dev.spendingtracker.shared.api.GoalPriority
import dev.spendingtracker.shared.api.GoalStatus
import dev.spendingtracker.shared.api.GoalsOverview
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

class GoalTest {
    private val today = LocalDate(2027, 1, 1)

    @Test
    fun comparesTheMonthlyPlanWithWhatTheDateNeeds() {
        val by = LocalDate(2031, 1, 1)
        val onTrack = goalProgress(280_000, 0, 5_900, by, done = false, today)
        // 48 months: 5,833.33 each, rounded up so the last one doesn't fall short.
        assertEquals(5_834, onTrack.neededMonthlyMinor)
        assertEquals(GoalHealth.ON_TRACK, onTrack.health)
        assertEquals(YearMonth(2031, 1), onTrack.expectedMonth)
        assertEquals(GoalHealth.BEHIND, goalProgress(280_000, 0, 5_000, by, false, today).health)
        assertEquals(GoalHealth.OPEN, goalProgress(280_000, 0, 0, by, false, today).health)
        assertEquals(GoalHealth.OPEN, goalProgress(280_000, 0, 5_000, null, false, today).health)
        // A date within this month leaves one month to put the rest in.
        assertEquals(1_000, goalProgress(1_000, 0, 0, LocalDate(2027, 1, 20), false, today).neededMonthlyMinor)
        assertEquals(GoalHealth.OVERDUE, goalProgress(1_000, 0, 100, LocalDate(2026, 12, 31), false, today).health)
        val reached = goalProgress(1_000, 1_200, 100, LocalDate(2026, 12, 31), false, today)
        assertEquals(GoalHealth.REACHED to 0L, reached.health to reached.remainingMinor)
        assertNull(reached.expectedMonth)
        // A target in months without a typical month yet.
        assertEquals(GoalHealth.OPEN, goalProgress(null, 500, 100, by, false, today).health)
    }

    @Test
    fun assignsPartsOfBalancesToGoals() = apiTest {
        val client = newClient().also { it.signup() }
        val household = "/api/households/${client.createHousehold(currency = "CZK").id}"
        val savings = client.post("$household/accounts") { setBody(AccountInput("Savings", kind = AccountKind.SAVINGS)) }.body<Account>()
        val card = client.post("$household/accounts") { setBody(AccountInput("Card", kind = AccountKind.CREDIT_CARD)) }.body<Account>()
        val goals = "$household/goals"
        val at = "today=2027-01-01"

        // Nothing says what there is yet: unknown, not zero.
        val empty = client.get("$goals?$at").body<GoalsOverview>()
        assertNull(empty.liquidMinor)
        assertNull(empty.unassignedMinor)
        assertEquals(listOf(GoalAccount(savings.id, null, 0, null)), empty.accounts)

        client.post("$household/accounts/${savings.id}/balances") { setBody(AccountBalanceInput(LocalDate(2026, 9, 1), 500_000)) }
        for (month in 10..12) client.post("$household/expenses") { setBody(ExpenseInput(LocalDate(2026, month, 5), 40_000, "Rent")) }

        val buffer = client.post("$goals?$at") {
            setBody(GoalInput("Buffer", targetMonths = 6, priority = GoalPriority.HIGH, allocations = listOf(GoalAllocation(savings.id, 240_000))))
        }.also { assertEquals(HttpStatusCode.Created, it.status) }.body<Goal>()
        // Six typical months of 40,000, the running month left out.
        assertEquals(240_000L to GoalHealth.REACHED, buffer.targetMinor to buffer.health)
        val car = client.post("$goals?$at") {
            setBody(
                GoalInput(
                    "Car", targetMinor = 280_000, targetDate = LocalDate(2031, 1, 1), monthlyMinor = 5_900,
                    allocations = listOf(GoalAllocation(savings.id, 50_000), GoalAllocation(null, 10_000)),
                ),
            )
        }.body<Goal>()
        assertEquals(60_000L to 220_000L, car.savedMinor to car.remainingMinor)

        val overview = client.get("$goals?$at").body<GoalsOverview>()
        assertEquals(listOf("Buffer", "Car"), overview.goals.map { it.name })
        assertEquals(500_000, overview.liquidMinor)
        assertEquals(300_000L to 200_000L, overview.assignedMinor to overview.unassignedMinor)
        assertEquals(40_000, overview.typicalSpendingMinor)
        // The buffer is reached, so only the car still takes money.
        assertEquals(5_900, overview.monthlyMinor)
        assertEquals(listOf(GoalAccount(savings.id, 500_000, 290_000, 210_000)), overview.accounts)

        // Saving replaces the allocations; assigning more than there is shows rather than fails.
        val more = client.put("$goals/${car.id}?$at") {
            setBody(GoalInput("Car", targetMinor = 280_000, allocations = listOf(GoalAllocation(savings.id, 280_000)), version = car.version))
        }.body<Goal>()
        assertEquals(listOf(GoalAllocation(savings.id, 280_000)), more.allocations)
        val over = client.get("$goals?$at").body<GoalsOverview>()
        assertEquals(-20_000, over.unassignedMinor)
        assertEquals(-20_000, over.accounts.single().freeMinor)
        client.put("$goals/${car.id}") { setBody(GoalInput("Car", targetMinor = 1, version = car.version)) }
            .assertError(HttpStatusCode.Conflict, "version_conflict")

        // A done goal lets go of its money but remembers it.
        val done = client.put("$goals/${car.id}?$at") {
            setBody(GoalInput("Car", targetMinor = 280_000, status = GoalStatus.DONE, allocations = more.allocations, version = more.version))
        }.body<Goal>()
        assertEquals(GoalHealth.DONE to 280_000L, done.health to done.savedMinor)
        assertEquals(260_000, client.get("$goals?$at").body<GoalsOverview>().unassignedMinor)

        // An account holding a goal's money can't be deleted; the activity log names the goal.
        val spare = client.post("$household/accounts") { setBody(AccountInput("Spare")) }.body<Account>()
        val trip = client.post(goals) { setBody(GoalInput("Norway", targetMinor = 100, allocations = listOf(GoalAllocation(spare.id, 50)))) }.body<Goal>()
        client.delete("$household/accounts/${spare.id}?version=${spare.version}").assertError(HttpStatusCode.Conflict, "account_in_use")
        assertEquals("Norway", client.get("$household/activity?entity=goal_allocation").body<ActivityPage>().entries.first().label)
        client.delete("$goals/${trip.id}?version=${trip.version}").also { assertEquals(HttpStatusCode.NoContent, it.status) }
        client.delete("$household/accounts/${spare.id}?version=${spare.version}").also { assertEquals(HttpStatusCode.NoContent, it.status) }

        suspend fun refused(input: GoalInput, code: String) =
            client.post(goals) { setBody(input) }.assertError(HttpStatusCode.BadRequest, code)
        refused(GoalInput("No target"), "invalid_target")
        refused(GoalInput("Both", targetMinor = 1, targetMonths = 1), "invalid_target")
        refused(GoalInput("Zero", targetMinor = 0), "invalid_amount")
        refused(GoalInput("Card", targetMinor = 1, allocations = listOf(GoalAllocation(card.id, 1))), "invalid_account")
        refused(GoalInput("Twice", targetMinor = 1, allocations = listOf(GoalAllocation(null, 1), GoalAllocation(null, 2))), "duplicate_account")
    }

    @Test
    fun goalsStayInTheirHousehold() = apiTest {
        val alice = newClient().also { it.signup() }
        val mine = "/api/households/${alice.createHousehold().id}"
        val goal = alice.post("$mine/goals") { setBody(GoalInput("Wedding", targetMinor = 200_000)) }.body<Goal>()
        val account = alice.post("$mine/accounts") { setBody(AccountInput("Current")) }.body<Account>()

        val eve = newClient().also { it.signup(email = "eve@example.com") }
        val hers = "/api/households/${eve.createHousehold().id}"
        eve.get("$mine/goals").also { assertEquals(HttpStatusCode.NotFound, it.status) }
        eve.delete("$hers/goals/${goal.id}?version=1").also { assertEquals(HttpStatusCode.NotFound, it.status) }
        eve.post("$hers/goals") { setBody(GoalInput("Theirs", targetMinor = 1, allocations = listOf(GoalAllocation(account.id, 1)))) }
            .assertError(HttpStatusCode.BadRequest, "invalid_account")
    }
}
