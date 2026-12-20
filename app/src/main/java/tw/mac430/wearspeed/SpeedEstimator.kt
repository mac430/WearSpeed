package tw.mac430.wearspeed

import android.location.Location
import kotlin.math.abs
import kotlin.math.max

/**
 * 把 GPS 原始定位轉成穩定的速度、最高速、距離。
 *
 * - 速度：優先用 GPS 晶片給的都卜勒速度（Location.speed），再用自適應 EMA 平滑。
 * - 可信度：同時看「位置精度」和「速度精度」(speedAccuracyMetersPerSecond)。
 *   室內或建築旁的多路徑反射常會給出看似不錯的位置精度、但速度精度很差，
 *   所以兩個都要過關才算「可信」。不可信的定位只給很小的權重，且不算進最高速/距離。
 * - 最高速：取「連續 3 筆可信定位」中的最小值再比大小，單一跳點灌不上去。
 * - 距離：連續可信、且確實在移動時才累加。
 */
class SpeedEstimator {

    companion object {
        const val GOOD_ACCURACY_M = 15f        // 位置精度門檻
        const val GOOD_SPEED_ACC_KMH = 4.0     // 速度精度門檻（±4 km/h 以內）
        const val STOP_KMH = 3.0               // 低於這個速度顯示 0
        const val MAX_PLAUSIBLE_MS = 70.0      // 252 km/h 以上視為跳點
        const val ALPHA_SLOW = 0.30
        const val ALPHA_FAST = 0.60
        const val ALPHA_UNRELIABLE = 0.10
        const val FAST_DELTA_KMH = 8.0
        const val SUSTAIN_COUNT = 3            // 最高速需要連續幾筆可信定位
    }

    private var ema = 0.0
    private var initialized = false
    private var lastGood: Location? = null
    private val recentShown = ArrayDeque<Double>()
    private var reliableStreak = 0

    var maxKmh = 0.0
        private set
    var distanceM = 0.0
        private set
    var lastReliable = false
        private set

    fun reset() {
        ema = 0.0
        initialized = false
        lastGood = null
        recentShown.clear()
        reliableStreak = 0
        maxKmh = 0.0
        distanceM = 0.0
        lastReliable = false
    }

    /** 暫停後繼續：清掉速度與「上一個點」，但保留最高速和距離 */
    fun prepareResume() {
        ema = 0.0
        initialized = false
        lastGood = null
        recentShown.clear()
        reliableStreak = 0
        lastReliable = false
    }

    /** 回傳要顯示的速度（km/h） */
    fun onLocation(loc: Location): Double {
        val acc = if (loc.hasAccuracy()) loc.accuracy else 999f
        val speedAccKmh: Double? =
            if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond * 3.6 else null
        val reliable = acc <= GOOD_ACCURACY_M &&
            (speedAccKmh == null || speedAccKmh <= GOOD_SPEED_ACC_KMH)
        lastReliable = reliable
        reliableStreak = if (reliable) reliableStreak + 1 else 0

        val prev = lastGood

        // 1. 原始速度
        val rawKmh: Double = when {
            loc.hasSpeed() -> loc.speed * 3.6
            prev != null -> {
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
                if (dt > 0.2) prev.distanceTo(loc) / dt * 3.6 else ema
            }
            else -> 0.0
        }.coerceIn(0.0, MAX_PLAUSIBLE_MS * 3.6)

        // 2. 自適應 EMA；不可信的定位只給很小權重
        if (!initialized) {
            ema = if (reliable) rawKmh else 0.0
            initialized = true
        } else {
            val alpha = when {
                !reliable -> ALPHA_UNRELIABLE
                abs(rawKmh - ema) > FAST_DELTA_KMH -> ALPHA_FAST
                else -> ALPHA_SLOW
            }
            ema += alpha * (rawKmh - ema)
        }
        val shown = if (ema < STOP_KMH) 0.0 else ema

        // 3. 最高速：連續 SUSTAIN_COUNT 筆可信定位的最小值
        if (reliable) {
            recentShown.addLast(shown)
            while (recentShown.size > SUSTAIN_COUNT) recentShown.removeFirst()
            if (recentShown.size == SUSTAIN_COUNT) {
                maxKmh = max(maxKmh, recentShown.min())
            }
        } else {
            recentShown.clear()
        }

        // 4. 距離：連續可信、且確實在移動
        if (reliable) {
            if (prev != null && reliableStreak >= 2 && shown > 0.0) {
                val d = prev.distanceTo(loc).toDouble()
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
                if (dt > 0 && d / dt < MAX_PLAUSIBLE_MS) distanceM += d
            }
            lastGood = loc
        }
        return shown
    }
}
