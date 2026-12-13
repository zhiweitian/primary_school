package com.zhiwei.primaryschool

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONArray

object Prefs {
    const val POINT_COST = 40.0
    const val PLAY_MS = 10 * 60 * 1000L
    const val DEFAULT_URL =
        "https://zhiweitian.github.io/primary_school/knowledge-tree/index.html"

    private const val NAME = "kiosk"
    private lateinit var p: SharedPreferences

    fun init(ctx: Context) {
        p = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }

    private fun sp(): SharedPreferences = p

    fun studyUrl(): String = sp().getString("url", DEFAULT_URL) ?: DEFAULT_URL
    fun setStudyUrl(url: String) {
        sp().edit().putString("url", url.trim()).apply()
    }

    fun balance(): Double = Double.fromBits(sp().getLong("bal", 0.0.toBits()))
    fun setBalance(v: Double) {
        val n = (v * 4).roundToInt() / 4.0
        sp().edit().putLong("bal", n.toBits()).apply()
    }

    fun isPlayFlag(): Boolean = sp().getBoolean("play", false)

    fun isPlayActive(): Boolean = isPlayFlag() && playRemainingMs() > 0

    fun playDeadlineRt(): Long = sp().getLong("deadlineRt", 0L)

    fun playRemainingMs(): Long {
        if (!isPlayFlag()) return 0L
        val dl = playDeadlineRt()
        if (dl > 0L) return (dl - SystemClock.elapsedRealtime()).coerceIn(0L, PLAY_MS)
        return sp().getLong("remain", 0L).coerceIn(0L, PLAY_MS)
    }

    fun startPlay(durationMs: Long = PLAY_MS, log: Boolean = true) {
        if (log) logPlayStart()
        val left = durationMs.coerceIn(1_000L, PLAY_MS)
        sp().edit()
            .putBoolean("play", true)
            .putLong("remain", left)
            .putLong("deadlineRt", SystemClock.elapsedRealtime() + left)
            .apply()
    }

    fun onBoot() {
        if (!isPlayFlag()) return
        val left = sp().getLong("remain", 0L).coerceIn(0L, PLAY_MS)
        if (left <= 0L) {
            endPlay()
            return
        }
        sp().edit()
            .putLong("remain", left)
            .putLong("deadlineRt", SystemClock.elapsedRealtime() + left)
            .apply()
    }

    fun pausePlayClock() {
        if (!sp().getBoolean("play", false)) return
        val left = playRemainingMs()
        val ed = sp().edit().putLong("remain", left).putLong("deadlineRt", 0L)
        if (left <= 0L) ed.putBoolean("play", false)
        ed.apply()
    }

    fun resumePlayClock() {
        if (!sp().getBoolean("play", false)) return
        val left = playRemainingMs()
        if (left <= 0L) {
            endPlay()
            return
        }
        sp().edit().putLong("deadlineRt", SystemClock.elapsedRealtime() + left).apply()
    }

    fun endPlay() {
        sp().edit()
            .putBoolean("play", false)
            .putLong("remain", 0L)
            .putLong("deadlineRt", 0L)
            .apply()
    }

    fun sawPerms(): Boolean = sp().getBoolean("sawPerms", false)
    fun setSawPerms() {
        sp().edit().putBoolean("sawPerms", true).apply()
    }

    fun holdKiosk(): Boolean = sp().getBoolean("holdKiosk", false)
    fun setHoldKiosk(v: Boolean) {
        sp().edit().putBoolean("holdKiosk", v).apply()
    }

    // Parent unlock: time-limited, measured on elapsedRealtime (resets on reboot -> locked again).
    const val PARENT_UNLOCK_MS = 15 * 60 * 1000L

    fun parentUnlockRemainingMs(): Long {
        val until = sp().getLong("parentUntil", 0L)
        if (until <= 0L) return 0L
        val left = until - SystemClock.elapsedRealtime()
        return if (left in 1..PARENT_UNLOCK_MS) left else 0L
    }

    fun isParentUnlocked(): Boolean = parentUnlockRemainingMs() > 0L

    /** A parent unlock was started but has run out (or the device rebooted). */
    fun parentUnlockExpired(): Boolean =
        sp().getLong("parentUntil", 0L) > 0L && parentUnlockRemainingMs() <= 0L

    fun setParentUnlock(ms: Long) {
        val until = if (ms <= 0L) 0L else SystemClock.elapsedRealtime() + ms.coerceAtMost(PARENT_UNLOCK_MS)
        sp().edit().putLong("parentUntil", until).apply()
    }

    // PIN brute-force lockout: 5 wrong tries -> wait 5 minutes.
    private const val PIN_MAX_FAILS = 5
    private const val PIN_LOCK_MS = 5 * 60 * 1000L

    fun pinLockedRemainingMs(): Long {
        val until = sp().getLong("pinLockUntil", 0L)
        val left = until - System.currentTimeMillis()
        return if (left in 1..PIN_LOCK_MS) left else 0L
    }

    fun notePinResult(ok: Boolean) {
        if (ok) {
            sp().edit().putInt("pinFails", 0).putLong("pinLockUntil", 0L).apply()
            return
        }
        val fails = sp().getInt("pinFails", 0) + 1
        val ed = sp().edit().putInt("pinFails", fails)
        if (fails >= PIN_MAX_FAILS) {
            ed.putInt("pinFails", 0).putLong("pinLockUntil", System.currentTimeMillis() + PIN_LOCK_MS)
        }
        ed.apply()
    }

    fun logPlayStart(at: Long = System.currentTimeMillis()) {
        val arr = try {
            JSONArray(sp().getString("playStarts", "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        if (arr.length() > 0) {
            val last = arr.optLong(arr.length() - 1)
            if (at >= last && at - last < 3000L) return
        }
        arr.put(at)
        while (arr.length() > 200) arr.remove(0)
        sp().edit().putString("playStarts", arr.toString()).commit()
    }

    fun playStartTimes(): List<Long> {
        val arr = try {
            JSONArray(playStartsJson())
        } catch (_: Exception) {
            JSONArray()
        }
        val out = ArrayList<Long>()
        for (i in 0 until arr.length()) {
            val t = arr.optLong(i)
            if (t <= 0L) continue
            if (out.isNotEmpty() && t - out.last() <= 3000L) continue
            out.add(t)
        }
        return out
    }

    fun playStartsJson(): String = sp().getString("playStarts", "[]") ?: "[]"

    fun lastBeat(): Long = sp().getLong("beat", 0L)
    fun touchBeat() {
        sp().edit().putLong("beat", System.currentTimeMillis()).apply()
    }

    fun sawOem(): Boolean = sp().getBoolean("sawOem", false)
    fun setSawOem() {
        sp().edit().putBoolean("sawOem", true).apply()
    }

    fun hasPin(): Boolean = !sp().getString("pin", "").isNullOrEmpty()

    fun setPin(pin: String) {
        sp().edit().putString("pin", sha(pin)).apply()
    }

    fun checkPin(pin: String): Boolean = sha(pin) == (sp().getString("pin", "") ?: "")

    private fun sha(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
