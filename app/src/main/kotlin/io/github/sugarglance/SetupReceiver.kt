package io.github.sugarglance

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The app process: loads the settings before anything else runs. */
class SugarGlanceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        App.context = this
        Settings.load(this)
    }
}

object App {
    lateinit var context: Context
}

/**
 * How the desktop installer talks to the watch. adb only: the manifest
 * requires android.permission.DUMP to send to it, which the adb shell has and
 * no app can get. Results come back as the broadcast's result data (JSON),
 * which `adb shell am broadcast` prints.
 *
 *   # save settings (JSON, base64 so the shell can't mangle it)
 *   am broadcast -n io.github.sugarglance/.SetupReceiver --es cmd set --es b64 <base64 JSON>
 *   # show what's set (passwords, token and PIN shown only as "(set)")
 *   am broadcast -n io.github.sugarglance/.SetupReceiver --es cmd get
 *   # fetch a reading now and report it (checks the login works)
 *   am broadcast -n io.github.sugarglance/.SetupReceiver --es cmd check
 *
 * Result: {"ok":true,...} or {"ok":false,"error":"<readable reason>"}.
 */
class SetupReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getStringExtra("cmd")) {
            "set" -> setResultData(set(context, intent.getStringExtra("b64")).toString())
            "get" -> setResultData(
                JSONObject().put("ok", true).put("setUp", Settings.current.isSetUp)
                    .put("settings", Settings.current.toMaskedJson()).toString(),
            )
            "check" -> {
                // A login can take several seconds: finish after onReceive returns.
                val pending = goAsync()
                scope.launch {
                    val r = BgFetcher.fetch("installer")
                    BgComplicationService.requestUpdateAll(context)
                    pending.resultData = JSONObject()
                        .put("ok", r.status == "ok")
                        .put("shows", r.big)
                        .put("status", r.status)
                        .put("detail", BgFetcher.describe(r.detail))
                        .toString()
                    pending.finish()
                }
            }
            else -> setResultData(error("cmd must be set, get or check").toString())
        }
    }

    private fun set(context: Context, b64: String?): JSONObject {
        if (b64.isNullOrEmpty()) return error("missing b64 (the settings JSON, base64)")
        val json = runCatching { String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
            ?: return error("b64 isn't valid base64")
        val incoming = runCatching { JSONObject(json) }.getOrNull() ?: return error("not valid JSON")
        // Secrets the installer didn't resend ("" or "(set)") keep their saved value,
        // so changing a contact doesn't mean retyping every password.
        val old = Settings.current
        for ((field, value) in listOf("password" to old.password, "token" to old.token, "pin" to old.pin)) {
            val sent = incoming.optString(field)
            if ((sent.isEmpty() || sent == "(set)") && value.isNotEmpty()) incoming.put(field, value)
        }
        incoming.optJSONObject("rules")?.let {
            if (Rules.parse(it.toString()) == null) return error("rules aren't a valid rule set")
        }
        val settings = try {
            WatchSettings.fromJson(incoming)
        } catch (e: IllegalArgumentException) {
            return error(e.message ?: "settings rejected")
        } catch (e: org.json.JSONException) {
            return error("settings JSON is missing a field: ${e.message}")
        }
        Settings.save(context, settings)
        // New login details: forget old sessions and any login hold-off.
        SecureSessionStore(context).clear()
        BgComplicationService.requestUpdateAll(context)
        return JSONObject().put("ok", true).put("setUp", settings.isSetUp)
    }

    private fun error(why: String): JSONObject {
        Log.w(TAG, "setup: rejected ($why)")
        return JSONObject().put("ok", false).put("error", why)
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
