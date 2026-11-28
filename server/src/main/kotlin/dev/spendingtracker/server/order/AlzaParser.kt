package dev.spendingtracker.server.order

import dev.spendingtracker.shared.api.OrderInput
import dev.spendingtracker.shared.api.OrderItemInput
import dev.spendingtracker.shared.api.OrderItemKind
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/**
 * Alza.cz's order emails, in two layouts:
 *
 * - "Už to chystáme." (the confirmation, sent on ordering whatever the delivery) and "Právě jsme odeslali váš nákup"
 *   (shipped) list each line as "<quantity>x <name>" and, on the next line, its total ("1 234 Kč", negative for
 *   discounts). The amount is under "Celkem k úhradě (včetně DPH)" (or "Částka k úhradě"), or "UHRAZENO" when it was
 *   paid on ordering, when the order's total is what its lines add up to.
 * - "Připraveno v AlzaBoxu" (ready for pickup) lists each line as three lines: the name, "<quantity> x" and the
 *   line's total. The amount is under "Částka k úhradě": what's left to pay (rounded to whole crowns, as the box
 *   charges it), or "Uhrazeno".
 *
 * Before "Už to chystáme." the confirmation was "Děkujeme za objednávku <number>.", in the same layout. Some emails
 * are in English ("Delivery - AlzaBox").
 *
 * Every email of an order reads as the same order (by its number), so the first one to arrive creates it and the
 * rest refresh it. The order date is the email's (the earliest one's, as the order keeps it). An item's picture is the
 * image right before its name. A discount on one item ("Sleva 30% k položce <code>", the code being its picture's
 * file name) is taken off that item, so it shows what was paid for it; free extras (0 Kč) are left out. An order of
 * nothing to pay (a parcel left in the box sent again, at 0 Kč) isn't one, and neither is a cancellation
 * ("Objednávka <number> byla zrušena", "Zrušení objednávky <number>"), which [cancels] reads instead.
 */
object AlzaParser : OrderParser {
    override val shop = "alza"

    private val number = Regex("""Obj\. č\. ?(\d{6,})|^Děkujeme za objednávku (\d{6,})""")
    private val cancelled = Regex("""^Objednávka (\d{6,}) byla zrušena|^Zrušení objednávky (\d{6,})""")
    private val itemDiscount = Regex("""k položce (\S+)$""")
    private val quantity = Regex("""^(\d+) x$""")
    private val listed = Regex("""^(\d+) ?x (.+)$""")
    private val price = Regex("""^(-?[\d\s  ]+(?:,\d{1,2})?)[\s  ]*Kč$""")

    /** The email's text lines, and for each the address of the image right before it (nothing else between). */
    private class Text(val lines: List<String>, val imageBefore: List<String?>)

    private fun text(email: OrderEmail): Text {
        val raw = email.html?.let { htmlLines(it, images = true) } ?: email.lines
        val lines = mutableListOf<String>()
        val images = mutableListOf<String?>()
        var image: String? = null
        for (line in raw) {
            if (line.startsWith(IMAGE_LINE)) {
                image = line.removePrefix(IMAGE_LINE)
            } else {
                lines += line
                images += image
                image = null
            }
        }
        return Text(lines, images)
    }

    /** Whether [email] is Alza's: by its sender, or for a pasted email (no sender), by Alza's footer. */
    private fun fromAlza(email: OrderEmail, lines: List<String>) =
        email.from.lowercase().endsWith("@alza.cz") || (email.from.isEmpty() && lines.any { it.startsWith("Alza.cz a.s.") })

    override fun cancels(email: OrderEmail): String? {
        if (!fromAlza(email, email.lines)) return null
        return cancelled.find(email.subject.trim())?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
    }

    override fun parse(email: OrderEmail): OrderInput? {
        val text = text(email)
        val lines = text.lines
        if (!fromAlza(email, lines) || cancels(email) != null) return null
        val orderNumber = number.find(email.subject.trim())?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?: lines.indexOf("Vaše objednávka").takeIf { it >= 0 }?.let { lines.getOrNull(it + 1) }?.takeIf { it.all(Char::isDigit) }
            ?: return null
        val pickup = pickupItems(text)
        val parsedLines = pickup.ifEmpty { listedItems(text) }
        val items = withItemDiscountsTaken(withoutFreeShipping(parsedLines))
            .filterNot { it.kind == OrderItemKind.ITEM && it.amountMinor == 0L }
        if (items.none { it.kind == OrderItemKind.ITEM }) return null
        val due = if (pickup.isNotEmpty()) pickupDue(lines) else listedDue(lines)
        val total = due ?: items.sumOf { it.amountMinor }
        if (total == 0L) return null
        val on = (email.sentAt ?: Clock.System.now()).toLocalDateTime(TimeZone.of("Europe/Prague")).date
        return OrderInput(
            shop = shop,
            number = orderNumber,
            orderedOn = on,
            totalMinor = total,
            currency = "CZK",
            merchant = "Alza",
            items = items,
        )
    }

