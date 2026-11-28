package dev.spendingtracker.server.order

import dev.spendingtracker.server.common.ApiException
import dev.spendingtracker.server.db.Households
import dev.spendingtracker.server.db.OrderMails
import dev.spendingtracker.server.db.Orders
import dev.spendingtracker.server.db.orderColumns
import dev.spendingtracker.server.db.dbQuery
import dev.spendingtracker.shared.api.OrderMail
import dev.spendingtracker.shared.api.OrderMailCheck
import dev.spendingtracker.shared.api.OrderMailStatus
import dev.spendingtracker.shared.api.OrderMailbox
import io.ktor.server.application.Application
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

private val log = LoggerFactory.getLogger("OrderMail")

/** The longest email kept; a longer one is recorded as failed without its text. */
const val MAX_ORDER_MAIL_CHARS = 5_000_000

/** One email as a mailbox handed it over: its Message-ID (or a hash), when it arrived, and the whole MIME text. */
class FetchedMail(val messageId: String, val receivedAt: Instant, val raw: String)

/** A mailbox the app reads order emails from. */
interface OrderMailSource {
    /** The address it reads, shown in the app. */
    val address: String

    /**
     * Hands [receive] each email received since [since] (to the day: IMAP searches by date) as it's read, leaving
     * out those whose Message-ID is in [known] without downloading them. Never changes the mailbox.
     */
    suspend fun fetch(since: Instant, known: Set<String>, receive: suspend (FetchedMail) -> Unit)
}

/**
 * The order mailbox the server reads, and for which household: [householdId], or the only household when it's
 * null. [every] is how often it's checked; each check looks [lookback] back.
 */
class OrderMailSetup(
    val source: OrderMailSource,
    val householdId: Uuid? = null,
    val every: Duration = Duration.INFINITE,
    val lookback: Duration = 14.days,
)

private val OrderMailerKey = AttributeKey<OrderMailer>("OrderMailer")

/** The app's order mailbox reader; null when no mailbox is set up. */
var Application.orderMailer: OrderMailer?
    get() = attributes.getOrNull(OrderMailerKey)
    set(value) {
        if (value == null) attributes.remove(OrderMailerKey) else attributes.put(OrderMailerKey, value)
    }

/** The hash standing in for the Message-ID of an email without one. */
fun mailHash(raw: String): String =
    "sha256:" + MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * Reads the order mailbox into [OrderMails] and, through the [parsers], into orders: one check at a time, whether
 * the schedule or someone pressing "Check now" asks. Keeps when it last checked and how that went.
 */
