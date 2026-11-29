package dev.spendingtracker.server.mcp

import dev.spendingtracker.mcp.FixedTokenStore
import dev.spendingtracker.mcp.SpendingApi
import dev.spendingtracker.mcp.SpendingTools
import dev.spendingtracker.mcp.spendingServer
import dev.spendingtracker.server.auth.MCP_AUTH
import dev.spendingtracker.server.auth.bearerToken
import dev.spendingtracker.shared.api.ApiError
import dev.spendingtracker.shared.client.ApiClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.ContentConverter
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import io.ktor.util.reflect.TypeInfo
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.charsets.Charset
import kotlinx.serialization.json.Json
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

/**
 * The MCP tools of `mcp/` over Streamable HTTP, stateless: each POST gets its own server and answers with JSON,
 * so there are no MCP sessions to keep (or to steal). Only OAuth access tokens get in ([MCP_AUTH]).
 *
 * The tools read through the API like any client, over loopback ([apiUrl]) with the caller's own token, so every
 * check the API makes (read-only tokens are GET-only, household membership) applies to them as to anyone.
 */
fun Route.mcpRoutes(apiUrl: String, engine: () -> HttpClientEngine, allowedOrigin: String) = route("/mcp") {
    authenticate(MCP_AUTH) {
        post {
            // A browser page on another site must not drive this (DNS rebinding); MCP clients send no Origin.
            val origin = call.request.headers[HttpHeaders.Origin]
            if (origin != null && origin.trimEnd('/') != allowedOrigin) {
                call.respond(HttpStatusCode.Forbidden, ApiError("bad_origin", "Requests from $origin aren't allowed"))
                return@post
            }
            val token = call.bearerToken()!!
            val client = ApiClient(apiUrl, FixedTokenStore(token), engine())
            try {
                val today = { Clock.System.todayIn(TimeZone.of("Europe/Prague")) }
                val server = spendingServer(SpendingTools(SpendingApi(client), today))
                val transport = StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))
                transport.setSessionIdGenerator(null)
                val session = server.createSession(transport)
                try {
                    transport.handleRequest(null, call)
                } finally {
                    session.close()
                }
            } finally {
                client.close()
            }
        }
        // Stateless: no server-sent event stream to open, no session to end.
        get { call.methodNotAllowed() }
        delete { call.methodNotAllowed() }
    }
}

private suspend fun io.ktor.server.application.ApplicationCall.methodNotAllowed() {
    response.header(HttpHeaders.Allow, "POST")
    // Plain text: a client asking for an event stream must still get 405 (no stream here), not 406.
    respondText("This MCP server is stateless: POST only.", status = HttpStatusCode.MethodNotAllowed)
}

/**
 * The app's JSON converter, except for MCP messages: the transport answers through ContentNegotiation, and the
 * app's JSON leaves out default values, which would drop `"jsonrpc": "2.0"` (and the protocol version) from every
 * MCP answer. Those are written with the SDK's own [McpJson].
 */
class McpAwareJsonConverter(appJson: Json) : ContentConverter {
    private val app = KotlinxSerializationConverter(appJson)
    private val mcp = KotlinxSerializationConverter(McpJson)

    private fun isMcp(type: TypeInfo) = type.type.qualifiedName.orEmpty().startsWith("io.modelcontextprotocol.")

    override suspend fun serialize(contentType: ContentType, charset: Charset, typeInfo: TypeInfo, value: Any?): OutgoingContent? =
        (if (isMcp(typeInfo) || value?.javaClass?.name.orEmpty().startsWith("io.modelcontextprotocol.")) mcp else app)
            .serialize(contentType, charset, typeInfo, value)

    override suspend fun deserialize(charset: Charset, typeInfo: TypeInfo, content: ByteReadChannel): Any? =
        (if (isMcp(typeInfo)) mcp else app).deserialize(charset, typeInfo, content)
}
