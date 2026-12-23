package com.example.readly.data.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CompanionUrlsTest {

    @Test fun displayTitleStripsOnlyMatchingFormatExtension() {
        assertEquals("Том 1. Начало", companionDisplayTitle("Том 1. Начало.fb2", "fb2"))
        assertEquals("Том 1. Начало", companionDisplayTitle("Том 1. Начало", "fb2"))
        assertEquals("Dr. Jekyll", companionDisplayTitle("Dr. Jekyll.EPUB", "epub"))
        assertEquals("ReadlyBot-7", companionDisplayTitle(".epub", "epub", fallback = "ReadlyBot-7"))
        assertEquals(".epub", companionDisplayTitle(".epub", "epub"))
    }

    @Test fun uploadNamePreservesUnicodeWithoutAllowingPathsOrControlCharacters() {
        val encoded = encodeCompanionUploadName("  Серия/Книга\\том\u00a0\u200b\r\n", "fb2")
        assertEquals("Серия Книга том.fb2", java.util.Base64.getUrlDecoder().decode(encoded).decodeToString())
        val longName = java.util.Base64.getUrlDecoder().decode(encodeCompanionUploadName("📖".repeat(200), "epub"))
        assertEquals(true, longName.size <= 200)
        assertEquals(true, longName.decodeToString(throwOnInvalidSequence = true).endsWith(".epub"))
    }

    @Test fun uploadNameAndCatalogPathSharePdfSupport() {
        val encoded = encodeCompanionUploadName("  Отчёт/2026  ", "pdf")
        assertEquals("Отчёт 2026.pdf", java.util.Base64.getUrlDecoder().decode(encoded).decodeToString())
        assertEquals("Отчёт", companionDisplayTitle("Отчёт.pdf", "pdf"))
        assertEquals("/v1/catalog?include_pdf=1", companionCatalogPath(null))
        assertEquals("/v1/catalog?include_pdf=1&before=42", companionCatalogPath(42))
        assertEquals("/v1/catalog?include_pdf=1&shelf=0", companionCatalogPath(null, shelf = 0))
        assertEquals("/v1/catalog?include_pdf=1&shelf=7&before=42", companionCatalogPath(42, shelf = 7))
        assertEquals("/v1/catalog", companionCatalogPath(null, includePdf = false))
        assertEquals("/v1/catalog?before=42", companionCatalogPath(42, includePdf = false))
        assertEquals("/v1/shelves?include_pdf=1", companionShelvesPath())
        assertThrows(IllegalArgumentException::class.java) { companionCatalogPath(null, shelf = -1) }
        assertEquals(setOf("epub", "fb2", "cbz", "cbr", "pdf"), COMPANION_FORMATS)
        assertThrows(IllegalArgumentException::class.java) { encodeCompanionUploadName("Файл", "exe") }
    }

    @Test fun pairingAddressKeepsPinnedTrustOutsideTheRequestOrigin() {
        val digest = "aB".repeat(32)
        com.example.readly.data.companion.parseCompanionAddress("https://192.168.88.50:8443#sha256=$digest")!!.let {
            assertEquals("https://192.168.88.50:8443", it.origin)
            assertEquals(digest.lowercase(), it.fingerprint)
            assertEquals("https://192.168.88.50:8443#sha256=${digest.lowercase()}", it.setupAddress)
        }
        assertNull(parseCompanionAddress("http://192.168.88.50:8443#sha256=$digest"))
        assertNull(parseCompanionAddress("https://192.168.88.50:8443#sha256=$digest&x=1"))
        assertNull(parseCompanionAddress("https://192.168.88.50:8443#sha256=${digest.dropLast(1)}"))
        assertEquals(null, parseCompanionAddress("https://example.com")!!.fingerprint)
    }

    @Test fun serverAddressIsNormalizedToAHttpsOrigin() {
        assertEquals("https://192.168.1.10:8443", normalizeServerAddress("192.168.1.10:8443"))
        assertEquals("https://192.168.1.10:8443", normalizeServerAddress("  https://192.168.1.10:8443/  "))
        assertEquals("https://readly.local", normalizeServerAddress("readly.local"))
        assertEquals("https://readly.local", normalizeServerAddress("HTTPS://Readly.Local"))
        assertEquals("https://[fd00::1]:8443", normalizeServerAddress("https://[fd00::1]:8443"))
    }

    @Test fun serverAddressRejectsEverythingBeyondAHttpsOrigin() {
        assertNull(normalizeServerAddress(""))
        assertNull(normalizeServerAddress("   "))
        assertNull(normalizeServerAddress("http://192.168.1.10:8443"))
        assertNull(normalizeServerAddress("ftp://readly.local"))
        assertNull(normalizeServerAddress("https://"))
        assertNull(normalizeServerAddress("https://user:pass@readly.local"))
        assertNull(normalizeServerAddress("https://readly.local/v1"))
        assertNull(normalizeServerAddress("https://readly.local/?x=1"))
        assertNull(normalizeServerAddress("https://readly.local/#frag"))
        assertNull(normalizeServerAddress("https://readly.local:0"))
        assertNull(normalizeServerAddress("https://readly.local:65536"))
        assertNull(normalizeServerAddress("https://readly.local:abc"))
        assertNull(normalizeServerAddress("https://readly.local\\@evil.example"))
    }

    @Test fun telegramDeepLinkKeepsOnlyTheValidatedBotAndStartParameter() {
        assertEquals(
            "https://t.me/ReadlyBot?start=pair-123",
            validateTelegramDeepLink("https://t.me/ReadlyBot?start=pair-123"),
        )
        assertEquals(
            "https://t.me/readly_bot?start=Ab9_-Xz",
            validateTelegramDeepLink("https://t.me/readly_bot?start=Ab9_-Xz&utm_source=x"),
        )
    }

    @Test fun telegramDeepLinkRejectsOtherOriginsAndPayloads() {
        assertNull(validateTelegramDeepLink("http://t.me/ReadlyBot?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://telegram.me/ReadlyBot?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://t.me.evil.example/ReadlyBot?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://t.me/ReadlyBot"))
        assertNull(validateTelegramDeepLink("https://t.me/ReadlyBot?start="))
        assertNull(validateTelegramDeepLink("https://t.me/bot?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://t.me/ReadlyBot/extra?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://t.me/ReadlyBot?start=pair%20123"))
        assertNull(validateTelegramDeepLink("https://t.me/Readly Bot?start=pair-123"))
        assertNull(validateTelegramDeepLink("https://t.me/ReadlyBot?start=" + "a".repeat(65)))
        assertNull(validateTelegramDeepLink("not a url"))
        assertNull(validateTelegramDeepLink("https://user@t.me/ReadlyBot?start=x"))
        assertNull(validateTelegramDeepLink("https://t.me:8443/ReadlyBot?start=x"))
    }
}
