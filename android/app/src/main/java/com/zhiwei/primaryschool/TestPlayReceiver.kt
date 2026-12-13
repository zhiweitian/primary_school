package com.zhiwei.primaryschool

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * ADB-only test hook (protected by android.permission.DUMP, which only the shell holds):
 *   adb shell am broadcast -n com.zhiwei.primaryschool/.TestPlayReceiver --ei secs 30
 * Starts a short free-time session without spending points, to verify auto-return.
 */
class TestPlayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Prefs.init(context)
        val parentSecs = intent.getIntExtra("parentSecs", 0)
        if (parentSecs > 0) {
            // adb shell am broadcast -n com.zhiwei.primaryschool/.TestPlayReceiver --ei parentSecs 20
            Prefs.setParentUnlock(parentSecs.coerceIn(5, 900) * 1000L)
            Watch.log(context, "test parent unlock ${parentSecs}s")
            KeepAliveService.start(context)
            context.startActivity(
                Intent(context, LauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            return
        }
        val secs = intent.getIntExtra("secs", 30).coerceIn(5, 600)
        Prefs.startPlay(secs * 1000L, log = false)
        Watch.log(context, "test play ${secs}s")
        KeepAliveService.start(context)
        context.startActivity(
            Intent(context, LauncherActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("testPlay", true)
        )
    }
}
