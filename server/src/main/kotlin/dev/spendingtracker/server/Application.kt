package dev.spendingtracker.server

import dev.spendingtracker.server.auth.AUTH_RATE_LIMIT
import dev.spendingtracker.server.auth.SESSION_AUTH
import dev.spendingtracker.server.auth.UserPrincipal
import dev.spendingtracker.server.auth.OAuthServer
import dev.spendingtracker.server.auth.authRoutes
import dev.spendingtracker.server.auth.mcpBearer
import dev.spendingtracker.server.auth.oauthMetadataRoutes
import dev.spendingtracker.server.auth.oauthRoutes
import dev.spendingtracker.server.mcp.McpAwareJsonConverter
import dev.spendingtracker.server.mcp.mcpRoutes
import io.ktor.http.ContentType
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.java.Java
import dev.spendingtracker.server.auth.sessionCookie
import dev.spendingtracker.server.bank.BankSetup
import dev.spendingtracker.server.bank.BankSync
import dev.spendingtracker.server.bank.GoCardlessBankData
import dev.spendingtracker.server.bank.bankSetup
import dev.spendingtracker.server.bank.bankSyncHour
import dev.spendingtracker.server.bank.nextPragueRunDelay
import dev.spendingtracker.server.common.apiErrors
import dev.spendingtracker.server.db.AuditActor
import dev.spendingtracker.server.db.connectDatabase
import dev.spendingtracker.server.household.householdRoutes
import dev.spendingtracker.server.household.inviteLinkRoutes
import dev.spendingtracker.server.market.LiveMarketData
import dev.spendingtracker.server.market.Market
import dev.spendingtracker.server.market.MarketData
import dev.spendingtracker.server.market.market
import dev.spendingtracker.server.market.securityRoutes
import dev.spendingtracker.server.order.OrderParser
import dev.spendingtracker.server.order.defaultOrderParsers
import dev.spendingtracker.server.order.ImapOrderMailSource
import dev.spendingtracker.server.order.OrderMailSetup
import dev.spendingtracker.server.order.OrderMailer
import dev.spendingtracker.server.order.orderMailer
import dev.spendingtracker.server.order.orderParsers
import dev.spendingtracker.server.want.ProductPages
import dev.spendingtracker.server.want.productPages
import io.github.smiley4.ktoropenapi.OpenApi
import io.github.smiley4.ktoropenapi.config.AuthKeyLocation
import io.github.smiley4.ktoropenapi.config.AuthScheme
import io.github.smiley4.ktoropenapi.config.AuthType
import io.github.smiley4.ktoropenapi.config.SchemaGenerator
import io.github.smiley4.ktoropenapi.openApi
import io.github.smiley4.ktorswaggerui.swaggerUI
import io.github.smiley4.schemakenerator.swagger.data.RefType
import io.github.smiley4.schemakenerator.swagger.data.TitleType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitRouteSelector
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.spendingtracker.shared.ApiJson
import org.slf4j.LoggerFactory
import javax.sql.DataSource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

private val appLog = LoggerFactory.getLogger("Application")

fun main() {
    val config = Config.fromEnv()
    val dataSource = connectDatabase(config.db)
    val bankSetup = config.goCardless?.let { BankSetup(GoCardlessBankData(it.secretId, it.secretKey), config.appUrl) }
    embeddedServer(Netty, port = config.port) {
        module(
            dataSource,
            config.secureCookies,
            bankSetup = bankSetup,
            bankSyncHour = config.bankSyncHour,
            signupOpen = config.signupOpen,
            behindProxy = config.behindProxy,
            orderMail = config.orderMail?.let {
                OrderMailSetup(ImapOrderMailSource(it.imap), it.householdId, it.every, it.lookback)
            },
            appUrl = config.appUrl,
            // The MCP tools read through this same API, over loopback.
            mcpApiUrl = "http://127.0.0.1:${config.port}",
        )
    }.start(wait = true)
}

// The server and mobile clients share one JSON config, so the two can't drift.
val apiJson = ApiJson

