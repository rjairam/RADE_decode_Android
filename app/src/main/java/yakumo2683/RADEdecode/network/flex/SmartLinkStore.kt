// SPDX-License-Identifier: LGPL-2.1-only
package yakumo2683.RADEdecode.network.flex

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One optional refresh token per app install, bound to the configured OAuth client ID. */
internal class SmartLinkStore(noBackupDir: File, clientId: String, private val alias: String = ALIAS) {
    private val file = AtomicFile(File(noBackupDir, "smartlink-v1.bin"))
    private val binding = MessageDigest.getInstance("SHA-256").digest(clientId.toByteArray())

    fun hasSavedLogin(): Boolean = synchronized(lock) {
        runCatching {
            file.openRead().use { input ->
                val header = ByteArray(binding.size)
                input.read(header) == header.size && header.contentEquals(binding)
            }
        }.getOrDefault(false)
    }

    fun load(): String = synchronized(lock) {
        try {
            open(file.readFully(), binding, key(create = false))
        } catch (_: Exception) {
            throw IOException("Cannot open saved SmartLink sign-in. Sign in again or forget this login.")
        }
    }

    fun save(refresh: String, checkActive: () -> Unit) = synchronized(lock) {
        checkActive()
        try {
            val encrypted = seal(refresh, binding, key(create = true))
            val out = file.startWrite()
            try {
                out.write(encrypted)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        } catch (_: Exception) {
            throw IOException("Unable to save SmartLink sign-in securely. Try signing in without Remember.")
        }
    }

    fun forget() = synchronized(lock) {
        file.delete()
        val ks = keyStore()
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun key(create: Boolean): SecretKey {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec)
            generateKey()
        }
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "rade.flex.smartlink.refresh.v1"
        private val lock = Any()
        private const val IV_SIZE = 12
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        internal fun seal(refresh: String, binding: ByteArray, key: SecretKey): ByteArray {
            require(refresh.isNotEmpty())
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == IV_SIZE)
            cipher.updateAAD(binding)
            return binding + cipher.iv + cipher.doFinal(refresh.toByteArray())
        }

        internal fun open(record: ByteArray, binding: ByteArray, key: SecretKey): String {
            val offset = binding.size + IV_SIZE
            require(record.size > offset + 16 && record.copyOfRange(0, binding.size).contentEquals(binding))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = record.copyOfRange(binding.size, offset)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(binding)
            return String(cipher.doFinal(record, offset, record.size - offset), Charsets.UTF_8)
        }
    }
}
