package com.example.readly.data.companion

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionCoverClientTest {
    @Test fun catalogMetadataAndCoverRequestsUseSessionAndBoundedResponses(): Unit = runBlocking {
        val png = coverBytes(Bitmap.CompressFormat.PNG)
        val jpeg = coverBytes(Bitmap.CompressFormat.JPEG)
        val fixture = LocalCompanionTlsFixture { path, headers ->
            val authorized = headers["authorization"] == "Bearer $TOKEN_A"
            when (path) {
                "/v1/catalog?include_pdf=1" -> if (!authorized) unauthorized() else LocalCompanionTlsFixture.Response(
                    200, "application/json", """
                        {"items":[
                          {"id":5,"name":"Book.epub","format":"epub","size":123,"ready":true,
                           "title":"Заголовок","author":"Автор","has_cover":true},
                          {"id":6,"name":"Legacy.fb2","format":"fb2","size":null,"ready":false}
                        ],"next_before":null}
                    """.trimIndent().toByteArray(),
                )
                "/v1/covers/5" -> if (!authorized) unauthorized() else
                    LocalCompanionTlsFixture.Response(200, "image/png", png)
                "/v1/covers/6" -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
                "/v1/covers/7" -> LocalCompanionTlsFixture.Response(200, "text/html", "<html>not a cover</html>".toByteArray())
                "/v1/covers/8" -> LocalCompanionTlsFixture.Response(
                    200, "image/jpeg", ByteArray(16), declaredLength = MAX_COMPANION_COVER_BYTES + 1L,
                )
                "/v1/covers/9" -> LocalCompanionTlsFixture.Response(200, "image/png", ByteArray(0))
                "/v1/covers/10" -> LocalCompanionTlsFixture.Response(200, "image/jpeg", jpeg)
                else -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
            }
        }
        try {
            val client = CompanionClient("https://127.0.0.1:${fixture.port}", fixture.fingerprint)
            val page = client.catalog(TOKEN_A, null)
            assertNull(page.next)
            assertEquals(2, page.items.size)
            val extended = page.items[0]
            assertEquals(5L, extended.id)
            assertEquals("Book.epub", extended.name)
            assertEquals("epub", extended.format)
            assertEquals(123L, extended.size)
            assertTrue(extended.ready)
            assertEquals("Заголовок", extended.title)
            assertEquals("Автор", extended.author)
            assertTrue(extended.hasCover)
            assertEquals(CompanionItem(6, "Legacy.fb2", "fb2", null, false), page.items[1])

            assertArrayEquals(png, client.cover(TOKEN_A, 5))
            assertArrayEquals(jpeg, client.cover(TOKEN_A, 10))
            assertNull(client.cover(TOKEN_A, 6))
            assertNull(client.cover(TOKEN_A, 0))

            for (id in listOf(7L, 8L, 9L)) {
                val failure = expectFailure { client.cover(TOKEN_A, id) }
                assertTrue("id=$id failure=$failure", failure is IOException && failure !is CompanionStatus)
            }
            val wrongCover = expectFailure { client.cover(TOKEN_B, 5) }
            assertTrue(wrongCover is CompanionStatus)
            assertEquals(401, (wrongCover as CompanionStatus).status)
            val wrongCatalog = expectFailure { client.catalog(TOKEN_B, null) }
            assertTrue(wrongCatalog is CompanionStatus)
            assertEquals(401, (wrongCatalog as CompanionStatus).status)

            val catalogRequest = fixture.requests.first { it.path == "/v1/catalog?include_pdf=1" }
            assertEquals("Bearer $TOKEN_A", catalogRequest.headers["authorization"])
            val coverRequest = fixture.requests.first { it.path == "/v1/covers/5" }
            assertEquals("Bearer $TOKEN_A", coverRequest.headers["authorization"])
            assertTrue(fixture.requests.any { it.path == "/v1/covers/5" && it.headers["authorization"] == "Bearer $TOKEN_B" })
            assertTrue(fixture.requests.none { it.path.startsWith("/v1/files/") })
            assertTrue(fixture.requests.none { it.path == "/v1/covers/0" })
            assertTrue(fixture.requests.any { it.path == "/v1/covers/10" })
            assertFalse(fixture.requests.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun pdfCatalogNegotiationRequestsPdfAndFallsBackForOldServers(): Unit = runBlocking {
        val pdfPage = """{"items":[{"id":9,"name":"Отчёт.pdf","format":"pdf","size":33,"ready":true}],"next_before":9,"supports_pdf":true}"""
        val secondPage = """{"items":[{"id":5,"name":"Книга.epub","format":"epub","size":10,"ready":true}],"next_before":null,"supports_pdf":true}"""
        val modern = LocalCompanionTlsFixture { path, headers ->
            if (headers["authorization"] != "Bearer $TOKEN_A") unauthorized()
            else when (path) {
                "/v1/catalog?include_pdf=1" ->
                    LocalCompanionTlsFixture.Response(200, "application/json", pdfPage.toByteArray())
                "/v1/catalog?include_pdf=1&before=9" ->
                    LocalCompanionTlsFixture.Response(200, "application/json", secondPage.toByteArray())
                else -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
            }
        }
        try {
            val client = CompanionClient("https://127.0.0.1:${modern.port}", modern.fingerprint)
            val first = client.catalog(TOKEN_A, null)
            assertEquals(true, first.supportsPdf)
            assertEquals(CompanionItem(9, "Отчёт.pdf", "pdf", 33, true), first.items.single())
            val second = client.catalog(TOKEN_A, 9)
            assertEquals(true, second.supportsPdf)
            assertEquals(listOf(5L), second.items.map { it.id })
            assertEquals(
                listOf("/v1/catalog?include_pdf=1", "/v1/catalog?include_pdf=1&before=9"),
                modern.requests.map { it.path },
            )
        } finally {
            modern.close()
        }
        val legacyPage = """{"items":[{"id":5,"name":"Книга.epub","format":"epub","size":10,"ready":true}],"next_before":null}"""
        val legacy = LocalCompanionTlsFixture { path, _ ->
            when (path) {
                "/v1/catalog?include_pdf=1" -> LocalCompanionTlsFixture.Response(400, null, ByteArray(0))
                "/v1/catalog" -> LocalCompanionTlsFixture.Response(200, "application/json", legacyPage.toByteArray())
                else -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
            }
        }
        try {
            val client = CompanionClient("https://127.0.0.1:${legacy.port}", legacy.fingerprint)
            val page = client.catalog(TOKEN_A, null)
            assertEquals(listOf(5L), page.items.map { it.id })
            assertNull(page.supportsPdf)
            assertEquals(listOf("/v1/catalog?include_pdf=1", "/v1/catalog"), legacy.requests.map { it.path })
        } finally {
            legacy.close()
        }
    }

    @Test fun shelvesAndShelfFilteredCatalogUseSessionAndOldServersFallBackOnlyForUnfilteredCatalog(): Unit = runBlocking {
        val shelvesBody = """
            {"shelves":[
              {"id":7,"name":"Фантастика","count":2},
              {"id":3,"name":"Архив","count":0}
            ],"unassigned_count":1}
        """.trimIndent()
        val modern = LocalCompanionTlsFixture { path, headers ->
            if (headers["authorization"] != "Bearer $TOKEN_A") unauthorized()
            else when (path) {
                "/v1/shelves?include_pdf=1" ->
                    LocalCompanionTlsFixture.Response(200, "application/json", shelvesBody.toByteArray())
                "/v1/catalog?include_pdf=1" ->
                    LocalCompanionTlsFixture.Response(200, "application/json", "{\"items\":[],\"next_before\":null}".toByteArray())
                "/v1/catalog?include_pdf=1&shelf=0" ->
                    LocalCompanionTlsFixture.Response(200, "application/json",
                        """{"items":[{"id":12,"name":"Без полки.epub","format":"epub","size":10,"ready":true}],"next_before":null}""".toByteArray())
                "/v1/catalog?include_pdf=1&shelf=7" ->
                    LocalCompanionTlsFixture.Response(200, "application/json",
                        """{"items":[{"id":12,"name":"A.epub","format":"epub","size":10,"ready":true},{"id":9,"name":"B.epub","format":"epub","size":10,"ready":true}],"next_before":9}""".toByteArray())
                "/v1/catalog?include_pdf=1&shelf=7&before=9" ->
                    LocalCompanionTlsFixture.Response(200, "application/json",
                        """{"items":[{"id":5,"name":"C.epub","format":"epub","size":10,"ready":true}],"next_before":null}""".toByteArray())
                else -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
            }
        }
        try {
            val client = CompanionClient("https://127.0.0.1:${modern.port}", modern.fingerprint)
            val shelves = client.shelves(TOKEN_A)
            assertEquals(
                CompanionShelves(
                    listOf(CompanionShelf(7, "Фантастика", 2), CompanionShelf(3, "Архив", 0)),
                    unassignedCount = 1,
                ),
                shelves,
            )
            val wrongShelves = expectFailure { client.shelves(TOKEN_B) }
            assertTrue(wrongShelves is CompanionStatus)
            assertEquals(401, (wrongShelves as CompanionStatus).status)

            assertEquals(emptyList<CompanionItem>(), client.catalog(TOKEN_A, null).items)
            assertEquals(listOf(12L), client.catalog(TOKEN_A, null, 0).items.map { it.id })
            val firstShelfPage = client.catalog(TOKEN_A, null, 7)
            assertEquals(listOf(12L, 9L), firstShelfPage.items.map { it.id })
            assertEquals(9L, firstShelfPage.next)
            assertEquals(listOf(5L), client.catalog(TOKEN_A, 9, 7).items.map { it.id })
            assertEquals(
                listOf(
                    "/v1/shelves?include_pdf=1",
                    "/v1/shelves?include_pdf=1",
                    "/v1/catalog?include_pdf=1",
                    "/v1/catalog?include_pdf=1&shelf=0",
                    "/v1/catalog?include_pdf=1&shelf=7",
                    "/v1/catalog?include_pdf=1&shelf=7&before=9",
                ),
                modern.requests.map { it.path },
            )
            val shelvesRequest = modern.requests.first { it.path == "/v1/shelves?include_pdf=1" }
            assertEquals("Bearer $TOKEN_A", shelvesRequest.headers["authorization"])
            assertTrue(modern.requests.none { it.path.startsWith("/v1/files/") })
        } finally {
            modern.close()
        }
        val legacy = LocalCompanionTlsFixture { path, _ ->
            when (path) {
                "/v1/shelves?include_pdf=1" -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
                "/v1/catalog?include_pdf=1&shelf=7" -> LocalCompanionTlsFixture.Response(400, null, ByteArray(0))
                "/v1/catalog?include_pdf=1" -> LocalCompanionTlsFixture.Response(400, null, ByteArray(0))
                "/v1/catalog" -> LocalCompanionTlsFixture.Response(200, "application/json",
                    """{"items":[{"id":5,"name":"Книга.epub","format":"epub","size":10,"ready":true}],"next_before":null}""".toByteArray())
                else -> LocalCompanionTlsFixture.Response(404, null, ByteArray(0))
            }
        }
        try {
            val client = CompanionClient("https://127.0.0.1:${legacy.port}", legacy.fingerprint)
            assertNull(client.shelves(TOKEN_A))
            assertEquals(
                listOf("/v1/shelves?include_pdf=1"),
                legacy.requests.map { it.path },
            )
            val filtered = expectFailure { client.catalog(TOKEN_A, null, 7) }
            assertTrue(filtered is CompanionStatus)
            assertEquals(400, (filtered as CompanionStatus).status)
            // A filtered request must never silently retry without its shelf filter.
            assertEquals(
                listOf("/v1/shelves?include_pdf=1", "/v1/catalog?include_pdf=1&shelf=7"),
                legacy.requests.map { it.path },
            )
            assertEquals(listOf(5L), client.catalog(TOKEN_A, null).items.map { it.id })
            assertEquals(
                listOf(
                    "/v1/shelves?include_pdf=1",
                    "/v1/catalog?include_pdf=1&shelf=7",
                    "/v1/catalog?include_pdf=1",
                    "/v1/catalog",
                ),
                legacy.requests.map { it.path },
            )
        } finally {
            legacy.close()
        }
    }

    private suspend fun expectFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Throwable) {
            return error
        }
        throw AssertionError("Expected request failure")
    }

    private fun unauthorized() = LocalCompanionTlsFixture.Response(401, null, ByteArray(0))

    private fun coverBytes(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(47, 93, 75))
            return ByteArrayOutputStream().also { check(bitmap.compress(format, 90, it)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private class LocalCompanionTlsFixture(
        private val respond: (path: String, headers: Map<String, String>) -> Response,
    ) : AutoCloseable {
        data class Request(val path: String, val headers: Map<String, String>)
        data class Response(
            val status: Int,
            val contentType: String?,
            val body: ByteArray,
            val declaredLength: Long? = null,
        )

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
        private val serverThread = thread(isDaemon = true, name = "companion-cover-fixture") {
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { client ->
                    try {
                        val input = BufferedInputStream(client.getInputStream())
                        val request = readRequest(input) ?: return@use
                        requests += request
                        val response = respond(request.path, request.headers)
                        val reason = when (response.status) {
                            200 -> "OK"
                            401 -> "Unauthorized"
                            404 -> "Not Found"
                            else -> "Error"
                        }
                        val head = buildString {
                            append("HTTP/1.1 ${response.status} $reason\r\n")
                            response.contentType?.let { append("Content-Type: $it\r\n") }
                            append("Content-Length: ${response.declaredLength ?: response.body.size.toLong()}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        val output = BufferedOutputStream(client.getOutputStream())
                        output.write(head.toByteArray(Charsets.ISO_8859_1))
                        output.write(response.body)
                        output.flush()
                    } catch (_: Exception) {
                        // The client may close early after rejecting an invalid response.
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
            val path = lines.first().split(' ').getOrNull(1) ?: return null
            val headers = lines.drop(1).filter { ':' in it }.associate { line ->
                line.substringBefore(':').trim().lowercase() to line.substringAfter(':').trim()
            }
            return Request(path, headers)
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
            serverThread.join(2_000)
        }
    }

    companion object {
        private const val TOKEN_A = "fixture_session_client_001"
        private const val TOKEN_B = "fixture_session_client_002"
    }
}
