package io.github.aiyou1124.yamabiko

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Single local profile. The encryption key never leaves Android Keystore. */
object ProfileStore {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "yamabiko-profile-v1"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val NONCE_BYTES = 12
    private const val MAX_BYTES = 256 * 1024

    private fun file(context: Context) = AtomicFile(context.noBackupFilesDir.resolve("profile.v1"))
    private fun keystore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    @Synchronized
    fun load(context: Context): String? {
        val profile = file(context)
        if (!profile.baseFile.exists()) return null
        val data = profile.readFully()
        require(data.size in (NONCE_BYTES + 17)..(MAX_BYTES + NONCE_BYTES + 16))
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, keystore().getKey(ALIAS, null) as SecretKey,
            GCMParameterSpec(128, data, 0, NONCE_BYTES))
        val plain = cipher.doFinal(data, NONCE_BYTES, data.size - NONCE_BYTES)
        return try {
            plain.decodeToString(throwOnInvalidSequence = true)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(context: Context, config: String) {
        val profile = file(context)
        val keys = keystore()
        if (config.isEmpty()) {
            profile.delete()
            if (keys.containsAlias(ALIAS)) keys.deleteEntry(ALIAS)
            return
        }
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, keys.getKey(ALIAS, null) as? SecretKey ?: newKey())
        check(cipher.iv.size == NONCE_BYTES)
        val plain = config.encodeToByteArray()
        val data = try {
            require(plain.size <= MAX_BYTES)
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val output = profile.startWrite()
        try {
            output.write(cipher.iv)
            output.write(data)
            profile.finishWrite(output)
        } catch (e: Exception) {
            profile.failWrite(output)
            throw e
        }
    }
}
