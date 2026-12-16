plugins {
    id("com.android.application")
}

// Release signing. The key never lives in the repo: set sugarglance.storeFile,
// .storePassword, .keyAlias, .keyPassword in ~/.gradle/gradle.properties, or
// SG_STOREFILE, SG_STOREPASSWORD, SG_KEYALIAS, SG_KEYPASSWORD in CI.
fun signingValue(name: String): String? =
    providers.gradleProperty("sugarglance.$name").orNull ?: System.getenv("SG_" + name.uppercase())

android {
    namespace = "io.github.sugarglance"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sugarglance"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    // Emulator tests only: -Pe2eRes=<dir> adds a debug-build resource folder
    // whose network config also trusts the throwaway test server certificate.
    providers.gradleProperty("e2eRes").orNull?.let { dir ->
        sourceSets.getByName("debug").res.srcDir(dir)
    }

    signingConfigs {
        signingValue("storeFile")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = signingValue("storePassword")
                keyAlias = signingValue("keyAlias")
                keyPassword = signingValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false // the lock reads other apps' screens; keep it simple and readable
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.3.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Logic tests on the PC (parsers, interpreter, settings checks). org.json
    // is part of Android but stubbed out in local tests, so bring the real one.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
