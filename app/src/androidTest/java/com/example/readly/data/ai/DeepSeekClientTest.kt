package com.example.readly.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import java.net.HttpURLConnection
import java.io.ByteArrayOutputStream
import java.io.IOException

class DeepSeekClientTest {
    @Test fun sendsOnlyTheFixedProbeAndRequiresCompletion() {
        val connection = StubConnection(200, """{"choices":[{"message":{"content":"OK"}}]}""")
        val client = DeepSeekClient { url ->
            assertEquals("https://api.deepseek.com/chat/completions", url.toString())
            connection
        }
        assertEquals(DeepSeekCheck.Ready, client.check("test-credential"))
        assertEquals("POST", connection.requestMethod)
        assertEquals("Bearer test-credential", connection.getRequestProperty("Authorization"))
        assertEquals(false, connection.instanceFollowRedirects)
        assertEquals("""{"model":"deepseek-flash","messages":[{"role":"user","content":"Reply with OK."}],"thinking":{"type":"disabled"},"stream":false,"max_tokens":8}""", connection.body.toString("UTF-8"))
        assertTrue(connection.closed)
    }

    @Test fun mapsProviderFailuresAndDoesNotAcceptEmptyResponses() {
        val outcomes = mapOf(401 to DeepSeekCheck.Rejected, 402 to DeepSeekCheck.NoBalance,
            429 to DeepSeekCheck.RateLimited, 302 to DeepSeekCheck.Unavailable,
            503 to DeepSeekCheck.Unavailable, 200 to DeepSeekCheck.Unavailable)
        outcomes.forEach { (code, expected) ->
            assertEquals(expected, DeepSeekClient { StubConnection(code, "{}") }.check("test-credential"))
        }
        assertEquals(DeepSeekCheck.Network, DeepSeekClient { throw IOException() }.check("test-credential"))
    }

    private class StubConnection(private val code: Int, private val response: String) :
        HttpURLConnection(URL("https://example.invalid")) {
        val body = ByteArrayOutputStream()
        var closed = false
        override fun getOutputStream() = body
        override fun getInputStream() = response.byteInputStream()
        override fun getResponseCode() = code
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
    }
}
