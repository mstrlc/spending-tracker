package dev.spendingtracker.server

import dev.spendingtracker.server.common.ApiException
import dev.spendingtracker.server.want.ProductPages
import dev.spendingtracker.server.want.isPublic
import dev.spendingtracker.server.want.parsePrice
import dev.spendingtracker.server.want.parseProductPage
import dev.spendingtracker.server.want.webUrl
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import java.net.InetAddress
import java.net.URI
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProductPageTest {
    private fun page(html: String, url: String = "https://www.kola.cz/p/1") = parseProductPage(Jsoup.parse(html, url), URI(url))

    @Test
    fun theProductDescribedForSearchEnginesComesFirst() {
        val read = page(
            """
            <html><head><title>Something else</title>
            <meta property="og:site_name" content="Kola.cz – vše pro kolo"><meta property="og:title" content="Wrong">
            <script type="application/ld+json">{broken</script>
            <script type="application/ld+json">{"@graph":[{"@type":"BreadcrumbList"},{"@type":["Product"],"name":"Radar &amp;amp; light",
              "image":[{"url":"/img/a b.jpg"}],"offers":{"@type":"AggregateOffer","priceCurrency":"CZK","offers":[
              {"price":"3 499,-"},{"price":3349}]}}]}</script></head></html>
            """,
            "https://www.kola.cz/p/1?utm_source=mail&size=M",
        )
        assertEquals("Radar & light", read.name)
        assertEquals("Kola", read.shop)
        assertEquals("https://www.kola.cz/img/a%20b.jpg", read.imageUrl)
        assertEquals(3349.toBigDecimal(), read.price)
        // The price comes from the offer inside, which names no currency; the shop's address does.
        assertEquals("CZK", read.currency)
        assertEquals("https://www.kola.cz/p/1?size=M", read.url)
    }

    @Test
    fun linkPreviewTagsAndTheTitleFillInForAMissingDescription() {
        val tags = page(
            """<meta property="og:title" content="Helmet RCR | Shop"><meta property="og:image" content="javascript:alert(1)">
               <meta property="product:price:amount" content="24,90"><meta property="product:price:currency" content="eur">""",
            "https://shop.de/helmet",
        )
        assertEquals("Helmet RCR", tags.name)
        assertEquals("", tags.imageUrl)
        assertEquals("24.90" to "EUR", tags.price.toString() to tags.currency)

        val title = page("<title>Coffee grinder - Kofio</title>", "https://www.kofio.co.uk/grinder")
        assertEquals("Coffee grinder" to "Kofio", title.name to title.shop)
        assertNull(title.price)
        assertNull(title.currency)
    }

    @Test
    fun pricesAreWrittenManyWays() {
        mapOf(
            "1299" to "1299", "1299.00" to "1299.00", "1 299,-" to "1299", "1\u00a0299,-- Kč" to "1299", "1.299,00" to "1299.00",
            "1,299.50" to "1299.50", "24,90" to "24.90", "12.990" to "12990", "€ 7.5" to "7.5", "0" to null, "on request" to null, "" to null,
        ).forEach { (text, price) -> assertEquals(price, parsePrice(text)?.toPlainString(), text) }
    }

    @Test
    fun onlyAddressesOnTheInternetArePublic() {
        listOf(
            "127.0.0.1", "0.0.0.0", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.1.1",
            "192.0.2.1", "198.18.0.1", "224.0.0.1", "255.255.255.255", "::1", "::", "fe80::1", "fc00::1", "fd7a:115c:a1e0::1", "ff02::1",
            "::ffff:192.168.1.1", "64:ff9b::c0a8:101", "2002:c0a8:101::1", "2001:0:1::1",
        ).forEach { assertEquals(false, isPublic(InetAddress.getByName(it)), it) }
        listOf("1.1.1.1", "172.32.0.1", "100.128.0.1", "192.0.1.1", "2606:4700::1111", "2001:4860:4860::8888")
            .forEach { assertEquals(true, isPublic(InetAddress.getByName(it)), it) }
    }

    @Test
    fun onlyPlainWebLinksAreRead() {
        listOf("file:///etc/passwd", "http://0x7f.1/", "ftp://shop.cz/a", "https://shop.cz:8443/", "https://user:pw@shop.cz/", "shop.cz/a", "javascript:alert(1)", "")
            .forEach { assertNull(webUrl(it), it) }
        assertEquals("https://shop.cz/a%20b", webUrl(" https://shop.cz/a b ").toString())
    }

    @Test
    fun privateAddressesAreRefusedHoweverTheyAreWritten() = runBlocking<Unit> {
        // The real client, against something that really listens on this machine.
        val hits = AtomicInteger()
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { hits.incrementAndGet(); it.sendResponseHeaders(200, -1); it.close() }
        server.start()
        try {
            val pages = ProductPages()
            listOf("http://localhost/", "http://127.0.0.1/", "http://2130706433/", "http://[::1]/", "http://[::ffff:127.0.0.1]/")
                .forEach { assertEquals("Couldn't reach that page", assertFailsWith<ApiException>(it) { pages.read(it) }.message, it) }
            assertEquals(0, hits.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aRedirectIsCheckedToo() = runBlocking<Unit> {
        val asked = mutableListOf<String>()
        val pages = ProductPages(MockEngine { request ->
            asked += request.url.toString()
            when (request.url.encodedPath) {
                "/moved" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/p"))
                "/inside" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://192.168.1.1/"))
                "/loop" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/loop"))
                "/file" -> respond("x", headers = headersOf(HttpHeaders.ContentType, "application/pdf"))
                "/empty" -> respond("<p>Nothing</p>", headers = headersOf(HttpHeaders.ContentType, "text/html"))
                "/blocked" -> respond("", HttpStatusCode.Forbidden)
                else -> respond("<title>Bike</title>", headers = headersOf(HttpHeaders.ContentType, "text/html"))
            }
        })
        val read = pages.read("https://shop.cz/moved")
        assertEquals("Bike" to "https://shop.cz/p", read.name to read.url)
        for (path in listOf("inside", "loop", "file", "empty", "blocked")) assertFailsWith<ApiException>(path) { pages.read("https://shop.cz/$path") }
        assertTrue(asked.none { "192.168" in it }, asked.toString())
    }
}
