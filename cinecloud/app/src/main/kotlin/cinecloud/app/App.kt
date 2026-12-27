package cinecloud.app

import android.app.Application
import android.content.Context
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

class App : Application() {
    val repo by lazy { Repo(Vault(filesDir), BuildConfig.MEGA_GATEWAY) }
    val previews by lazy {
        // Clé en mémoire, elle-même gardée chiffrée : Keystore est trop lent pour des centaines d'images.
        val key by lazy {
            val main = Vault(filesDir)
            val saved = main.readBytes("apercus-cle") ?: ByteArray(32).also { SecureRandom().nextBytes(it); main.writeBytes("apercus-cle", it) }
            SecretKeySpec(saved, "AES")
        }
        Previews(this, Vault(filesDir.resolve("apercus").apply { mkdirs() }) { key }, Vault(cacheDir.resolve("previews")), repo::read, repo::knowsDuration, repo::setDuration)
    }
}

val Context.repo get() = (applicationContext as App).repo
