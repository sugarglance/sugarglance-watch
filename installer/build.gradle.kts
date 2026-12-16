import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

// Builds with whatever JDK runs Gradle (the toolchain's), targeting Java 17.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.json:json:20250517")
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "io.github.sugarglance.installer.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg)
            packageName = "SugarGlance Installer"
            packageVersion = "1.0.0"
            description = "Sets up SugarGlance on a Wear OS watch"
            vendor = "SugarGlance"
            windows {
                iconFile.set(project.file("icons/icon.ico"))
                menuGroup = "SugarGlance"
                perUserInstall = true // no admin rights needed
                shortcut = true // desktop shortcut
                menu = true // Start menu entry
                // Fixed so new versions upgrade this one in place instead of installing beside it.
                upgradeUuid = "6f0c9a2e-5b1d-4c8e-9a47-3d2b7e8f1c05"
            }
            macOS {
                iconFile.set(project.file("icons/icon.icns"))
                bundleID = "io.github.sugarglance.installer"
            }
            linux { iconFile.set(project.file("icons/icon.png")) }
            // The release watch APKs, versions.txt and this OS's adb (see bundleWatch).
            appResourcesRootDir.set(layout.buildDirectory.dir("bundled"))
        }
    }
}

// Renders the setup screens to docs/screenshots/installer (sample data).
tasks.register<JavaExec>("screenshots") {
    group = "documentation"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.sugarglance.installer.ScreenshotsKt")
    args(rootDir.resolve("../docs/screenshots/installer").absolutePath)
}

// Emulator end-to-end run (see e2e/README.md): the installer's real steps
// against a watch emulator and the fake Nightscout server.
tasks.register<JavaExec>("e2e") {
    group = "verification"
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("io.github.sugarglance.installer.E2eKt")
    args(
        providers.gradleProperty("serial").getOrElse("emulator-5554"),
        providers.gradleProperty("url").getOrElse("https://10.0.2.2:8443"),
    )
}

// Puts what the packaged installer carries into build/bundled: the release
// watch APKs and versions.txt (common/), and adb for the OS building it
// (windows/, macos/ or linux/). Build the APKs first: ./gradlew assembleRelease
val bundleWatch = tasks.register("bundleWatch") {
    group = "distribution"
    val root = layout.buildDirectory.dir("bundled").get().asFile
    val repo = rootDir.resolve("..")
    outputs.dir(root)
    outputs.upToDateWhen { false }
    doLast {
        root.deleteRecursively()
        val common = root.resolve("common").apply { mkdirs() }
        fun versionCode(module: String) = Regex("""versionCode\s*=\s*(\d+)""")
            .find(repo.resolve("$module/build.gradle.kts").readText())?.groupValues?.get(1) ?: "1"
        val app = repo.resolve("app/build/outputs/apk/release/app-release.apk")
        val face = repo.resolve("watchface/build/outputs/apk/release/watchface-release.apk")
        if (app.isFile && face.isFile) {
            app.copyTo(common.resolve("sugarglance-app.apk"))
            face.copyTo(common.resolve("sugarglance-face.apk"))
            common.resolve("versions.txt").writeText("app=${versionCode("app")}\nface=${versionCode("watchface")}\n")
        }
        val os = System.getProperty("os.name").lowercase()
        val osDir = root.resolve(if ("win" in os) "windows" else if ("mac" in os) "macos" else "linux").apply { mkdirs() }
        val sdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        val tools = sdk?.let { File(it, "platform-tools") }
        listOf("adb", "adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll", "NOTICE.txt")
            .mapNotNull { n -> tools?.resolve(n)?.takeIf { it.isFile } }
            .forEach { f -> f.copyTo(osDir.resolve(f.name)).setExecutable(true) }
    }
}

// Packaging refuses to build an installer that would be missing anything.
val checkBundle = tasks.register("checkBundle") {
    group = "distribution"
    dependsOn(bundleWatch)
    doLast {
        val root = layout.buildDirectory.dir("bundled").get().asFile
        val missing = listOf("common/sugarglance-app.apk", "common/sugarglance-face.apk", "common/versions.txt")
            .filterNot { root.resolve(it).isFile } +
            listOf("adb").filter { root.walk().none { f -> f.name == "adb" || f.name == "adb.exe" } }
        if (missing.isNotEmpty()) throw GradleException(
            "The installer bundle is missing ${missing.joinToString()}. Run ./gradlew assembleRelease (with the " +
                "release key set up) and set ANDROID_HOME, then package again.",
        )
    }
}
tasks.matching { it.name.startsWith("prepareAppResources") }.configureEach { dependsOn(bundleWatch) }
tasks.matching { it.name.startsWith("package") || it.name.startsWith("createDistributable") }
    .configureEach { dependsOn(checkBundle) }

// Windows: our main.wxs (jpackage's, plus opening the app when setup finishes).
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>()
    .matching { it.name.endsWith("Msi") }
    .configureEach {
        inputs.dir("wix")
        freeArgs.addAll("--resource-dir", file("wix").absolutePath)
    }
