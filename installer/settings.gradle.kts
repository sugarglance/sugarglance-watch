// The desktop installer: its own Gradle build, separate from the watch app
// (different plugins). Run from the repo root:  ./gradlew -p installer run
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "sugarglance-installer"
