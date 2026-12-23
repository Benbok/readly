package com.example.readly.data.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionHttpsImportTest {
    @Test
    fun verifiedHttpsPairingCatalogAndImport(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("companionPort")?.toIntOrNull()
        val certificate = args.getString("companionCert")
        assumeTrue("Requires isolated HTTPS fixture", port != null && certificate != null)
        val fixtureCertificate = CertificateFactory.getInstance("X.509").generateCertificate(
            ByteArrayInputStream(Base64.getDecoder().decode(requireNotNull(certificate))),
        )
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(fixtureCertificate.encoded).toHexString()
        val origin = "https://127.0.0.1:$port"
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = BookRepository(app)
        val temp = File.createTempFile("readlybot-test-", ".pending", app.cacheDir)
        var imported: String? = null
        try {
            val wrong = (if (fingerprint.startsWith('0')) "1" else "0") + fingerprint.drop(1)
            try {
                CompanionClient(origin, wrong).startPairing()
                error("Mismatched certificate fingerprint was accepted")
            } catch (_: SSLException) { }
            try {
                CompanionClient("https://localhost:$port", fingerprint).startPairing()
                error("Mismatched certificate hostname was accepted")
            } catch (_: SSLException) { }
            val client = CompanionClient(origin, fingerprint)
            val pairing = client.startPairing()
            var token = client.exchange(pairing)
            repeat(15) {
                if (token == null) {
                    kotlinx.coroutines.delay(100)
                    token = client.exchange(pairing)
                }
            }
            val access = checkNotNull(token)
            val item = client.catalog(access, null).items.single()
            assertTrue(item.ready)
            client.download(access, item, temp) { _, _ -> }
            val book = repo.importDownloadedFile(temp, item.name)
            imported = book.id
            assertEquals("ReadlyBot: контрольная книга", book.title)
            val duplicate = client.upload(access, temp, "Другое имя того же файла", "epub") { _, _ -> }
            assertEquals(CompanionUpload(item.id, created = false), duplicate)
            assertEquals(listOf(item.id), client.catalog(access, null).items.map { it.id })
            val local = """<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><genre>sf</genre><author><first-name>Readly</first-name><last-name>Test</last-name></author><book-title>Проверка экспорта</book-title><lang>ru</lang></title-info></description><body><section><p>Локальный документ.</p></section></body></FictionBook>"""
            temp.writeText(local)
            val pushed = client.upload(access, temp, "Локальная книга", "fb2") { _, _ -> }
            assertTrue(pushed.created)
            val uploadedItem = client.catalog(access, null).items.first { it.id == pushed.id }
            assertEquals("Локальная книга.fb2", uploadedItem.name)
            client.download(access, uploadedItem, temp) { _, _ -> }
            assertEquals(local, temp.readText())
            client.revoke(access)
            try {
                client.catalog(access, null)
                error("Revoked session could still query the catalog")
            } catch (error: CompanionStatus) { assertEquals(401, error.status) }
            temp.delete()
            val publication = BookRepository(app).open(book.id)
            publication.close()
        } finally {
            temp.delete()
            imported?.let { repo.deleteBook(it) }
        }
    }
}
