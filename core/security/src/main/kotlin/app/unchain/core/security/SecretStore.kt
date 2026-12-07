package app.unchain.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.unchain.core.common.AppLog
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Small secrets such as private keys. Never logged, never backed up. */
interface SecretStore {
    fun put(name: String, secret: ByteArray)
    fun get(name: String): ByteArray?
    fun delete(name: String)
}

/**
 * AES-256-GCM with a key that lives in the Android Keystore and cannot be exported. The files
 * sit in the no-backup directory, and the name is authenticated so that one identity's secret
 * cannot be swapped in for another's.
 */
class KeystoreSecretStore(context: Context, private val alias: String = "unchain.secrets") : SecretStore {
    private val directory = File(context.noBackupFilesDir, "secrets")

    private fun file(name: String): File {
        require(NAME.matches(name)) { "invalid secret name" }
        return File(directory, name.replace(':', '_'))
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun put(name: String, secret: ByteArray) {
        val target = file(name)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        val sealed = cipher.doFinal(secret)
        directory.mkdirs()
        val temporary = File(directory, target.name + ".tmp")
        temporary.writeBytes(byteArrayOf(VERSION, cipher.iv.size.toByte()) + cipher.iv + sealed)
        check(temporary.renameTo(target)) { "could not store the secret" }
    }

    override fun get(name: String): ByteArray? {
        val source = file(name).takeIf { it.isFile } ?: return null
        return runCatching {
            val data = source.readBytes()
            require(data[0] == VERSION)
            val ivLength = data[1].toInt()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 2, ivLength))
            cipher.updateAAD(name.toByteArray())
            cipher.doFinal(data, 2 + ivLength, data.size - 2 - ivLength)
        }.onFailure {
            // For example after restoring the app's files onto another device.
            AppLog.w("SecretStore", "a stored secret can no longer be decrypted")
        }.getOrNull()
    }

    override fun delete(name: String) {
        file(name).delete()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        val NAME = Regex("[a-z0-9:_-]{1,100}")
    }
}
