package io.github.sugarglance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Test switches, for adb only: the manifest requires android.permission.DUMP
 * to send to it, which the adb shell has and apps can't get.
 *
 *   # lock now (as if the screen went off) and re-check what's showing
 *   adb shell am broadcast -n io.github.sugarglance/.TestReceiver --es cmd lock
 *   # for 60 s, treat this contact name as a stranger
 *   adb shell am broadcast -n io.github.sugarglance/.TestReceiver --es cmd stranger --es name "Grandma"
 */
class TestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getStringExtra("cmd")) {
            "lock" -> {
                Log.i(TAG, "test: lock now")
                LockState.lock()
                LockService.instance?.recheckNow(fresh = true)
            }
            "stranger" -> intent.getStringExtra("name")?.let {
                Log.i(TAG, "test: treating '$it' as a stranger for 60 s")
                LockState.treatAsStrangerForTest(it)
            }
        }
    }
}
