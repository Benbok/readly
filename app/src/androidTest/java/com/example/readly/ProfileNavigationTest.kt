package com.example.readly

import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.feature.profile.ProfileActivity
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun profileSectionsOpenSeparatePagesAndAboutShowsInstalledVersion() {
        val context = instrumentation.targetContext
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        ActivityScenario.launch(ProfileActivity::class.java).use { scenario ->
            await("Профиль")
            assertNull(find("Локальное хранение"))

            click("Оформление")
            await("Режим")
            assertNull(find("О приложении"))
            click("Назад")

            click("Настройки ИИ")
            await("API-ключ")
            assertNull(find("Локальное хранение"))
            back()

            click("Данные и приватность")
            await("Локальное хранение")
            back()

            click("О приложении")
            await("Версия $version")
            await("Проверить обновления")
            click("Что нового")
            await("Что нового в Readly $version")
            click("Закрыть")
            scenario.recreate()
            await("Версия $version")
            click("Назад")
            await("Профиль")
            assertNull(find("Версия $version"))
        }
    }

    @Test
    fun directAiEntryReturnsToTheCallerRatherThanProfileMenu() {
        val context = instrumentation.targetContext
        val intent = ProfileActivity.aiSettingsIntent(context)
        ActivityScenario.launch<ProfileActivity>(intent).use { scenario ->
            await("API-ключ")
            assertNull(find("О приложении"))
            back()
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (scenario.state != androidx.lifecycle.Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(50)
            }
            org.junit.Assert.assertEquals(androidx.lifecycle.Lifecycle.State.DESTROYED, scenario.state)
        }
    }

    private fun back() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

    private fun await(label: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (find(label) != null) return
            SystemClock.sleep(80)
        }
        throw AssertionError("Profile label not found: $label")
    }

    private fun click(label: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var node = find(label)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(80)
        }
        throw AssertionError("Profile action not found: $label")
    }

    private fun find(label: String): AccessibilityNodeInfo? {
        val nodes = ArrayDeque(listOfNotNull(instrumentation.uiAutomation.rootInActiveWindow))
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            if (node.isVisibleToUser && (node.text?.toString()?.lineSequence()?.any { it == label } == true ||
                    node.contentDescription?.toString() == label)) return node
            repeat(node.childCount) { node.getChild(it)?.let(nodes::addLast) }
        }
        return null
    }
}
