// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small encrypted, app-private records. Keys never leave Android Keystore; backups are disabled.
 */
class SecureLocalStore(context: Context, private val bucket: String) {
    private val directory =
        File(context.applicationContext.noBackupFilesDir, bucket).apply { mkdirs() }
    private val lock = Any()

    private fun key(): SecretKey =
        synchronized(KEY_LOCK) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)
                ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                    .run {
                        init(
                            KeyGenParameterSpec.Builder(
                                    KEY_ALIAS,
                                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                                )
                                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                                .setRandomizedEncryptionRequired(true)
                                .setKeySize(256)
                                .build()
                        )
                        generateKey()
                    }
        }

    private fun file(id: String): File {
        val hash =
            MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") {
                "%02x".format(it)
            }
        return File(directory, hash + ".bin")
    }

    fun read(id: String): ByteArray? =
        synchronized(lock) {
            val target = file(id)
            if (!target.isFile) return@synchronized null
            try {
                val bytes = target.readBytes()
                if (bytes.size < 29) return@synchronized null
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    key(),
                    GCMParameterSpec(128, bytes.copyOfRange(0, 12)),
                )
                cipher.updateAAD((bucket + ":" + id).toByteArray())
                cipher.doFinal(bytes.copyOfRange(12, bytes.size))
            } catch (_: java.security.GeneralSecurityException) {
                null
            } catch (_: java.io.IOException) {
                null
            }
        }

    fun write(id: String, bytes: ByteArray) =
        synchronized(lock) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD((bucket + ":" + id).toByteArray())
            val target = file(id)
            val temporary = File.createTempFile("record-", ".tmp", directory)
            try {
                temporary.outputStream().use {
                    it.write(cipher.iv)
                    it.write(cipher.doFinal(bytes))
                    it.fd.sync()
                }
                check(temporary.renameTo(target)) { "Unable to save encrypted record" }
            } finally {
                temporary.delete()
            }
        }

    fun delete(id: String) =
        synchronized(lock) {
            file(id).delete()
            Unit
        }

    companion object {
        private const val KEY_ALIAS = "devsync.local.aes.v1"
        private val KEY_LOCK = Any()
    }
}
