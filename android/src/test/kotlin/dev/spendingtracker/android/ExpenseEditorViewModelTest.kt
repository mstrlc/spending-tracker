package dev.spendingtracker.android

import app.cash.turbine.test
import dev.spendingtracker.android.expenses.ExpenseEditorViewModel
import dev.spendingtracker.android.expenses.EditorEvent
import dev.spendingtracker.android.expenses.EditorUiState
import dev.spendingtracker.android.expenses.ExpensesViewModel
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseLine
import dev.spendingtracker.shared.api.Share
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpenseEditorViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMainDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun vms(expenseId: String? = null, expensesApi: FakeExpensesApi = FakeExpensesApi()): Pair<ExpenseEditorViewModel, FakeExpensesApi> {
        val session = FakeSessionApi()
        val list = ExpensesViewModel(session, expensesApi, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi())
        val vm = ExpenseEditorViewModel(session, expensesApi, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi(), list, "2026-11", expenseId)
        return vm to expensesApi
    }

    @Test
    fun `an invalid amount shows an error and saves nothing`() = runTest(dispatcher) {
        val (vm, api) = vms()
        advanceUntilIdle()
        vm.onAmountChange("abc")
        vm.save()
        advanceUntilIdle()
        val state = vm.uiState.value as EditorUiState.Ready
        assertNotNull(state.editor.error)
        assertNull(api.lastInput)
    }

    @Test
    fun `saving a new expense posts the input and emits Saved`() = runTest(dispatcher) {
        val (vm, api) = vms()
        advanceUntilIdle()
        vm.events.test {
            vm.onAmountChange("129.90")
            vm.onMerchantChange("Alza")
            vm.onCategoryChange("c1")
            vm.save()
            advanceUntilIdle()
            val event = awaitItem() as EditorEvent.Saved
            assertEquals(12990L, event.expense.amountMinor) // expenses are positive
            assertEquals(12990L, api.lastInput!!.amountMinor)
            assertNull(api.lastInput!!.version) // create carries no version
        }
    }

    @Test
    fun `saving an existing expense sends its version`() = runTest(dispatcher) {
        val existing = fakeExpense("e1", version = 3, amountMinor = 500)
        val api = FakeExpensesApi(mutableListOf(existing))
        val (vm, _) = vms("e1", api)
        advanceUntilIdle()
        vm.events.test {
            vm.onAmountChange("5")
            vm.save()
            advanceUntilIdle()
            awaitItem()
        }
        assertEquals(3, api.lastInput!!.version)
    }

    @Test
    fun `a version conflict reloads the expense and says so`() = runTest(dispatcher) {
        val existing = fakeExpense("e1", version = 3)
        val api = FakeExpensesApi(mutableListOf(existing), failUpdateWith = apiException(409, "version_conflict", "Changed elsewhere"))
        val session = FakeSessionApi()
        val list = ExpensesViewModel(session, api, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi())
        val vm = ExpenseEditorViewModel(session, api, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi(), list, "2026-11", "e1")
        advanceUntilIdle()
        vm.onAmountChange("9.99")
        vm.save()
        advanceUntilIdle()
        val state = vm.uiState.value as EditorUiState.Ready
        assertTrue(state.editor.error!!.contains("another device"))
    }

    /** Opens [existing], applies [edit], saves, and returns the row the API then holds. */
    private fun TestScope.edited(existing: Expense, edit: (ExpenseEditorViewModel) -> Unit): Expense {
        val (vm, api) = vms(existing.id, FakeExpensesApi(mutableListOf(existing)))
        advanceUntilIdle()
        edit(vm)
        vm.save()
        advanceUntilIdle()
        return api.expenses.single()
    }

    @Test
    fun `a minus sign makes a new expense a refund`() = runTest(dispatcher) {
        val (vm, api) = vms()
        advanceUntilIdle()
        vm.onAmountChange("-50")
        vm.save()
        advanceUntilIdle()
        assertEquals(-5000L, api.lastInput!!.amountMinor)
    }

    @Test
    fun `editing keeps every field the editor doesn't show`() = runTest(dispatcher) {
        val existing = fakeExpense("e1").copy(tripId = "t1", originalAmountMinor = 520, originalCurrency = "EUR", createsDebt = false)
        val saved = edited(existing) { it.onNotesChange("Lunch") }
        assertEquals(existing.copy(notes = "Lunch", version = 2), saved)
    }

    @Test
    fun `editing a refund keeps it negative and attached to its original`() = runTest(dispatcher) {
        val refund = fakeExpense("e1", amountMinor = -500).copy(refundOfId = "e0")
        val saved = edited(refund) { it.onNotesChange("Returned") }
        assertEquals(refund.copy(notes = "Returned", version = 2), saved)
    }

    @Test
    fun `a refund made positive is no longer a refund of its original`() = runTest(dispatcher) {
        val refund = fakeExpense("e1", amountMinor = -500).copy(refundOfId = "e0")
        val saved = edited(refund) { it.onAmountChange("5") }
        assertEquals(500L, saved.amountMinor)
        assertNull(saved.refundOfId)
    }

    @Test
    fun `a foreign expense keeps its amount next to the original one`() = runTest(dispatcher) {
        val existing = fakeExpense("e1").copy(originalAmountMinor = 520, originalCurrency = "EUR")
        val saved = edited(existing) { vm ->
            assertTrue((vm.uiState.value as EditorUiState.Ready).amountLocked)
            vm.onAmountChange("1")
        }
        assertEquals(existing.copy(version = 2), saved)
    }

    @Test
    fun `an expense with lines or its own split is edited on the web`() = runTest(dispatcher) {
        val lines = listOf(ExpenseLine("c1", 10000, "", "u1"), ExpenseLine("c2", 2990, "", null))
        val split = listOf(Share("u1", 2), Share("u2", 1))
        for (existing in listOf(fakeExpense("e1").copy(categoryId = null, lines = lines), fakeExpense("e1").copy(split = split))) {
            val saved = edited(existing) { vm ->
                assertTrue((vm.uiState.value as EditorUiState.Ready).editOnWeb)
                vm.onNotesChange("Lunch")
            }
            assertEquals(existing, saved)
        }
    }

    @Test
    fun `an expense that is gone from the month shows an error instead of an empty form`() = runTest(dispatcher) {
        val (vm, _) = vms("gone")
        advanceUntilIdle()
        assertTrue(vm.uiState.value is EditorUiState.Error)
    }
}
