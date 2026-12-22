package tw.mac430.wearspeed

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/** 前台服務：持續收 GPS，螢幕暗掉或切到錶面也不會停 */
class SpeedService : Service() {

    companion object {
        const val ACTION_PAUSE = "tw.mac430.wearspeed.PAUSE"
        const val ACTION_RESUME = "tw.mac430.wearspeed.RESUME"
        private const val CHANNEL_ID = "speed"
        private const val NOTIFICATION_ID = 1
    }

    private val estimator = SpeedEstimator()
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false
    private var paused = false

    // 只用手錶自己的 GPS 晶片（不經手機、不經 Google Play 服務）
    private val gpsListener = LocationListener { handleLocation(it) }

    private lateinit var battery: BatteryMeter
    private var lastBatteryMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started) {
            when (intent?.action) {
                ACTION_PAUSE -> pause()
                ACTION_RESUME -> resume()
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_PAUSE || intent?.action == ACTION_RESUME) {
            // 服務沒在跑時收到暫停/繼續，直接忽略
            stopSelf()
            return START_NOT_STICKY
        }
        started = true

        startAsForeground()

        estimator.reset()
        TripRepo.set(TripState(running = true, hasTrip = true))

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WearSpeed::gps")
        holdCpu()
        battery = BatteryMeter(this).also { it.begin() }

        requestGps()
        return START_STICKY
    }

    private fun holdCpu() {
        wakeLock?.acquire(6 * 60 * 60 * 1000L) // 最長 6 小時保險
    }

    private fun releaseCpu() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    /** 暫停：停止收 GPS 並讓處理器可以休眠，保留最高速與距離 */
    private fun pause() {
        if (paused) return
        paused = true
        stopGps()
        val use = battery.end()
        TripRepo.update { it.copy(paused = true, speedKmh = 0.0, battery = use) }
        releaseCpu()
    }

    /** 繼續：重新收 GPS；暫停期間移動的距離不會被算進去 */
    private fun resume() {
        if (!paused) return
        paused = false
        holdCpu()
        battery.begin()
        estimator.prepareResume()
        TripRepo.update { it.copy(paused = false, lastFixElapsedMs = 0L) }
        requestGps()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "速度表", NotificationManager.IMPORTANCE_LOW)
        )

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_speed)
            .setContentTitle("速度表")
            .setContentText("GPS 測速中")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        // Wear OS 的「進行中活動」：錶面下方會出現圖示，點一下就回到速度表
        OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_speed)
            .setTouchIntent(openApp)
            .setStatus(Status.Builder().addTemplate("測速中").build())
            .build()
            .apply(applicationContext)

        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, builder.build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
    }

    @SuppressLint("MissingPermission")
    private fun requestGps() {
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            stopSelf()
            return
        }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        // 每秒一筆、不設最小距離
        lm.requestLocationUpdates(
            LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper()
        )
    }

    private fun stopGps() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        lm.removeUpdates(gpsListener)
    }

    private fun handleLocation(location: Location) {
        if (paused) return
        val shown = estimator.onLocation(location)
        val now = SystemClock.elapsedRealtime()
        val use = if (now - lastBatteryMs >= 30_000L) {
            lastBatteryMs = now
            battery.snapshot()
        } else null
        TripRepo.update {
            it.copy(
                speedKmh = shown,
                maxKmh = estimator.maxKmh,
                distanceM = estimator.distanceM,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null,
                lastFixElapsedMs = now,
                reliable = estimator.lastReliable,
                battery = use ?: it.battery,
            )
        }
    }


    override fun onDestroy() {
        stopGps()
        releaseCpu()
        if (::battery.isInitialized) {
            val use = battery.end()
            TripRepo.update { it.copy(running = false, paused = false, battery = use) }
        }
        super.onDestroy()
    }
}
