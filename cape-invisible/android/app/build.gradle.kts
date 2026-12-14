plugins {
    id("com.android.application")
}

// Les fichiers web de la cape (dossier parent) sont copiés dans les assets de l'APK.
val webDir = layout.buildDirectory.dir("generated/web")
val copyWebAssets by tasks.registering(Copy::class) {
    from(rootDir.parentFile) {
        include("index.html", "style.css", "app.js", "cloak.js", "icon.svg", "icon-192.png", "icon-512.png")
    }
    into(webDir)
}

android {
    namespace = "fr.enzo.capeinvisible"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.enzo.capeinvisible"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        // Clé incluse dans le dépôt : chaque nouvel APK peut s'installer
        // par-dessus le précédent. Elle ne sert pas pour le Play Store.
        create("cape") {
            storeFile = file("../cape.keystore")
            storePassword = "capeinvisible"
            keyAlias = "cape"
            keyPassword = "capeinvisible"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("cape")
        }
        debug {
            signingConfig = signingConfigs.getByName("cape")
        }
    }

    sourceSets["main"].assets.srcDir(webDir)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild") { dependsOn(copyWebAssets) }

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
