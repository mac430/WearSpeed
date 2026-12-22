package tw.mac430.wearspeed

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock

data class BatteryUse(
    val usedPct: Int = 0,
    val activeMs: Long = 0L,
    /** 途中充過電，數字沒有意義 */
    val charged: Boolean = false,
) {
    /** 每小時耗電 %；電量只有 1% 的解析度，未滿 5 分鐘不估算 */
    val pctPerHour: Int?
        get() = if (charged || activeMs < 5 * 60_000L) null
        else Math.round(usedPct * 3_600_000.0 / activeMs).toInt()
}

/** 記錄本趟測速期間（不含暫停）用掉多少電 */
class BatteryMeter(context: Context) {
    private val bm = context.getSystemService(BatteryManager::class.java)
    private var saved = BatteryUse()
    private var segmentPct = 0
    private var segmentStartMs = 0L
    private var active = false

    private fun level() = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    fun begin() {
        segmentPct = level()
        segmentStartMs = SystemClock.elapsedRealtime()
        active = true
    }

    fun snapshot(): BatteryUse {
        if (!active) return saved
        val used = segmentPct - level()
        if (bm.isCharging || used < 0) saved = saved.copy(charged = true)
        return saved.copy(
            usedPct = saved.usedPct + used.coerceAtLeast(0),
            activeMs = saved.activeMs + SystemClock.elapsedRealtime() - segmentStartMs,
        )
    }

    fun end(): BatteryUse {
        saved = snapshot()
        active = false
        return saved
    }
}
