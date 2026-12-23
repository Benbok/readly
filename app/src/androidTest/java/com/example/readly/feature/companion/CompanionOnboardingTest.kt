package com.example.readly.feature.companion

import android.app.Application
import android.content.Context
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.MainActivity
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.Pairing
import com.example.readly.ui.theme.ReadlyTheme
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionOnboardingTest {
    @Test
    fun missingKeyLetsUserReconnect() = assertUnreadableSessionCanBeReplaced { name, _ ->
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("readly.$name")
    }

    @Test
    fun damagedSessionLetsUserReconnect() = assertUnreadableSessionCanBeReplaced { _, file ->
        val data = file.readBytes()
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        file.writeBytes(data)
    }

    private fun assertUnreadableSessionCanBeReplaced(damage: (String, File) -> Unit): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val name = "readlybot-recovery-${UUID.randomUUID()}"
        val session = DeepSeekKeyStore(app, name)
        val links = app.getSharedPreferences("$name-links", Context.MODE_PRIVATE)
        val address = CompanionAddress(READLYBOT_ORIGIN, null)
        val oldToken = "fixture_session_before_reset"
        val newToken = "fixture_session_after_reset"
        val request = Pairing("fixture_pairing_id", "fixture_pairing_secret", "123456", "https://t.me/ReadlyBot?start=fixture_pairing_id")
        var pairingStarts = 0
        var catalogReads = 0
        val client = object : CompanionConnection {
            override suspend fun startPairing(): Pairing { pairingStarts++; return request }
            override suspend fun exchange(pairing: Pairing): String {
                assertEquals(request, pairing)
                return newToken
            }
            override suspend fun catalog(token: String, before: Long?): CompanionPage {
                assertEquals(newToken, token)
                catalogReads++
                return CompanionPage(emptyList(), null)
            }
            override suspend fun revoke(token: String) = error("No readable session to revoke")
            override suspend fun cover(token: String, itemId: Long) = error("Unexpected cover")
            override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) = error("Unexpected download")
            override suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit) = error("Unexpected upload")
        }
        val model = CompanionModel(app, session, links, address, client)
        suspend fun act(action: CompanionModel.() -> Unit) = withContext(Dispatchers.Main) {
            model.action()
            withTimeout(5_000) { while (model.busy) delay(10) }
        }
        try {
            session.save("${address.origin}|$oldToken")
            links.edit().putString("1", "old-local-book").commit()
            damage(name, File(app.noBackupFilesDir, name))

            act { open() }
            assertFalse(model.connected)
            assertNull(session.read())
            assertTrue(links.all.isEmpty())
            assertEquals(0, pairingStarts)
            assertEquals(0, catalogReads)

            act { start() }
            assertEquals(1, pairingStarts)
            assertEquals(request, model.pairing)
            act { exchange() }
            assertTrue(model.connected)
            assertEquals("${address.origin}|$newToken", session.read())
            assertEquals(1, catalogReads)
        } finally {
            session.delete()
            app.deleteSharedPreferences("$name-links")
        }
    }

    @Test
    fun optionalConnectionOpensTelegramOnceThenChecksOnReturn(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val name = "readlybot-onboarding-${UUID.randomUUID()}"
        val session = DeepSeekKeyStore(app, name)
        val links = app.getSharedPreferences("$name-links", Context.MODE_PRIVATE)
        val settings = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val address = CompanionAddress(READLYBOT_ORIGIN, null)
        val currentToken = "fixture_session_current"
        val request = Pairing("fixture_pairing_id", "fixture_pairing_secret", "123456", "https://t.me/ReadlyBot?start=fixture_pairing_id")
        val linkLaunched = CompletableDeferred<String>()
        var starts = 0
        var opens = 0
        var exchanges = 0
        var catalogReads = 0
        var approved = false
        val client = object : CompanionConnection {
            override suspend fun startPairing(): Pairing { starts++; return request }
            override suspend fun exchange(pairing: Pairing): String? {
                assertEquals(request, pairing)
                exchanges++
                return if (approved) currentToken else null
            }
            override suspend fun catalog(token: String, before: Long?): CompanionPage {
                assertEquals(currentToken, token)
                catalogReads++
                return CompanionPage(emptyList(), null)
            }
            override suspend fun revoke(token: String) = error("Unexpected revocation")
            override suspend fun cover(token: String, itemId: Long) = error("Unexpected cover")
            override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) = error("Unexpected download")
            override suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit) = error("Unexpected upload")
        }
        fun model() = CompanionModel(app, session, links, address, client, settings)
        suspend fun CompanionModel.act(action: CompanionModel.() -> Unit) = withContext(Dispatchers.Main) {
            action()
            withTimeout(5_000) { while (busy) delay(10) }
        }
        try {
            val skipped = model()
            skipped.act { firstLaunch(); finishIntro(false); resumed() }
            assertFalse(skipped.visible)
            assertFalse(skipped.showIntro)
            assertEquals(0, starts)

            session.save("https://other.example|fixture_session_other")
            val companion = model()
            companion.act { firstLaunch(); open() }
            assertFalse(companion.showIntro)
            assertFalse(companion.connected)
            assertNull(session.read())
            assertEquals(0, catalogReads)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme {
                            CompanionScreen(companion, { link ->
                                opens++
                                companion.telegramOpened()
                                linkLaunched.complete(link)
                            }, { error("Unexpected download") }, emptyMap(), openBook = {})
                        }
                    }
                    companion.finishIntro(true)
                }
                assertEquals(request.link, withTimeout(5_000) { linkLaunched.await() })
                companion.act { resumed() }
                assertEquals(1, exchanges)
                assertFalse(companion.connected)
                assertEquals(R.string.companion_pending, companion.message)
                companion.act { approved = true; telegramOpened(); resumed() }
                assertEquals(2, exchanges)
                assertTrue(companion.connected)
                assertNull(companion.pairing)
                assertEquals(1, starts)
                assertEquals(1, opens)
                assertEquals(1, catalogReads)
            }
            val restored = model()
            restored.act { resumed() }
            assertFalse(restored.connected)
            assertEquals(1, catalogReads)
            restored.act { open() }
            assertTrue(restored.connected)
            assertEquals(2, catalogReads)
            restored.act { leaveTab(); resumed() }
            assertEquals(2, catalogReads)
            restored.act { open() }
            assertEquals(2, catalogReads)
            restored.act { resumed() }
            assertEquals(2, catalogReads)
            assertEquals(1, starts)
            assertEquals(2, exchanges)
        } finally {
            session.delete()
            app.deleteSharedPreferences("$name-links")
            app.deleteSharedPreferences(name)
        }
    }
}
