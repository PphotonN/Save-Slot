plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.saveslot.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.saveslot.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 40
        versionName = "1.0.0-native"
    }

    androidResources {
        localeFilters += listOf("uk", "en")
    }

    signingConfigs {
        create("development") {
            storeFile = rootProject.file("../signing/save-slot-test.keystore")
            storePassword = "saveslot"
            keyAlias = "saveslot"
            keyPassword = "saveslot"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("development")
            // Phones plus the x86_64 emulator.
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // The on-device translator carries ~16 MB of native code per ABI; every phone this
            // build is for is 64-bit ARM, so shipping the other three would quadruple the APK.
            ndk { abiFilters += listOf("arm64-v8a") }
            // Development signing: the upstream project ships a test key, not a release key.
            signingConfig = signingConfigs.getByName("development")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Needed for BuildConfig.DEBUG, which gates the artwork trace so release builds pay
        // nothing for it (see core/log/ImageLog).
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            kotlin.srcDir("src/main/kotlin")
            assets.srcDir("src/main/assets")
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-opt-in=kotlin.time.ExperimentalTime")
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    // Trailer playback. Streams only: no CacheDataSource is configured, so video never hits disk.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.ui)
    // On-device description translation: the model downloads once, text never leaves the phone.
    implementation(libs.mlkit.translate)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    // Installs the Compose libraries' baseline profiles on a sideloaded APK, so scrolling and
    // navigation run ahead-of-time compiled code from the first launch instead of after hours of
    // JIT warm-up (Play would otherwise do this through cloud profiles).
    implementation(libs.androidx.profileinstaller)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.okhttp.mockwebserver)
}
