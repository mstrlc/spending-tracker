package dev.spendingtracker.shared.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class OrderMailStatus {
    /** Read as an order: [OrderMail.orderId] is it (null once that order was deleted). */
    @SerialName("imported") IMPORTED,
    /** No parser knows it: another shop's email, or a mail provider's forwarding confirmation. */
    @SerialName("unrecognised") UNRECOGNISED,
    /** A parser read it but the order was refused; [OrderMail.error] says why. */
    @SerialName("failed") FAILED,
}

/**
 * An email the app received on its own (from the household's order mailbox) and read as an order email. [preview]
 * is the start of its text, for an email that didn't become an order: a forwarding confirmation's code is in it.
 * Times are ISO-8601 instants.
 */
@Serializable
data class OrderMail(
    val id: String,
    val source: String,
    val sender: String,
    val subject: String,
    val receivedAt: String,
    val status: OrderMailStatus,
    val error: String,
    val orderId: String?,
    val orderTitle: String?,
    val preview: List<String>,
)

/**
 * The household's order mailbox: whether one is set up for it ([configured]; on the server, `ORDER_MAIL_*`), which
 * address it reads, when it was last checked and how that went ([lastError] empty when it worked), and the emails
 * received, newest first.
 */
@Serializable
data class OrderMailbox(
    val configured: Boolean,
    val address: String?,
    val lastCheckedAt: String?,
    val lastError: String,
    val mails: List<OrderMail>,
)

/** What one check of the mailbox found: emails new to the app, of which [imported] became orders. */
@Serializable
data class OrderMailCheck(val fetched: Int, val imported: Int, val mailbox: OrderMailbox)
