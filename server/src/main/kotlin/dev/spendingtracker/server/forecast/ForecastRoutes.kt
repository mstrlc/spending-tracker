package dev.spendingtracker.server.forecast

import dev.spendingtracker.server.asset.wealthOn
import dev.spendingtracker.server.auth.userId
import dev.spendingtracker.server.category.dbValue
import dev.spendingtracker.server.common.badRequest
import dev.spendingtracker.server.common.checkVersioned
import dev.spendingtracker.server.common.dateParam
import dev.spendingtracker.server.common.optionalText
import dev.spendingtracker.server.common.parseId
import dev.spendingtracker.server.common.pathId
import dev.spendingtracker.server.common.requireVersion
import dev.spendingtracker.server.common.requiredText
import dev.spendingtracker.server.common.versionParam
import dev.spendingtracker.server.db.AssetContributions
import dev.spendingtracker.server.db.Assets
import dev.spendingtracker.server.db.Categories
import dev.spendingtracker.server.db.GoalLineExpenses
import dev.spendingtracker.server.db.Goals
import dev.spendingtracker.server.db.PlannedItems
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.server.goal.loadGoals
import dev.spendingtracker.server.household.household
import dev.spendingtracker.server.household.isMember
import dev.spendingtracker.server.overview.typicalWindow
import dev.spendingtracker.server.recurring.loadPayments
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.AssetKind
import dev.spendingtracker.shared.api.CategoryKind
import dev.spendingtracker.shared.api.Forecast
import dev.spendingtracker.shared.api.ForecastGoalPayment
import dev.spendingtracker.shared.api.GoalForecast
import dev.spendingtracker.shared.api.GoalStatus
import dev.spendingtracker.shared.api.PlannedItem
import dev.spendingtracker.shared.api.PlannedItemInput
import dev.spendingtracker.shared.api.PlannedKind
import dev.spendingtracker.shared.api.RecurringHealth
import dev.spendingtracker.shared.api.RecurringStatus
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
import kotlinx.datetime.YearMonth
import kotlinx.datetime.todayIn
import kotlinx.datetime.yearMonth
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val DEFAULT_MONTHS = 12
private const val MAX_MONTHS = 60
private val INTERVALS = setOf(1, 2, 3, 6, 12)

