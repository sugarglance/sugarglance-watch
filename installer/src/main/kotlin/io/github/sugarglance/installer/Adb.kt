package io.github.sugarglance.installer

import java.io.File
import java.util.concurrent.TimeUnit

data class AdbResult(val code: Int, val out: String) {
    val ok get() = code == 0
}

/** A wireless-debugging service the watch advertises on the network. */
data class MdnsService(val name: String, val type: String, val address: String) {
    /** "_adb-tls-pairing._tcp" while the Pair screen is open, "_adb-tls-connect._tcp" otherwise. */
    val isPairing get() = type.contains("pairing")
}

/**
 * Runs Google's adb. Every device command names its device ([serial]); the
 * installer never runs a command without one.
 */
class Adb(private val exe: String) {

    fun run(vararg args: String, timeoutSec: Long = 60): AdbResult {
        val p = ProcessBuilder(listOf(exe) + args).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            reader.join(1000)
            return AdbResult(-1, out.toString() + "\n(timed out after ${timeoutSec}s)")
        }
        reader.join(2000)
        return AdbResult(p.exitValue(), out.toString())
    }

    fun startServer() = run("start-server", timeoutSec = 30)

    fun mdnsServices(): List<MdnsService> = parseMdns(run("mdns", "services", timeoutSec = 15).out)

    /** Pairs with the watch's "Pair new device" address and 6-digit code. */
    fun pair(address: String, code: String): AdbResult = run("pair", address, code, timeoutSec = 30)

    fun connect(address: String): AdbResult = run("connect", address, timeoutSec = 20)

    fun disconnect(address: String) = run("disconnect", address, timeoutSec = 10)

    fun shell(serial: String, command: String, timeoutSec: Long = 60) =
        run("-s", serial, "shell", command, timeoutSec = timeoutSec)

    fun install(serial: String, apk: File) = run("-s", serial, "install", "-r", apk.absolutePath, timeoutSec = 300)

    companion object {
        /** `adb mdns services` lines: "<name>\t<type>\t<ip:port>". */
        fun parseMdns(out: String): List<MdnsService> = out.lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 3 || !parts[1].startsWith("_adb")) return@mapNotNull null
            val addr = parts.last()
            if (!ADDRESS.matches(addr)) return@mapNotNull null
            MdnsService(parts[0], parts[1], addr)
        }

        private val ADDRESS = Regex("^[0-9a-fA-F.:\\[\\]]+:\\d{1,5}$")

        fun connected(r: AdbResult) = r.out.contains("connected to") && !r.out.contains("cannot connect")
        fun paired(r: AdbResult) = r.out.contains("Successfully paired", ignoreCase = true)
        fun installed(r: AdbResult) = r.out.lines().any { it.trim() == "Success" }

        /**
         * The JSON a broadcast receiver set as its result. `am broadcast` prints
         * `Broadcast completed: result=0, data="{...}"`; the data isn't escaped,
         * so take everything between the first `data="` and the last quote.
         */
        fun broadcastData(out: String): String? {
            val start = out.indexOf("data=\"").takeIf { it >= 0 } ?: return null
            val end = out.lastIndexOf('"').takeIf { it > start + 6 } ?: return null
            return out.substring(start + 6, end)
        }

        /** `getprop ro.build.characteristics` on a Wear OS watch includes "watch". */
        fun isWatch(characteristics: String) = characteristics.split(',').any { it.trim() == "watch" }

        /**
         * [pkg]'s versionCode from `pm list packages --show-versioncode`
         * ("package:<name> versionCode:<n>" lines), matched exactly: the app's
         * name is a prefix of the face's. Null if it isn't installed.
         */
        fun versionCode(pmList: String, pkg: String): Int? = pmList.lines().firstNotNullOfOrNull { line ->
            val m = Regex("^package:(\\S+)\\s+versionCode:(\\d+)").find(line.trim()) ?: return@firstNotNullOfOrNull null
            m.groupValues[2].toIntOrNull()?.takeIf { m.groupValues[1] == pkg }
        }

        /**
         * The enabled-accessibility-services list with [service] added, keeping
         * every other service (TalkBack, ...). "null" from settings means empty.
         */
        fun withService(current: String, service: String): String {
            val list = current.trim().takeUnless { it.isEmpty() || it == "null" }
                ?.split(':')?.map(String::trim)?.filter(String::isNotEmpty) ?: emptyList()
            return (if (service in list) list else list + service).joinToString(":")
        }
    }
}

/**
 * Finds adb: one bundled next to the installer (packaged app), else the
 * Android SDK (ANDROID_HOME), else whatever's on PATH.
 */
fun findAdb(): String {
    val exeName = if (System.getProperty("os.name").lowercase().contains("win")) "adb.exe" else "adb"
    listOfNotNull(
        System.getProperty("compose.application.resources.dir")?.let { File(it, exeName) },
        System.getenv("ANDROID_HOME")?.let { File(it, "platform-tools/$exeName") },
        System.getenv("ANDROID_SDK_ROOT")?.let { File(it, "platform-tools/$exeName") },
    ).firstOrNull { it.isFile }?.let { return it.absolutePath }
    return exeName
}
