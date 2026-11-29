package dev.spendingtracker.mcp

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ServerUrlTest {
    @Test
    fun httpsAndLocalHttpAreAccepted() {
        assertNull(serverUrlProblem("https://spend.example.com"))
        assertNull(serverUrlProblem("https://spend.example.com:8443"))
        assertNull(serverUrlProblem("http://localhost:8080"))
        assertNull(serverUrlProblem("http://127.0.0.1:8080"))
        assertNull(serverUrlProblem("http://[::1]:8080"))
    }

    @Test
    fun theTokenNeverGoesOutInTheClear() {
        assertNotNull(serverUrlProblem("http://spend.example.com"))
        assertNotNull(serverUrlProblem("http://192.168.1.10:8080"))
        // A lookalike host must not pass the loopback check.
        assertNotNull(serverUrlProblem("http://localhost.example.com"))
    }

    @Test
    fun onlyTheRootIsAccepted() {
        assertNotNull(serverUrlProblem("https://user:pw@spend.example.com"))
        assertNotNull(serverUrlProblem("https://spend.example.com/api"))
        assertNotNull(serverUrlProblem("https://spend.example.com?x=1"))
        assertNotNull(serverUrlProblem("ftp://spend.example.com"))
        assertNotNull(serverUrlProblem("spend.example.com"))
    }
}
