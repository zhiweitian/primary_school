package com.zhiwei.primaryschool

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager

object Kiosk {
    private val OWNER_RESTRICTIONS = arrayOf(
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_ADD_USER
    )

    /** System Settings: suspended unless a parent has unlocked with the PIN. */
    private const val SETTINGS_APP = "com.android.settings"

    fun admin(ctx: Context) = ComponentName(ctx, KioskAdminReceiver::class.java)

    fun dpm(ctx: Context) =
        ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isOwner(ctx: Context) = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

    fun setupOwner(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        dpm.setUninstallBlocked(admin, ctx.packageName, true)
        try {
            dpm.clearPackagePersistentPreferredActivities(admin, ctx.packageName)
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            } catch (_: Exception) {
            }
        }
        try {
            dpm.setKeyguardDisabled(admin, true)
        } catch (_: Exception) {
        }
        for (r in OWNER_RESTRICTIONS) {
            try {
                dpm.addUserRestriction(admin, r)
            } catch (_: Exception) {
            }
        }
        grantPerms(ctx)
        applyRestrictions(ctx, Prefs.isPlayActive())
    }

    fun grantPerms(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        val perms = arrayOf(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SCHEDULE_EXACT_ALARM,
            Manifest.permission.PACKAGE_USAGE_STATS
        )
        for (perm in perms) {
            try {
                dpm.setPermissionGrantState(
                    admin,
                    ctx.packageName,
                    perm,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                )
            } catch (_: Exception) {
            }
        }
    }

    fun homePackages(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val listed = pm.queryIntentActivities(home, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
        val resolved = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        return (listed + listOfNotNull(resolved))
            .filter { it != ctx.packageName && it !in SETTINGS_PKGS }
            .toSet()
    }

    fun otherLaunchers(ctx: Context): Array<String> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .filter { it != ctx.packageName }
            .distinct()
            .toTypedArray()
    }

    fun playablePackages(ctx: Context): Array<String> {
        val homes = homePackages(ctx)
        return otherLaunchers(ctx)
            .filter { it !in homes && it !in SETTINGS_PKGS }
            .toTypedArray()
    }

    fun applyRestrictions(ctx: Context, play: Boolean) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        val games = playablePackages(ctx)
        val parent = Prefs.isParentUnlocked()
        for (pkg in SETTINGS_PKGS) {
            try {
                dpm.setApplicationHidden(admin, pkg, false)
            } catch (_: Exception) {
            }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            } catch (_: Exception) {
            }
        }
        try {
            dpm.setStatusBarDisabled(admin, !(play || parent))
        } catch (_: Exception) {
        }
        try {
            dpm.setPackagesSuspended(admin, games, !(play || parent))
        } catch (_: Exception) {
        }
        // Children never get system Settings, even during free time.
        try {
            dpm.setPackagesSuspended(admin, arrayOf(SETTINGS_APP), !parent)
        } catch (_: Exception) {
        }
        try {
            dpm.setLockTaskPackages(admin, arrayOf(ctx.packageName))
        } catch (_: Exception) {
        }
    }

    internal val SETTINGS_PKGS = setOf(
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller"
    )

    fun allowSettings(activity: Activity) {
        for (pkg in SETTINGS_PKGS) allowExtra(activity, pkg)
    }

    fun allowExtra(activity: Activity, pkg: String) {
        if (!isOwner(activity)) {
            try {
                activity.stopLockTask()
            } catch (_: Exception) {
            }
            return
        }
        val dpm = dpm(activity)
        val admin = admin(activity)
        try {
            dpm.setApplicationHidden(admin, pkg, false)
        } catch (_: Exception) {
        }
        val cur = try {
            dpm.getLockTaskPackages(admin)
        } catch (_: Exception) {
            arrayOf(activity.packageName)
        }
        try {
            dpm.setLockTaskPackages(admin, (cur.toList() + pkg).distinct().toTypedArray())
        } catch (_: Exception) {
        }
        try {
            dpm.setPackagesSuspended(admin, arrayOf(pkg), false)
        } catch (_: Exception) {
        }
    }

    /** Parent entered the PIN: unlock everything for a limited time, then relock automatically. */
    fun parentUnlock(activity: Activity, ms: Long = Prefs.PARENT_UNLOCK_MS) {
        Prefs.setParentUnlock(ms)
        applyRestrictions(activity, Prefs.isPlayActive())
        try {
            activity.stopLockTask()
        } catch (_: Exception) {
        }
        KeepAliveService.start(activity)
    }

    /** End a parent unlock now (or when it times out). */
    fun parentRelock(ctx: Context) {
        Prefs.setParentUnlock(0L)
        if (Prefs.isPlayActive()) applyRestrictions(ctx, true) else bringStudy(ctx)
    }

    @Suppress("DEPRECATION")
    fun clearOwner(activity: Activity) {
        if (!isOwner(activity)) return
        val dpm = dpm(activity)
        val admin = admin(activity)
        Prefs.setParentUnlock(0L)
        try {
            activity.stopLockTask()
        } catch (_: Exception) {
        }
        for (r in OWNER_RESTRICTIONS) {
            try {
                dpm.clearUserRestriction(admin, r)
            } catch (_: Exception) {
            }
        }
        try {
            dpm.setPackagesSuspended(admin, arrayOf(SETTINGS_APP), false)
        } catch (_: Exception) {
        }
        try {
            dpm.setStatusBarDisabled(admin, false)
        } catch (_: Exception) {
        }
        try {
            dpm.setKeyguardDisabled(admin, false)
        } catch (_: Exception) {
        }
        try {
            dpm.setUninstallBlocked(admin, activity.packageName, false)
        } catch (_: Exception) {
        }
        try {
            dpm.setLockTaskPackages(admin, emptyArray())
        } catch (_: Exception) {
        }
        try {
            dpm.setPackagesSuspended(admin, otherLaunchers(activity), false)
        } catch (_: Exception) {
        }
        for (pkg in homePackages(activity) + SETTINGS_PKGS) {
            try {
                dpm.setApplicationHidden(admin, pkg, false)
            } catch (_: Exception) {
            }
        }
        try {
            dpm.clearPackagePersistentPreferredActivities(admin, activity.packageName)
        } catch (_: Exception) {
        }
        try {
            dpm.clearDeviceOwnerApp(activity.packageName)
        } catch (_: Exception) {
        }
        goSystemHome(activity)
    }

    fun goSystemHome(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    fun bringStudy(ctx: Context) {
        applyRestrictions(ctx, false)
        val launch = Intent(ctx, LauncherActivity::class.java)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            .putExtra("expired", true)
        try {
            if (Build.VERSION.SDK_INT >= 28 && isOwner(ctx)) {
                val opts = ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle()
                ctx.startActivity(launch, opts)
            } else {
                ctx.startActivity(launch)
            }
        } catch (_: Exception) {
            try {
                ctx.startActivity(launch)
            } catch (_: Exception) {
            }
        }
    }

    fun setPlayMode(activity: Activity, play: Boolean) {
        val owner = isOwner(activity)
        // Non-owner fallback: permission setup flow may leave the app.
        if (!owner && Prefs.holdKiosk()) {
            try {
                activity.stopLockTask()
            } catch (_: Exception) {
            }
            allowSettings(activity)
            return
        }
        if (owner && Prefs.isParentUnlocked()) {
            applyRestrictions(activity, play)
            try {
                activity.stopLockTask()
            } catch (_: Exception) {
            }
            return
        }
        if (play) {
            applyRestrictions(activity, true)
            try {
                activity.stopLockTask()
            } catch (_: Exception) {
            }
            return
        }
        setupOwner(activity)
        try {
            if (owner) activity.startLockTask()
            else activity.stopLockTask()
        } catch (_: Exception) {
        }
    }
}
