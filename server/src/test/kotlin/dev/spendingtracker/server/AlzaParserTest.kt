package dev.spendingtracker.server

import dev.spendingtracker.server.order.AlzaParser
import dev.spendingtracker.server.order.readOrderEmail
import dev.spendingtracker.shared.api.OrderItemKind
import kotlinx.datetime.LocalDate
import java.util.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A made-up email in the layout of Alza's "ready in AlzaBox" ones: the real ones hold household data. */
private fun alzaEmail(due: String, items: List<Triple<String, Int, String>>, from: String = "sluzebnicek@alza.cz"): String {
    val rows = items.joinToString("") { (name, qty, price) ->
        "<tr><td>$name</td><td>$qty x</td><td>$price</td></tr>"
    }
    val html = """
        <html><body>
        <h1>Přijďte si pro nákup do AlzaBoxu</h1>
        <p>Vaše objednávka</p><p>1234567890</p><p>právě dorazila do</p><p>AlzaBoxu - Někde</p>
        <table><tr><td>Kód pro vyzvednutí</td><td>Částka k úhradě</td><td>K vyzvednutí do</td></tr>
        <tr><td>123 456</td><td>$due</td><td>Středy 16.9. 23:59</td></tr></table>
        <table>$rows</table>
        <p>Potřebujete poradit?</p>
        <p>Alza.cz a.s., se sídlem Někde 1, Praha</p>
        </body></html>
    """.trimIndent()
    val subject = "=?utf-8?B?" + Base64.getEncoder().encodeToString("Připraveno v AlzaBoxu / Obj. č. 1234567890".toByteArray()) + "?="
    return listOf(
        "From: \"Alza.cz\" <$from>",
        "Subject: $subject",
        "Date: 14 Sep 2026 22:30:00 +0000",
        "MIME-Version: 1.0",
        "Content-Type: text/html; charset=utf-8",
        "Content-Transfer-Encoding: base64",
        "",
        Base64.getMimeEncoder().encodeToString(html.toByteArray()),
    ).joinToString("\r\n")
}

/**
 * A made-up email in the layout of Alza's "Už to chystáme." confirmations: each item's picture, then "<n>x <name>" and
 * its total; the amount under "Celkem k úhradě (včetně DPH)".
 */
private fun alzaConfirmation(due: String, items: List<Triple<String, Int, String>>, number: String = "1234567890"): String {
    val rows = items.joinToString("") { (name, qty, price) ->
        val code = name.filter(Char::isLetter).take(6).uppercase()
        "<tr><td><img src=\"https://cdn.alza.cz/Foto/f1/XX/$code.jpg\" alt=\"Produkt\"></td>" +
            "<td>${qty}x $name</td><td>$price</td><td>Rezervováno pro vás</td></tr>"
    }
    val html = """
        <html><body>
        <img src="https://cdn.alza.cz/Foto/ImgGalery/Mailing/Alzabox_Logo.jpg">
        <p>Vaši objednávku $number začínáme zpracovávat.</p>
        <table>$rows</table>
        <table><tr><td>Celkem k úhradě (včetně DPH)</td></tr><tr><td>$due</td></tr></table>
        <p>Alza.cz a.s., se sídlem Někde 1, Praha</p>
        </body></html>
    """.trimIndent()
    val subject = "=?utf-8?B?" + Base64.getEncoder().encodeToString("Už to chystáme. / Obj. č. $number".toByteArray()) + "?="
    return listOf(
        "From: \"Alza.cz\" <objednavky@alza.cz>",
        "Subject: $subject",
        "Date: 14 Sep 2026 10:30:00 +0000",
        "MIME-Version: 1.0",
        "Content-Type: text/html; charset=utf-8",
        "Content-Transfer-Encoding: base64",
        "",
        Base64.getMimeEncoder().encodeToString(html.toByteArray()),
    ).joinToString("\r\n")
}

