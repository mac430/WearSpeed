package tw.mac430.wearspeed

import android.location.Location
import kotlin.math.abs
import kotlin.math.max

/**
 * 把 GPS 原始定位轉成穩定的速度、最高速、距離。
 *
 * - 速度：優先用 GPS 晶片給的都卜勒速度（Location.speed），比用座標差算的準；
 *   再用自適應指數平滑（EMA）壓掉跳動：速度變化大時跟得快、變化小時壓得穩。
 * - 低速死區：低於 STOP_KMH 顯示 0，避免停紅燈時數字亂飄。
 * - 最高速 / 距離：只採用精度夠好的定位，並過濾不合理的跳點。
 */
class SpeedEstimator {

    companion object {
        const val GOOD_ACCURACY_M = 20f      // 精度在這以內才拿來算最高速、距離
        const val STOP_KMH = 2.5             // 低於這個速度視為停止
        const val MAX_PLAUSIBLE_MS = 70.0    // 252 km/h 以上視為跳點
        const val ALPHA_SLOW = 0.30          // 速度穩定時的平滑係數
        const val ALPHA_FAST = 0.60          // 速度劇烈變化（加速/煞車）時的平滑係數
        const val FAST_DELTA_KMH = 8.0
    }

    private var ema = 0.0
    private var initialized = false
    private var lastGood: Location? = null

    var maxKmh = 0.0
        private set
    var distanceM = 0.0
        private set

    fun reset() {
        ema = 0.0
        initialized = false
        lastGood = null
        maxKmh = 0.0
        distanceM = 0.0
    }

    /** 回傳要顯示的速度（km/h） */
    fun onLocation(loc: Location): Double {
        val acc = if (loc.hasAccuracy()) loc.accuracy else 999f
        val prev = lastGood
        val good = acc <= GOOD_ACCURACY_M

        // 1. 原始速度
        val rawKmh: Double = when {
            loc.hasSpeed() -> loc.speed * 3.6
            prev != null -> {
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
                if (dt > 0.2) prev.distanceTo(loc) / dt * 3.6 else ema
            }
            else -> 0.0
        }.coerceIn(0.0, MAX_PLAUSIBLE_MS * 3.6)

        // 2. 自適應 EMA；精度很差時把權重再壓低
        if (!initialized) {
            ema = rawKmh
            initialized = true
        } else {
            var alpha = if (abs(rawKmh - ema) > FAST_DELTA_KMH) ALPHA_FAST else ALPHA_SLOW
            if (!good) alpha *= 0.5
            ema += alpha * (rawKmh - ema)
        }
        val shown = if (ema < STOP_KMH) 0.0 else ema

        // 3. 最高速：只採用精度好的
        if (good) maxKmh = max(maxKmh, shown)

        // 4. 距離：兩個精度好的點之間，且確實在移動
        if (good) {
            if (prev != null && rawKmh >= STOP_KMH) {
                val d = prev.distanceTo(loc).toDouble()
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
                if (dt > 0 && d / dt < MAX_PLAUSIBLE_MS) distanceM += d
            }
            lastGood = loc
        }
        return shown
    }
}
