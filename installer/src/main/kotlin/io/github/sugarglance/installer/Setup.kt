package io.github.sugarglance.installer

import org.json.JSONObject
import java.io.File
import java.util.Base64

const val APP_PACKAGE = "io.github.sugarglance"
const val FACE_PACKAGE = "io.github.sugarglance.face"
private const val LOCK_SERVICE = "$APP_PACKAGE/$APP_PACKAGE.LockService"
private const val SETUP_RECEIVER = "$APP_PACKAGE/.SetupReceiver"

class SetupException(message: String) : Exception(message)

/** What's on a connected watch already. */
data class WatchState(
    val serial: String,
    val model: String,
    val appVersion: Int?,
    val faceVersion: Int?,
    /** The watch's current settings (secrets masked), if SugarGlance is set up. */
    val settings: JSONObject?,
) {
    val installed get() = appVersion != null
}

/**
 * The installer's steps. Blocking: run off the UI thread. [log] gets one
 * plain-language line per step.
 */
class Setup(private val adb: Adb, private val log: (String) -> Unit) {

    /**
     * Connects to the watch at [address] ("ip:port" from Wireless debugging),
     * pairing first if a pairing address and code are given. Then makes sure
     * it really is a watch: this installer must never touch a phone.
     */
    fun connect(address: String, pairAddress: String?, pairCode: String?): WatchState {
        adb.startServer()
        if (!pairAddress.isNullOrBlank() && !pairCode.isNullOrBlank()) {
            log("Pairing with the watch…")
            val r = adb.pair(pairAddress.trim(), pairCode.trim())
            if (!Adb.paired(r)) throw SetupException("Pairing didn't work. Check the pairing code and address on the watch's \"Pair new device\" screen, then try again.\n${r.out.trim()}")
        }
        log("Connecting to $address…")
        val r = adb.connect(address.trim())
        if (!Adb.connected(r)) throw SetupException("Couldn't connect to $address. Is Wireless debugging still on, and is the watch on the same Wi-Fi as this computer?\n${r.out.trim()}")
        val serial = address.trim()

        val kind = adb.shell(serial, "getprop ro.build.characteristics").out.trim()
        if (!Adb.isWatch(kind)) {
            adb.disconnect(serial)
            throw SetupException("That device isn't a Wear OS watch, so nothing was changed. SugarGlance only installs on the watch. Check the address on the watch's Wireless debugging screen.")
        }
        val model = adb.shell(serial, "getprop ro.product.model").out.trim()
        log("Connected to $model.")
        return state(serial, model)
    }

    fun state(serial: String, model: String): WatchState {
        val packages = adb.shell(serial, "pm list packages --show-versioncode $APP_PACKAGE").out
        val app = Adb.versionCode(packages, APP_PACKAGE)
        val face = Adb.versionCode(packages, FACE_PACKAGE)
        val settings = if (app == null) null else runCatching {
            val data = Adb.broadcastData(adb.shell(serial, "am broadcast -n $SETUP_RECEIVER --es cmd get").out)
            JSONObject(data).takeIf { it.optBoolean("setUp") }?.optJSONObject("settings")
        }.getOrNull()
        return WatchState(serial, model, app, face, settings)
    }

    /**
     * Installs or updates everything and applies [form]. App first, face
     * second, as separate steps: updating both at once can leave the face's
     * glucose slot empty.
     */
    fun install(w: WatchState, form: Form, apps: BundledApps, vibrateOnly: Boolean): CheckResult {
        val problems = form.problems()
        if (problems.isNotEmpty()) throw SetupException(problems.joinToString("\n"))

        installIfNewer(w.serial, "the SugarGlance app", apps.app, apps.appVersion, w.appVersion)
        installIfNewer(w.serial, "the SugarGlance watch face", apps.face, apps.faceVersion, w.faceVersion)

        log("Granting permissions (calls, call history, alarms)…")
        for (p in listOf("CALL_PHONE", "READ_CALL_LOG", "POST_NOTIFICATIONS")) {
            adb.shell(w.serial, "pm grant $APP_PACKAGE android.permission.$p")
        }

        log("Sending settings to the watch…")
        sendSettings(w.serial, form)

        log("Turning on the parental lock…")
        val current = adb.shell(w.serial, "settings get secure enabled_accessibility_services").out.trim()
        val list = Adb.withService(current, LOCK_SERVICE)
        adb.shell(w.serial, "settings put secure enabled_accessibility_services '$list'")
        adb.shell(w.serial, "settings put secure accessibility_enabled 1")
        val now = adb.shell(w.serial, "settings get secure enabled_accessibility_services").out
        if (!now.contains(LOCK_SERVICE)) throw SetupException("The watch didn't accept the parental lock setting.")
        if (!waitForLock(w.serial)) log("The lock is switched on but hasn't started yet; it will within a minute.")

        if (vibrateOnly) {
            log("Setting the watch to vibrate only…")
            for (stream in listOf(1, 2, 5)) adb.shell(w.serial, "cmd media_session volume --stream $stream --set 0")
        }
        return check(w.serial)
    }

