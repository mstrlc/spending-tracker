package dev.spendingtracker.server

import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.CategoryInput
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.MatchOrder
import dev.spendingtracker.shared.api.Order
import dev.spendingtracker.shared.api.OrderInput
import dev.spendingtracker.shared.api.OrderItemAssignment
import dev.spendingtracker.shared.api.OrderItemInput
import dev.spendingtracker.shared.api.OrderItemsInput
import io.ktor.client.HttpClient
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Every order here is made up: real ones hold household data.
private val kitchenOrder = OrderInput(
    shop = "testshop",
    number = "7001",
    orderedOn = LocalDate(2026, 11, 15),
    totalMinor = 1_298_00,
    currency = "CZK",
    merchant = "Alza",
    items = listOf(OrderItemInput("Toaster", 699_00), OrderItemInput("Mixer", 599_00)),
)

/** Orders whose payment was already filed as an expense (before their email came, or entered by hand). */
class OrderExpenseTest {
    private suspend fun HttpClient.expense(base: String, date: LocalDate, amount: Long, merchant: String = "Alza") =
        post("$base/expenses") { setBody(ExpenseInput(date, amount, merchant = merchant)) }.body<Expense>()

    @Test
    fun anOrderBelongsToTheExpenseAlreadyFiledForIt() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val kitchen = client.post("$base/categories") { setBody(CategoryInput("Kitchen")) }.body<Category>()
        val filed = client.expense(base, LocalDate(2026, 11, 16), 1_298_00)
        // Another expense of the amount, but long after: not it.
        client.expense(base, LocalDate(2026, 12, 20), 1_298_00)

        val order = client.post("$base/orders") { setBody(kitchenOrder) }.body<Order>()
        assertEquals(filed.id, order.expenseId)
        assertTrue(order.linkedToExpense)
        assertNull(order.bankRowId)
        assertTrue(client.get("$base/orders?unmatched=true").body<List<Order>>().isEmpty())
        // The expense lists its order's items, and the split its items make, adding up to the expense.
        val ofExpense = client.get("$base/orders?expenseId=${filed.id}").body<List<Order>>().single()
        assertEquals(listOf("Toaster", "Mixer"), ofExpense.items.map { it.name })
        // Nothing decided yet: one line per product, to pick categories on the expense.
        assertEquals(listOf(699_00L to "Toaster", 599_00L to "Mixer"), ofExpense.split.map { it.amountMinor to it.notes })

        // Deciding where items go changes the split it offers.
        val decided = client.put("$base/orders/${order.id}/items") {
            setBody(OrderItemsInput(order.items.map { OrderItemAssignment(it.id, kitchen.id, null) }.take(1), order.version))
        }.body<Order>()
        assertEquals(setOf(kitchen.id, null), decided.split.map { it.categoryId }.toSet())

