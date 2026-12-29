package dev.spendingtracker.mcp

import dev.spendingtracker.shared.client.ApiClient
import dev.spendingtracker.shared.client.TokenStore
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.JsonObject
import kotlin.system.exitProcess
import kotlin.time.Clock

const val SERVER_NAME = "spending-tracker"
const val SERVER_VERSION = "0.1.0"

private const val INSTRUCTIONS = "Access to a household's spending tracker: households, members, " +
    "month overviews, expenses, categories and accounts. Amounts are integer minor units (cents, haléře) of the " +
    "currency given beside them. Everything only reads, except sync_bank_feed, which fetches a feed's new bank rows."

/** The MCP server with every tool registered; each goes through [SpendingApi] and says whether it only reads. */
fun spendingServer(tools: SpendingTools): Server {
    val server = Server(
        Implementation(name = SERVER_NAME, version = SERVER_VERSION, title = "Spending Tracker"),
        ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        INSTRUCTIONS,
    )
    for (tool in tools.all) {
        server.addTool(
            name = tool.name,
            title = tool.title,
            description = tool.description,
            inputSchema = ToolSchema(properties = tool.properties, required = tool.required.ifEmpty { null }),
            toolAnnotations = ToolAnnotations(
                title = tool.title,
                readOnlyHint = tool.readOnly,
                destructiveHint = false,
                // A sync spends one of the day's few and asks the bank, outside this server.
                idempotentHint = tool.readOnly,
                openWorldHint = !tool.readOnly,
            ),
        ) { request ->
            val outcome = tool.call(request.arguments ?: JsonObject(emptyMap()))
            CallToolResult(content = listOf(TextContent(outcome.text)), isError = outcome.isError.takeIf { it })
        }
    }
    return server
}

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1")

/**
 * Why [url] can't be used, or null when it can. The token goes with every request, so it only travels over HTTPS;
 * plain HTTP is allowed to this machine alone (a local dev server). No path, query or credentials in the URL.
 */
fun serverUrlProblem(url: String): String? {
    val uri = runCatching { java.net.URI(url) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    val host = uri?.host?.lowercase()
    return when {
        uri == null || host == null || (scheme != "https" && scheme != "http") ->
            "SPENDING_TRACKER_URL must be the server's root, like https://spend.example.com"
        uri.userInfo != null || !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null ->
            "SPENDING_TRACKER_URL must be the server's root only, with no path, query or credentials"
        scheme == "http" && host !in LOOPBACK_HOSTS ->
            "SPENDING_TRACKER_URL must use https:// (plain http is only allowed to localhost), so the token isn't sent in the clear"
        else -> null
    }
}

/** A token handed over at start; a 401 clears it, after which every call fails until the server restarts. */
class FixedTokenStore(private var token: String?) : TokenStore {
    override suspend fun get() = token
    override suspend fun set(token: String) { this.token = token }
    override suspend fun clear() { token = null }
}

/**
 * Runs over stdio. `SPENDING_TRACKER_URL` is the server's root (e.g. `http://localhost:8080`), and
 * `SPENDING_TRACKER_TOKEN` a session token from `POST /api/auth/token` (see mcp/README.md).
 */
fun main() {
    // stdout is the protocol: kotlin-logging would print a startup line there. Logs go to stderr, warnings only.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    val url = System.getenv("SPENDING_TRACKER_URL")?.trim()?.trimEnd('/')?.ifEmpty { null }
    val token = System.getenv("SPENDING_TRACKER_TOKEN")?.trim()?.ifEmpty { null }
    if (url == null || token == null) {
        System.err.println("Set SPENDING_TRACKER_URL (the server's root) and SPENDING_TRACKER_TOKEN (from POST /api/auth/token).")
        exitProcess(2)
    }
    serverUrlProblem(url)?.let {
        System.err.println(it)
        exitProcess(2)
    }
    val api = SpendingApi(ApiClient(url, FixedTokenStore(token)))
    val server = spendingServer(SpendingTools(api) { Clock.System.todayIn(TimeZone.currentSystemDefault()) })
    runBlocking {
        val transport = StdioServerTransport(System.`in`.asSource().buffered(), System.out.asSink().buffered())
        val closed = CompletableDeferred<Unit>()
        val session = server.createSession(transport)
        session.onClose { closed.complete(Unit) }
        closed.await()
    }
}
