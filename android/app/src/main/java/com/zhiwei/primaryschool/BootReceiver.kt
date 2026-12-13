package com.zhiwei.primaryschool

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val a = intent.action ?: return
        if (a != Intent.ACTION_BOOT_COMPLETED && a != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Prefs.init(context)
        if (a == Intent.ACTION_BOOT_COMPLETED) Prefs.onBoot()
        KeepAliveService.start(context)
        if (!Prefs.isPlayActive()) {
            Kiosk.bringStudy(context)
        }
    }
}
