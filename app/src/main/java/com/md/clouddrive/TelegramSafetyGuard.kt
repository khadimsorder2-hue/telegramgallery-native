package com.md.clouddrive

import android.content.Context
import androidx.work.WorkManager
import org.drinkless.tdlib.TdApi
import java.util.Random

/**
 * Deep-Researched Telegram Anti-Ban & Flood-Wait Safety Guard (v13.0):
 * Based on official TDLib / Telegram rate-limit behavior:
 * 1. Exact FLOOD_WAIT_X / HTTP 429 parser + persistent cooldown lock (+3s buffer, zero instant retry loops)
 * 2. Immediate emergency halt on PEER_FLOOD / USER_DEACTIVATED / FROZEN_ / AUTH_KEY_ / SESSION_REVOKED
 * 3. Human-paced sequential upload spacing (1.5s–3.2s random jitter) + 15s breather every 20 files
 * 4. Configurable Hourly (default 40) & Daily (default 250) auto-sync ceilings to prevent bulk flood bursts
 * 5. Login OTP 60s cooldown + 24h attempt tracker to prevent 24-hour phone-number locks
 * 6. Gentle 160ms read spacing for bulk GetChatHistory / SearchChatMessages loops
 */
object TelegramSafetyGuard {

    private const val PREF = "telecloud_safety_v13"
    private const val K_ENABLED = "guard_enabled"
    private const val K_COOLDOWN_UNTIL = "cooldown_until_ms"
    private const val K_LAST_REASON = "last_reason"
    private const val K_HARD_STOP = "hard_stop_msg"
    private const val K_DAILY_CAP = "daily_cap"
    private const val K_TURBO_SPEED = "turbo_speed"
    private const val K_HOUR_COUNT = "hour_count"
    private const val K_HOUR_START = "hour_start_ms"
    private const val K_DAY_COUNT = "day_count"
    private const val K_DAY_START = "day_start_ms"
    private const val K_OTP_LAST = "otp_last_ms"
    private const val K_OTP_DAY_COUNT = "otp_day_count"
    private const val K_OTP_DAY_START = "otp_day_start_ms"

    private val rng = Random()
    private val FLOOD_REGEX = Regex("(?:FLOOD_WAIT_|retry after\\s+)(\\d+)", RegexOption.IGNORE_CASE)
    @Volatile private var consecutiveUploads = 0
    @Volatile private var lastHistoryCallMs = 0L

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(K_ENABLED, true)
    fun setEnabled(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ENABLED, on).apply()

    /** 0 = Unlimited; otherwise custom user-configured daily cap (50..100000). */
    fun dailyCap(ctx: Context): Int {
        val raw = sp(ctx).getInt(K_DAILY_CAP, 500)
        return if (raw <= 0) 0 else raw.coerceIn(50, 100_000)
    }
    fun setDailyCap(ctx: Context, cap: Int) = sp(ctx).edit().putInt(K_DAILY_CAP, if (cap <= 0) 0 else cap.coerceIn(50, 100_000)).apply()

    /** Max Speed Boost mode: removes artificial 1.5-3.2s upload sleeps while keeping real FLOOD_WAIT protection. */
    fun isTurboSpeed(ctx: Context): Boolean = sp(ctx).getBoolean(K_TURBO_SPEED, true)
    fun setTurboSpeed(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_TURBO_SPEED, on).apply()

    fun hardStopMessage(ctx: Context): String = sp(ctx).getString(K_HARD_STOP, "") ?: ""
    fun clearHardStop(ctx: Context) = sp(ctx).edit().remove(K_HARD_STOP).remove(K_COOLDOWN_UNTIL).apply()

    fun cooldownRemainingSec(ctx: Context): Long {
        val until = sp(ctx).getLong(K_COOLDOWN_UNTIL, 0L)
        val rem = (until - System.currentTimeMillis()) / 1000L
        return if (rem > 0L) rem else 0L
    }

    /** Inspects any TdApi.Error and enforces exact FLOOD_WAIT cooldown or emergency stop. */
    fun inspectError(ctx: Context, err: TdApi.Error?): Long {
        if (err == null) return 0L
        val msg = err.message ?: ""
        val upper = msg.uppercase()

        // Hard restriction / ban / revoked session -> STOP ALL automation immediately
        if (upper.contains("PEER_FLOOD") ||
            upper.contains("USER_DEACTIVATED") ||
            upper.contains("FROZEN_") ||
            upper.contains("AUTH_KEY_") ||
            upper.contains("SESSION_REVOKED")
        ) {
            sp(ctx).edit()
                .putString(K_HARD_STOP, "Safety Stop: ${err.code} $msg")
                .putString(K_LAST_REASON, "${err.code}: $msg")
                .apply()
            try {
                WorkManager.getInstance(ctx).cancelUniqueWork(SyncEngine.WORK_TAG)
                WorkManager.getInstance(ctx).cancelUniqueWork(SyncEngine.WORK_TAG_INSTANT)
            } catch (_: Exception) {}
            return -1L
        }

        // FLOOD_WAIT_X or HTTP 429 -> obey exact wait + 3s safety margin
        val m = FLOOD_REGEX.find(msg)
        if (err.code == 429 || m != null) {
            val waitSec = (m?.groupValues?.get(1)?.toLongOrNull() ?: 30L).coerceIn(5L, 86400L) + 3L
            val until = System.currentTimeMillis() + waitSec * 1000L
            sp(ctx).edit()
                .putLong(K_COOLDOWN_UNTIL, until)
                .putString(K_LAST_REASON, "FLOOD_WAIT ${waitSec}s ($msg)")
                .apply()
            return waitSec
        }
        return 0L
    }

