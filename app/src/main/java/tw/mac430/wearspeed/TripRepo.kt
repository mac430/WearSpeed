package tw.mac430.wearspeed

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TripState(
    val running: Boolean = false,
    val paused: Boolean = false,
    /** 平滑後、要顯示的速度（km/h） */
    val speedKmh: Double = 0.0,
    val maxKmh: Double = 0.0,
    val distanceM: Double = 0.0,
    /** 最近一次定位的精度（公尺），null = 還沒定位到 */
    val accuracyM: Float? = null,
    /** 最近一次定位的時間（SystemClock.elapsedRealtime 毫秒），0 = 還沒定位到 */
    val lastFixElapsedMs: Long = 0L,
    val hasTrip: Boolean = false,
    /** 最近一次定位是否同時通過位置精度與速度精度門檻 */
    val reliable: Boolean = false,
    /** 手錶 GPS 晶片：用於定位的衛星數 / 可見衛星數（診斷用） */
    val satsUsed: Int = 0,
    val satsVisible: Int = 0,
)

/** Service 和畫面之間共用的狀態 */
object TripRepo {
    private val _state = MutableStateFlow(TripState())
    val state: StateFlow<TripState> = _state.asStateFlow()

    fun set(newState: TripState) {
        _state.value = newState
    }

    fun update(block: (TripState) -> TripState) {
        _state.value = block(_state.value)
    }
}
