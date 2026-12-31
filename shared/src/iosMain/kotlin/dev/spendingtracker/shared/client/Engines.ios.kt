package dev.spendingtracker.shared.client

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin

/**
 * NSURLSession with nothing kept on disk: no response cache (the ledger would end up in the app's Caches folder) and no
 * cookies (mobile clients use the bearer token). [debugBuild] changes nothing here: the simulator reaches the Mac's
 * localhost past any system proxy.
 */
internal actual fun defaultEngine(debugBuild: Boolean): HttpClientEngine = Darwin.create {
    configureSession {
        setURLCache(null)
        setHTTPCookieStorage(null)
        setHTTPShouldSetCookies(false)
    }
}
