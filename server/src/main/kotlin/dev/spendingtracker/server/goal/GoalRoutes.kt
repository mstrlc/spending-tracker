package dev.spendingtracker.server.goal

import dev.spendingtracker.server.asset.wealthOn
import dev.spendingtracker.server.auth.userId
import dev.spendingtracker.server.common.badRequest
import dev.spendingtracker.server.common.checkVersioned
import dev.spendingtracker.server.common.dateParam
import dev.spendingtracker.server.common.nonNegativeAmount
import dev.spendingtracker.server.common.optionalText
import dev.spendingtracker.server.common.parseId
import dev.spendingtracker.server.common.pathId
import dev.spendingtracker.server.common.requireVersion
import dev.spendingtracker.server.common.requiredText
import dev.spendingtracker.server.common.versionParam
import dev.spendingtracker.server.db.Accounts
import dev.spendingtracker.server.db.GoalAllocations
import dev.spendingtracker.server.db.Goals
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.server.household.household
import dev.spendingtracker.server.household.isMember
import dev.spendingtracker.server.overview.householdTypicalMonth
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.Goal
import dev.spendingtracker.shared.api.GoalAccount
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalHealth
import dev.spendingtracker.shared.api.GoalInput
import dev.spendingtracker.shared.api.GoalPriority
import dev.spendingtracker.shared.api.GoalStatus
import dev.spendingtracker.shared.api.GoalsOverview
import io.github.smiley4.ktoropenapi.delete
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.github.smiley4.ktoropenapi.put
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.route
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import org.jetbrains.exposed.v1.core.ResultRow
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

// The accounts that count as money at hand (see wealthOn); only their balances can be assigned.
private val LIQUID_KINDS = listOf("bank", "savings", "cash")
private const val MAX_TARGET_MONTHS = 60

