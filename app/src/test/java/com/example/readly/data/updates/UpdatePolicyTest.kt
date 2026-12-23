package com.example.readly.data.updates

import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    @Test fun comparesStableVersionsNumericallyAndRejectsInvalidTags() {
        assertTrue(isNewerRelease("v1.10.0", "1.9.5"))
        assertFalse(isNewerRelease("v1.2.0", "1.2.0"))
        assertFalse(isNewerRelease("v1.2.0", "2.0.0"))
        for (tag in listOf("1.3.0", "v1.3.0-rc1", "v01.3.0", "v1.9999999999.0", "v1.3.0\n")) {
            assertFalse(tag, isNewerRelease(tag, "1.2.0"))
        }
    }

    @Test fun acceptsOnlyExpectedGitHubAssetAndSafeRedirectHosts() {
        val expected = "https://github.com/Benbok/readly/releases/download/v1.3.0/Readly-1.3.0.apk"
        assertTrue(isOfficialUpdateUrl(expected, "1.3.0"))
        assertFalse(isOfficialUpdateUrl("$expected?other=1", "1.3.0"))
        assertFalse(isOfficialUpdateUrl(expected, "2.0.0"))
        assertTrue(isUpdateDownloadHost("https://release-assets.githubusercontent.com/test?signature=abc"))
        for (url in listOf("http://github.com/test", "https://github.com.evil.test/test", "https://github.com:8080/test", "https://user@github.com/test", "https://api.github.com/test")) {
            assertFalse(url, isUpdateDownloadHost(url))
        }
    }

    @Test fun notesAreShownOnlyAfterUpdateAndUntilAcknowledged() {
        assertFalse(shouldShowReleaseNotes(5L, 5L, 4L, 1L, 1L))
        assertFalse(shouldShowReleaseNotes(5L, 5L, 5L, 1L, 2L))
        assertFalse(shouldShowReleaseNotes(5L, 4L, 4L, 1L, 2L))
        assertTrue(shouldShowReleaseNotes(5L, 5L, 4L, 1L, 2L))
    }

    @Test fun readsTheLatestTagFromTheOfficialLegacyAssetRedirectOnly() {
        val url = "https://github.com/Benbok/readly/releases/download/v1.2.0/readly-update.json"
        assertEquals("v1.2.0", legacyReleaseTag(url))
        assertNull(legacyReleaseTag(url.replace("/Benbok/", "/Other/")))
        assertNull(legacyReleaseTag(url.replace("v1.2.0", "v1.2.0-beta")))
        assertNull(legacyReleaseTag("$url?unexpected=true"))
    }
}
