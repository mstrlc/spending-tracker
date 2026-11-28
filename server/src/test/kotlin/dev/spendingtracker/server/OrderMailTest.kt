package dev.spendingtracker.server

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetupTest
import dev.spendingtracker.server.order.ImapOrderMailSource
import dev.spendingtracker.server.order.ImapSettings
import dev.spendingtracker.server.order.OrderEmail
import dev.spendingtracker.server.order.OrderMailSetup
import dev.spendingtracker.server.order.OrderMailer
import dev.spendingtracker.server.order.OrderParser
import dev.spendingtracker.shared.api.Order
import dev.spendingtracker.shared.api.OrderInput
import dev.spendingtracker.shared.api.OrderItemInput
import dev.spendingtracker.shared.api.OrderMail
import dev.spendingtracker.shared.api.OrderMailCheck
import dev.spendingtracker.shared.api.OrderMailStatus
import dev.spendingtracker.shared.api.OrderMailbox
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import jakarta.mail.Flags
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.datetime.LocalDate
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Every email here is made up: real ones hold household data.
private fun mail(from: String, subject: String, body: String, id: String) = listOf(
    "From: $from",
    "To: orders@example.com",
    "Subject: $subject",
    "Message-ID: <$id@example.com>",
    "Date: Fri, 6 Nov 2026 10:00:00 +0100",
    "MIME-Version: 1.0",
    "Content-Type: text/plain; charset=utf-8",
    "",
    body,
).joinToString("\r\n").replace(Regex("(?<!\r)\n"), "\r\n")

/** Reads "Order <number>" mails from shop.example; the body's "Total: <crowns>" is the one item. */
private class ShopParser(var knowsShop: Boolean = true) : OrderParser {
    override val shop = "testshop"
    override fun cancels(email: OrderEmail): String? = Regex("^Cancelled order (\\d+)").find(email.subject)?.groupValues?.get(1)
    override fun parse(email: OrderEmail): OrderInput? {
        if (!knowsShop) return null
        val number = Regex("Order (\\d+)").find(email.subject)?.groupValues?.get(1) ?: return null
        val total = email.lines.firstNotNullOfOrNull { Regex("Total: (-?\\d+)").find(it) }?.groupValues?.get(1)?.toLong() ?: return null
        return OrderInput(shop, number, LocalDate(2026, 11, 6), total * 100, "CZK", "Shop", listOf(OrderItemInput("Thing", total * 100)))
    }
}

class OrderMailTest {
    private val greenMail = GreenMail(ServerSetupTest.IMAP)
    private val session = Session.getInstance(Properties())

    @BeforeTest fun start() = greenMail.start()

    @AfterTest fun stop() = greenMail.stop()

    private fun deliver(raw: String) {
        greenMail.setUser("orders@example.com", "orders", "secret")
            .deliver(MimeMessage(session, raw.byteInputStream()))
    }

    private fun setup(from: String? = null) = OrderMailSetup(
        ImapOrderMailSource(
            ImapSettings(host = "127.0.0.1", port = greenMail.imap.port, ssl = false, user = "orders", password = "secret", from = from),
        ),
    )

    @Test
    fun aCheckReadsNewEmailsIntoOrdersOnceAndLeavesTheMailboxAlone() {
        val parser = ShopParser()
        apiTest(orderParsers = listOf(parser), orderMail = setup(from = "shop.example")) {
            val client = newClient().also { it.signup() }
            val base = "/api/households/${client.createHousehold().id}"
            deliver(mail("Shop <orders@shop.example>", "Order 1001", "Thanks!\nTotal: 250", "a1"))
            deliver(mail("Shop <orders@shop.example>", "Your newsletter", "Nothing to buy", "a2"))
            deliver(mail("Bank <news@bank.example>", "Order 1002", "Total: 99", "a3"))

            val first = client.post("$base/order-mail/check").body<OrderMailCheck>()
            // The bank's email isn't from the shop, so it's never read.
            assertEquals(2, first.fetched)
            assertEquals(1, first.imported)
            assertTrue(first.mailbox.configured)
            assertEquals("orders", first.mailbox.address)
            assertEquals("", first.mailbox.lastError)
            val bySubject = first.mailbox.mails.associateBy { it.subject }
            val imported = bySubject.getValue("Order 1001")
            assertEquals(OrderMailStatus.IMPORTED, imported.status)
            assertEquals("Shop order 1001", imported.orderTitle)
            assertEquals(emptyList(), imported.preview)
            val newsletter = bySubject.getValue("Your newsletter")
            assertEquals(OrderMailStatus.UNRECOGNISED, newsletter.status)
            assertEquals(listOf("Nothing to buy"), newsletter.preview)
            assertEquals("orders@shop.example", newsletter.sender)
            val order = client.get("$base/orders").body<List<Order>>().single()
            assertEquals(imported.orderId, order.id)
            assertEquals(250_00, order.totalMinor)

            // Checking again finds nothing new; the mailbox wasn't changed (nothing marked as read).
            assertEquals(0, client.post("$base/order-mail/check").body<OrderMailCheck>().fetched)
            assertEquals(1, client.get("$base/orders").body<List<Order>>().size)
            assertTrue(greenMail.receivedMessages.none { it.isSet(Flags.Flag.SEEN) })
        }
    }

