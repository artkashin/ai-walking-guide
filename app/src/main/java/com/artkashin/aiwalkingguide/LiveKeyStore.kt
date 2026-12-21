package com.artkashin.aiwalkingguide

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Independent of the ChatGPT account. Serialize disk and Keystore access across activities. */
internal object LiveKeyStore {
    private const val ALIAS = "guide.live.project.v1"
    private const val IV_BYTES = 12

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "live-project.enc"))
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized fun present(context: Context) = file(context).baseFile.exists()

    @Synchronized fun save(context: Context, value: String) {
        require(LiveSession.valid(value))
        val key = store().getKey(ALIAS, null) as? SecretKey ?:
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val plain = value.toByteArray()
        val encrypted = try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        val target = file(context)
        val stream = target.startWrite()
        try {
            stream.write(encrypted)
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        check(target.readFully().contentEquals(encrypted))
    }

    @Synchronized fun read(context: Context): String {
        val bytes = file(context).readFully()
        require(bytes.size in (IV_BYTES + 16)..1024)
        val key = checkNotNull(store().getKey(ALIAS, null) as? SecretKey)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
        val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        return try { String(plain, Charsets.UTF_8).also { require(LiveSession.valid(it)) } }
        finally { plain.fill(0) }
    }

    @Synchronized fun forget(context: Context) {
        store().deleteEntry(ALIAS)
        file(context).delete()
        check(!present(context))
    }
}
