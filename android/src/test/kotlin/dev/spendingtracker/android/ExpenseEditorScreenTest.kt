package dev.spendingtracker.android

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.spendingtracker.android.expenses.ExpenseEditorViewModel
import dev.spendingtracker.android.expenses.ExpensesViewModel
import dev.spendingtracker.android.theme.SpendingTrackerTheme
import dev.spendingtracker.android.expenses.ExpenseEditorScreen
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.Share
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.annotation.Config

/** What the editor lets you change: Save waits for an amount, and split or foreign expenses are locked. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ExpenseEditorScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMainDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
        stopKoin() // every test starts the Application, and Koin with it
    }

    /** Shows the editor for [expense], or for a new one. */
    private fun show(expense: Expense?) {
        val session = FakeSessionApi()
        val expensesApi = FakeExpensesApi(listOfNotNull(expense).toMutableList())
        val list = ExpensesViewModel(session, expensesApi, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi())
        val vm = ExpenseEditorViewModel(session, expensesApi, FakeCategoriesApi(), FakeAccountsApi(), FakeHouseholdsApi(), list, "2026-11", expense?.id)
        dispatcher.scheduler.advanceUntilIdle() // let the editor load

        composeRule.setContent {
            SpendingTrackerTheme {
                ExpenseEditorScreen(
                    month = "2026-11",
                    expenseId = expense?.id,
                    onDone = {},
                    sessionApi = session,
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun saveIsDisabledUntilAnAmountIsEntered() {
        show(null)
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.onNodeWithText("Amount").performTextInput("129.90")
        dispatcher.scheduler.advanceUntilIdle() // let the StateFlow collection deliver the new state
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save").assertIsEnabled()
    }

    @Test
    fun aSplitExpenseIsReadOnlyButCanBeDeleted() {
        show(fakeExpense("e1").copy(split = listOf(Share("u1", 2), Share("u2", 1))))
        composeRule.onNodeWithText("Edit on the web", substring = true).assertExists()
        composeRule.onNodeWithText("Amount").assertIsNotEnabled()
        composeRule.onNodeWithText("Save").assertDoesNotExist()
        composeRule.onNodeWithText("Delete").assertIsEnabled()
    }

    @Test
    fun aForeignExpenseLocksOnlyTheAmount() {
        show(fakeExpense("e1").copy(originalAmountMinor = 520, originalCurrency = "EUR"))
        composeRule.onNodeWithText("Amount").assertIsNotEnabled()
        composeRule.onNodeWithText("Paid as", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Notes").assertIsEnabled()
        composeRule.onNodeWithText("Save").assertIsEnabled()
    }

    @Test
    fun anUnknownOriginalCurrencyStillOpens() {
        show(fakeExpense("e1").copy(originalAmountMinor = 520, originalCurrency = "QQQ"))
        composeRule.onNodeWithText("Paid as QQQ", substring = true, useUnmergedTree = true).assertExists()
    }
}
