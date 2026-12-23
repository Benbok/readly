package com.example.readly.data.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionDeviceHeadersTest {
    @Test fun pairingSendsInstallationAndModelOnlyOnPairingAndKeepsIdAcrossRestart(): Unit = runBlocking {
        val fixture = LocalTlsFixture()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.noBackupFilesDir, "readly-installation-test-${UUID.randomUUID()}")
        try {
            val origin = "https://127.0.0.1:${fixture.port}"
            val first = companionClient(origin, dir, "  Pixel 8 Pro  ", fixture.fingerprint)
            assertPairing(first.startPairing())

            val pairingRequest = fixture.requests.single { it.path == "/v1/pairings" }
            val installation = pairingRequest.headers["x-readly-installation"]
            assertTrue(installation!!.matches(CANONICAL_UUID_V4))
            assertEquals(installation, File(dir, COMPANION_INSTALLATION_FILE).readText(Charsets.UTF_8))
            assertEquals(
                Base64.getUrlEncoder().withoutPadding().encodeToString("Pixel 8 Pro".encodeToByteArray()),
                pairingRequest.headers["x-readly-model"],
            )

            assertEquals(CompanionPage(emptyList(), null), first.catalog(TOKEN, null))
            val catalogRequest = fixture.requests.single { it.path == "/v1/catalog?include_pdf=1" }
            assertNull(catalogRequest.headers["x-readly-installation"])
            assertNull(catalogRequest.headers["x-readly-model"])

            val restarted = companionClient(origin, dir, null, fixture.fingerprint)
            assertPairing(restarted.startPairing())
            val restartedPairing = fixture.requests.filter { it.path == "/v1/pairings" }.last()
            assertEquals(installation, restartedPairing.headers["x-readly-installation"])
            assertFalse(restartedPairing.headers.containsKey("x-readly-model"))

            val oversized = companionClient(origin, dir, "😀".repeat(61), fixture.fingerprint)
            assertPairing(oversized.startPairing())
            val oversizedPairing = fixture.requests.filter { it.path == "/v1/pairings" }.last()
            assertEquals(installation, oversizedPairing.headers["x-readly-installation"])
            assertFalse(oversizedPairing.headers.containsKey("x-readly-model"))

            val direct = CompanionClient(origin, fixture.fingerprint)
            assertPairing(direct.startPairing())
        } finally {
            fixture.close()
            dir.deleteRecursively()
        }
    }

    private fun assertPairing(pairing: Pairing) {
        assertEquals(PAIRING_ID, pairing.id)
        assertEquals(PAIRING_SECRET, pairing.secret)
        assertEquals("123456", pairing.code)
        assertEquals(PAIRING_LINK, pairing.link)
    }

    private class LocalTlsFixture : AutoCloseable {
        data class Request(val method: String, val path: String, val headers: Map<String, String>)
        data class Response(val status: Int, val contentType: String?, val body: ByteArray)

        val requests = CopyOnWriteArrayList<Request>()
        private val keyStore = KeyStore.getInstance("PKCS12").apply {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            assets.open("companion-cover-fixture.p12").use { load(it, "changeit".toCharArray()) }
        }
        private val certificate = keyStore.getCertificate("fixture") as X509Certificate
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).toHexString()
        private val serverContext = SSLContext.getInstance("TLS").apply {
            val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            factory.init(keyStore, "changeit".toCharArray())
            init(factory.keyManagers, null, null)
        }
        private val serverSocket = serverContext.serverSocketFactory
            .createServerSocket(0, 50, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val port: Int = serverSocket.localPort
        @Volatile private var running = true
        private val serverThread = thread(isDaemon = true, name = "companion-device-fixture") {
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { client ->
                    try {
                        val request = readRequest(BufferedInputStream(client.getInputStream())) ?: return@use
                        requests += request
                        val response = when (request.path) {
                            "/v1/pairings" -> Response(
                                201,
                                "application/json",
                                """{"id":"$PAIRING_ID","secret":"$PAIRING_SECRET","code":"123456","telegram_url":"$PAIRING_LINK"}"""
                                    .toByteArray(),
                            )
                            "/v1/catalog?include_pdf=1" -> Response(200, "application/json", """{"items":[],"next_before":null}""".toByteArray())
                            else -> Response(404, null, ByteArray(0))
                        }
                        val head = buildString {
                            append("HTTP/1.1 ${response.status} ${if (response.status == 201) "Created" else "OK"}\r\n")
                            response.contentType?.let { append("Content-Type: $it\r\n") }
                            append("Content-Length: ${response.body.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        val output = BufferedOutputStream(client.getOutputStream())
                        output.write(head.toByteArray(Charsets.ISO_8859_1))
                        output.write(response.body)
                        output.flush()
                    } catch (_: Exception) {
                        // Client may close early on rejected TLS handshakes or test teardown.
                    }
                }
            }
        }

        private fun readRequest(input: BufferedInputStream): Request? {
            val headerBytes = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) return null
                headerBytes.write(next)
                if (headerBytes.size() >= 4) {
                    val bytes = headerBytes.toByteArray()
                    val end = bytes.size
                    if (bytes[end - 4] == '\r'.code.toByte() && bytes[end - 3] == '\n'.code.toByte() &&
                        bytes[end - 2] == '\r'.code.toByte() && bytes[end - 1] == '\n'.code.toByte()) break
                }
            }
            val lines = headerBytes.toString(Charsets.ISO_8859_1.name()).split("\r\n")
            val requestLine = lines.first().split(' ')
            val method = requestLine.getOrNull(0) ?: return null
            val path = requestLine.getOrNull(1) ?: return null
            val headers = lines.drop(1).filter { ':' in it }.associate { line ->
                line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim()
            }
            return Request(method, path, headers)
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
            serverThread.join(2_000)
        }
    }

    private companion object {
        const val TOKEN = "fixture_session_device_001"
        const val PAIRING_ID = "fixture_pairing_device_001"
        const val PAIRING_SECRET = "fixture_secret_device_001"
        const val PAIRING_LINK = "https://t.me/ReadlyBot?start=$PAIRING_ID"
        val CANONICAL_UUID_V4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    }
}