fun Application.module(
    dataSource: DataSource,
    secureCookies: Boolean = false,
    marketData: MarketData = LiveMarketData(),
    productPages: ProductPages = ProductPages(),
    bankSetup: BankSetup? = null,
    bankSyncHour: Int? = null,
    orderParsers: List<OrderParser> = defaultOrderParsers,
    signupOpen: Boolean = true,
    behindProxy: Boolean = false,
    orderMail: OrderMailSetup? = null,
    /** Where the web app is served: the OAuth issuer and the MCP resource live under it. */
    appUrl: String = "http://localhost:5173",
    mcpApiUrl: String = "http://127.0.0.1:8080",
    /** The HTTP engine the MCP tools reach the API with; tests pass the test client's. */
    mcpEngine: (() -> HttpClientEngine)? = null,
) {
    val oauth = OAuthServer(appUrl.trimEnd('/'))
    val loopbackEngine by lazy { mcpEngine?.invoke() ?: Java.create() }
    market = Market(marketData)
    this.productPages = productPages
    this.orderParsers = orderParsers
    orderMailer = orderMail?.let { OrderMailer(it, { this.orderParsers }) }
    orderMailer?.takeIf { it.every.isFinite() }?.let { mailer ->
        launch {
            while (isActive) {
                try {
                    withContext(AuditActor { null }) { mailer.check() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    appLog.warn("Checking the order mailbox failed", e)
                }
                delay(mailer.every)
            }
        }
    }
    this.bankSetup = bankSetup
    this.bankSyncHour = bankSyncHour.takeIf { bankSetup != null }
    if (bankSetup != null && bankSyncHour != null) {
        launch {
            while (isActive) {
                delay(nextPragueRunDelay(bankSyncHour, Clock.System.now()))
                try {
                    val results = withContext(AuditActor { null }) { BankSync(bankSetup.data, market).syncAll() }
                    appLog.info("Daily bank sync finished across {} feeds", results.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    appLog.warn("Daily bank sync failed", e)
                }
            }
        }
    }
    // Before anything reads the client address (the auth rate limit, call logging).
    if (behindProxy) install(XForwardedHeaders)
    install(CallLogging)
    install(ContentNegotiation) { register(ContentType.Application.Json, McpAwareJsonConverter(apiJson)) }
    install(StatusPages) { apiErrors() }
    install(Authentication) {
        sessionCookie(secureCookies)
        mcpBearer(oauth.resourceMetadataUrl)
    }
    install(RateLimit) {
        register(AUTH_RATE_LIMIT) {
            rateLimiter(limit = 20, refillPeriod = 1.minutes)
            requestKey { call -> call.request.origin.remoteHost }
        }
    }
    install(OpenApi) {
        // rateLimit { } adds a route segment that isn't part of the URL.
        ignoredRouteSelectors = ignoredRouteSelectors + RateLimitRouteSelector::class
        info {
            title = "Spending Tracker API"
            version = "0.1.0"
        }
        security {
            securityScheme("sessionCookie") {
                type = AuthType.API_KEY
                name = "sid"
                location = AuthKeyLocation.COOKIE
                description = "Session cookie set by /auth/login or /auth/signup (web clients)."
            }
            securityScheme("bearer") {
                type = AuthType.HTTP
                scheme = AuthScheme.BEARER
                description = "Session token from POST /auth/token, sent as 'Authorization: Bearer <token>' (mobile clients)."
            }
            // Every authenticated route takes either; login and signup are the exceptions.
            defaultSecuritySchemeNames("sessionCookie", "bearer")
        }
        schemas {
            // Generate schemas from the same serializers the API uses, named "Health"
            // rather than "dev.spendingtracker.server.Health" so the generated TS types stay readable.
            generator = SchemaGenerator.kotlinx(apiJson) {
                title = TitleType.SIMPLE
                referencePath = RefType.OPENAPI_SIMPLE
            }
        }
    }

    routing {
        oauthMetadataRoutes(oauth)
        route("/api") {
            intercept(ApplicationCallPipeline.Call) {
                val call = context
                withContext(AuditActor { call.principal<UserPrincipal>()?.userId }) { proceed() }
            }
            route("/openapi.json") { openApi() }
            route("/docs") { swaggerUI("/api/openapi.json") }
            healthRoutes(dataSource)
            authRoutes(secureCookies, signupOpen, appLoginUrl = "${appUrl.trimEnd('/')}/app-login")
            inviteLinkRoutes()
            oauthRoutes(oauth)
            mcpRoutes(mcpApiUrl, { loopbackEngine }, oauth.issuer)
            authenticate(SESSION_AUTH) {
                householdRoutes()
                securityRoutes()
            }
        }
    }
}
