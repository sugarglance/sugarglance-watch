// Watch Face Format face: resources only, no code. It draws the BG
// complication from :app full-screen, plus the time.
plugins {
    id("com.android.application")
}

// Release signing. The key never lives in the repo: set sugarglance.storeFile,
// .storePassword, .keyAlias, .keyPassword in ~/.gradle/gradle.properties, or
// SG_STOREFILE, SG_STOREPASSWORD, SG_KEYALIAS, SG_KEYPASSWORD in CI.
fun signingValue(name: String): String? =
    providers.gradleProperty("sugarglance.$name").orNull ?: System.getenv("SG_" + name.uppercase())

android {
    namespace = "io.github.sugarglance.face"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sugarglance.face"
        minSdk = 33 // Watch Face Format needs Wear OS 4+ (Pixel Watch 2 is fine)
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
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

    // Lint runs on Kotlin, which this module strips out (below); there's no code to check anyway.
    lint { checkReleaseBuilds = false }

    buildTypes {
        release {
            isMinifyEnabled = false // the lock reads other apps' screens; keep it simple and readable
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

// AGP's built-in Kotlin adds the stdlib to every module. A Watch Face Format
// package must carry no code, so keep it out of this one.
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin")
}
