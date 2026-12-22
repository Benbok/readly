package com.example.readly.data.ai

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DeepSeekKeyStoreTest {
    @Test fun savesWithoutPlaintextAndSupportsReplacementAndDeletion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "credential-test-${UUID.randomUUID()}"
        val store = DeepSeekKeyStore(context, name)
        try {
            assertNull(store.read())
            val first = "fixture-first-not-a-real-secret"
            store.save(first)
            val file = File(context.noBackupFilesDir, name)
            val initialBytes = file.readBytes()
            assertFalse(initialBytes.decodeToString().contains(first))
            assertEquals(first, DeepSeekKeyStore(context, name).read())
            store.save(first)
            assertFalse(initialBytes.contentEquals(file.readBytes()))
            store.save("fixture-second")
            assertEquals("fixture-second", store.read())
            store.delete()
            assertNull(store.read())
            assertFalse(file.exists())
        } finally {
            store.delete()
        }
    }
}
