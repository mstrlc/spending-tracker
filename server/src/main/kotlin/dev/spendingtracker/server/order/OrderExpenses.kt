package dev.spendingtracker.server.order

import dev.spendingtracker.server.db.BankRows
import dev.spendingtracker.server.db.ExpenseLines
import dev.spendingtracker.server.db.Expenses
import dev.spendingtracker.server.db.Merchants
import dev.spendingtracker.server.db.OrderExpenses
import dev.spendingtracker.server.db.OrderItems
import dev.spendingtracker.server.db.Orders
import dev.spendingtracker.server.db.orderColumns
import dev.spendingtracker.server.inbox.normalizeText
import dev.spendingtracker.shared.api.OrderExpenseCandidate
import dev.spendingtracker.shared.api.OrderItemKind
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

/*
 * Orders paid by expenses already filed: the payment was decided before the order's email came, or entered by hand,
 * possibly as several expenses (one per category) adding up to the order. See ARCHITECTURE.md, "E-shop orders".
 */

private val EXPENSE_BEFORE = DatePeriod(days = 14)
private val EXPENSE_AFTER = DatePeriod(days = 7)

/** The most expenses of one day tried in combinations: more makes too many sums to be sure of any. */
private const val MAX_PARTS_PER_DAY = 8

/** The most order lines divided among expenses: beyond, too many ways to try. */
private const val MAX_LINES_TO_DIVIDE = 14

/** The expenses linked to each of [orderIds], in the order they were linked. */
fun linkedExpenses(orderIds: List<Uuid>): Map<Uuid, List<Uuid>> {
    if (orderIds.isEmpty()) return emptyMap()
    return OrderExpenses.select(OrderExpenses.orderId, OrderExpenses.expenseId)
        .where { OrderExpenses.orderId inList orderIds }
        .groupBy({ it[OrderExpenses.orderId] }) { it[OrderExpenses.expenseId] }
}

/** Links [orderId] to exactly [expenseIds] (none unlinks), then gives its products their expenses' categories. */
fun linkExpenses(householdId: Uuid, orderId: Uuid, expenseIds: List<Uuid>) {
    OrderExpenses.deleteWhere { OrderExpenses.orderId eq orderId }
    OrderItems.update({ OrderItems.orderId eq orderId }) { it[OrderItems.expenseId] = null }
    OrderExpenses.batchInsert(expenseIds, shouldReturnGeneratedValues = false) { expenseId ->
        this[OrderExpenses.id] = Uuid.random()
        this[OrderExpenses.householdId] = householdId
        this[OrderExpenses.orderId] = orderId
        this[OrderExpenses.expenseId] = expenseId
    }
    inheritFromExpense(orderId)
}

/** Expenses some order already belongs to: linked, or through the row it matched. */
fun takenExpenses(householdId: Uuid): Set<Uuid> {
    val linked = OrderExpenses.select(OrderExpenses.expenseId).where { OrderExpenses.householdId eq householdId }
        .map { it[OrderExpenses.expenseId] }
    val rows = Orders.select(Orders.bankRowId).where { (Orders.householdId eq householdId) and Orders.bankRowId.isNotNull() }
        .mapNotNull { it[Orders.bankRowId] }
    val throughRows = if (rows.isEmpty()) emptyList() else BankRows.select(BankRows.expenseId)
        .where { (BankRows.id inList rows) and BankRows.expenseId.isNotNull() }.mapNotNull { it[BankRows.expenseId] }
    return (linked + throughRows).toSet()
}

/** An expense that could have paid an order (or part of it), whether its merchant names the shop, how far its date is. */
class ExpenseCandidate(
    val id: Uuid,
    val candidate: OrderExpenseCandidate,
    val namesShop: Boolean,
    val days: Int,
    val categoryId: Uuid?,
)

/**
 * The one candidate to link without asking: the only one, or the only one whose merchant names the shop, or of those
 * naming it (or of all, when none does) the one clearly closest in date, two days or more closer than the next: the
 * same product bought twice, each order paid soon after it.
 */
fun List<ExpenseCandidate>.singleSure(): ExpenseCandidate? {
    singleOrNull()?.let { return it }
    filter { it.namesShop }.singleOrNull()?.let { return it }
    val pool = filter { it.namesShop }.ifEmpty { this }.sortedBy { it.days }
    if (pool.size < 2) return pool.singleOrNull()
    return pool[0].takeIf { pool[1].days - it.days >= 2 }
}

/** How far from an order's total an expense may be when none is exactly it: shops round their discounts. */
const val EXPENSE_TOLERANCE_MINOR = 100L

