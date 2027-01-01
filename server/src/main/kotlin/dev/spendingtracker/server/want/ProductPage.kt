package dev.spendingtracker.server.want

import dev.spendingtracker.server.common.badRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import io.ktor.util.AttributeKey
import io.ktor.server.application.Application
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Dns
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.math.BigDecimal
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.seconds

// Reads what a shop publishes about a product for search engines and link previews. The address comes from a person and
// the request leaves from the server, which sits on a home network: see [publicOnly].

data class ProductPage(
    val url: String,
    val name: String,
    val imageUrl: String,
    val shop: String,
    val price: BigDecimal?,
    /** ISO code; null when the page doesn't say. */
    val currency: String?,
)

// Shops put whole catalogues into their pages as JSON, and the product's data sometimes at the very end.
private const val MAX_BYTES = 3_000_000L
private const val MAX_REDIRECTS = 5
private val TIMEOUT = 10.seconds

/** Fetches product pages. Tests pass an [engine] of their own, which then has to do without [publicOnly]. */
class ProductPages(engine: HttpClientEngine = publicEngine()) {
    private val client = HttpClient(engine) {
        // Each hop is checked before it's followed.
        followRedirects = false
        expectSuccess = false
    }

    suspend fun read(address: String): ProductPage {
        var current = webUrl(address) ?: throw unreadable("That isn't a web link (https://…)")
        val page = try {
            withTimeout(TIMEOUT) {
                repeat(MAX_REDIRECTS) {
                    when (val step = fetch(current)) {
                        is Step.Page -> return@withTimeout step.document
                        is Step.Redirect -> current = step.to
                    }
                }
                throw unreadable("The page kept redirecting")
            }
        } catch (_: TimeoutCancellationException) {
            throw unreadable("The shop took too long to answer")
        }
        return parseProductPage(page, current).also {
            if (it.name.isEmpty() && it.price == null) throw unreadable("There's no product on that page. Fill it in by hand")
        }
    }

    private sealed interface Step {
        data class Page(val document: Document) : Step
        data class Redirect(val to: URI) : Step
    }