/** Must be inside a HouseholdAccess scope. */
fun Route.forecastRoutes() {
    get("/forecast", {
        operationId = "getForecast"
        description = "Money at hand projected to the end of the running month and of the ones after it, from planned " +
            "income and expenses, recurring payments and typical spending, against what the goals' plans claim."
        request {
            queryParameter<String>("today") { description = "The caller's date, YYYY-MM-DD; defaults to the server's" }
            queryParameter<Int>("months") { description = "How many months after the running one, 1–$MAX_MONTHS (default $DEFAULT_MONTHS)" }
        }
        response {
            code(HttpStatusCode.OK) { body<Forecast>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        val today = call.dateParam("today") ?: Clock.System.todayIn(TimeZone.currentSystemDefault())
        val count = call.request.queryParameters["months"]?.let {
            it.toIntOrNull()?.takeIf { n -> n in 1..MAX_MONTHS } ?: throw badRequest("invalid_months", "months must be 1–$MAX_MONTHS", "months")
        } ?: DEFAULT_MONTHS
        call.respond(call.forecast(today, count))
    }

    route("/planned-items") {
        post({
            operationId = "createPlannedItem"
            request { body<PlannedItemInput>() }
            response {
                code(HttpStatusCode.Created) { body<PlannedItem>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val raw = call.receive<PlannedItemInput>()
            val id = Uuid.random()
            val item = dbQuery {
                val input = raw.validated(householdId)
                PlannedItems.insert {
                    it[PlannedItems.id] = id
                    it[PlannedItems.householdId] = householdId
                    it.write(input)
                    it[createdBy] = call.userId
                }
                PlannedItems.selectAll().where { match(householdId, id) }.single().toItem()
            }
            call.respond(HttpStatusCode.Created, item)
        }

        put("/{itemId}", {
            operationId = "updatePlannedItem"
            request {
                pathParameter<String>("itemId")
                body<PlannedItemInput>()
            }
            response {
                code(HttpStatusCode.OK) { body<PlannedItem>() }
                code(HttpStatusCode.BadRequest) { body<ApiError>() }
                code(HttpStatusCode.NotFound) { body<ApiError>() }
                code(HttpStatusCode.Conflict) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val id = call.pathId("itemId", "Planned item")
            val raw = call.receive<PlannedItemInput>()
            val version = requireVersion(raw.version)
            val item = dbQuery {
                val input = raw.validated(householdId)
                val affected = PlannedItems.update({ match(householdId, id) and (PlannedItems.version eq version) }) {
                    it.write(input)
                    it[PlannedItems.version] = version + 1
                    it[updatedAt] = Clock.System.now()
                }
                checkVersioned(affected, { exists(householdId, id) }, "Planned item")
                PlannedItems.selectAll().where { match(householdId, id) }.single().toItem()
            }
            call.respond(item)
        }

        delete("/{itemId}", {
            operationId = "deletePlannedItem"
            request {
                pathParameter<String>("itemId")
                queryParameter<Int>("version") { required = true }
            }
            response {
                code(HttpStatusCode.NoContent) {}
                code(HttpStatusCode.NotFound) { body<ApiError>() }
                code(HttpStatusCode.Conflict) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val id = call.pathId("itemId", "Planned item")
            val version = call.versionParam()
            dbQuery {
                val affected = PlannedItems.deleteWhere { match(householdId, id) and (PlannedItems.version eq version) }
                checkVersioned(affected, { exists(householdId, id) }, "Planned item")
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

/** Money at hand projected from [today] to the end of the running month and of the [count] after it. */
internal suspend fun RoutingCall.forecast(today: LocalDate, count: Int): Forecast {
    val householdId = household.id
    val wealth = wealthOn(today)
    val window = typicalWindow(householdId, today)
    return dbQuery {
        val planned = PlannedItems.selectAll().where { PlannedItems.householdId eq householdId }
            .orderBy(PlannedItems.date to SortOrder.ASC, PlannedItems.name to SortOrder.ASC)
            .map { it.toItem() }
        val goals = loadGoals(householdId, today, window?.typical?.spendingMinor?.takeIf { it > 0 }).filter { it.status == GoalStatus.ACTIVE }

        val goalPayments = goals.flatMap { goal ->
            goal.lines.filter { it.dueDate != null && it.expectedMinor > it.paidMinor }
                .map { ForecastGoalPayment(goal.id, goal.name, it.id, it.name, it.dueDate!!, it.expectedMinor - it.paidMinor) }
        }.sortedBy { it.date }

        // An investment category's payments are counted with what is usually invested, not as spending.
        val investmentCategories = Categories.select(Categories.id)
            .where { (Categories.householdId eq householdId) and (Categories.kind eq CategoryKind.INVESTMENT.dbValue) }
            .map { it[Categories.id].toString() }.toSet()
        val payments = loadPayments(householdId, today).filter { it.status != RecurringStatus.DISMISSED && it.categoryId !in investmentCategories }
        val active = payments.filter { it.status == RecurringStatus.ACTIVE }

        val months = window?.months.orEmpty()
        // What a goal paid for is a one-off with a budget of its own, not everyday spending.
        val forGoals = GoalLineExpenses.select(GoalLineExpenses.expenseId).where { GoalLineExpenses.householdId eq householdId }
            .mapTo(HashSet()) { it[GoalLineExpenses.expenseId] }
        val spends = window?.spends.orEmpty().filter { it.expenseId !in forGoals }
        val byMerchant = spends.groupBy { it.merchantId?.toString() }.mapValues { (_, rows) -> rows.sumOf { it.amountMinor } }
        val other = otherSpending(
            totalMinor = spends.sumOf { it.amountMinor },
            months = months,
            // Ended ones too: they were paid in those months and won't be again.
            recurring = payments.map { PastRecurring(byMerchant[it.merchantId] ?: 0L, it.expectedAmountMinor, it.anchorDate, it.intervalMonths) },
        )
        val put = putAside(householdId, months, today)

        val start = wealth.liquidMinor.takeIf { wealth.liquidKnown }
        val projection = start?.let {
            project(
                ForecastInputs(
                    today = today,
                    startMinor = it,
                    cardsMinor = -wealth.cardsMinor,
                    otherSpendingMinor = other,
                    spreadMinor = spread(months.map { m -> spends.filter { s -> s.date.yearMonth == m }.sumOf { s -> s.amountMinor } }),
                    investingMinor = median(months.map { m -> put[m] ?: 0L }).coerceAtLeast(0),
                    investedThisMonthMinor = put[today.yearMonth] ?: 0L,
                    recurring = active.map { p -> Dues(p.expectedAmountMinor, p.anchorDate, p.intervalMonths) },
                    awaitedMinor = active.filter { p -> p.health == RecurringHealth.DUE }.sumOf { p -> p.expectedAmountMinor },
                    income = planned.filter { p -> p.kind == PlannedKind.INCOME }.map { p -> p.dues() },
                    planned = planned.filter { p -> p.kind == PlannedKind.EXPENSE }.map { p -> PlannedOut(p.dues(), p.goalId?.let(Uuid::parse)) } +
                        goalPayments.map { p -> PlannedOut(Dues(p.amountMinor, p.date, null, overdue = p.date <= today), Uuid.parse(p.goalId)) },
                    goals = goals.map { g -> GoalPlan(Uuid.parse(g.id), g.targetMinor, g.savedMinor, g.monthlyMinor, g.paidMinor) },
                ),
                count,
            )
        }
        val names = goals.associate { it.id to it.name }
        Forecast(
            startMinor = start,
            months = projection?.months.orEmpty(),
            goals = projection?.goals.orEmpty().map {
                GoalForecast(it.id.toString(), names.getValue(it.id.toString()), it.reachedMonth?.toString(), it.shortMonth?.toString(), it.shortMinor)
            },
            shortMonth = projection?.months?.firstOrNull { it.freeMinor < 0 }?.month,
            emptyMonth = projection?.months?.firstOrNull { it.endMinor < 0 }?.month,
            otherSpendingMinor = other,
            basedOnMonths = months.size,
            planned = planned,
            goalPayments = goalPayments,
        )
    }
}

/**
 * What left money at hand for assets and loans by month: [months] and [today]'s. Savings are money at hand themselves,
 * and paying off a card pays for spending already counted. Call inside a transaction.
 */
private fun putAside(householdId: Uuid, months: List<YearMonth>, today: LocalDate): Map<YearMonth, Long> {
    val from = (months.firstOrNull() ?: today.yearMonth).firstDay
    return AssetContributions.join(Assets, JoinType.INNER, AssetContributions.assetId, Assets.id)
        .select(AssetContributions.date, AssetContributions.amountMinor)
        .where {
            (AssetContributions.householdId eq householdId) and AssetContributions.date.between(from, today) and
                (Assets.kind notInList listOf(AssetKind.SAVINGS, AssetKind.CARD_DEBT).map { it.name.lowercase() })
        }
        .groupBy({ it[AssetContributions.date].yearMonth }) { it[AssetContributions.amountMinor] }
        .mapValues { (_, amounts) -> amounts.sum() }
}

private fun PlannedItem.dues() = Dues(amountMinor, date, intervalMonths, lastDate)

private data class ValidItem(
    val kind: PlannedKind,
    val name: String,
    val amountMinor: Long,
    val date: LocalDate,
    val intervalMonths: Int?,
    val lastDate: LocalDate?,
    val ownerUserId: Uuid?,
    val goalId: Uuid?,
    val notes: String,
)

/** Call inside a transaction. */
private fun PlannedItemInput.validated(householdId: Uuid): ValidItem {
    if (amountMinor <= 0) throw badRequest("invalid_amount", "The amount must be more than 0", "amountMinor")
    val interval = intervalMonths
    if (interval != null && interval !in INTERVALS) throw badRequest("invalid_interval", "Once, or every 1, 2, 3, 6 or 12 months", "intervalMonths")
    val last = lastDate
    if (last != null && interval == null) throw badRequest("invalid_last_date", "Only something that repeats can have an end", "lastDate")
    if (last != null && last < date) throw badRequest("invalid_last_date", "The end can't be before the first date", "lastDate")
    val owner = parseId(ownerUserId, "ownerUserId")
    if (owner != null && !isMember(householdId, owner)) {
        throw badRequest("invalid_member", "Whose must be a member of the household", "ownerUserId")
    }
    val goal = parseId(goalId, "goalId")
    if (goal != null) {
        if (kind != PlannedKind.EXPENSE) throw badRequest("invalid_goal", "Only an expense can be paid from a goal", "goalId")
        if (Goals.selectAll().where { (Goals.householdId eq householdId) and (Goals.id eq goal) }.empty()) {
            throw badRequest("invalid_goal", "Unknown goal", "goalId")
        }
    }
    return ValidItem(kind, requiredText(name, "name"), amountMinor, date, interval, last, owner, goal, optionalText(notes, "notes"))
}

private fun UpdateBuilder<*>.write(input: ValidItem) {
    this[PlannedItems.kind] = input.kind.name.lowercase()
    this[PlannedItems.name] = input.name
    this[PlannedItems.amountMinor] = input.amountMinor
    this[PlannedItems.date] = input.date
    this[PlannedItems.intervalMonths] = input.intervalMonths
    this[PlannedItems.lastDate] = input.lastDate
    this[PlannedItems.ownerUserId] = input.ownerUserId
    this[PlannedItems.goalId] = input.goalId
    this[PlannedItems.notes] = input.notes
}

private fun ResultRow.toItem() = PlannedItem(
    id = this[PlannedItems.id].toString(),
    kind = PlannedKind.valueOf(this[PlannedItems.kind].uppercase()),
    name = this[PlannedItems.name],
    amountMinor = this[PlannedItems.amountMinor],
    date = this[PlannedItems.date],
    intervalMonths = this[PlannedItems.intervalMonths],
    lastDate = this[PlannedItems.lastDate],
    ownerUserId = this[PlannedItems.ownerUserId]?.toString(),
    goalId = this[PlannedItems.goalId]?.toString(),
    notes = this[PlannedItems.notes],
    version = this[PlannedItems.version],
)

private fun match(householdId: Uuid, id: Uuid) = (PlannedItems.id eq id) and (PlannedItems.householdId eq householdId)

private fun exists(householdId: Uuid, id: Uuid) = !PlannedItems.selectAll().where { match(householdId, id) }.empty()
