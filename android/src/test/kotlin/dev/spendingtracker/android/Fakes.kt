package dev.spendingtracker.android

import dev.spendingtracker.android.data.AccountsApi
import dev.spendingtracker.android.data.CategoriesApi
import dev.spendingtracker.android.data.ExpensesApi
import dev.spendingtracker.android.data.HouseholdsApi
import dev.spendingtracker.android.data.OverviewApi
import dev.spendingtracker.android.data.SessionApi
import dev.spendingtracker.android.data.Session
import dev.spendingtracker.shared.api.Account
import dev.spendingtracker.shared.api.AccountKind
import dev.spendingtracker.shared.api.AccountStatus
import dev.spendingtracker.shared.api.Category
import dev.spendingtracker.shared.api.CategoryKind
import dev.spendingtracker.shared.api.Expense
import dev.spendingtracker.shared.api.ExpenseInput
import dev.spendingtracker.shared.api.ExpenseLine
import dev.spendingtracker.shared.api.Household
import dev.spendingtracker.shared.api.HouseholdRole
import dev.spendingtracker.shared.api.JointFunding
import dev.spendingtracker.shared.api.Me
import dev.spendingtracker.shared.api.Member
import dev.spendingtracker.shared.api.CategoryTotal
import dev.spendingtracker.shared.api.Freshness
import dev.spendingtracker.shared.api.MonthFlow
import dev.spendingtracker.shared.api.NetWorth
import dev.spendingtracker.shared.api.Overview
import dev.spendingtracker.shared.api.TypicalMonth
import dev.spendingtracker.shared.client.ApiException
import dev.spendingtracker.shared.api.ApiError
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.LocalDate

val fakeHousehold = Household("h1", "Home", "CZK", HouseholdRole.OWNER, null, JointFunding.POT)
val fakeMe = Me("u1", "a@b.c", "Ann")
val fakeMembers = listOf(
    Member("u1", "Ann", HouseholdRole.OWNER, true),
    Member("u2", "Bob", HouseholdRole.MEMBER, true),
)
val fakeCategories = listOf(
    Category("c1", null, "Groceries", CategoryKind.CONSUMPTION, false, 0, 1),
    Category("c2", null, "Transport", CategoryKind.CONSUMPTION, false, 1, 1),
)
val fakeAccounts = listOf(
    Account("a1", "Main", null, AccountStatus.ACTIVE, 1, AccountKind.BANK, null),
)

fun fakeExpense(id: String, amountMinor: Long = 12990, date: LocalDate = LocalDate(2026, 11, 20), version: Int = 1) =
    Expense(
        id = id,
        date = date,
        amountMinor = amountMinor,
        merchantId = "m1",
        merchant = "Alza",
        categoryId = "c1",
        accountId = "a1",
        paidByUserId = "u1",
        notes = "",
        version = version,
        tripId = null,
        originalAmountMinor = null,
        originalCurrency = null,
        split = null,
        createsDebt = true,
        debts = emptyList(),
        lines = emptyList(),
        refundOfId = null,
        refundedMinor = 0,
    )

/** The expense the server would store for this input: a PUT replaces every field, so what's left out is lost. */
fun ExpenseInput.toExpense(id: String, version: Int) = fakeExpense(id, amountMinor, date, version).copy(
    merchant = merchant,
    categoryId = categoryId,
    accountId = accountId,
    paidByUserId = paidByUserId,
    notes = notes,
    tripId = tripId,
    originalAmountMinor = originalAmountMinor,
    originalCurrency = originalCurrency,
    split = split,
    createsDebt = createsDebt,
    lines = lines.map { ExpenseLine(it.categoryId, it.amountMinor, it.notes, it.paidByUserId) },
    refundOfId = refundOfId,
)

class FakeSessionApi(
    initialUrl: String = "http://10.0.2.2:8080",
    var loginResult: Result<Me> = Result.success(fakeMe),
) : SessionApi {
    override val serverUrl: StateFlow<String> = MutableStateFlow(initialUrl)
    /** Tests set this to log in or out. */
    val sessionFlow = MutableStateFlow<Session?>(null)
    override val session: StateFlow<Session?> = sessionFlow
    private val _household = MutableStateFlow<Household?>(fakeHousehold)
    override val household: StateFlow<Household?> = _household
    var lastLogin: Triple<String, String, String>? = null
    var loggedOut = false

    override suspend fun restore(): Boolean = false
    override suspend fun login(serverUrl: String, email: String, password: String): Result<Me> {
        lastLogin = Triple(serverUrl, email, password)
        return loginResult
    }
    override suspend fun logout() { loggedOut = true }
    override fun selectHousehold(household: Household) { _household.value = household }
}