    /** Sends [form] to the watch; throws with the watch's own reason if it refuses. */
    fun sendSettings(serial: String, form: Form) {
        val b64 = Base64.getEncoder().encodeToString(form.toSettingsJson().toString().toByteArray(Charsets.UTF_8))
        val out = adb.shell(serial, "am broadcast -n $SETUP_RECEIVER --es cmd set --es b64 $b64").out
        val reply = Adb.broadcastData(out)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: throw SetupException("The watch didn't answer the settings. Is the SugarGlance app installed?\n${out.trim()}")
        if (!reply.optBoolean("ok")) throw SetupException("The watch refused the settings: ${reply.optString("error")}")
    }

    /**
     * Asks the watch to fetch a reading now: proves the login and the network
     * work. "No connection" is tried a few times, as a watch's Wi-Fi can take
     * a moment to wake.
     */
    fun check(serial: String): CheckResult {
        log("Checking a glucose reading comes through…")
        var result = checkOnce(serial)
        repeat(3) {
            if (result.ok || result.detail != "No connection") return result
            Thread.sleep(5_000)
            result = checkOnce(serial)
        }
        return result
    }

    private fun checkOnce(serial: String): CheckResult {
        val out = adb.shell(serial, "am broadcast -n $SETUP_RECEIVER --es cmd check", timeoutSec = 45).out
        val reply = Adb.broadcastData(out)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return CheckResult(false, "--", "The watch didn't report back")
        return CheckResult(reply.optBoolean("ok"), reply.optString("shows"), reply.optString("detail"))
    }

    /** Waits up to [seconds] for the lock service to report it's running (its log line). */
    fun waitForLock(serial: String, seconds: Int = 20): Boolean {
        repeat(seconds) {
            if (adb.shell(serial, "logcat -d -s SugarGlance:I").out.contains("lock: service on")) return true
            Thread.sleep(1_000)
        }
        return false
    }

    private fun installIfNewer(serial: String, what: String, apk: File, bundled: Int, onWatch: Int?) {
        if (onWatch != null && onWatch >= bundled) {
            log("${what.replaceFirstChar(Char::uppercase)} is up to date.")
            return
        }
        log(if (onWatch == null) "Installing $what…" else "Updating $what…")
        val r = adb.install(serial, apk)
        if (!Adb.installed(r)) {
            if (r.out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) throw SetupException(
                "A different build of $what is already on this watch, so it can't be updated in place. " +
                    "On the watch, uninstall SugarGlance (and its watch face), then run this installer again.",
            )
            throw SetupException("Installing $what failed.\n${r.out.trim()}")
        }
    }
}

data class CheckResult(val ok: Boolean, val shows: String, val detail: String)

/** The watch APKs the installer carries, with their versions. */
data class BundledApps(val app: File, val appVersion: Int, val face: File, val faceVersion: Int) {
    companion object {
        /**
         * Packaged: next to the installer (resources dir). Developing: the
         * watch build's outputs in this repo. Versions come from versions.txt
         * next to them, or 1.
         */
        fun find(): BundledApps {
            val dirs = listOfNotNull(
                System.getProperty("compose.application.resources.dir")?.let(::File),
                File("../app/build/outputs/apk/debug"),
                File("app/build/outputs/apk/debug"),
            )
            fun locate(vararg names: String): File = dirs.flatMap { d -> names.map { File(d, it) } }
                .firstOrNull { it.isFile }
                ?: File("../watchface/build/outputs/apk/debug/${names.last()}").takeIf { it.isFile }
                ?: throw SetupException("The watch app files are missing from this installer (${names.first()}).")
            val app = locate("sugarglance-app.apk", "app-debug.apk")
            val face = locate("sugarglance-face.apk", "watchface-debug.apk")
            val versions = File(app.parentFile, "versions.txt").takeIf { it.isFile }?.readLines()
                ?.associate { it.substringBefore('=').trim() to (it.substringAfter('=').trim().toIntOrNull() ?: 1) }
                ?: emptyMap()
            return BundledApps(app, versions["app"] ?: 1, face, versions["face"] ?: 1)
        }
    }
}
