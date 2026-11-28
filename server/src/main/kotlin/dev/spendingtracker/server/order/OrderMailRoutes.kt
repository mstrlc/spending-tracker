package dev.spendingtracker.server.order

import dev.spendingtracker.server.common.conflict
import dev.spendingtracker.server.common.notFound
import dev.spendingtracker.server.common.pathId
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.server.household.household
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.api.OrderMail
import dev.spendingtracker.shared.api.OrderMailCheck
import dev.spendingtracker.shared.api.OrderMailbox
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.application
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.route

/** Must be inside a HouseholdAccess scope. */
fun Route.orderMailRoutes() = route("/order-mail") {
    get({
        operationId = "getOrderMailbox"
        description = "The household's order mailbox: whether the server reads one for it, when it last did, and the " +
            "emails received, newest first."
        response { code(HttpStatusCode.OK) { body<OrderMailbox>() } }
    }) {
        val householdId = call.household.id
        val mailer = call.application.orderMailer
        call.respond(
            mailer?.mailbox(householdId)
                ?: OrderMailbox(false, null, null, "", dbQuery { loadOrderMails(householdId) }),
        )
    }

    post("/check", {
        operationId = "checkOrderMailbox"
        description = "Reads the order mailbox now instead of waiting for the next scheduled check."
        response {
            code(HttpStatusCode.OK) { body<OrderMailCheck>() }
            code(HttpStatusCode.Conflict) { body<ApiError>() }
        }
    }) {
        val householdId = call.household.id
        val mailer = call.application.orderMailer?.takeIf { it.isFor(householdId) }
            ?: throw conflict("not_configured", "No order mailbox is set up for this household")
        call.respond(mailer.checkFor(householdId))
    }

    route("/{mailId}") {
        post("/read", {
            operationId = "readOrderMailAgain"
            description = "Reads a received email again with the parsers the server has now, e.g. once its shop is known."
            response {
                code(HttpStatusCode.OK) { body<OrderMail>() }
                code(HttpStatusCode.NotFound) { body<ApiError>() }
                code(HttpStatusCode.Conflict) { body<ApiError>() }
            }
        }) {
            val householdId = call.household.id
            val mailId = call.pathId("mailId", "Email")
            val mailer = call.application.orderMailer
                ?: throw conflict("not_configured", "No order mailbox is set up for this household")
            mailer.readAgain(householdId, mailId) ?: throw notFound("Email")
            call.respond(dbQuery { loadOrderMails(householdId, only = mailId) }.single())
        }
    }
}
