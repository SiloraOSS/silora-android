plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.siloserver.silo.updates"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 24
    }
    buildFeatures {
        aidl = true
    }
    providers.environmentVariable("SILORA_RELEASE_HIGHLIGHTS_DIR").orNull?.let {
        sourceSets.named("release") { assets.srcDir(it) }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.session)
    implementation(libs.okhttp.core)
    constraints {
        // Match the app's AndroidX versions when building this library on its own.
        implementation("com.squareup.okio:okio:3.18.2")
        implementation("androidx.core:core:1.19.0")
        implementation("androidx.annotation:annotation-experimental:1.5.1")
        implementation("androidx.lifecycle:lifecycle-service:${libs.versions.lifecycle.get()}")
        implementation("androidx.lifecycle:lifecycle-livedata:${libs.versions.lifecycle.get()}")
        implementation("androidx.room:room-runtime:${libs.versions.room.get()}")
        implementation(libs.androidx.profileinstaller)
    }
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation(libs.junit4)
    testImplementation(libs.okhttp.mockwebserver)
}