    /** The pickup layout's lines: name, "<n> x", total. */
    private fun pickupItems(text: Text): List<OrderItemInput> = buildList {
        val lines = text.lines
        for (i in 1 until lines.size - 1) {
            val qty = quantity.matchEntire(lines[i]) ?: continue
            val amount = parsePrice(lines[i + 1]) ?: continue
            val name = lines[i - 1]
            add(item(name, amount, qty.groupValues[1].toDouble(), text.imageBefore[i - 1]))
        }
    }

    /** The confirmation's (and shipped email's) lines: "<n>x <name>", total. */
    private fun listedItems(text: Text): List<OrderItemInput> = buildList {
        val lines = text.lines
        for (i in 0 until lines.size - 1) {
            val match = listed.matchEntire(lines[i]) ?: continue
            val amount = parsePrice(lines[i + 1]) ?: continue
            val name = match.groupValues[2].trim().removePrefix("- ").trim()
            if (name.isEmpty()) continue
            add(item(name, amount, match.groupValues[1].toDouble(), text.imageBefore[i]))
        }
    }

    private fun item(name: String, amount: Long, quantity: Double, image: String?): OrderItemInput {
        val kind = kindOf(name, amount)
        // Only products have pictures worth keeping; shipping and discounts show Alza's icons.
        val picture = image?.takeIf { kind == OrderItemKind.ITEM && it.startsWith("https://") }
        return OrderItemInput(name, amount, quantity, kind, picture)
    }

    /** Pickup: the headers stand in a row ("Kód pro vyzvednutí", "Částka k úhradě", "K vyzvednutí do"), their values below. */
    private fun pickupDue(lines: List<String>): Long? =
        lines.indexOf("Částka k úhradě").takeIf { it >= 0 }?.let { header ->
            lines.drop(header + 1).dropWhile { it == "K vyzvednutí do" }.getOrNull(1)
        }?.let(::parsePrice)

    /** Confirmation and shipped: the amount right under its header; "UHRAZENO" (paid) reads as null. */
    private fun listedDue(lines: List<String>): Long? {
        val header = lines.indexOfFirst { it.startsWith("Celkem k úhradě") }.takeIf { it >= 0 }
            ?: lines.indexOf("Částka k úhradě").takeIf { it >= 0 }
            ?: return null
        return lines.getOrNull(header + 1)?.let(::parsePrice)
    }

    /**
     * [lines] without shipping that a shipping discount cancels (AlzaPlus+ makes every delivery free, so it's on nearly
     * every order and says nothing): each "Sleva na dopravné…" line goes with a "Doprava…" line of the same amount.
     * Shipping that was charged, or only partly discounted, stays.
     */
    private fun withoutFreeShipping(lines: List<OrderItemInput>): List<OrderItemInput> {
        val dropped = mutableSetOf<Int>()
        lines.forEachIndexed { i, discount ->
            if (!discount.name.startsWith("Sleva na dopravné")) return@forEachIndexed
            val shipping = lines.indices.firstOrNull { j ->
                j !in dropped && lines[j].kind == OrderItemKind.SHIPPING && lines[j].amountMinor == -discount.amountMinor
            } ?: return@forEachIndexed
            dropped += setOf(i, shipping)
        }
        return lines.filterIndexed { i, _ -> i !in dropped }
    }

    /**
     * [lines] with each discount on one item ("Sleva … k položce <code>") taken off that item: the one whose picture's
     * file name is the code. A discount whose item can't be told stays a line of its own.
     */
    private fun withItemDiscountsTaken(lines: List<OrderItemInput>): List<OrderItemInput> {
        val result = lines.toMutableList()
        val dropped = mutableSetOf<Int>()
        lines.forEachIndexed { i, discount ->
            if (discount.kind != OrderItemKind.DISCOUNT) return@forEachIndexed
            val code = itemDiscount.find(discount.name)?.groupValues?.get(1)?.lowercase() ?: return@forEachIndexed
            val target = result.indices.singleOrNull { j ->
                result[j].kind == OrderItemKind.ITEM &&
                    result[j].imageUrl?.substringAfterLast('/')?.substringBeforeLast('.')?.lowercase() == code
            } ?: return@forEachIndexed
            result[target] = result[target].copy(amountMinor = result[target].amountMinor + discount.amountMinor)
            dropped += i
        }
        return result.filterIndexed { i, _ -> i !in dropped }
    }

    /** "1 234,56 Kč" (any spaces) as minor units, or null. */
    private fun parsePrice(text: String): Long? {
        val match = price.matchEntire(text.trim()) ?: return null
        val digits = match.groupValues[1].filterNot(Char::isWhitespace)
        val negative = digits.startsWith("-")
        val (whole, fraction) = digits.removePrefix("-").split(',').let { it[0] to it.getOrElse(1) { "" } }
        if (whole.isEmpty()) return null
        val minor = whole.toLong() * 100 + fraction.padEnd(2, '0').toLong()
        return if (negative) -minor else minor
    }

    private fun kindOf(name: String, amountMinor: Long): OrderItemKind = when {
        name.startsWith("Doprava") || name.startsWith("Delivery") -> OrderItemKind.SHIPPING
        amountMinor < 0 || name.startsWith("Sleva") -> OrderItemKind.DISCOUNT
        name.startsWith("Platba") || name.startsWith("Poplatek") || name.startsWith("Dobírka") -> OrderItemKind.FEE
        else -> OrderItemKind.ITEM
    }
}
