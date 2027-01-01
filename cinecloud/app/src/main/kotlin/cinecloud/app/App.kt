package cinecloud.app

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Après une minute hors de l'appli, le code PIN est redemandé.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var left = Long.MAX_VALUE
            override fun onStop(owner: LifecycleOwner) { left = SystemClock.elapsedRealtime() }
            override fun onStart(owner: LifecycleOwner) { if (SystemClock.elapsedRealtime() - 60_000 > left) profiles.lock() }
        })
    }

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
