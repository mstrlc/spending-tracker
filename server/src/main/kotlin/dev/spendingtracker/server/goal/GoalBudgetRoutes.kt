package dev.spendingtracker.server.goal

import dev.spendingtracker.server.common.badRequest
import dev.spendingtracker.server.common.checkVersioned
import dev.spendingtracker.server.common.nonNegativeAmount
import dev.spendingtracker.server.common.notFound
import dev.spendingtracker.server.common.optionalText
import dev.spendingtracker.server.common.parseId
import dev.spendingtracker.server.common.pathId
import dev.spendingtracker.server.common.requireVersion
import dev.spendingtracker.server.common.requiredText
import dev.spendingtracker.server.common.versionParam
import dev.spendingtracker.server.db.Expenses
import dev.spendingtracker.server.db.GoalLineExpenses
import dev.spendingtracker.server.db.GoalLines
import dev.spendingtracker.server.db.Goals
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.server.expense.loadRefundedMinor
import dev.spendingtracker.server.household.household
import dev.spendingtracker.server.merchant.merchantNames
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.GoalExpense
import dev.spendingtracker.shared.api.GoalExpenseInput
import dev.spendingtracker.shared.api.GoalLine
import dev.spendingtracker.shared.api.GoalLineInput
import io.github.smiley4.ktoropenapi.delete
import io.github.smiley4.ktoropenapi.post
import io.github.smiley4.ktoropenapi.put
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Must be inside a HouseholdAccess scope. */
fun Route.goalBudgetRoutes() {
    route("/goals/{goalId}/lines") {
        post({
            operationId = "createGoalLine"
            description = "Adds a line to the goal's budget."
            request {
                pathParameter<String>("goalId")
                body<GoalLineInput>()
            }
            response {
                code(HttpStatusCode.Created) { body<GoalLine>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
                code(HttpStatusCode.NotFound) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val goalId = call.pathId("goalId", "Goal")
            val input = call.receive<GoalLineInput>().validated()
            val id = Uuid.random()
            val line = dbQuery {
                if (Goals.selectAll().where { (Goals.id eq goalId) and (Goals.householdId eq householdId) }.empty()) throw notFound("Goal")
                GoalLines.insert {
                    it[GoalLines.id] = id
                    it[GoalLines.householdId] = householdId
                    it[GoalLines.goalId] = goalId
                    it.write(input)
                }
                loadLine(householdId, goalId, id)
            }
            call.respond(HttpStatusCode.Created, line)
        }

        put("/{lineId}", {
            operationId = "updateGoalLine"
            request {
                pathParameter<String>("goalId")
                pathParameter<String>("lineId")
                body<GoalLineInput>()
            }
            response {
                code(HttpStatusCode.OK) { body<GoalLine>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
                code(HttpStatusCode.NotFound) { body<ApiError>() }
                code(HttpStatusCode.Conflict) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val goalId = call.pathId("goalId", "Goal")
            val id = call.pathId("lineId", "Budget line")
            val raw = call.receive<GoalLineInput>()
            val version = requireVersion(raw.version)
            val input = raw.validated()
            val line = dbQuery {
                val affected = GoalLines.update({ match(householdId, goalId, id) and (GoalLines.version eq version) }) {
                    it.write(input)
                    it[GoalLines.version] = version + 1
                    it[updatedAt] = Clock.System.now()
                }
                checkVersioned(affected, { exists(householdId, goalId, id) }, "Budget line")
                loadLine(householdId, goalId, id)
            }
            call.respond(line)
        }

        delete("/{lineId}", {
            operationId = "deleteGoalLine"
            description = "Deletes a budget line. The expenses that paid for it stay, as ordinary spending."
            request {
                pathParameter<String>("goalId")
                pathParameter<String>("lineId")
                queryParameter<Int>("version") { required = true }
            }
            response {
                code(HttpStatusCode.NoContent) {}
                code(HttpStatusCode.NotFound) { body<ApiError>() }
                code(HttpStatusCode.Conflict) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val goalId = call.pathId("goalId", "Goal")
            val id = call.pathId("lineId", "Budget line")
            val version = call.versionParam()
            dbQuery {
                val affected = GoalLines.deleteWhere { match(householdId, goalId, id) and (GoalLines.version eq version) }
                checkVersioned(affected, { exists(householdId, goalId, id) }, "Budget line")
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }

    put("/goal-expenses/{expenseId}", {
        operationId = "setGoalExpense"
        description = "Says which budget line an expense pays for, moving it off the one it was on; a null line takes it off."
        request {
            pathParameter<String>("expenseId")
            body<GoalExpenseInput>()
        }
        response {
            code(HttpStatusCode.NoContent) {}
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
            code(HttpStatusCode.NotFound) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val expenseId = call.pathId("expenseId", "Expense")
        val wanted = parseId(call.receive<GoalExpenseInput>().lineId, "lineId")
        dbQuery {
            val expense = Expenses.select(Expenses.refundOf)
                .where { (Expenses.id eq expenseId) and (Expenses.householdId eq householdId) }.singleOrNull() ?: throw notFound("Expense")
            if (wanted != null) {
                if (GoalLines.selectAll().where { (GoalLines.id eq wanted) and (GoalLines.householdId eq householdId) }.empty()) {
                    throw badRequest("invalid_line", "Unknown budget line", "lineId")
                }
                // Its original carries it: refunds are taken off what that paid.
                if (expense[Expenses.refundOf] != null) throw badRequest("is_refund", "Link the expense it refunds instead", "expenseId")
            }
            val current = GoalLineExpenses.selectAll().where { GoalLineExpenses.expenseId eq expenseId }.singleOrNull()
            when {
                current?.get(GoalLineExpenses.lineId) == wanted -> Unit
                wanted == null -> GoalLineExpenses.deleteWhere { GoalLineExpenses.expenseId eq expenseId }
                current != null -> GoalLineExpenses.update({ GoalLineExpenses.expenseId eq expenseId }) { it[lineId] = wanted }
                else -> GoalLineExpenses.insert {
                    it[id] = Uuid.random()
                    it[GoalLineExpenses.householdId] = householdId
                    it[lineId] = wanted
                    it[GoalLineExpenses.expenseId] = expenseId
                }
            }
        }
        call.respond(HttpStatusCode.NoContent)
    }
}

/** A budget line with the accounts its expenses were paid from. */
internal data class BudgetLine(val line: GoalLine, val payments: List<GoalPayment>)

/** Each goal's budget lines in the order they were added, with what was paid for them. Call inside a transaction. */
internal fun loadBudgets(householdId: Uuid, goalIds: List<Uuid>): Map<Uuid, List<BudgetLine>> {
    val lines = GoalLines.selectAll().where { (GoalLines.householdId eq householdId) and (GoalLines.goalId inList goalIds) }
        .orderBy(GoalLines.createdAt to SortOrder.ASC, GoalLines.id to SortOrder.ASC)
        .toList()
    if (lines.isEmpty()) return emptyMap()
    val paid = GoalLineExpenses.join(Expenses, JoinType.INNER, GoalLineExpenses.expenseId, Expenses.id)
        .select(GoalLineExpenses.lineId, Expenses.id, Expenses.date, Expenses.merchantId, Expenses.amountMinor, Expenses.accountId)
        .where { (GoalLineExpenses.householdId eq householdId) and (GoalLineExpenses.lineId inList lines.map { it[GoalLines.id] }) }
        .orderBy(Expenses.date to SortOrder.DESC)
        .toList()
    val refunded = loadRefundedMinor(householdId, paid.map { it[Expenses.id] })
    val merchants = if (paid.isEmpty()) emptyMap() else merchantNames(householdId)
    val byLine = paid.groupBy { it[GoalLineExpenses.lineId] }
    return lines.groupBy({ it[GoalLines.goalId] }) { row ->
        val rows = byLine[row[GoalLines.id]].orEmpty()
        val expenses = rows.map {
            GoalExpense(
                expenseId = it[Expenses.id].toString(),
                date = it[Expenses.date],
                merchant = it[Expenses.merchantId]?.let(merchants::get).orEmpty(),
                amountMinor = it[Expenses.amountMinor] - (refunded[it[Expenses.id]] ?: 0L),
            )
        }
        val paidMinor = expenses.sumOf { it.amountMinor }.coerceAtLeast(0)
        BudgetLine(
            line = GoalLine(
                id = row[GoalLines.id].toString(),
                name = row[GoalLines.name],
                plannedMinor = row[GoalLines.plannedMinor],
                agreedMinor = row[GoalLines.agreedMinor],
                dueDate = row[GoalLines.dueDate],
                settled = row[GoalLines.settled],
                notes = row[GoalLines.notes],
                version = row[GoalLines.version],
                paidMinor = paidMinor,
                expectedMinor = expectedCost(row[GoalLines.plannedMinor], row[GoalLines.agreedMinor], paidMinor, row[GoalLines.settled]),
                expenses = expenses,
            ),
            payments = rows.zip(expenses) { source, expense -> GoalPayment(source[Expenses.accountId]?.toString(), expense.amountMinor) },
        )
    }
}

private fun loadLine(householdId: Uuid, goalId: Uuid, id: Uuid): GoalLine =
    loadBudgets(householdId, listOf(goalId)).getValue(goalId).first { it.line.id == id.toString() }.line

private data class ValidLine(
    val name: String,
    val plannedMinor: Long,
    val agreedMinor: Long?,
    val dueDate: LocalDate?,
    val settled: Boolean,
    val notes: String,
)

private fun GoalLineInput.validated() = ValidLine(
    name = requiredText(name, "name"),
    plannedMinor = nonNegativeAmount(plannedMinor, "plannedMinor"),
    agreedMinor = agreedMinor?.let { nonNegativeAmount(it, "agreedMinor") },
    dueDate = dueDate,
    settled = settled,
    notes = optionalText(notes, "notes"),
)

private fun UpdateBuilder<*>.write(input: ValidLine) {
    this[GoalLines.name] = input.name
    this[GoalLines.plannedMinor] = input.plannedMinor
    this[GoalLines.agreedMinor] = input.agreedMinor
    this[GoalLines.dueDate] = input.dueDate
    this[GoalLines.settled] = input.settled
    this[GoalLines.notes] = input.notes
}

private fun match(householdId: Uuid, goalId: Uuid, id: Uuid) =
    (GoalLines.id eq id) and (GoalLines.goalId eq goalId) and (GoalLines.householdId eq householdId)

private fun exists(householdId: Uuid, goalId: Uuid, id: Uuid) = !GoalLines.selectAll().where { match(householdId, goalId, id) }.empty()