class FakeHouseholdsApi(var households: List<Household> = listOf(fakeHousehold)) : HouseholdsApi {
    override suspend fun listHouseholds(): List<Household> = households
    override suspend fun listMembers(householdId: String): List<Member> = fakeMembers
}

class FakeOverviewApi(var overview: Overview? = null) : OverviewApi {
    /** When set, answers each month with its own overview after that month's delay (paging-race tests). */
    var byMonth: Map<String, Pair<Long, Overview>>? = null

    override suspend fun get(householdId: String, month: String): Overview {
        byMonth?.get(month)?.let { (delayMillis, overview) ->
            delay(delayMillis)
            return overview
        }
        return overview ?: error("no overview")
    }
}

/** A logged-in [Session] for tests that log out; the client is never called. */
fun fakeSession() = Session(
    "http://10.0.2.2:8080",
    dev.spendingtracker.shared.client.ApiClient("http://10.0.2.2:8080", object : dev.spendingtracker.shared.client.TokenStore {
        override suspend fun get(): String? = null
        override suspend fun set(token: String) {}
        override suspend fun clear() {}
    }),
    fakeMe,
)

class FakeExpensesApi(
    var expenses: MutableList<Expense> = mutableListOf(),
    var failDeleteWith: ApiException? = null,
    var failUpdateWith: ApiException? = null,
) : ExpensesApi {
    val deleted = mutableListOf<Pair<String, Int>>()
    var lastInput: ExpenseInput? = null

    /** How long list() takes for the month starting at [from]; lets tests make one month answer slower. */
    var listDelayMillis: (from: LocalDate) -> Long = { 0L }

    override suspend fun list(householdId: String, from: LocalDate, to: LocalDate): List<Expense> {
        delay(listDelayMillis(from))
        return expenses.filter { it.date in from..to }
    }
    override suspend fun create(householdId: String, input: ExpenseInput): Expense {
        lastInput = input
        val e = input.toExpense("new", 1)
        expenses.add(e)
        return e
    }
    override suspend fun update(householdId: String, id: String, input: ExpenseInput): Expense {
        failUpdateWith?.let { throw it }
        lastInput = input
        val e = input.toExpense(id, (input.version ?: 0) + 1)
        expenses.removeAll { it.id == id }
        expenses.add(e)
        return e
    }
    override suspend fun delete(householdId: String, id: String, version: Int) {
        failDeleteWith?.let { throw it }
        deleted.add(id to version)
        expenses.removeAll { it.id == id }
    }
}

class FakeCategoriesApi : CategoriesApi {
    override suspend fun list(householdId: String): List<Category> = fakeCategories
}

fun fakeOverview(month: String, spendingMinor: Long = 44000) = Overview(
    month = month,
    daysElapsed = 24,
    daysInMonth = 30,
    thisMonth = MonthFlow(month, 38000, spendingMinor, 3700),
    typicalMonth = TypicalMonth(36000, 42000, 3000, 3, emptyList()),
    history = listOf(MonthFlow(month, 38000, spendingMinor, 3700)),
    anomalyMonth = month,
    anomalies = emptyList(),
    subscriptions = emptyList(),
    topCategories = listOf(CategoryTotal("c1", spendingMinor)),
    topMerchants = emptyList(),
    topSources = emptyList(),
    incomeSources = emptyList(),
    deductionsMinor = 0,
    netWorth = NetWorth(LocalDate(2026, 11, 30), 100000, 100000, 0, 0, 100000, 2.0, 1),
    freshness = Freshness(emptyList(), 0, 0),
)

class FakeAccountsApi : AccountsApi {
    override suspend fun list(householdId: String): List<Account> = fakeAccounts
}

fun apiException(status: Int, code: String, message: String? = null) = ApiException(status, ApiError(code, message))
