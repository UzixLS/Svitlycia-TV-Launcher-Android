plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.quiettv.launcher"

    // Optional, private developer key for upgrading a debug build across clean SDK caches.
    val localDebugKey = rootProject.file(".local/debug.keystore")
    if (localDebugKey.isFile) {
        signingConfigs.getByName("debug") { storeFile = localDebugKey }
    }

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "org.quiettv.launcher"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "0.1.10"
        buildConfigField("boolean", "SILENT_DEVICE_TEST", "false")
    }

    // Same local signing identity as debug upgrades, without the runtime debugger overhead.
    // Release signing is a separate decision for distributors.
    buildTypes.create("local") {
        initWith(buildTypes.getByName("release"))
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += "release"
    }

    // Never let an incoming intent alter playback volume or history in an ordinary build.
    if (providers.gradleProperty("quiettv.silentTest").orNull == "true") {
        buildTypes.getByName("debug") {
            buildConfigField("boolean", "SILENT_DEVICE_TEST", "true")
        }
    }

    bundle { language { enableSplit = false } }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.3")

    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
    implementation("com.hierynomus:smbj:0.15.0")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("net.lingala.zip4j:zip4j:2.12.0")
    implementation("com.google.code.gson:gson:2.15.0")

    testImplementation("junit:junit:4.13.2")
}