class OrderMailer(
    private val setup: OrderMailSetup,
    private val parsers: () -> List<OrderParser>,
    private val clock: Clock = Clock.System,
) {
    private val lock = Mutex()

    @Volatile var lastCheckedAt: Instant? = null
        private set

    @Volatile var lastError: String = ""
        private set

    val every: Duration get() = setup.every

    /** Whether this run of the server read its stored emails again yet: its parsers may be newer than they were. */
    @Volatile private var reread = false

    /** The household the mailbox fills, or null (with [lastError] saying why) when there's no single one. */
    suspend fun household(): Uuid? {
        setup.householdId?.let { id ->
            val exists = dbQuery { Households.select(Households.id).where { Households.id eq id }.any() }
            return id.takeIf { exists }
        }
        return dbQuery { Households.select(Households.id).limit(2).map { it[Households.id] } }.singleOrNull()
    }

    private suspend fun noHousehold(): String = when {
        setup.householdId != null -> "The household set for the order mailbox (ORDER_MAIL_HOUSEHOLD) doesn't exist"
        dbQuery { Households.select(Households.id).empty() } -> "There's no household yet to read order emails for"
        else -> "Set ORDER_MAIL_HOUSEHOLD: the order mailbox can't tell which household its orders belong to"
    }

    suspend fun isFor(householdId: Uuid): Boolean = household() == householdId

    /** Reads the mailbox once. Returns how many emails were new and how many of those became orders. */
    suspend fun check(): Pair<Int, Int> = lock.withLock {
        val householdId = household()
        if (householdId == null) {
            val error = noHousehold()
            // No household's page shows it, so the log does (once, not on every check).
            if (error != lastError) log.warn(error)
            lastCheckedAt = clock.now()
            lastError = error
            return@withLock 0 to 0
        }
        val since = clock.now() - setup.lookback
        if (!reread) {
            rereadStored(householdId, since)
            reread = true
        }
        val known = dbQuery {
            OrderMails.select(OrderMails.messageId)
                .where { (OrderMails.householdId eq householdId) and (OrderMails.receivedAt greaterEq since - 1.days) }
                .map { it[OrderMails.messageId] }.toSet()
        }
        var added = 0
        var imported = 0
        try {
            // Each email is kept as it comes: a check cut short keeps what it read.
            setup.source.fetch(since, known) { mail ->
                val status = receive(householdId, mail) ?: return@fetch
                added++
                if (status == OrderMailStatus.IMPORTED) imported++
                if (added % 50 == 0) log.info("Order mailbox: {} new emails so far, {} orders", added, imported)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Reading the order mailbox failed", e)
            lastCheckedAt = clock.now()
            lastError = "Couldn't read the mailbox: ${e.message ?: e::class.simpleName}"
            if (added > 0) log.info("Order mailbox: {} new emails, {} orders before it failed", added, imported)
            return@withLock added to imported
        }
        lastCheckedAt = clock.now()
        lastError = ""
        if (added > 0) log.info("Order mailbox: {} new emails, {} orders", added, imported)
        added to imported
    }

    /**
     * Reads the stored emails since [since] that didn't become orders again: once per run of the server, since only a
     * new version brings new parsers (a shop's confirmation emails, say).
     */
    private suspend fun rereadStored(householdId: Uuid, since: Instant) {
        val ids = dbQuery {
            OrderMails.select(OrderMails.id)
                .where {
                    (OrderMails.householdId eq householdId) and (OrderMails.status inList listOf("unrecognised", "failed")) and
                        (OrderMails.receivedAt greaterEq since)
                }
                .map { it[OrderMails.id] }
        }
        val imported = ids.count { readAgain(householdId, it) == OrderMailStatus.IMPORTED }
        if (imported > 0) log.info("Order mailbox: {} stored emails read as orders this time", imported)
        // The matcher may know more ways to pay an order than it did (expenses already filed, say).
        dbQuery {
            val currency = Households.select(Households.currency).where { Households.id eq householdId }.single()[Households.currency]
            matchOrders(householdId, currency)
            inheritFromExpenses(householdId)
        }
    }

    /** Records [mail] and reads it as an order; null when the household already has it. */
    private suspend fun receive(householdId: Uuid, mail: FetchedMail): OrderMailStatus? {
        val have = dbQuery {
            OrderMails.select(OrderMails.id)
                .where { (OrderMails.householdId eq householdId) and (OrderMails.messageId eq mail.messageId) }.any()
        }
        if (have) return null
        val tooLarge = mail.raw.length > MAX_ORDER_MAIL_CHARS
        val raw = if (tooLarge) "" else mail.raw
        val email = if (tooLarge) null else runCatching { readOrderEmail(raw) }.getOrNull()
        val mailId = Uuid.random()
        dbQuery {
            OrderMails.insert {
                it[id] = mailId
                it[OrderMails.householdId] = householdId
                it[mailSource] = "imap"
                it[messageId] = mail.messageId
                it[sender] = email?.from.orEmpty().take(500)
                it[subject] = email?.subject.orEmpty().take(1000)
                it[receivedAt] = mail.receivedAt
                it[status] = if (tooLarge || email == null) "failed" else "unrecognised"
                it[error] = when {
                    tooLarge -> "The email is over 5 MB"
                    email == null -> "The email couldn't be decoded"
                    else -> ""
                }
                it[OrderMails.raw] = raw
            }
        }
        if (email == null) return OrderMailStatus.FAILED
        return readAsOrder(householdId, mailId, raw, email)
    }

    /** Reads the stored email [mailId] again with today's parsers, e.g. after a parser for its shop was added. */
    suspend fun readAgain(householdId: Uuid, mailId: Uuid): OrderMailStatus? {
        val raw = dbQuery {
            OrderMails.select(OrderMails.raw)
                .where { (OrderMails.id eq mailId) and (OrderMails.householdId eq householdId) }
                .singleOrNull()?.get(OrderMails.raw)
        } ?: return null
        val email = runCatching { readOrderEmail(raw) }.getOrNull()
        if (raw.isEmpty() || email == null) return OrderMailStatus.FAILED
        return readAsOrder(householdId, mailId, raw, email)
    }

    private suspend fun readAsOrder(householdId: Uuid, mailId: Uuid, raw: String, email: OrderEmail): OrderMailStatus {
        val cancellation = try {
            parsers().firstNotNullOfOrNull { parser -> parser.cancels(email)?.let { parser.shop to it } }
        } catch (e: Exception) {
            log.warn("An order parser failed on a mailbox email", e)
            return mark(mailId, OrderMailStatus.FAILED, "The parser failed: ${e.message ?: e::class.simpleName}")
        }
        if (cancellation != null) {
            val (shop, number) = cancellation
            val on = (email.sentAt ?: clock.now()).toLocalDateTime(TimeZone.of("Europe/Prague")).date
            val orderId = dbQuery { cancelOrder(householdId, shop, number, on)?.also { setStatus(mailId, OrderMailStatus.IMPORTED, "", it) } }
            // The order may come later (a mailbox read out of order): read again on the next start.
            return if (orderId != null) OrderMailStatus.IMPORTED else
                mark(mailId, OrderMailStatus.UNRECOGNISED, "Cancels order $number, which isn't here (yet)")
        }
        val parsed = try {
            parsers().firstNotNullOfOrNull { it.parse(email) }
        } catch (e: Exception) {
            log.warn("An order parser failed on a mailbox email", e)
            return mark(mailId, OrderMailStatus.FAILED, "The parser failed: ${e.message ?: e::class.simpleName}")
        } ?: return mark(mailId, OrderMailStatus.UNRECOGNISED, "")
        return try {
            val input = parsed.copy(raw = raw).validated()
            dbQuery {
                val currency = Households.select(Households.currency).where { Households.id eq householdId }.single()[Households.currency]
                val orderId = saveOrder(householdId, null, input)
                matchOrders(householdId, currency)
                setStatus(mailId, OrderMailStatus.IMPORTED, "", orderId)
            }
            OrderMailStatus.IMPORTED
        } catch (e: ApiException) {
            mark(mailId, OrderMailStatus.FAILED, e.message ?: e.code)
        }
    }

    private suspend fun mark(mailId: Uuid, status: OrderMailStatus, error: String): OrderMailStatus {
        dbQuery { setStatus(mailId, status, error, null) }
        return status
    }

    private fun setStatus(mailId: Uuid, status: OrderMailStatus, error: String, orderId: Uuid?) {
        OrderMails.update({ OrderMails.id eq mailId }) {
            it[OrderMails.status] = status.dbValue
            it[OrderMails.error] = error
            it[OrderMails.orderId] = orderId
            it[updatedAt] = clock.now()
        }
    }

    /** The mailbox as the household sees it, with its [limit] newest emails. */
    suspend fun mailbox(householdId: Uuid, limit: Int = 50): OrderMailbox {
        val configured = isFor(householdId)
        val mails = dbQuery { loadOrderMails(householdId, limit) }
        return OrderMailbox(
            configured = configured,
            address = setup.source.address.takeIf { configured },
            lastCheckedAt = lastCheckedAt?.takeIf { configured }?.toString(),
            lastError = lastError.takeIf { configured }.orEmpty(),
            mails = mails,
        )
    }

    suspend fun checkFor(householdId: Uuid): OrderMailCheck {
        val (fetched, imported) = check()
        return OrderMailCheck(fetched, imported, mailbox(householdId))
    }
}

private val OrderMailStatus.dbValue: String
    get() = when (this) {
        OrderMailStatus.IMPORTED -> "imported"
        OrderMailStatus.UNRECOGNISED -> "unrecognised"
        OrderMailStatus.FAILED -> "failed"
    }

private fun statusOf(value: String) = OrderMailStatus.entries.single { it.dbValue == value }

/** How many lines of an email that didn't become an order the app shows. */
private const val PREVIEW_LINES = 40

/** The household's received emails (or just [only]), newest first. Call inside a transaction. */
fun loadOrderMails(householdId: Uuid, limit: Int = 50, only: Uuid? = null): List<OrderMail> {
    val rows = OrderMails.select(OrderMails.columns - OrderMails.raw)
        .where { (OrderMails.householdId eq householdId) and (if (only == null) Op.TRUE else OrderMails.id eq only) }
        .orderBy(OrderMails.receivedAt to SortOrder.DESC).limit(limit).toList()
    // The text, only of those that didn't become orders: their previews.
    val previewIds = rows.filter { it[OrderMails.status] != "imported" }.map { it[OrderMails.id] }
    val raws = if (previewIds.isEmpty()) emptyMap() else OrderMails.select(OrderMails.id, OrderMails.raw)
        .where { OrderMails.id inList previewIds }.associate { it[OrderMails.id] to it[OrderMails.raw] }
    val orderIds = rows.mapNotNull { it[OrderMails.orderId] }
    val titles = if (orderIds.isEmpty()) emptyMap() else Orders.select(orderColumns)
        .where { (Orders.householdId eq householdId) and (Orders.id inList orderIds) }
        .associate { it[Orders.id] to draftSource(it[Orders.merchant], it[Orders.shop], it[Orders.number]) }
    return rows.map { row ->
        val status = statusOf(row[OrderMails.status])
        val orderId = row[OrderMails.orderId]
        OrderMail(
            id = row[OrderMails.id].toString(),
            source = row[OrderMails.mailSource],
            sender = row[OrderMails.sender],
            subject = row[OrderMails.subject],
            receivedAt = row[OrderMails.receivedAt].toString(),
            status = status,
            error = row[OrderMails.error],
            orderId = orderId?.toString(),
            orderTitle = orderId?.let { titles[it] },
            preview = raws[row[OrderMails.id]]?.takeIf { it.isNotEmpty() }
                ?.let { raw -> runCatching { readOrderEmail(raw).lines.take(PREVIEW_LINES) }.getOrDefault(emptyList()) }
                .orEmpty(),
        )
    }
}
