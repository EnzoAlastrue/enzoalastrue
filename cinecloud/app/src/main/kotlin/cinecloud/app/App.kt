package cinecloud.app

import android.app.Application
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

class App : Application() {
    /** Clé des aperçus, en mémoire et elle-même gardée chiffrée : Keystore est trop lent pour des centaines d'images. */
    private val previewKey by lazy {
        val main = Vault(filesDir)
        val saved = main.readBytes("apercus-cle") ?: ByteArray(32).also { SecureRandom().nextBytes(it); main.writeBytes("apercus-cle", it) }
        SecretKeySpec(saved, "AES")
    }

    val profiles by lazy {
        Profiles(filesDir, { Vault(it) }, BuildConfig.MEGA_GATEWAY) { dir, repo ->
            val old = if (dir == filesDir) Vault(cacheDir.resolve("previews")) else null
            Previews(this, Vault(dir.resolve("apercus").apply { mkdirs() }) { previewKey }, old, repo::read, repo::knowsDuration, repo::setDuration)
        }
    }
}