    private suspend fun fetch(url: URI): Step {
        checkAddress(url)
        val request = client.prepareGet(url.toString()) {
            header(HttpHeaders.Accept, "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
            header(HttpHeaders.AcceptLanguage, "cs-CZ,cs;q=0.9,en;q=0.8")
            header(HttpHeaders.UserAgent, "Mozilla/5.0 (compatible; link preview)")
        }
        try {
            return request.execute { response ->
                val status = response.status
                val location = response.headers[HttpHeaders.Location]
                if (status.value in 300..399 && location != null) {
                    val to = runCatching { url.resolve(location.trim()) }.getOrNull()?.let { webUrl(it.toString()) }
                    return@execute Step.Redirect(to ?: throw unreadable("The page redirected somewhere that isn't a web page"))
                }
                if (status.value in listOf(401, 403, 429, 503)) throw unreadable("The shop doesn't let apps read its pages. Fill it in by hand")
                if (!status.isSuccess()) throw unreadable("The page answered with an error (${status.value})")
                val type = response.headers[HttpHeaders.ContentType].orEmpty()
                if (type.isNotEmpty() && "html" !in type && "xml" !in type) throw unreadable("That link isn't a web page")
                val bytes = response.bodyAsChannel().readRemaining(MAX_BYTES).readByteArray()
                val charset = Regex("charset=\"?([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
                    ?.takeIf { runCatching { java.nio.charset.Charset.isSupported(it) }.getOrDefault(false) }
                Step.Page(Jsoup.parse(bytes.inputStream(), charset, url.toString()))
            }
        } catch (e: java.io.IOException) {
            // The same words for a private address and a dead one: what answers on the home network isn't told.
            throw unreadable("Couldn't reach that page")
        }
    }
}

private fun unreadable(message: String) = badRequest("unreadable_page", message, "url")

// ---- Addresses ----

/** [text] as an http(s) address on the usual ports without a login in it; null for anything else. */
fun webUrl(text: String): URI? {
    // Shops' links carry characters a URI doesn't allow.
    val url = runCatching { URI(text.trim().replace(" ", "%20").replace("|", "%7C")) }.getOrNull() ?: return null
    return url.takeIf {
        it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrEmpty() && it.userInfo == null && it.port in setOf(-1, 80, 443)
    }
}

/**
 * Lets only public addresses through, as the server can reach the router, the Pi's other services and the tailnet, and
 * whoever gives it a link shouldn't. It runs when the connection looks up its host, so the address checked is the one
 * connected to, and a name that changes its answer in between gains nothing.
 */
private val publicOnly = Dns { host ->
    InetAddress.getAllByName(host).filter(::isPublic).ifEmpty { throw UnknownHostException(host) }
}

private fun publicEngine() = OkHttp.create {
    config {
        dns(publicOnly)
        proxy(Proxy.NO_PROXY)
        followRedirects(false)
        followSslRedirects(false)
    }
}

/** An address written in numbers is connected to without a lookup, so [publicOnly] never sees it. */
private fun checkAddress(url: URI) {
    val host = url.host.removeSurrounding("[", "]")
    val numeric = ':' in host || host.all { it.isDigit() || it == '.' }
    if (numeric && runCatching { InetAddress.getAllByName(host).all(::isPublic) }.getOrDefault(false).not()) {
        throw unreadable("Couldn't reach that page")
    }
}

/** Whether [address] is somewhere on the internet rather than this machine, a local network or a VPN. */
fun isPublic(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) {
        return false
    }
    val bytes = address.address.map { it.toInt() and 0xff }
    return when (address) {
        is Inet4Address -> publicV4(bytes)
        // Global unicast only (2000::/3), without the ranges that wrap an IPv4 address: 6to4 and Teredo. NAT64 and
        // unique local ones are outside it already.
        is Inet6Address -> bytes[0] and 0xe0 == 0x20 &&
            !(bytes[0] == 0x20 && bytes[1] == 0x02) &&
            !(bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0 && bytes[3] == 0)
        else -> false
    }
}

private fun publicV4(b: List<Int>): Boolean = when (b[0]) {
    0, 10, 127 -> false
    // Carrier-grade NAT, which Tailscale uses.
    100 -> b[1] !in 64..127
    169 -> b[1] != 254
    172 -> b[1] !in 16..31
    192 -> b[1] != 168 && !(b[1] == 0 && b[2] in setOf(0, 2))
    198 -> b[1] !in 18..19 && !(b[1] == 51 && b[2] == 100)
    203 -> !(b[1] == 0 && b[2] == 113)
    else -> b[0] < 224
}

// ---- Pages ----

/**
 * The product on [page]: its schema.org description first, then the tags meant for link previews, then the title. The
 * address stays the one read, without the parts that only track where a visitor came from.
 */
fun parseProductPage(page: Document, url: URI): ProductPage {
    val nodes = page.select("script[type=application/ld+json]").flatMap { script ->
        runCatching { Json.parseToJsonElement(script.data().replace(Regex("[\\r\\n\\t]+"), " ")) }.getOrNull()?.let(::objects).orEmpty()
    }
    val product = nodes.firstOrNull { it.isA("Product") && ("offers" in it || "name" in it) }
        ?: nodes.firstOrNull { it.isA("ProductGroup") }
    fun meta(vararg names: String) = names.firstNotNullOfOrNull { name ->
        page.select("meta[property=$name], meta[name=$name], meta[itemprop=$name]").firstOrNull { it.attr("content").isNotBlank() }?.attr("content")?.trim()
    }

    val shop = shopName(meta("og:site_name"), url.host)
    val offer = product?.get("offers")?.let(::cheapestOffer)
        ?: product?.get("hasVariant")?.let { variants -> objects(variants).mapNotNull { it["offers"] }.mapNotNull(::cheapestOffer).minByOrNull { it.price } }
    val price = offer?.price ?: parsePrice(meta("product:price:amount", "og:price:amount", "price"))
    val currency = (if (offer != null) offer.currency else null) ?: meta("product:price:currency", "og:price:currency", "priceCurrency")
    return ProductPage(
        url = withoutTracking(url),
        name = withoutShop(clean(product?.text("name") ?: meta("og:title", "twitter:title") ?: page.title()), shop).take(200),
        imageUrl = (product?.get("image")?.let(::firstLink) ?: meta("og:image", "twitter:image"))
            ?.let { runCatching { url.resolve(it.trim().replace(" ", "%20")) }.getOrNull() }
            ?.let { webUrl(it.toString()) }?.toString()?.takeIf { it.length <= MAX_LINK }.orEmpty(),
        shop = shop,
        price = price,
        currency = currency?.trim()?.uppercase()?.takeIf { Regex("[A-Z]{3}").matches(it) }
            ?: "CZK".takeIf { price != null && url.host.endsWith(".cz") },
    )
}

/** Every object in [element], wherever it's nested in lists and graphs. */
private fun objects(element: JsonElement): List<JsonObject> = when (element) {
    is JsonArray -> element.flatMap(::objects)
    is JsonObject -> listOf(element) + listOfNotNull(element["@graph"], element["mainEntity"]).flatMap(::objects)
    else -> emptyList()
}

private fun JsonObject.isA(type: String): Boolean {
    val types = when (val value = this["@type"]) {
        is JsonArray -> value
        null -> return false
        else -> listOf(value)
    }
    return types.any { (it as? JsonPrimitive)?.contentOrNull?.substringAfterLast('/') == type }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private data class Offer(val price: BigDecimal, val currency: String?)

/** The lowest price among [offers]: one, a list, or one that sums up others. */
private fun cheapestOffer(offers: JsonElement): Offer? = objects(offers).mapNotNull { offer ->
    val spec = offer["priceSpecification"]?.let(::objects)?.firstOrNull()
    val price = parsePrice(offer.text("price")) ?: parsePrice(offer.text("lowPrice")) ?: parsePrice(spec?.text("price"))
    price?.let { Offer(it, offer.text("priceCurrency") ?: spec?.text("priceCurrency")) } ?: offer["offers"]?.let(::cheapestOffer)
}.minByOrNull { it.price }

private fun firstLink(image: JsonElement): String? = when (image) {
    is JsonPrimitive -> image.contentOrNull?.takeIf { it.isNotBlank() }
    is JsonArray -> image.firstNotNullOfOrNull(::firstLink)
    is JsonObject -> (image["url"] ?: image["contentUrl"])?.let(::firstLink)
}

/** A price as shops write it: 1299, 1299.00, "1 299,-", 1.299,00 or 24,90; null for anything else and for nothing. */
fun parsePrice(text: String?): BigDecimal? {
    val digits = text?.replace(Regex("[,.]-+\\s*(Kč)?\\s*$"), "")?.filter { it.isDigit() || it in ".," }?.trim('.', ',') ?: return null
    val comma = digits.lastIndexOf(',')
    val dot = digits.lastIndexOf('.')
    val plain = when {
        // Both: the later one starts the decimals.
        comma >= 0 && dot >= 0 -> if (comma > dot) digits.replace(".", "").replace(',', '.') else digits.replace(",", "")
        // One of them before three digits separates thousands.
        Regex("\\d{1,3}([.,]\\d{3})+").matches(digits) -> digits.replace(",", "").replace(".", "")
        else -> digits.replace(',', '.')
    }
    return plain.toBigDecimalOrNull()?.takeIf { it.signum() > 0 && it < BigDecimal(100_000_000) }
}

/** Entities written twice ("&amp;amp;") and runs of spaces are common in shops' data. */
private fun clean(text: String) = Parser.unescapeEntities(Parser.unescapeEntities(text, false), false).replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim()

/** "Alza.cz – nakupujte bezpečně" is Alza, and without a name of its own www.kofio.cz is Kofio. */
private fun shopName(siteName: String?, host: String): String {
    val named = clean(siteName.orEmpty()).split(Regex("\\s[|–—-]\\s")).first().replace(Regex("\\.[a-z]{2,4}$", RegexOption.IGNORE_CASE), "")
    if (named.isNotEmpty() && named.length <= 40) return named
    val parts = host.lowercase().removePrefix("www.").split('.')
    val core = if (parts.size >= 3 && parts[parts.size - 2].length <= 3) parts[parts.size - 3] else parts.getOrElse(parts.size - 2) { parts[0] }
    return core.replaceFirstChar { it.uppercase() }
}

/** Titles often end with the shop's name. */
private fun withoutShop(title: String, shop: String): String {
    val parts = title.split(Regex("\\s[|–—-]\\s"))
    return if (parts.size > 1 && parts.last().contains(shop, ignoreCase = true)) title.substringBeforeLast(parts.last()).trimEnd(' ', '|', '–', '—', '-') else title
}

private val TRACKING = Regex("(utm_.*|gclid|fbclid|gad_.*|msclkid|gbraid|wbraid)", RegexOption.IGNORE_CASE)

private fun withoutTracking(url: URI): String {
    val query = url.rawQuery?.split('&')?.filterNot { TRACKING.matches(it.substringBefore('=')) }?.joinToString("&").orEmpty()
    return "${url.scheme}://${url.rawAuthority}${url.rawPath.orEmpty()}${if (query.isEmpty()) "" else "?$query"}"
}

const val MAX_LINK = 2000

private val ProductPagesKey = AttributeKey<ProductPages>("ProductPages")

var Application.productPages: ProductPages
    get() = attributes[ProductPagesKey]
    set(value) = attributes.put(ProductPagesKey, value)
