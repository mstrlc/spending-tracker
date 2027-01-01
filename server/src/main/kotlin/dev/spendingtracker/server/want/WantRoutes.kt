package dev.spendingtracker.server.want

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
import dev.spendingtracker.server.db.Categories
import dev.spendingtracker.server.db.Wants
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.server.forecast.forecast
import dev.spendingtracker.server.goal.loadGoals
import dev.spendingtracker.server.household.household
import dev.spendingtracker.server.household.isMember
import dev.spendingtracker.server.inbox.FxTable
import dev.spendingtracker.server.inbox.toMinor
import dev.spendingtracker.server.market.market
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.GoalStatus
import dev.spendingtracker.shared.api.PlannedKind
import dev.spendingtracker.shared.api.Want
import dev.spendingtracker.shared.api.WantInput
import dev.spendingtracker.shared.api.WantPreview
import dev.spendingtracker.shared.api.WantPreviewInput
import dev.spendingtracker.shared.api.WantStatus
import dev.spendingtracker.shared.api.WantsOverview
import io.github.smiley4.ktoropenapi.delete
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.github.smiley4.ktoropenapi.put
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.application
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.route
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val MONTHS_AHEAD = 12

/** Must be inside a HouseholdAccess scope. */
fun Route.wantRoutes() = route("/wants") {
    get({
        operationId = "getWants"
        description = "Things the household would like to buy, and when each fits into the money no goal claims."
        request { queryParameter<String>("today") { description = "The caller's date, YYYY-MM-DD; defaults to the server's" } }
        response {
            code(HttpStatusCode.OK) { body<WantsOverview>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        call.respond(call.wants(call.dateParam("today") ?: serverToday()))
    }

    post({
        operationId = "createWant"
        request {
            queryParameter<String>("today") {}
            body<WantInput>()
        }
        response {
            code(HttpStatusCode.Created) { body<Want>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val raw = call.receive<WantInput>()
        val id = Uuid.random()
        dbQuery {
            val input = raw.validated(householdId)
            Wants.insert {
                it[Wants.id] = id
                it[Wants.householdId] = householdId
                it.write(input)
                it[createdBy] = call.userId
            }
        }
        call.respond(HttpStatusCode.Created, call.want(id))
    }

    post("/preview", {
        operationId = "previewWant"
        description = "Reads a product's page to fill in a want with. Saves nothing."
        request { body<WantPreviewInput>() }
        response {
            code(HttpStatusCode.OK) { body<WantPreview>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
        }
    }) {
        val currency = call.household.currency
        val page = call.application.productPages.read(requiredText(call.receive<WantPreviewInput>().url, "url", MAX_LINK))
        val from = page.currency
        val original = if (page.price != null && from != null) runCatching { toMinor(page.price, from) }.getOrNull() else null
        val price = when {
            original == null || from == null -> null
            from == currency -> original
            else -> serverToday().let { today ->
                call.application.market.refreshFx(today)
                dbQuery { FxTable.load(setOf(from, currency)).convert(original, from, currency, today) }
            }
        }
        call.respond(
            WantPreview(
                url = page.url,
                name = page.name,
                imageUrl = page.imageUrl,
                shop = page.shop,
                priceMinor = price?.takeIf { it > 0 },
                originalPriceMinor = original.takeIf { from != currency },
                originalCurrency = from.takeIf { original != null && it != currency },
            ),
        )
    }

    put("/{wantId}", {
        operationId = "updateWant"
        request {
            pathParameter<String>("wantId")
            queryParameter<String>("today") {}
            body<WantInput>()
        }
        response {
            code(HttpStatusCode.OK) { body<Want>() }
            code(HttpStatusCode.BadRequest) { body<ApiError>() }
            code(HttpStatusCode.NotFound) { body<ApiError>() }
            code(HttpStatusCode.Conflict) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val id = call.pathId("wantId", "Want")
        val raw = call.receive<WantInput>()
        val version = requireVersion(raw.version)
        dbQuery {
            val input = raw.validated(householdId)
            val affected = Wants.update({ match(householdId, id) and (Wants.version eq version) }) {
                it.write(input)
                it[Wants.version] = version + 1
                it[updatedAt] = Clock.System.now()
            }
            checkVersioned(affected, { exists(householdId, id) }, "Want")
        }
        call.respond(call.want(id))
    }

    delete("/{wantId}", {
        operationId = "deleteWant"
        request {
            pathParameter<String>("wantId")
            queryParameter<Int>("version") { required = true }
        }
        response {
            code(HttpStatusCode.NoContent) {}
            code(HttpStatusCode.NotFound) { body<ApiError>() }
            code(HttpStatusCode.Conflict) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val id = call.pathId("wantId", "Want")
        val version = call.versionParam()
        dbQuery {
            val affected = Wants.deleteWhere { match(householdId, id) and (Wants.version eq version) }
            checkVersioned(affected, { exists(householdId, id) }, "Want")
        }
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun serverToday() = Clock.System.todayIn(TimeZone.currentSystemDefault())

private suspend fun RoutingCall.want(id: Uuid): Want =
    wants(dateParam("today") ?: serverToday()).wants.first { it.id == id.toString() }

private suspend fun RoutingCall.wants(today: LocalDate): WantsOverview {
    val householdId = household.id
    val forecast = forecast(today, MONTHS_AHEAD)
    return dbQuery {
        // Only what they claim matters here, which doesn't depend on a typical month.
        val goals = loadGoals(householdId, today, null).filter { it.status == GoalStatus.ACTIVE }
        val free = forecast.startMinor?.let { start ->
            // Credit cards are paid off in the running month, so what they're owed isn't free today either.
            val cards = forecast.months.firstOrNull()?.cardsMinor ?: 0
            FreeMoney(start - cards - goals.sumOf { goal -> goal.claims.sumOf { it.amountMinor } }, forecast.months)
        }
        val wants = Wants.selectAll().where { Wants.householdId eq householdId }
            .orderBy(Wants.createdAt to SortOrder.DESC, Wants.id to SortOrder.ASC)
            .map { it.toWant(free) }
            .sortedBy { it.status.ordinal }
        val total = wants.filter { it.status == WantStatus.WANTED }.sumOf { it.priceMinor ?: 0 }
        val totalFit = free?.takeIf { total > 0 }?.fits(total)
        WantsOverview(
            wants = wants,
            freeMinor = free?.nowMinor,
            lowestMonth = free?.lowestMonth,
            totalMinor = total,
            totalFit = totalFit?.fit,
            totalFitMonth = totalFit?.month,
            hasGoals = goals.isNotEmpty(),
            hasPlannedIncome = forecast.planned.any { it.kind == PlannedKind.INCOME },
        )
    }
}

private data class ValidWant(val input: WantInput, val categoryId: Uuid?, val ownerUserId: Uuid?)

/** Call inside a transaction. */
private fun WantInput.validated(householdId: Uuid): ValidWant {
    val price = priceMinor
    if (price != null && nonNegativeAmount(price, "priceMinor") == 0L) throw badRequest("invalid_amount", "The price must be more than 0", "priceMinor")
    val category = parseId(categoryId, "categoryId")
    if (category != null && Categories.selectAll().where { (Categories.householdId eq householdId) and (Categories.id eq category) }.empty()) {
        throw badRequest("invalid_category", "Unknown category", "categoryId")
    }
    val owner = parseId(ownerUserId, "ownerUserId")
    if (owner != null && !isMember(householdId, owner)) {
        throw badRequest("invalid_member", "Whose must be a member of the household", "ownerUserId")
    }
    return ValidWant(
        copy(
            name = requiredText(name, "name"),
            url = link(url, "url"),
            imageUrl = link(imageUrl, "imageUrl"),
            shop = optionalText(shop, "shop", 200),
            notes = optionalText(notes, "notes"),
        ),
        category,
        owner,
    )
}

/** Shown as a link and a picture, so only web addresses: nothing like `javascript:`. */
private fun link(value: String, field: String): String {
    val text = optionalText(value, field, MAX_LINK)
    if (text.isNotEmpty() && webUrl(text) == null) throw badRequest("invalid_url", "Enter a web link, like https://…", field)
    return text
}

private fun UpdateBuilder<*>.write(want: ValidWant) {
    this[Wants.name] = want.input.name
    this[Wants.url] = want.input.url
    this[Wants.imageUrl] = want.input.imageUrl
    this[Wants.shop] = want.input.shop
    this[Wants.priceMinor] = want.input.priceMinor
    this[Wants.categoryId] = want.categoryId
    this[Wants.ownerUserId] = want.ownerUserId
    this[Wants.notes] = want.input.notes
    this[Wants.status] = want.input.status.name.lowercase()
}

private fun ResultRow.toWant(free: FreeMoney?): Want {
    val status = WantStatus.valueOf(this[Wants.status].uppercase())
    val price = this[Wants.priceMinor]
    val fit = if (status == WantStatus.WANTED && price != null) free?.fits(price) else null
    return Want(
        id = this[Wants.id].toString(),
        name = this[Wants.name],
        url = this[Wants.url],
        imageUrl = this[Wants.imageUrl],
        shop = this[Wants.shop],
        priceMinor = price,
        categoryId = this[Wants.categoryId]?.toString(),
        ownerUserId = this[Wants.ownerUserId]?.toString(),
        notes = this[Wants.notes],
        status = status,
        version = this[Wants.version],
        fit = fit?.fit,
        fitMonth = fit?.month,
    )
}

private fun match(householdId: Uuid, id: Uuid) = (Wants.id eq id) and (Wants.householdId eq householdId)

private fun exists(householdId: Uuid, id: Uuid) = !Wants.selectAll().where { match(householdId, id) }.empty()
