package tw.mac430.wearspeed

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.HorizontalPageIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PageIndicatorState
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) startTrip()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        var brightness by mutableStateOf(
            Brightness.entries.getOrElse(prefs.getInt("brightness", 1)) { Brightness.MID }
        )
        applyBrightness(brightness)
        setContent {
            App(
                brightness = brightness,
                onBrightness = {
                    brightness = Brightness.entries[(brightness.ordinal + 1) % Brightness.entries.size]
                    prefs.edit().putInt("brightness", brightness.ordinal).apply()
                    applyBrightness(brightness)
                },
                onKeepScreenOn = { on ->
                    val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    if (on) window.addFlags(flag) else window.clearFlags(flag)
                },
                onStart = { ensurePermissionThenStart() },
                onPause = { sendAction(SpeedService.ACTION_PAUSE) },
                onResume = { sendAction(SpeedService.ACTION_RESUME) },
                onStop = { stopService(Intent(this, SpeedService::class.java)) },
            )
        }
    }

    /** 只影響本 App 顯示時的亮度，不改手錶的系統設定 */
    private fun applyBrightness(b: Brightness) {
        window.attributes = window.attributes.apply { screenBrightness = b.value }
    }

    private fun sendAction(action: String) {
        startService(Intent(this, SpeedService::class.java).setAction(action))
    }

    private fun ensurePermissionThenStart() {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (fine) {
            startTrip()
            return
        }
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun startTrip() {
        ContextCompat.startForegroundService(this, Intent(this, SpeedService::class.java))
    }
}

enum class Brightness(val label: String, val value: Float) {
    LOW("低", 0.15f),
    MID("中", 0.40f),
    HIGH("高", 1.0f),
    AUTO("自動", WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE),
}

private enum class Gps(val label: String, val color: Color) {
    SEARCHING("搜尋 GPS…", Color(0xFFFFB300)),
    LOST("GPS 中斷", Color(0xFFE53935)),
    WEAK("GPS 訊號弱", Color(0xFFFFB300)),
    GOOD("GPS", Color(0xFF43A047)),
}

private const val FRESH_MS = 3000L          // 3 秒內有新定位 → 正常
private const val HOLD_MS = 8000L           // 3~8 秒沒新定位 → 保留最後速度（灰色），短暫遮蔽不跳「中斷」
private const val LOST_SHOW_MS = 10_000L    // 超過 8 秒 → 紅色「GPS 中斷」，顯示 10 秒後回到「搜尋 GPS…」

private const val PAGE_CONTROLS = 0
private const val PAGE_SPEED = 1

private val Yellow = Color(0xFFFFB300)
private val Red = Color(0xFFE53935)
private val Green = Color(0xFF43A047)

/** 依精度換算成 0~4 格，像手機訊號格 */
private fun signalBars(gps: Gps, accuracyM: Float?, reliable: Boolean): Int = when {
    gps == Gps.SEARCHING || gps == Gps.LOST || accuracyM == null -> 0
    !reliable -> 1
    accuracyM <= 5f -> 4
    accuracyM <= 10f -> 3
    else -> 2
}

@Composable
private fun SignalBars(bars: Int, color: Color) {
    Row(verticalAlignment = Alignment.Bottom) {
        for (i in 1..4) {
            Box(
                Modifier
                    .padding(horizontal = 1.dp)
                    .width(4.dp)
                    .height((3 + i * 3).dp)
                    .background(
                        if (i <= bars) color else Color(0xFF333333),
                        RoundedCornerShape(1.dp),
                    )
            )
        }
    }
}

/** 速度頁實際顯示的內容；內容沒變就不重畫 */
private data class SpeedUi(
    val hasTrip: Boolean,
    val running: Boolean,
    val paused: Boolean,
    val gps: Gps,
    val bars: Int,
    val accuracyM: Int?,
    val speed: Int?,
    val maxKmh: Int,
    val distance10m: Int,
)

private fun TripState.toSpeedUi(): SpeedUi {
    val age = SystemClock.elapsedRealtime() - lastFixElapsedMs
    val gps = when {
        lastFixElapsedMs == 0L -> Gps.SEARCHING
        age > HOLD_MS + LOST_SHOW_MS -> Gps.SEARCHING
        age > HOLD_MS -> Gps.LOST
        age > FRESH_MS -> Gps.WEAK
        !reliable -> Gps.WEAK
        else -> Gps.GOOD
    }
    val hasFix = running && !paused && (gps == Gps.GOOD || gps == Gps.WEAK)
    return SpeedUi(
        hasTrip = hasTrip,
        running = running,
        paused = paused,
        gps = gps,
        bars = signalBars(gps, accuracyM, reliable),
        accuracyM = if (hasFix) accuracyM?.toInt() else null,
        speed = if (hasFix) speedKmh.toInt() else null,
        maxKmh = maxKmh.toInt(),
        distance10m = (distanceM / 10.0).roundToInt(),
    )
}

private data class ControlsUi(
    val hasTrip: Boolean,
    val running: Boolean,
    val paused: Boolean,
    val battery: BatteryUse,
)

private fun TripState.toControlsUi() = ControlsUi(hasTrip, running, paused, battery)

private val ticker = flow {
    while (true) {
        emit(Unit)
        delay(1000)
    }
}

