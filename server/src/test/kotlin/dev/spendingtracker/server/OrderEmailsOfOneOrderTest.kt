package dev.spendingtracker.server

import dev.spendingtracker.shared.api.Order
import dev.spendingtracker.shared.api.OrderInput
import dev.spendingtracker.shared.api.OrderItemInput
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A shop sends several emails per order (confirmed, shipped, ready for pickup): each refreshes the one order. */
class OrderEmailsOfOneOrderTest {
    private val confirmed = OrderInput(
        shop = "testshop",
        number = "5001",
        orderedOn = LocalDate(2026, 11, 16),
        totalMinor = 1_298_00,
        currency = "CZK",
        merchant = "Shop",
        items = listOf(
            OrderItemInput("Toaster", 699_00, imageUrl = "https://cdn.example.com/toaster.jpg"),
            OrderItemInput("Mixer", 599_00, imageUrl = "http://cdn.example.com/mixer.jpg"),
        ),
    )

    @Test
    fun aLaterEmailKeepsTheOrderDateAndThePictures() = apiTest {
        val client = newClient().also { it.signup() }
        val base = "/api/households/${client.createHousehold().id}"
        val first = client.post("$base/orders") { setBody(confirmed) }.body<Order>()
        assertEquals("https://cdn.example.com/toaster.jpg", first.items[0].imageUrl)
        // Only pictures on the web over https are kept.
        assertNull(first.items[1].imageUrl)

        // Ready for pickup four days later, its email without pictures.
        val pickup = confirmed.copy(
            orderedOn = LocalDate(2026, 11, 20),
            items = confirmed.items.map { it.copy(imageUrl = null) },
        )
        val again = client.post("$base/orders") { setBody(pickup) }.body<Order>()
        assertEquals(first.id, again.id)
        assertEquals(LocalDate(2026, 11, 16), again.orderedOn)
        assertEquals("https://cdn.example.com/toaster.jpg", again.items[0].imageUrl)
    }
}
