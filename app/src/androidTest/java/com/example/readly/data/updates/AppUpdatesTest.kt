package com.example.readly.data.updates

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdatesTest {
    @Test fun publishedUpdateRequiresExpectedApkWithDigest() {
        val version = "1.10.0"
        val digest = "0a".repeat(32)
        val url = "https://github.com/Benbok/readly/releases/download/v$version/Readly-$version.apk"
        val asset = JSONObject().put("name", "Readly-$version.apk").put("size", 1234)
            .put("state", "uploaded").put("digest", "sha256:$digest").put("browser_download_url", url)
        val release = JSONObject().put("tag_name", "v$version").put("draft", false).put("prerelease", false)
            .put("body", "- Список изменений").put("assets", JSONArray().put(asset))
        val result = parseLatestRelease(release.toString(), "1.9.0") as UpdateCheck.Available
        assertEquals(AppRelease(version, "- Список изменений", url, 1234L, digest), result.release)
        assertEquals(UpdateCheck.Current, parseLatestRelease(release.toString(), version))
        release.put("prerelease", true)
        assertEquals(UpdateCheck.Current, parseLatestRelease(release.toString(), "1.9.0"))
        release.put("prerelease", false)
        asset.remove("digest")
        assertEquals(UpdateCheck.MissingApk(version), parseLatestRelease(release.toString(), "1.9.0"))
        asset.put("digest", "sha256:$digest").put("browser_download_url", "https://example.org/update.apk")
        assertEquals(UpdateCheck.MissingApk(version), parseLatestRelease(release.toString(), "1.9.0"))
    }

    @Test fun apkContainsNotesForInstalledVersion() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val notes = requireNotNull(AppUpdates(app).installedNotes())
        assertEquals(info.longVersionCode, notes.code)
        assertTrue(notes.text.isNotBlank())
    }
}