/**
 * Filed expenses dated as a paying row would be for [order] (14 days before to 7 after), not another order's, of
 * [amountMinor] give or take [tolerance] (in the household's currency, or the original amount in the order's), or of
 * any positive amount when it's null. Those whose merchant or notes name the shop come first, then the closest in date.
 */
fun expenseCandidates(
    householdId: Uuid,
    order: ResultRow,
    taken: Set<Uuid>,
    householdCurrency: String,
    amountMinor: Long? = order[Orders.totalMinor],
    tolerance: Long = 0,
): List<ExpenseCandidate> {
    val on = order[Orders.orderedOn]
    val names = listOf(order[Orders.merchant], order[Orders.shop]).map(::normalizeText).filter { it.length >= 3 }
    val inHouseholdCurrency = order[Orders.currency] == householdCurrency
    val amount = when {
        amountMinor == null -> Expenses.amountMinor greater 0L
        inHouseholdCurrency -> Expenses.amountMinor.between(amountMinor - tolerance, amountMinor + tolerance)
        else -> (Expenses.originalCurrency eq order[Orders.currency]) and
            Expenses.originalAmountMinor.between(amountMinor - tolerance, amountMinor + tolerance)
    }
    return Expenses.join(Merchants, JoinType.LEFT, Expenses.merchantId, Merchants.id)
        .select(Expenses.id, Expenses.date, Expenses.amountMinor, Expenses.notes, Expenses.categoryId, Merchants.name)
        .where {
            (Expenses.householdId eq householdId) and amount and
                Expenses.date.between(on.minus(EXPENSE_BEFORE), on.plus(EXPENSE_AFTER))
        }
        .filter { it[Expenses.id] !in taken }
        .map { row ->
            val merchant = row.getOrNull(Merchants.name).orEmpty()
            val text = normalizeText("$merchant ${row[Expenses.notes]}")
            ExpenseCandidate(
                row[Expenses.id],
                OrderExpenseCandidate(row[Expenses.id].toString(), row[Expenses.date], row[Expenses.amountMinor], merchant),
                names.any { it in text },
                kotlin.math.abs(on.daysUntil(row[Expenses.date])),
                row[Expenses.categoryId],
            )
        }
        .sortedWith(compareByDescending<ExpenseCandidate> { it.namesShop }.thenBy { it.days })
}

/**
 * The expenses that together paid [order], when exactly one set fits: two or more of one day, each at a merchant
 * naming the shop, adding up to its total. Only in the household's currency.
 */
fun expenseParts(householdId: Uuid, order: ResultRow, taken: Set<Uuid>, householdCurrency: String): List<ExpenseCandidate>? {
    if (order[Orders.currency] != householdCurrency || order[Orders.totalMinor] <= 0) return null
    val total = order[Orders.totalMinor]
    val sets = expenseCandidates(householdId, order, taken, householdCurrency, amountMinor = null)
        .filter { it.namesShop && it.candidate.amountMinor < total }
        .groupBy { it.candidate.date }
        .values
        .filter { it.size in 2..MAX_PARTS_PER_DAY }
        .flatMap { day -> subsetsAddingUpTo(day, total) { it.candidate.amountMinor } }
        .filter { it.size >= 2 }
    return sets.singleOrNull()
}

/** Every subset of [items] whose [amount]s add up to [total] (stopping at the second: one is all a caller wants). */
private fun <T> subsetsAddingUpTo(items: List<T>, total: Long, amount: (T) -> Long): List<List<T>> {
    val found = mutableListOf<List<T>>()
    for (mask in 1 until (1 shl items.size)) {
        val subset = items.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
        if (subset.sumOf(amount) == total) found += subset
        if (found.size > 1) break
    }
    return found
}

/**
 * Gives [orderId]'s undecided products the category and whose of the expense that paid them, so later orders of the
 * same products start from them. Paid by one expense (linked, or the one its row became): that expense's, or with
 * lines, the line whose notes name the product. Paid by several: the products are divided among them so each
 * expense's amount is what its products add up to; where that's one way only, each product takes its expense's (and
 * remembers which it is). An uncategorized expense or line says nothing. Call inside a transaction.
 */
