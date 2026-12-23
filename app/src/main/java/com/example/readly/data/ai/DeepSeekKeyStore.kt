package com.example.readly.data.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A stored value that cannot be recovered by retrying a read. Not used for storage/service outages. */
internal class UnreadableCredentialException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class DeepSeekKeyStore(context: Context, name: String = "deepseek-credential-v1") {
    private val file = AtomicFile(File(context.noBackupFilesDir, name))
    private val alias = "readly.$name"

    fun read(): String? = synchronized(lock) {
        val data = try { file.readFully() } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@synchronized null
        }
        if (data.size !in 29..1024) throw UnreadableCredentialException("Invalid credential data")
        val plaintext = try {
            val key = loadKeyStore().getKey(alias, null) as? SecretKey
                ?: throw UnreadableCredentialException("Credential key unavailable")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, IV_BYTES)))
            cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
        } catch (error: KeyPermanentlyInvalidatedException) {
            throw UnreadableCredentialException("Credential key invalidated", error)
        } catch (error: AEADBadTagException) {
            throw UnreadableCredentialException("Credential data cannot be authenticated", error)
        }
        try { plaintext.decodeToString() } finally { plaintext.fill(0) }
    }

    fun save(value: String) = synchronized(lock) {
        require(value.length in 1..512 && value.all { it in '!'..'~' })
        val key = loadKeyStore().getKey(alias, null) as? SecretKey ?: generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val plaintext = value.encodeToByteArray()
        val data = try { cipher.iv + cipher.doFinal(plaintext) } finally { plaintext.fill(0) }
        val stream = file.startWrite()
        try {
            stream.write(data)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        if (!file.readFully().contentEquals(data)) throw IOException("Could not save credential")
    }

    fun delete() = synchronized(lock) {
        file.delete()
        loadKeyStore().deleteEntry(alias)
        if (file.baseFile.exists()) throw IOException("Could not delete credential file")
    }

    private fun loadKeyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun generateKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generateKey()
    }

    private companion object {
        val lock = Any()
        const val IV_BYTES = 12
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