/** Must be inside a HouseholdAccess scope. */
fun Route.goalRoutes() = route("/goals") {
    get({
        operationId = "getGoals"
        description = "What the household saves for and how each goal stands on the given day, with how much of the money " +
            "at hand is assigned to goals and how much isn't."
        request {
            queryParameter<String>("today") { description = "The caller's date, YYYY-MM-DD; defaults to the server's" }
        }
        response {
            code(HttpStatusCode.OK) { body<GoalsOverview>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val today = call.today()
        val wealth = call.wealthOn(today)
        val typical = typicalSpending(householdId, today)
        val overview = dbQuery {
            val goals = loadGoals(householdId, today, typical)
            val active = goals.filter { it.status == GoalStatus.ACTIVE }
            val assigned = active.sumOf { goal -> goal.claims.sumOf { it.amountMinor } }
            val assignedByAccount = active.flatMap { it.claims }.filter { it.accountId != null }
                .groupBy { it.accountId!! }.mapValues { (_, parts) -> parts.sumOf { it.amountMinor } }
            val liquid = wealth.liquidMinor.takeIf { wealth.liquidKnown }
            GoalsOverview(
                goals = goals,
                liquidMinor = liquid,
                assignedMinor = assigned,
                unassignedMinor = liquid?.minus(assigned),
                monthlyMinor = active.filter { it.health != GoalHealth.REACHED }.sumOf { it.monthlyMinor },
                typicalSpendingMinor = typical,
                accounts = Accounts.select(Accounts.id, Accounts.kind, Accounts.status).where { Accounts.householdId eq householdId }
                    .orderBy(Accounts.name)
                    .filter {
                        val open = it[Accounts.kind] in LIQUID_KINDS && it[Accounts.status] != "closed"
                        open || it[Accounts.id].toString() in assignedByAccount
                    }
                    .map {
                        val value = wealth.liquidAccounts[it[Accounts.id]]
                        val taken = assignedByAccount[it[Accounts.id].toString()] ?: 0L
                        GoalAccount(it[Accounts.id].toString(), value, taken, value?.minus(taken))
                    },
            )
        }
        call.respond(overview)
    }

    post({
        operationId = "createGoal"
        request {
            queryParameter<String>("today")
            body<GoalInput>()
        }
        response {
            code(HttpStatusCode.Created) { body<Goal>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val today = call.today()
        val raw = call.receive<GoalInput>()
        val typical = typicalSpending(householdId, today)
        val id = Uuid.random()
        val goal = dbQuery {
            val input = raw.validated(householdId)
            Goals.insert {
                it[Goals.id] = id
                it[Goals.householdId] = householdId
                it.write(input)
                it[createdBy] = call.userId
            }
            writeAllocations(householdId, id, input.allocations)
            loadGoals(householdId, today, typical, id).single()
        }
        call.respond(HttpStatusCode.Created, goal)
    }

    put("/{goalId}", {
        operationId = "updateGoal"
        description = "Changes a goal and replaces the money assigned to it, in one step."
        request {
            pathParameter<String>("goalId")
            queryParameter<String>("today")
            body<GoalInput>()
        }
        response {
            code(HttpStatusCode.OK) { body<Goal>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
            code(HttpStatusCode.NotFound) { body<ApiError>() }
            code(HttpStatusCode.Conflict) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val id = call.pathId("goalId", "Goal")
        val today = call.today()
        val raw = call.receive<GoalInput>()
        val version = requireVersion(raw.version)
        val typical = typicalSpending(householdId, today)
        val goal = dbQuery {
            val input = raw.validated(householdId)
            val affected = Goals.update({ match(householdId, id) and (Goals.version eq version) }) {
                it.write(input)
                it[Goals.version] = version + 1
                it[updatedAt] = Clock.System.now()
            }
            checkVersioned(affected, { exists(householdId, id) }, "Goal")
            writeAllocations(householdId, id, input.allocations)
            loadGoals(householdId, today, typical, id).single()
        }
        call.respond(goal)
    }

    delete("/{goalId}", {
        operationId = "deleteGoal"
        description = "Deletes a goal; the money assigned to it is free again."
        request {
            pathParameter<String>("goalId")
            queryParameter<Int>("version") { required = true }
        }
        response {
            code(HttpStatusCode.NoContent) {}
            code(HttpStatusCode.NotFound) { body<ApiError>() }
            code(HttpStatusCode.Conflict) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val id = call.pathId("goalId", "Goal")
        val version = call.versionParam()
        dbQuery {
            val affected = Goals.deleteWhere { match(householdId, id) and (Goals.version eq version) }
            checkVersioned(affected, { exists(householdId, id) }, "Goal")
        }
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun RoutingCall.today(): LocalDate = dateParam("today") ?: Clock.System.todayIn(TimeZone.currentSystemDefault())

private suspend fun typicalSpending(householdId: Uuid, today: LocalDate): Long? =
    householdTypicalMonth(householdId, today)?.spendingMinor?.takeIf { it > 0 }

private data class ValidGoal(
    val name: String,
    val status: GoalStatus,
    val priority: GoalPriority,
    val targetMinor: Long?,
    val targetMonths: Int?,
    val targetDate: LocalDate?,
    val monthlyMinor: Long,
    val ownerUserId: Uuid?,
    val notes: String,
    /** By account; null is money at hand in general. */
    val allocations: Map<Uuid?, Long>,
)

/** Call inside a transaction. */
private fun GoalInput.validated(householdId: Uuid): ValidGoal {
    val amount = targetMinor
    val months = targetMonths
    if ((amount == null) == (months == null)) {
        throw badRequest("invalid_target", "Set either a target amount or a number of months", "targetMinor")
    }
    if (amount != null && amount <= 0) throw badRequest("invalid_amount", "The target must be more than 0", "targetMinor")
    if (months != null && months !in 1..MAX_TARGET_MONTHS) {
        throw badRequest("invalid_months", "Between 1 and $MAX_TARGET_MONTHS months", "targetMonths")
    }
    val owner = parseId(ownerUserId, "ownerUserId")
    if (owner != null && !isMember(householdId, owner)) {
        throw badRequest("invalid_member", "Whose must be a member of the household", "ownerUserId")
    }
    val parts = allocations.map { parseId(it.accountId, "allocations") to it.amountMinor }
    if (parts.any { it.second <= 0 }) throw badRequest("invalid_amount", "Assigned amounts must be more than 0", "allocations")
    if (parts.distinctBy { it.first }.size != parts.size) {
        throw badRequest("duplicate_account", "Each account can be listed once", "allocations")
    }
    val accountIds = parts.mapNotNull { it.first }
    if (accountIds.isNotEmpty()) {
        val usable = Accounts.select(Accounts.id).where {
            (Accounts.householdId eq householdId) and (Accounts.id inList accountIds) and (Accounts.kind inList LIQUID_KINDS)
        }.count().toInt()
        if (usable != accountIds.size) {
            throw badRequest("invalid_account", "Money can be assigned from current, savings and cash accounts", "allocations")
        }
    }
    return ValidGoal(
        name = requiredText(name, "name"),
        status = status,
        priority = priority,
        targetMinor = amount,
        targetMonths = months,
        targetDate = targetDate,
        monthlyMinor = nonNegativeAmount(monthlyMinor, "monthlyMinor"),
        ownerUserId = owner,
        notes = optionalText(notes, "notes"),
        allocations = parts.toMap(),
    )
}

private fun UpdateBuilder<*>.write(input: ValidGoal) {
    this[Goals.name] = input.name
    this[Goals.status] = input.status.name.lowercase()
    this[Goals.priority] = input.priority.name.lowercase()
    this[Goals.targetMinor] = input.targetMinor
    this[Goals.targetMonths] = input.targetMonths
    this[Goals.targetDate] = input.targetDate
    this[Goals.monthlyMinor] = input.monthlyMinor
    this[Goals.ownerUserId] = input.ownerUserId
    this[Goals.notes] = input.notes
}

/** Makes the goal's allocations [wanted], touching only the ones that differ so the activity log shows real changes. */
private fun writeAllocations(householdId: Uuid, goalId: Uuid, wanted: Map<Uuid?, Long>) {
    val current = GoalAllocations.selectAll().where { GoalAllocations.goalId eq goalId }.toList()
    for (row in current) {
        val id = row[GoalAllocations.id]
        val amount = wanted[row[GoalAllocations.accountId]]
        if (amount == null) {
            GoalAllocations.deleteWhere { GoalAllocations.id eq id }
        } else if (amount != row[GoalAllocations.amountMinor]) {
            GoalAllocations.update({ GoalAllocations.id eq id }) { it[amountMinor] = amount }
        }
    }
    val known = current.map { it[GoalAllocations.accountId] }.toSet()
    for ((account, amount) in wanted) {
        if (account in known) continue
        GoalAllocations.insert {
            it[id] = Uuid.random()
            it[GoalAllocations.householdId] = householdId
            it[GoalAllocations.goalId] = goalId
            it[accountId] = account
            it[amountMinor] = amount
        }
    }
}

/** The household's goals (or just [id]) as they stand on [today]. Call inside a transaction. */
internal fun loadGoals(householdId: Uuid, today: LocalDate, typicalSpendingMinor: Long?, id: Uuid? = null): List<Goal> {
    val rows = Goals.selectAll().where { if (id == null) Goals.householdId eq householdId else match(householdId, id) }.toList()
    if (rows.isEmpty()) return emptyList()
    val allocations = GoalAllocations.selectAll()
        .where { (GoalAllocations.householdId eq householdId) and (GoalAllocations.goalId inList rows.map { it[Goals.id] }) }
        .groupBy({ it[GoalAllocations.goalId] }) {
            GoalAllocation(it[GoalAllocations.accountId]?.toString(), it[GoalAllocations.amountMinor])
        }
    val budgets = loadBudgets(householdId, rows.map { it[Goals.id] })
    return rows.map {
        val parts = allocations[it[Goals.id]].orEmpty().sortedByDescending { a -> a.amountMinor }
        it.toGoal(parts, budgets[it[Goals.id]].orEmpty(), typicalSpendingMinor, today)
    }
        .sortedWith(compareBy({ it.status }, { it.priority }, { it.targetDate ?: LocalDate(9999, 12, 31) }, { it.name.lowercase() }))
}

private fun ResultRow.toGoal(allocations: List<GoalAllocation>, budget: List<BudgetLine>, typicalSpendingMinor: Long?, today: LocalDate): Goal {
    val status = GoalStatus.valueOf(this[Goals.status].uppercase())
    val months = this[Goals.targetMonths]
    val target = this[Goals.targetMinor] ?: typicalSpendingMinor?.let { it * months!! }
    val paid = budget.sumOf { it.line.paidMinor }
    val saved = maxOf(allocations.sumOf { it.amountMinor }, paid)
    val progress = goalProgress(target, saved, this[Goals.monthlyMinor], this[Goals.targetDate], status == GoalStatus.DONE, today)
    return Goal(
        id = this[Goals.id].toString(),
        name = this[Goals.name],
        status = status,
        priority = GoalPriority.valueOf(this[Goals.priority].uppercase()),
        targetMinor = target,
        targetMonths = months,
        targetDate = this[Goals.targetDate],
        monthlyMinor = this[Goals.monthlyMinor],
        ownerUserId = this[Goals.ownerUserId]?.toString(),
        notes = this[Goals.notes],
        version = this[Goals.version],
        allocations = allocations,
        savedMinor = saved,
        paidMinor = paid,
        claims = if (status == GoalStatus.DONE) emptyList() else drawDown(allocations, budget.flatMap { it.payments }),
        lines = budget.map { it.line },
        remainingMinor = progress.remainingMinor,
        neededMonthlyMinor = progress.neededMonthlyMinor,
        expectedMonth = progress.expectedMonth?.toString(),
        health = progress.health,
    )
}

private fun match(householdId: Uuid, id: Uuid) = (Goals.id eq id) and (Goals.householdId eq householdId)

private fun exists(householdId: Uuid, id: Uuid) = !Goals.selectAll().where { match(householdId, id) }.empty()