    @Test
    fun anUnrecognisedEmailIsReadAgainOnceItsShopIsKnown() {
        val parser = ShopParser(knowsShop = false)
        apiTest(orderParsers = listOf(parser), orderMail = setup()) {
            val client = newClient().also { it.signup() }
            val base = "/api/households/${client.createHousehold().id}"
            deliver(mail("orders@shop.example", "Order 2001", "Total: 120", "b1"))
            // A refund is negative, but zero is refused: the email is kept as failed with the reason.
            deliver(mail("orders@shop.example", "Order 2002", "Total: 0", "b2"))
            val check = client.post("$base/order-mail/check").body<OrderMailCheck>()
            assertEquals(0, check.imported)
            val waiting = check.mailbox.mails.single { it.subject == "Order 2001" }
            assertEquals(OrderMailStatus.UNRECOGNISED, waiting.status)

            // A new version of the server (a new mailer, its parsers newer) reads what it stored again on its first check.
            deliver(mail("orders@shop.example", "Order 2003", "Total: 40", "b3"))
            client.post("$base/order-mail/check")
            val newer = OrderMailer(setup(), { listOf(ShopParser(knowsShop = true)) })
            assertEquals(0 to 0, newer.check())
            val after = client.get("$base/order-mail").body<OrderMailbox>().mails.associate { it.subject to it.status }
            assertEquals(OrderMailStatus.IMPORTED, after["Order 2003"])
            assertEquals(OrderMailStatus.FAILED, after["Order 2002"])

            parser.knowsShop = true
            val read = client.post("$base/order-mail/${waiting.id}/read").body<OrderMail>()
            assertEquals(OrderMailStatus.IMPORTED, read.status)
            assertEquals("Shop order 2001", read.orderTitle)
            val zero = check.mailbox.mails.single { it.subject == "Order 2002" }
            val failed = client.post("$base/order-mail/${zero.id}/read").body<OrderMail>()
            assertEquals(OrderMailStatus.FAILED, failed.status)
            assertEquals("The total can't be zero", failed.error)
            assertEquals(listOf("Total: 0"), failed.preview)
        }
    }

    @Test
    fun onlyAnEmailsTextIsDownloadedAndKept() {
        apiTest(orderParsers = listOf(ShopParser()), orderMail = setup()) {
            val client = newClient().also { it.signup() }
            val base = "/api/households/${client.createHousehold().id}"
            val terms = java.util.Base64.getMimeEncoder().encodeToString("TERMS-PDF-".repeat(5_000).toByteArray())
            deliver(
                listOf(
                    "From: orders@shop.example",
                    "Subject: Order 4001",
                    "Message-ID: <d1@example.com>",
                    "MIME-Version: 1.0",
                    "Content-Type: multipart/mixed; boundary=\"m1\"",
                    "",
                    "--m1",
                    "Content-Type: text/html; charset=utf-8",
                    "",
                    "<p>Thanks!</p><p>Total: 75</p>",
                    "--m1",
                    "Content-Type: application/pdf; name=\"terms.pdf\"",
                    "Content-Disposition: attachment; filename=\"terms.pdf\"",
                    "Content-Transfer-Encoding: base64",
                    "",
                    terms,
                    "--m1--",
                ).joinToString("\r\n"),
            )
            val check = client.post("$base/order-mail/check").body<OrderMailCheck>()
            assertEquals(1, check.imported)
            val raw = TestDatabase.dataSource.connection.use { c ->
                c.createStatement().executeQuery("SELECT raw FROM order_mails").use { it.next(); it.getString(1) }
            }
            // The text and who sent it are there; the attachment isn't.
            assertTrue("Message-ID: <d1@example.com>" in raw)
            assertTrue(raw.length < 2_000, "kept ${raw.length} characters")
            assertEquals("Total: 75", dev.spendingtracker.server.order.readOrderEmail(raw).lines.last())
        }
    }

    @Test
    fun aCancelledOrderWaitsForNothing() {
        apiTest(orderParsers = listOf(ShopParser()), orderMail = setup()) {
            val client = newClient().also { it.signup() }
            val base = "/api/households/${client.createHousehold().id}"
            // A cancellation of an order the app doesn't have yet waits for it.
            deliver(mail("orders@shop.example", "Cancelled order 6002", "Sorry", "e0"))
            deliver(mail("orders@shop.example", "Order 6001", "Total: 120", "e1"))
            deliver(mail("orders@shop.example", "Cancelled order 6001", "Not picked up in time", "e2"))
            val check = client.post("$base/order-mail/check").body<OrderMailCheck>()
            val bySubject = check.mailbox.mails.associateBy { it.subject }
            assertEquals(OrderMailStatus.IMPORTED, bySubject.getValue("Cancelled order 6001").status)
            assertEquals("Cancels order 6002, which isn't here (yet)", bySubject.getValue("Cancelled order 6002").error)
            val order = client.get("$base/orders").body<List<Order>>().single()
            assertEquals(LocalDate(2026, 11, 6), order.cancelledOn)
            assertTrue(client.get("$base/orders?unmatched=true").body<List<Order>>().isEmpty())
        }
    }

    @Test
    fun withoutAMailboxNothingIsChecked() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val mailbox = client.get("$base/order-mail").body<OrderMailbox>()
        assertFalse(mailbox.configured)
        assertNull(mailbox.address)
        client.post("$base/order-mail/check").assertError(HttpStatusCode.Conflict, "not_configured")
    }

    @Test
    fun aMailboxForNoSingleHouseholdSaysSoAndReadsNothing() = apiTest(orderMail = setup()) {
        val client = newClient().also { it.signup() }
        val first = client.createHousehold("Home")
        client.createHousehold("Cottage")
        deliver(mail("orders@shop.example", "Order 3001", "Total: 10", "c1"))
        // Two households and none named: the mailbox belongs to neither.
        client.post("/api/households/${first.id}/order-mail/check").assertError(HttpStatusCode.Conflict, "not_configured")
        assertFalse(client.get("/api/households/${first.id}/order-mail").body<OrderMailbox>().configured)
    }
}
