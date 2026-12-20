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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay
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
            SpeedScreen(
                onStart = { ensurePermissionThenStart() },
                onStop = { stopService(Intent(this, SpeedService::class.java)) },
            )
        }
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

private const val STALE_MS = 4000L          // 超過 4 秒沒新定位 → 紅色「GPS 中斷」
private const val LOST_SHOW_MS = 10_000L     // 中斷顯示 10 秒後 → 回到黃色「搜尋 GPS…」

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
fun SpeedScreen(onStart: () -> Unit, onStop: () -> Unit) {
    val s by TripRepo.state.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current

    // 每半秒更新一次「現在時間」，用來判斷 GPS 是否中斷
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            now = SystemClock.elapsedRealtime()
        }
    }

    val gps = when {
        s.lastFixElapsedMs == 0L -> Gps.SEARCHING
        now - s.lastFixElapsedMs > STALE_MS + LOST_SHOW_MS -> Gps.SEARCHING
        now - s.lastFixElapsedMs > STALE_MS -> Gps.LOST
        !s.reliable -> Gps.WEAK
        else -> Gps.GOOD
    }
    val speedFresh = s.running && (gps == Gps.GOOD || gps == Gps.WEAK)

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(s.running) {
                    detectTapGestures(onLongPress = {
                        if (s.running) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onStop()
                        }
                    })
                },
            contentAlignment = Alignment.Center,
        ) {
            if (!s.hasTrip) {
                Chip(
                    onClick = onStart,
                    label = { Text("開始測速", fontSize = 18.sp) },
                    colors = ChipDefaults.primaryChipColors(),
                )
                return@Box
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (s.running) {
                    val accText = s.accuracyM?.takeIf { gps == Gps.GOOD || gps == Gps.WEAK }
                        ?.let { " ±${it.toInt()}m" } ?: ""
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SignalBars(signalBars(gps, s.accuracyM, s.reliable), gps.color)
                        Spacer(Modifier.width(5.dp))
                        Text(gps.label + accText, color = gps.color, fontSize = 13.sp)
                    }
                } else {
                    Text("已結束", color = Color.Gray, fontSize = 13.sp)
                }

                Text(
                    text = if (speedFresh) s.speedKmh.toInt().toString() else "--",
                    color = when {
                        !speedFresh -> Color.DarkGray
                        gps == Gps.WEAK -> Color.Gray   // 訊號弱：數字變灰，提醒不太準
                        else -> Color.White
                    },
                    fontSize = 96.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    lineHeight = 96.sp,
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
                Spacer(Modifier.height(6.dp))

                if (s.running) {
                    Text("長按結束", color = Color.DarkGray, fontSize = 11.sp)
                } else {
                    Chip(
                        onClick = onStart,
                        label = { Text("新的一趟") },
                        colors = ChipDefaults.primaryChipColors(),
                    )
                }
            }
        }
    }
}
