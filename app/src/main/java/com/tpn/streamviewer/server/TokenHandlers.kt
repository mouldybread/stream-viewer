package com.tpn.streamviewer.server

import com.tpn.streamviewer.security.ApiToken
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONObject

/**
 * The API token box of the page. The token is in one answer only, the one of
 * POST /api/token/regenerate, because only its hash is kept. No log line or message holds it.
 */
internal class TokenHandlers(
    private val token: ApiToken,
    private val log: LogBuffer
) {
    private val tag = "AndroidWebServer"

    fun handleGetStatus(): Response = guarded(log, tag, "API token status") {
        Responses.json(Response.Status.OK, JSONObject().put("exists", token.exists()))
    }

    fun handleRegenerate(): Response = guarded(log, tag, "API token change") {
        val replaced = token.exists()
        val fresh = token.regenerate()
        log.add(if (replaced) "API token replaced" else "API token made")
        Responses.success("New API token made. It is shown once", "token" to fresh)
    }

    fun handleRevoke(): Response = guarded(log, tag, "API token removal") {
        token.revoke()
        log.add("API token removed")
        Responses.success("API token removed")
    }
}