@Composable
fun App(
    brightness: Brightness,
    onBrightness: () -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = PAGE_SPEED) { 2 }
    val scope = rememberCoroutineScope()
    val backToSpeed: () -> Unit = { scope.launch { pagerState.animateScrollToPage(PAGE_SPEED) } }
    val indicatorState = remember(pagerState) { PagerIndicatorState(pagerState) }

    // 只有測速中才保持常亮；未開始、暫停、結束後照手錶設定自動熄屏
    val measuring by remember {
        TripRepo.state.map { it.running && !it.paused }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(TripRepo.state.value.let { it.running && !it.paused })
    LaunchedEffect(measuring) { onKeepScreenOn(measuring) }

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                when (page) {
                    PAGE_CONTROLS -> ControlsPage(
                        brightness = brightness,
                        onBrightness = onBrightness,
                        onStart = { onStart(); backToSpeed() },
                        onPause = { onPause(); backToSpeed() },
                        onResume = { onResume(); backToSpeed() },
                        onStop = { onStop(); backToSpeed() },
                    )
                    else -> SpeedPage(onStart = onStart)
                }
            }
            HorizontalPageIndicator(
                pageIndicatorState = indicatorState,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
            )
        }
    }
}

private class PagerIndicatorState(private val pager: PagerState) : PageIndicatorState {
    override val pageOffset: Float get() = pager.currentPageOffsetFraction
    override val selectedPage: Int get() = pager.currentPage
    override val pageCount: Int get() = pager.pageCount
}

@Composable
private fun SpeedPage(onStart: () -> Unit) {
    val s by remember {
        combine(TripRepo.state, ticker) { state, _ -> state.toSpeedUi() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(TripRepo.state.value.toSpeedUi())

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (!s.hasTrip) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RoundButton("開始", Green, onStart)
                Spacer(Modifier.height(10.dp))
                Text("往右滑：暫停 / 停止 / 亮度", color = Color.Gray, fontSize = 11.sp)
            }
            return@Box
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                !s.running -> Text("已結束", color = Color.Gray, fontSize = 13.sp)
                s.paused -> Text("⏸ 已暫停", color = Yellow, fontSize = 13.sp)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    SignalBars(s.bars, s.gps.color)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        s.gps.label + (s.accuracyM?.let { " ±${it}m" } ?: ""),
                        color = s.gps.color, fontSize = 13.sp,
                    )
                }
            }

            Text(
                text = s.speed?.toString() ?: "--",
                color = when {
                    s.speed == null -> Color.DarkGray
                    s.gps == Gps.WEAK -> Color.Gray   // 訊號弱：數字變灰，提醒不太準
                    else -> Color.White
                },
                fontSize = 88.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 88.sp,
            )
            Text("km/h", color = Color.Gray, fontSize = 14.sp)

            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("最高 ${s.maxKmh}", color = Color.White, fontSize = 16.sp)
                Spacer(Modifier.width(14.dp))
                Text(
                    String.format(Locale.US, "%.2f km", s.distance10m / 100.0),
                    color = Color.White, fontSize = 16.sp,
                )
            }
        }
    }
}

/** 衛星數（用於定位 / 可見）；只在控制頁顯示且畫面亮著時才向系統註冊 */
@SuppressLint("MissingPermission")
@Composable
private fun rememberSatellites(enabled: Boolean): String? {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    LifecycleStartEffect(enabled) {
        val lm = context.getSystemService(LocationManager::class.java)
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val used = (0 until status.satelliteCount).count { status.usedInFix(it) }
                text = "$used/${status.satelliteCount}"
            }
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (enabled && granted) {
            lm.registerGnssStatusCallback(callback, Handler(Looper.getMainLooper()))
        }
        onStopOrDispose {
            lm.unregisterGnssStatusCallback(callback)
            text = null
        }
    }
    return text
}

private fun batteryText(b: BatteryUse): String = when {
    b.charged -> "途中有充電，不計耗電"
    b.pctPerHour == null -> "用電 ${b.usedPct}%"
    else -> "用電 ${b.usedPct}%・約 ${b.pctPerHour}%/時"
}

@Composable
private fun ControlsPage(
    brightness: Brightness,
    onBrightness: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val s by remember {
        TripRepo.state.map { it.toControlsUi() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(TripRepo.state.value.toControlsUi())
    val sats = rememberSatellites(enabled = s.running && !s.paused)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    !s.running -> if (s.hasTrip) "上一趟已結束" else "尚未開始"
                    s.paused -> "已暫停"
                    else -> "測速中" + (sats?.let { "・衛星 $it" } ?: "")
                },
                color = Color.Gray, fontSize = 12.sp,
            )
            if (s.hasTrip) {
                Text(batteryText(s.battery), color = Color.Gray, fontSize = 11.sp)
            }
            Spacer(Modifier.height(6.dp))

            if (!s.running) {
                RoundButton(if (s.hasTrip) "新的一趟" else "開始", Green, onStart)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (s.paused) {
                        RoundButton("繼續", Green, onResume)
                    } else {
                        RoundButton("暫停", Yellow, onPause)
                    }
                    Spacer(Modifier.width(18.dp))
                    RoundButton("停止", Red, onStop)
                }
            }

            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(17.dp))
                    .background(Color(0xFF333333))
                    .clickable(onClick = onBrightness)
                    .size(width = 100.dp, height = 34.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("亮度：${brightness.label}", color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun RoundButton(label: String, color: Color, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Button(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        modifier = Modifier.size(64.dp),
        colors = ButtonDefaults.buttonColors(backgroundColor = color, contentColor = Color.Black),
    ) {
        Text(label, fontSize = if (label.length > 2) 13.sp else 16.sp, fontWeight = FontWeight.Bold)
    }
}
