package cinecloud.app

import android.app.Application
import android.content.Context

class App : Application() {
    val repo by lazy { Repo(Vault(filesDir), BuildConfig.MEGA_GATEWAY) }
    val previews by lazy { Previews(this, Vault(cacheDir.resolve("previews").apply { mkdirs() }), repo::read) }
}

val Context.repo get() = (applicationContext as App).repo
