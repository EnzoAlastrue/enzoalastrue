package cinecloud.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Petits fichiers privés chiffrés (AES-GCM). La clé vient d'Android Keystore et ne quitte pas l'appareil. */
class Vault(private val dir: File, private val key: () -> SecretKey = ::keystoreKey) {
    private fun file(name: String) = AtomicFile(File(dir, "$name.bin"))

    /** Null si absent ou illisible (clé perdue) : l'appli redemande alors la connexion. */
    fun read(name: String): String? = readBytes(name)?.decodeToString()

    @Synchronized fun readBytes(name: String): ByteArray? = runCatching {
        val raw = file(name).readFully()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        c.doFinal(raw, 12, raw.size - 12)
    }.getOrNull()

    fun write(name: String, text: String) = writeBytes(name, text.toByteArray())

    @Synchronized fun writeBytes(name: String, bytes: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.iv + c.doFinal(bytes)
        val f = file(name)
        val out = f.startWrite()
        try { out.write(data); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
    }

    @Synchronized fun has(name: String) = File(dir, "$name.bin").exists()

    @Synchronized fun clear() { dir.listFiles()?.forEach { it.delete() } }

    @Synchronized fun delete(name: String) = file(name).delete()

    companion object {
        private fun keystoreKey(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey("cinecloud", null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder("cinecloud", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
                generateKey()
            }
        }
    }
}