class AlzaParserTest {
    @Test
    fun readsAnOrderLeftToPay() {
        val order = AlzaParser.parse(
            readOrderEmail(
                alzaEmail(
                    "1 148 Kč",
                    listOf(
                        Triple("Peanut butter 1kg", 1, "164,08 Kč"),
                        Triple("Headphones", 2, "1 000,00 Kč"),
                        Triple("Doprava - AlzaBox", 1, "69,00 Kč"),
                        Triple("Sleva na dopravné - AlzaPlus+", 1, "-69,00 Kč"),
                        Triple("Sleva 10% k položce XY_1", 1, "-16,41 Kč"),
                    ),
                ),
            ),
        )!!
        assertEquals("1234567890", order.number)
        assertEquals("alza", order.shop)
        assertEquals("Alza", order.merchant)
        // Sent late in the evening UTC: already the next day in Prague.
        assertEquals(LocalDate(2026, 9, 15), order.orderedOn)
        assertEquals(1_148_00, order.totalMinor)
        // Shipping its AlzaPlus+ discount cancels is left out; the item's own discount stays.
        assertEquals(listOf(16_408L, 100_000L, -1_641L), order.items.map { it.amountMinor })
        assertEquals(listOf(1.0, 2.0, 1.0), order.items.map { it.quantity })
        assertEquals(listOf(OrderItemKind.ITEM, OrderItemKind.ITEM, OrderItemKind.DISCOUNT), order.items.map { it.kind })
    }

    @Test
    fun shippingChargedOrOnlyPartlyDiscountedStays() {
        val order = AlzaParser.parse(
            readOrderEmail(
                alzaEmail(
                    "229 Kč",
                    listOf(
                        Triple("Cable", 1, "199,90 Kč"),
                        Triple("Doprava - AlzaBox", 1, "69,00 Kč"),
                        Triple("Sleva na dopravné - AlzaPlus+", 1, "-40,00 Kč"),
                    ),
                ),
            ),
        )!!
        assertEquals(listOf(OrderItemKind.ITEM, OrderItemKind.SHIPPING, OrderItemKind.DISCOUNT), order.items.map { it.kind })
    }

    @Test
    fun aPaidOrderTotalsItsLines() {
        val order = AlzaParser.parse(
            readOrderEmail(alzaEmail("Uhrazeno", listOf(Triple("Cable", 1, "199,90 Kč"), Triple("Doprava - AlzaBox", 1, "0,00 Kč")))),
        )!!
        assertEquals(199_90, order.totalMinor)
    }

    @Test
    fun otherSendersAndPastedTextWithoutTheFooterAreNotAlzas() {
        val items = listOf(Triple("Cable", 1, "199,90 Kč"))
        assertNull(AlzaParser.parse(readOrderEmail(alzaEmail("200 Kč", items, from = "shop@example.com"))))
        assertNull(AlzaParser.parse(readOrderEmail("Vaše objednávka\n1234567890\nCable\n1 x\n199,90 Kč")))
        // Pasted with Alza's footer, it reads.
        val pasted = AlzaParser.parse(readOrderEmail("Vaše objednávka\n1234567890\nCable\n1 x\n199,90 Kč\nAlza.cz a.s., Praha"))!!
        assertEquals("1234567890" to 199_90L, pasted.number to pasted.totalMinor)
    }

    @Test
    fun readsAConfirmationWithItsPictures() {
        val order = AlzaParser.parse(
            readOrderEmail(
                alzaConfirmation(
                    "1 298 Kč",
                    listOf(
                        Triple("Toaster", 1, "699 Kč"),
                        Triple("Mixer", 1, "599 Kč"),
                        Triple("Doprava - AlzaBox", 1, "69 Kč"),
                        Triple("Sleva na dopravné - AlzaPlus+", 1, "-69 Kč"),
                    ),
                ),
            ),
        )!!
        assertEquals("1234567890" to 1_298_00L, order.number to order.totalMinor)
        assertEquals(LocalDate(2026, 9, 14), order.orderedOn)
        assertEquals(listOf("Toaster", "Mixer"), order.items.map { it.name })
        // The picture right before each item's line is its own; the logo above isn't anyone's.
        assertEquals(
            listOf("https://cdn.alza.cz/Foto/f1/XX/TOASTE.jpg", "https://cdn.alza.cz/Foto/f1/XX/MIXER.jpg"),
            order.items.map { it.imageUrl },
        )
    }