        // Deleting the expense leaves the order waiting again.
        client.delete("$base/expenses/${filed.id}?version=${filed.version}").also { assertEquals(HttpStatusCode.NoContent, it.status) }
        assertNull(client.get("$base/orders").body<List<Order>>().single().expenseId)
    }

    @Test
    fun itsProductsTakeTheCategoryTheExpenseWasFiledUnder() = apiTest {
        val client = newClient()
        val me = client.signup()
        val base = "/api/households/${client.createHousehold().id}"
        val kitchen = client.post("$base/categories") { setBody(CategoryInput("Kitchen")) }.body<Category>()
        client.post("$base/expenses") {
            setBody(ExpenseInput(LocalDate(2026, 11, 16), 1_298_00, merchant = "Alza", categoryId = kitchen.id, paidByUserId = me.id))
        }

        val order = client.post("$base/orders") { setBody(kitchenOrder) }.body<Order>()
        assertTrue(order.items.all { it.assigned && it.categoryId == kitchen.id && it.paidByUserId == me.id })
        // "Split by items" keeps the category: one line per product, each under it.
        assertEquals(listOf(kitchen.id, kitchen.id), order.split.map { it.categoryId })
        // A later order of the same product starts from it.
        client.post("$base/expenses") { setBody(ExpenseInput(LocalDate(2026, 11, 26), 50_00, merchant = "Lidl")) }
        val next = client.post("$base/orders") {
            setBody(kitchenOrder.copy(number = "7003", orderedOn = LocalDate(2026, 11, 25), totalMinor = 699_00, items = kitchenOrder.items.take(1)))
        }.body<Order>()
        assertEquals(kitchen.id, next.items.single().categoryId)
    }

    @Test
    fun anOrderEnteredAsAnExpensePerCategoryBelongsToAllOfThem() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val tech = client.post("$base/categories") { setBody(CategoryInput("Test gadgets")) }.body<Category>()
        val groceries = client.post("$base/categories") { setBody(CategoryInput("Test food")) }.body<Category>()
        val day = LocalDate(2026, 10, 16)
        val gadgets = client.post("$base/expenses") { setBody(ExpenseInput(day, 409_00, merchant = "Alza", categoryId = tech.id)) }.body<Expense>()
        val food = client.post("$base/expenses") { setBody(ExpenseInput(day, 144_00, merchant = "Alza", categoryId = groceries.id)) }.body<Expense>()
        // Elsewhere the same day: never part of an Alza order.
        client.expense(base, day, 100_00, merchant = "Lidl")

        val order = client.post("$base/orders") {
            setBody(
                kitchenOrder.copy(
                    number = "8001",
                    orderedOn = day,
                    totalMinor = 553_00,
                    items = listOf(
                        OrderItemInput("Headphones", 409_00),
                        OrderItemInput("Peanut butter", 144_00),
                        OrderItemInput("Doprava - AlzaBox", 69_00, kind = dev.spendingtracker.shared.api.OrderItemKind.SHIPPING),
                        OrderItemInput("Sleva na dopravné", -69_00, kind = dev.spendingtracker.shared.api.OrderItemKind.DISCOUNT),
                    ),
                ),
            )
        }.body<Order>()
        assertEquals(setOf(gadgets.id, food.id), order.expenseIds.toSet())
        assertTrue(order.linkedToExpense)
        // Each product fell to the expense its amount makes up, and took its category.
        val byName = order.items.associateBy { it.name }
        assertEquals(gadgets.id to tech.id, byName.getValue("Headphones").let { it.expenseId to it.categoryId })
        assertEquals(food.id to groceries.id, byName.getValue("Peanut butter").let { it.expenseId to it.categoryId })
        // Already split by the expenses themselves: no "Split by items".
        assertTrue(order.split.isEmpty())
        assertEquals(order.id, client.get("$base/orders?expenseId=${food.id}").body<List<Order>>().single().id)
        assertTrue(client.get("$base/orders?unmatched=true").body<List<Order>>().isEmpty())
    }

    @Test
    fun theSameProductTwiceAndACrownOfRoundingStillFindTheirExpenses() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val third = client.expense(base, LocalDate(2026, 9, 3), 199_00)
        val eighth = client.expense(base, LocalDate(2026, 9, 8), 199_00)
        val rounded = client.expense(base, LocalDate(2026, 10, 2), 9_540_00)
        val cable = OrderInput("testshop", "9001", LocalDate(2026, 9, 2), 199_00, "CZK", "Alza", listOf(OrderItemInput("Cable", 199_00)))

        // Each order takes the expense clearly closest to it.
        assertEquals(third.id, client.post("$base/orders") { setBody(cable) }.body<Order>().expenseId)
        assertEquals(eighth.id, client.post("$base/orders") { setBody(cable.copy(number = "9002", orderedOn = LocalDate(2026, 9, 7))) }.body<Order>().expenseId)
        // A crown off the total: still it, when it's the only one.
        val phone = cable.copy(number = "9003", orderedOn = LocalDate(2026, 10, 2), totalMinor = 9_539_00, items = listOf(OrderItemInput("Phone", 9_539_00)))
        assertEquals(rounded.id, client.post("$base/orders") { setBody(phone) }.body<Order>().expenseId)
    }

    @Test
    fun twoLikelyExpensesWaitForAPersonAndOneOrderEach() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val first = client.expense(base, LocalDate(2026, 11, 16), 1_298_00, merchant = "Shop A")
        val second = client.expense(base, LocalDate(2026, 11, 17), 1_298_00, merchant = "Shop B")

        val order = client.post("$base/orders") { setBody(kitchenOrder) }.body<Order>()
        assertNull(order.expenseId)
        assertEquals(listOf(first.id, second.id), order.expenseCandidates.map { it.id })

        val matched = client.post("$base/orders/${order.id}/match") { setBody(MatchOrder(null, order.version, expenseId = second.id)) }.body<Order>()
        assertEquals(second.id, matched.expenseId)
        assertTrue(matched.matchedByHand)

        // Another order can't take the same expense, by hand or by the matcher.
        val other = client.post("$base/orders") { setBody(kitchenOrder.copy(number = "7002")) }.body<Order>()
        assertEquals(first.id, other.expenseId)
        client.post("$base/orders/${matched.id}/match") { setBody(MatchOrder(null, matched.version, expenseId = first.id)) }
            .assertError(HttpStatusCode.Conflict, "expense_has_order")

        // Unmatching by hand frees it, and the matcher leaves it alone.
        val unmatched = client.post("$base/orders/${matched.id}/match") { setBody(MatchOrder(null, matched.version)) }.body<Order>()
        assertNull(unmatched.expenseId)
        assertFalse(unmatched.linkedToExpense)
    }
}
