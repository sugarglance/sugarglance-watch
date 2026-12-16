package io.github.sugarglance.installer

import kotlin.system.exitProcess

/**
 * End-to-end run against an emulator (see e2e/ and .github/workflows/e2e.yml).
 * Drives the installer's real [Setup] steps, then checks the watch's
 * behaviour over adb. The fake Nightscout server in e2e/ must be running.
 *
 *   ./gradlew -p installer e2e -Pserial=emulator-5554 -Purl=https://10.0.2.2:8443
 */
private const val GOOD_TOKEN = "e2e-0123456789abcdef"
private const val BAD_TOKEN = "e2e-ffffffffffffffff"

private val people = listOf(
    PersonRow("Mom", "555-201-0101", "Mom"),
    PersonRow("Dad", "555-201-0102", "Dad"),
    PersonRow("Grandma", "555-201-0103", "Grandma, Gran"),
    PersonRow("Grandpa", "555-201-0104", "Grandpa"),
)

private var failures = 0

private fun expect(what: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS  " else "FAIL  ") + what + if (detail.isNotEmpty()) "  ($detail)" else "")
    if (!ok) failures++
}

fun main(args: Array<String>) {
    val serial = args.getOrNull(0) ?: "emulator-5554"
    val url = args.getOrNull(1) ?: "https://10.0.2.2:8443"
    val adb = Adb(findAdb())
    val setup = Setup(adb) { println("      · $it") }
    fun sh(cmd: String) = adb.shell(serial, cmd).out

    // 1. It's a watch (the installer refuses anything else).
    val kind = sh("getprop ro.build.characteristics").trim()
    expect("device reports itself as a watch", Adb.isWatch(kind), kind)
    val model = sh("getprop ro.product.model").trim()
    println("      emulator: $model, Android ${sh("getprop ro.build.version.release").trim()} (API ${sh("getprop ro.build.version.sdk").trim()})")

    // 2. Fresh install with the installer's steps.
    val fresh = setup.state(serial, model)
    expect("fresh watch has no SugarGlance", !fresh.installed)
    val form = Form(
        source = Source.NIGHTSCOUT, url = url, token = GOOD_TOKEN,
        people = people, pin = "2468", pinAgain = "2468",
    )
    expect("installer form has no problems", form.problems().isEmpty(), form.problems().joinToString())
    val first = runCatching { setup.install(fresh, form, BundledApps.find(), vibrateOnly = true) }
        .onFailure { expect("install", false, it.message ?: "$it") }.getOrNull()
    if (first != null) {
        expect("first check gets a reading", first.ok, first.detail)
        expect("watch shows the server's 112", first.shows.startsWith("112"), first.shows)
    }

    // 3. Re-running the installer: it finds the settings and can change them.
    val again = setup.state(serial, model)
    expect("installed app is detected", again.installed && again.faceVersion != null)
    val saved = again.settings
    expect("existing settings are read back", saved != null)
    if (saved != null) {
        expect("secrets come back masked", saved.optString("token") == KEEP && saved.optString("pin") == KEEP, saved.toString())
        val reconf = Form.fromWatch(saved)
        expect("reconfigure form prefills people", reconf.people.count { !it.isBlank } == 4)
        expect("reconfigure form needs no secrets", reconf.problems().isEmpty(), reconf.problems().joinToString())
        val changed = reconf.copy(people = reconf.people.take(2) + List(2) { PersonRow() })
        runCatching { setup.sendSettings(serial, changed) }.onFailure { expect("reconfigure", false, it.message ?: "") }
        val after = setup.check(serial)
        expect("kept token still works after reconfigure", after.ok, after.detail)
        val people2 = setup.state(serial, model).settings?.optJSONArray("people")?.length()
        expect("reconfigure changed the people", people2 == 2, "$people2")
    }

    // 4. A wrong token is reported plainly; fixing it recovers at once (no hold-off).
    runCatching { setup.sendSettings(serial, form.copy(token = BAD_TOKEN, existing = true)) }
    val bad = setup.check(serial)
    expect("wrong token is reported as a login failure", !bad.ok && bad.shows == "--" && bad.detail == "Login failed", "${bad.shows}: ${bad.detail}")
    runCatching { setup.sendSettings(serial, form) }.onFailure { expect("restore settings", false, it.message ?: "") }
    val fixed = setup.check(serial)
    expect("fixing the token recovers immediately", fixed.ok, "${fixed.shows}: ${fixed.detail}")

    // 5. The lock: settings is closed straight away while locked.
    val services = sh("settings get secure enabled_accessibility_services")
    expect("parental lock is enabled", services.contains("io.github.sugarglance/io.github.sugarglance.LockService"), services.trim())
    expect("lock service is running", setup.waitForLock(serial, seconds = 60))
    sh("am broadcast -n io.github.sugarglance/.TestReceiver --es cmd lock")
    sh("am start -a android.settings.SETTINGS")
    Thread.sleep(5000)
    val top = sh("dumpsys activity activities").lines().firstOrNull { "ResumedActivity" in it }.orEmpty().trim()
    expect("lock closes Settings", !top.contains("settings", ignoreCase = true), top)

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    exitProcess(if (failures == 0) 0 else 1)
}