    @Test
    fun aPaidConfirmationTotalsItsLinesAndNothingToPayIsNoOrder() {
        val paid = AlzaParser.parse(readOrderEmail(alzaConfirmation("UHRAZENO", listOf(Triple("Cable", 2, "398 Kč")))))!!
        assertEquals(398_00, paid.totalMinor)
        assertEquals(2.0, paid.items.single().quantity)
        // A parcel left in the box, sent again: 0 Kč, nothing to pay.
        assertNull(AlzaParser.parse(readOrderEmail(alzaConfirmation("UHRAZENO", listOf(Triple("- Váš nevyzvednutý balík", 1, "0 Kč"))))))
    }

    @Test
    fun aDiscountOnOneItemComesOffThatItem() {
        val order = AlzaParser.parse(
            readOrderEmail(
                alzaConfirmation(
                    "1 230 Kč",
                    listOf(
                        Triple("Toaster", 1, "699 Kč"),
                        Triple("Mixer", 1, "599 Kč"),
                        Triple("+ ZDARMA Magazine", 1, "0 Kč"),
                        Triple("Sleva 10% k položce MIXER", 1, "-60 Kč"),
                        Triple("Sleva 5% k položce UNKNOWN", 1, "-8 Kč"),
                    ),
                ),
            ),
        )!!
        // The mixer's picture is MIXER.jpg: its discount is taken off it. The free extra is left out; a discount
        // whose item can't be told stays.
        assertEquals(listOf("Toaster" to 699_00L, "Mixer" to 539_00L, "Sleva 5% k položce UNKNOWN" to -8_00L), order.items.map { it.name to it.amountMinor })
    }

    @Test
    fun aCancellationIsNoOrder() {
        val subject = "=?utf-8?B?" + Base64.getEncoder().encodeToString("Objednávka 561234567 byla zrušena".toByteArray()) + "?="
        val email = alzaConfirmation("UHRAZENO", listOf(Triple("Cable", 1, "199 Kč")))
            .replace(Regex("Subject: [^\r\n]+"), "Subject: $subject")
        assertEquals("561234567", AlzaParser.cancels(readOrderEmail(email)))
        assertNull(AlzaParser.parse(readOrderEmail(email)))
        assertNull(AlzaParser.cancels(readOrderEmail(alzaConfirmation("199 Kč", listOf(Triple("Cable", 1, "199 Kč"))))))
    }

    /** The real emails that aren't orders (delays, reminders, a refund, a parcel sent again, cancellations): none reads as one. */
    @Test
    fun readsNoOrderFromAlzasOtherEmails() {
        val files = orderEmailFixtures("alza-other")
        println("Other Alza emails: ${files.size}")
        for (file in files) {
            val email = readOrderEmail(file.readText())
            assertNull(AlzaParser.parse(email), "${file.name}: read as an order")
            val cancellation = "zrušena" in file.name || "Zrušení" in file.name
            assertEquals(cancellation, AlzaParser.cancels(email)?.let { it in file.name } ?: false, "${file.name}: cancellation not read")
        }
    }

    /** The real emails on this machine (none elsewhere): each reads, and its lines add up to its total within 1 Kč. */
    @Test
    fun readsEveryRealEmail() {
        val files = orderEmailFixtures("alza")
        println("Alza fixtures: ${files.size}")
        for (file in files) {
            val order = AlzaParser.parse(readOrderEmail(file.readText()))
            assertTrue(order != null, "${file.name}: not read")
            assertTrue(file.name.contains(order.number), "${file.name}: read order ${order.number}")
            assertTrue(order.items.any { it.kind == OrderItemKind.ITEM }, "${file.name}: no items")
            val off = abs(order.items.sumOf { it.amountMinor } - order.totalMinor)
            assertTrue(off <= 100, "${file.name}: lines are $off off the total")
            // Read from its text alone (as the mailbox downloads it), it's the same order.
            val session = jakarta.mail.Session.getInstance(java.util.Properties())
            val text = dev.spendingtracker.server.order.textOnly(jakarta.mail.internet.MimeMessage(session, file.inputStream()), session)
            assertEquals(order, AlzaParser.parse(readOrderEmail(text)), "${file.name}: differs read from its text alone")
            val products = order.items.filter { it.kind == OrderItemKind.ITEM }
            assertTrue(products.all { it.imageUrl?.startsWith("https://cdn.alza.cz/") == true }, "${file.name}: items without their pictures")
        }
    }
}
