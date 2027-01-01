import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    kotlin("plugin.compose")
}

android {
    namespace = "cinecloud.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "fr.cinecloud"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "1.7"
        buildConfigField("String", "MEGA_GATEWAY", "\"https://g.api.mega.co.nz/\"")
    }
    buildTypes {
        debug {
            // Pour essayer l'appli avec un faux serveur : -PmegaGateway=http://10.0.2.2:8080/
            (findProperty("megaGateway") as String?)?.let { buildConfigField("String", "MEGA_GATEWAY", "\"$it\"") }
        }
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    splits.abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-process:2.9.4")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Reels : enchaînement rapide de vidéos courtes. VLC reste le lecteur principal, il lit plus de formats.
    implementation("androidx.media3:media3-exoplayer:1.10.2")
    implementation("org.videolan.android:libvlc-all:3.7.8")
    // IA du code PIN : fait tourner assets/nsfw.tflite.
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
