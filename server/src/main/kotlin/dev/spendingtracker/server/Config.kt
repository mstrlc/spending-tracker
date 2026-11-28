package dev.spendingtracker.server

import dev.spendingtracker.server.order.ImapSettings
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

data class Config(
    val port: Int,
    val db: DbConfig,
    /** Marks the session cookie Secure. Off for local http; on anywhere served over https. */
    val secureCookies: Boolean,
    /** GoCardless Bank Account Data keys; null without them, and bank connections are then reported as not configured. */
    val goCardless: GoCardlessKeys?,
    /** Where the web app is served: the bank sends people back to it after they agree to share their data. */
    val appUrl: String,
    /** The hour (0-23, Prague time) the daily bank sync runs; null turns it off. */
    val bankSyncHour: Int?,
    /** Whether anyone can create an account; `SIGNUP=off` closes it on a private deployment. */
    val signupOpen: Boolean = true,
    /** Behind a reverse proxy: take the client address from X-Forwarded-For (`BEHIND_PROXY=true`). */
    val behindProxy: Boolean = false,
    /** The mailbox order emails are read from (`ORDER_MAIL_*`); null without `ORDER_MAIL_IMAP_HOST`. */
    val orderMail: OrderMailConfig? = null,
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = Config(
            port = env["PORT"]?.toInt() ?: 8080,
            db = DbConfig(
                url = env["DB_URL"] ?: "jdbc:postgresql://localhost:5433/spending_tracker",
                user = env["DB_USER"] ?: "spending_tracker",
                password = env["DB_PASSWORD"] ?: "spending_tracker",
            ),
            secureCookies = env["SECURE_COOKIES"]?.toBoolean() ?: false,
            goCardless = env["GOCARDLESS_SECRET_ID"]?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                env["GOCARDLESS_SECRET_KEY"]?.trim()?.takeIf { it.isNotEmpty() }?.let { GoCardlessKeys(id, it) }
            },
            appUrl = env["APP_URL"]?.trim()?.takeIf { it.isNotEmpty() } ?: "http://localhost:5173",
            bankSyncHour = syncHour(env["BANK_SYNC_HOUR"]),
            signupOpen = !env["SIGNUP"].orEmpty().trim().equals("off", ignoreCase = true),
            behindProxy = env["BEHIND_PROXY"]?.toBoolean() ?: false,
            orderMail = orderMail(env),
        )

        private fun orderMail(env: Map<String, String>): OrderMailConfig? {
            fun value(name: String) = env[name]?.trim()?.takeIf { it.isNotEmpty() }
            val host = value("ORDER_MAIL_IMAP_HOST") ?: return null
            val user = value("ORDER_MAIL_USER") ?: error("ORDER_MAIL_USER is required with ORDER_MAIL_IMAP_HOST")
            val password = env["ORDER_MAIL_PASSWORD"]?.takeIf { it.isNotBlank() }
                ?: error("ORDER_MAIL_PASSWORD is required with ORDER_MAIL_IMAP_HOST")
            return OrderMailConfig(
                imap = ImapSettings(
                    host = host,
                    port = value("ORDER_MAIL_IMAP_PORT")?.let { it.toIntOrNull() ?: error("ORDER_MAIL_IMAP_PORT must be a number") } ?: 993,
                    ssl = value("ORDER_MAIL_IMAP_SSL")?.toBoolean() ?: true,
                    user = user,
                    password = password,
                    folder = value("ORDER_MAIL_FOLDER") ?: "INBOX",
                    from = value("ORDER_MAIL_FROM"),
                ),
                householdId = value("ORDER_MAIL_HOUSEHOLD")?.let {
                    runCatching { Uuid.parse(it) }.getOrElse { error("ORDER_MAIL_HOUSEHOLD must be a household id") }
                },
                every = (value("ORDER_MAIL_EVERY_MINUTES")?.let {
                    it.toIntOrNull()?.takeIf { m -> m > 0 } ?: error("ORDER_MAIL_EVERY_MINUTES must be a positive number")
                } ?: 10).minutes,
                lookback = (value("ORDER_MAIL_LOOKBACK_DAYS")?.let {
                    it.toIntOrNull()?.takeIf { d -> d > 0 } ?: error("ORDER_MAIL_LOOKBACK_DAYS must be a positive number")
                } ?: 14).days,
            )
        }

        /** Absent means 5 (Prague time), "off" none. */
        private fun syncHour(value: String?): Int? = when {
            value == null || value.isBlank() -> 5
            value.trim().equals("off", ignoreCase = true) -> null
            else -> value.trim().toIntOrNull()?.takeIf { it in 0..23 } ?: error("BANK_SYNC_HOUR must be 0-23 or off")
        }
    }
}

/** The order mailbox: where it is, which household it fills (null: the only one), how often and how far back it's read. */
class OrderMailConfig(val imap: ImapSettings, val householdId: Uuid?, val every: Duration, val lookback: Duration)

data class DbConfig(val url: String, val user: String, val password: String)

/** Never printed: this class has no toString that shows the key. */
class GoCardlessKeys(val secretId: String, val secretKey: String) {
    override fun toString() = "GoCardlessKeys(…)"
}
