package com.tpn.streamviewer.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTokenTest {
    private val store = MemorySecretStore()
    private val access = AccessControl(store)
    private val apiToken = ApiToken(store)
    private val limiter = RateLimiter { 1_000_000L }
    private val guard = RequestGuard(access, limiter, 9090, { setOf("192.168.1.50") }, apiToken = apiToken)
    private val peer = "192.168.1.10"

    private fun req(headers: Map<String, String>, method: String = "GET", path: String = "/api/status"): RequestInfo {
        val all = HashMap<String, String>()
        all["host"] = "192.168.1.50:9090"
        all.putAll(headers)
        return RequestInfo(method, path, all, peer)
    }

    private fun bearer(token: String) = mapOf("authorization" to "Bearer $token")

    private fun status(result: GuardResult): Int {
        assertTrue("expected a rejection", result is GuardResult.Reject)
        return (result as GuardResult.Reject).status
    }

    @Test
    fun theRightTokenIsAllowedForReadsAndWrites() {
        val token = apiToken.regenerate()
        assertTrue(guard.check(req(bearer(token))) is GuardResult.Allow)
        assertTrue(guard.check(req(bearer(token) + ("content-length" to "2"), "POST", "/api/stop")) is GuardResult.Allow)
    }

    @Test
    fun aWrongTokenIs401AndDoesNotCountAsAWrongCode() {
        apiToken.regenerate()
        repeat(30) { assertEquals(401, status(guard.check(req(bearer("f".repeat(64)))))) }
        assertEquals(0, limiter.retryAfterSeconds(peer))
    }

    @Test
    fun aTokenWhenNoneWasMadeIs401() {
        assertEquals(401, status(guard.check(req(bearer("f".repeat(64))))))
    }

    @Test
    fun aWrongTokenDoesNotFallBackToTheAccessCode() {
        apiToken.regenerate()
        val headers = bearer("f".repeat(64)) + ("x-access-code" to access.currentCode())
        assertEquals(401, status(guard.check(req(headers))))
    }

    @Test
    fun theTokenWorksWhileTheAddressIsLockedAndDuringTheGlobalLimit() {
        val token = apiToken.regenerate()
        repeat(5) { limiter.recordFailure(peer) }
        for (i in 1..20) limiter.recordFailure("address-$i")
        assertTrue(limiter.retryAfterSeconds(peer) > 0)
        assertTrue(guard.check(req(bearer(token))) is GuardResult.Allow)
        assertEquals(429, status(guard.check(req(mapOf("x-access-code" to access.currentCode())))))
    }

    @Test
    fun otherAuthorizationSchemesFallThroughToTheAccessCode() {
        val headers = mapOf("authorization" to "Basic dXNlcjpwYXNz", "x-access-code" to access.currentCode())
        assertTrue(guard.check(req(headers)) is GuardResult.Allow)
    }

    @Test
    fun theHostAndOriginChecksStillComeFirst() {
        val token = apiToken.regenerate()
        val wrongHost = HashMap(bearer(token)).apply { put("host", "evil.example:9090") }
        assertEquals(403, status(guard.check(RequestInfo("GET", "/api/status", wrongHost, peer))))
        val crossOrigin = bearer(token) + mapOf("origin" to "http://evil.example", "content-length" to "2")
        assertEquals(403, status(guard.check(req(crossOrigin, "POST", "/api/stop"))))
    }

    @Test
    fun aRevokedTokenIsRefused() {
        val token = apiToken.regenerate()
        apiToken.revoke()
        assertEquals(401, status(guard.check(req(bearer(token)))))
    }
}
