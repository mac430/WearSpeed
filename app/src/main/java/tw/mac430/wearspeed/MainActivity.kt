package tw.mac430.wearspeed

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.HorizontalPageIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PageIndicatorState
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) startTrip()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 這個畫面開著時螢幕保持常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            App(
                onStart = { ensurePermissionThenStart() },
                onPause = { sendAction(SpeedService.ACTION_PAUSE) },
                onResume = { sendAction(SpeedService.ACTION_RESUME) },
                onStop = { stopService(Intent(this, SpeedService::class.java)) },
            )
        }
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

@Composable
fun App(
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val s by TripRepo.state.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = PAGE_SPEED) { 2 }
    val scope = rememberCoroutineScope()
    val backToSpeed: () -> Unit = { scope.launch { pagerState.animateScrollToPage(PAGE_SPEED) } }

    val indicatorState = remember(pagerState) { PagerIndicatorState(pagerState) }

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                when (page) {
                    PAGE_CONTROLS -> ControlsPage(
                        s = s,
                        onStart = { onStart(); backToSpeed() },
                        onPause = { onPause(); backToSpeed() },
                        onResume = { onResume(); backToSpeed() },
                        onStop = { onStop(); backToSpeed() },
                    )
                    else -> SpeedPage(s = s, onStart = onStart)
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
private fun SpeedPage(s: TripState, onStart: () -> Unit) {
    // 每半秒更新一次「現在時間」，用來判斷 GPS 是否中斷
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            now = SystemClock.elapsedRealtime()
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (!s.hasTrip) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RoundButton("開始", Green, onStart)
                Spacer(Modifier.height(10.dp))
                Text("之後往右滑可暫停 / 停止", color = Color.Gray, fontSize = 11.sp)
            }
            return@Box
        }

        val gps = when {
            s.lastFixElapsedMs == 0L -> Gps.SEARCHING
            now - s.lastFixElapsedMs > HOLD_MS + LOST_SHOW_MS -> Gps.SEARCHING
            now - s.lastFixElapsedMs > HOLD_MS -> Gps.LOST
            now - s.lastFixElapsedMs > FRESH_MS -> Gps.WEAK
            !s.reliable -> Gps.WEAK
            else -> Gps.GOOD
        }
        val active = s.running && !s.paused
        val speedFresh = active && (gps == Gps.GOOD || gps == Gps.WEAK)

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                !s.running -> Text("已結束", color = Color.Gray, fontSize = 13.sp)
                s.paused -> Text("⏸ 已暫停", color = Yellow, fontSize = 13.sp)
                else -> {
                    val accText = s.accuracyM?.takeIf { gps == Gps.GOOD || gps == Gps.WEAK }
                        ?.let { " ±${it.toInt()}m" } ?: ""
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SignalBars(signalBars(gps, s.accuracyM, s.reliable), gps.color)
                        Spacer(Modifier.width(5.dp))
                        Text(gps.label + accText, color = gps.color, fontSize = 13.sp)
                    }
                }
            }

            Text(
                text = if (speedFresh) s.speedKmh.toInt().toString() else "--",
                color = when {
                    !speedFresh -> Color.DarkGray
                    gps == Gps.WEAK -> Color.Gray   // 訊號弱：數字變灰，提醒不太準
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
                Text("最高 ${s.maxKmh.toInt()}", color = Color.White, fontSize = 16.sp)
                Spacer(Modifier.width(14.dp))
                Text(
                    String.format(Locale.US, "%.2f km", s.distanceM / 1000.0),
                    color = Color.White, fontSize = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun ControlsPage(
    s: TripState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    !s.running -> if (s.hasTrip) "上一趟已結束" else "尚未開始"
                    s.paused -> "已暫停"
                    else -> "測速中"
                },
                color = Color.Gray, fontSize = 13.sp,
            )
            if (s.running && !s.paused && s.satsVisible > 0) {
                Text(
                    "手錶衛星 ${s.satsUsed} / ${s.satsVisible}",
                    color = Color.DarkGray, fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(12.dp))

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