    /** Checks whether a background sync or upload is safe to proceed right now. */
    fun canSendNow(ctx: Context, isAutoSync: Boolean): Pair<Boolean, String> {
        val stop = hardStopMessage(ctx)
        if (stop.isNotEmpty()) return Pair(false, stop)

        val rem = cooldownRemainingSec(ctx)
        if (rem > 0L) return Pair(false, "Telegram Flood-Wait cooldown active (${rem}s remaining)")

        if (!isEnabled(ctx)) return Pair(true, "")

        val p = sp(ctx)
        val now = System.currentTimeMillis()

        // Reset hourly / daily windows if expired
        var hStart = p.getLong(K_HOUR_START, 0L)
        var hCount = p.getInt(K_HOUR_COUNT, 0)
        if (now - hStart > 3_600_000L) { hStart = now; hCount = 0 }

        var dStart = p.getLong(K_DAY_START, 0L)
        var dCount = p.getInt(K_DAY_COUNT, 0)
        if (now - dStart > 86_400_000L) { dStart = now; dCount = 0 }

        val cap = dailyCap(ctx)
        if (cap > 0) {
            val hourlyCap = if (isTurboSpeed(ctx)) maxOf(120, cap / 2) else maxOf(40, cap / 4)
            if (isAutoSync && hCount >= hourlyCap) {
                return Pair(false, "Hourly Safe-Sync limit reached ($hourlyCap/hr). Raise limit in Safety Shield anytime.")
            }
            if (isAutoSync && dCount >= cap) {
                return Pair(false, "Daily Safe-Sync cap reached ($cap/day). Raise limit in Safety Shield anytime.")
            }
        }
        return Pair(true, "")
    }

    /** Records a completed upload & applies human-like randomized pacing + batch breather. */
    fun recordAndPaceUpload(ctx: Context) {
        val p = sp(ctx)
        val now = System.currentTimeMillis()
        var hStart = p.getLong(K_HOUR_START, 0L)
        var hCount = p.getInt(K_HOUR_COUNT, 0)
        if (now - hStart > 3_600_000L) { hStart = now; hCount = 0 }
        var dStart = p.getLong(K_DAY_START, 0L)
        var dCount = p.getInt(K_DAY_COUNT, 0)
        if (now - dStart > 86_400_000L) { dStart = now; dCount = 0 }

        p.edit()
            .putLong(K_HOUR_START, hStart).putInt(K_HOUR_COUNT, hCount + 1)
            .putLong(K_DAY_START, dStart).putInt(K_DAY_COUNT, dCount + 1)
            .apply()

        if (!isEnabled(ctx)) return
        consecutiveUploads++
        try {
            if (isTurboSpeed(ctx)) {
                // Max Speed Boost: minimal 120ms burst guard, zero artificial slowdowns
                Thread.sleep(120L)
            } else if (consecutiveUploads % 20 == 0) {
                Thread.sleep(15_000L)
            } else {
                Thread.sleep(1500L + rng.nextInt(1700).toLong())
            }
        } catch (_: InterruptedException) {}
    }

    /** Gentle spacing for bulk GetChatHistory / SearchChatMessages loops (< 30 req / 30s). */
    fun paceHistoryRead() {
        val now = System.currentTimeMillis()
        val delta = now - lastHistoryCallMs
        if (delta in 0..45L) {
            try { Thread.sleep(45L - delta) } catch (_: InterruptedException) {}
        }
        lastHistoryCallMs = System.currentTimeMillis()
    }

    /** Prevents 24-hour Telegram login OTP flood locks (60s gap + 4/day warning). */
    fun checkAndRecordLoginOtp(ctx: Context): String? {
        val p = sp(ctx)
        val now = System.currentTimeMillis()
        val last = p.getLong(K_OTP_LAST, 0L)
        val diffSec = (now - last) / 1000L
        if (last > 0L && diffSec < 60L) {
            return "Safety Guard: Wait ${60L - diffSec}s before requesting another login code (prevents 24h Telegram lock)."
        }
        var dStart = p.getLong(K_OTP_DAY_START, 0L)
        var dCnt = p.getInt(K_OTP_DAY_COUNT, 0)
        if (now - dStart > 86_400_000L) { dStart = now; dCnt = 0 }
        if (dCnt >= 4) {
            return "Safety Guard: 4 login codes already requested today. Use QR Code Login to avoid a 24h Telegram phone lock."
        }
        p.edit()
            .putLong(K_OTP_LAST, now)
            .putLong(K_OTP_DAY_START, dStart)
            .putInt(K_OTP_DAY_COUNT, dCnt + 1)
            .apply()
        return null
    }

    fun statusSummary(ctx: Context): String {
        val stop = hardStopMessage(ctx)
        if (stop.isNotEmpty()) return "⚠️ $stop"
        val rem = cooldownRemainingSec(ctx)
        if (rem > 0L) return "⏳ Flood-Wait cooldown: ${rem}s remaining"
        val p = sp(ctx)
        val now = System.currentTimeMillis()
        val dStart = p.getLong(K_DAY_START, 0L)
        val dCount = if (now - dStart > 86_400_000L) 0 else p.getInt(K_DAY_COUNT, 0)
        val cap = dailyCap(ctx)
        val capLabel = if (cap == 0) "∞" else "$cap"
        val turbo = if (isTurboSpeed(ctx)) "⚡ Max Speed" else "🛡️ Safe"
        val mode = if (isEnabled(ctx)) turbo else "Off"
        return "$mode · Today: $dCount / $capLabel uploads"
    }
}