fun inheritFromExpense(orderId: Uuid) {
    val order = Orders.select(orderColumns).where { Orders.id eq orderId }.single()
    val expenseIds = linkedExpenses(listOf(orderId))[orderId] ?: order[Orders.bankRowId]?.let { rowId ->
        BankRows.select(BankRows.expenseId).where { BankRows.id eq rowId }.singleOrNull()?.get(BankRows.expenseId)
    }?.let(::listOf) ?: return
    val items = OrderItems.selectAll().where { OrderItems.orderId eq orderId }.orderBy(OrderItems.position).toList()
    val expenses = Expenses.select(Expenses.id, Expenses.amountMinor, Expenses.categoryId, Expenses.paidByUserId)
        .where { Expenses.id inList expenseIds }.associateBy { it[Expenses.id] }
    if (expenseIds.size == 1) {
        val expense = expenses[expenseIds.single()] ?: return
        val lines = ExpenseLines.select(ExpenseLines.categoryId, ExpenseLines.paidByUserId, ExpenseLines.notes)
            .where { ExpenseLines.expenseId eq expense[Expenses.id] }.toList()
        for (item in items.filter { it.isUndecidedProduct() }) {
            val name = normalizeText(item[OrderItems.name])
            val decision = if (lines.isEmpty()) {
                expense[Expenses.categoryId] to expense[Expenses.paidByUserId]
            } else {
                lines.singleOrNull { name.isNotEmpty() && name in normalizeText(it[ExpenseLines.notes]) }
                    ?.let { it[ExpenseLines.categoryId] to it[ExpenseLines.paidByUserId] }
                    ?: continue
            }
            decide(item, decision.first, decision.second)
        }
        return
    }
    val parts = expenseIds.mapNotNull { expenses[it] }
    val owners = divide(items, parts.map { it[Expenses.amountMinor] }) ?: return
    for ((item, part) in items.zip(owners)) {
        if (part == null) continue
        val expense = parts[part]
        OrderItems.update({ OrderItems.id eq item[OrderItems.id] }) { it[OrderItems.expenseId] = expense[Expenses.id] }
        if (item.isUndecidedProduct()) decide(item, expense[Expenses.categoryId], expense[Expenses.paidByUserId])
    }
}

private fun ResultRow.isUndecidedProduct() =
    !this[OrderItems.assigned] && this[OrderItems.kind] == KIND_DB.getValue(OrderItemKind.ITEM)

private fun decide(item: ResultRow, categoryId: Uuid?, whose: Uuid?) {
    if (categoryId == null) return
    OrderItems.update({ OrderItems.id eq item[OrderItems.id] }) {
        it[OrderItems.categoryId] = categoryId
        it[paidByUserId] = whose
        it[assigned] = true
    }
}

/**
 * Which of [parts] (amounts) each of [items] fell to, so each part is what its items add up to: all of the order's
 * lines, or if they can't be, its products alone (shipping and discounts then belong to none). Per item, the part
 * every way of dividing agrees on, or null where they differ; null when there's no way at all.
 */
private fun divide(items: List<ResultRow>, parts: List<Long>): List<Int?>? {
    fun attempt(lines: List<ResultRow>): List<Int?>? {
        if (lines.isEmpty() || lines.size > MAX_LINES_TO_DIVIDE) return null
        val amounts = lines.map { it[OrderItems.amountMinor] }
        val ways = mutableListOf<IntArray>()
        val owner = IntArray(lines.size)
        val left = parts.toLongArray()
        fun place(i: Int) {
            if (ways.size >= 50) return
            if (i == lines.size) {
                if (left.all { it == 0L }) ways += owner.copyOf()
                return
            }
            for (p in parts.indices) {
                owner[i] = p
                left[p] -= amounts[i]
                place(i + 1)
                left[p] += amounts[i]
            }
        }
        place(0)
        if (ways.isEmpty()) return null
        val agreed = lines.indices.map { i -> ways.map { it[i] }.distinct().singleOrNull() }
        return items.map { item -> lines.indexOf(item).takeIf { it >= 0 }?.let { agreed[it] } }
    }
    return attempt(items) ?: attempt(items.filter { it[OrderItems.kind] == KIND_DB.getValue(OrderItemKind.ITEM) })
}

/** [inheritFromExpense] for every order of the household that an expense paid. Call inside a transaction. */
fun inheritFromExpenses(householdId: Uuid) {
    val linked = OrderExpenses.select(OrderExpenses.orderId).where { OrderExpenses.householdId eq householdId }
        .map { it[OrderExpenses.orderId] }
    val paidRows = BankRows.select(BankRows.id).where { (BankRows.householdId eq householdId) and BankRows.expenseId.isNotNull() }
        .map { it[BankRows.id] }.toSet()
    val throughRows = Orders.select(Orders.id, Orders.bankRowId)
        .where { (Orders.householdId eq householdId) and Orders.bankRowId.isNotNull() }
        .filter { it[Orders.bankRowId] in paidRows }.map { it[Orders.id] }
    (linked + throughRows).distinct().forEach(::inheritFromExpense)
}
