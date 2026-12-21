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
import android.location.GnssStatus
import android.location.LocationManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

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

    // 用 Google 的 Fused Location Provider：手錶和手機連線時可改用手機 GPS（天線較好），
    // 斷線時自動用手錶自己的 GPS（Wear OS 官方建議做法）
    private lateinit var fused: FusedLocationProviderClient
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.locations.forEach { handleLocation(it) }
        }
    }

    // 手錶自己 GPS 晶片的衛星狀態（只拿來顯示診斷資訊）
    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val used = (0 until status.satelliteCount).count { status.usedInFix(it) }
            TripRepo.update { it.copy(satsUsed = used, satsVisible = status.satelliteCount) }
        }
    }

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
            .apply { acquire(6 * 60 * 60 * 1000L) } // 最長 6 小時保險

        requestGps()
        return START_STICKY
    }

    /** 暫停：停止收 GPS（省電），保留最高速與距離 */
    private fun pause() {
        if (paused) return
        paused = true
        stopGps()
        TripRepo.update { it.copy(paused = true, speedKmh = 0.0) }
    }

    /** 繼續：重新收 GPS；暫停期間移動的距離不會被算進去 */
    private fun resume() {
        if (!paused) return
        paused = false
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
        if (!::fused.isInitialized) fused = LocationServices.getFusedLocationProviderClient(this)
        // 每秒一筆、高精度
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .setWaitForAccurateLocation(false)
            .build()
        fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        lm.registerGnssStatusCallback(gnssCallback, Handler(Looper.getMainLooper()))
    }

    private fun stopGps() {
        if (::fused.isInitialized) fused.removeLocationUpdates(locationCallback)
        (getSystemService(LOCATION_SERVICE) as LocationManager)
            .unregisterGnssStatusCallback(gnssCallback)
        TripRepo.update { it.copy(satsUsed = 0, satsVisible = 0) }
    }

    private fun handleLocation(location: Location) {
        if (paused) return
        val shown = estimator.onLocation(location)
        TripRepo.update {
            it.copy(
                speedKmh = shown,
                maxKmh = estimator.maxKmh,
                distanceM = estimator.distanceM,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null,
                lastFixElapsedMs = SystemClock.elapsedRealtime(),
                reliable = estimator.lastReliable,
            )
        }
    }


    override fun onDestroy() {
        stopGps()
        wakeLock?.let { if (it.isHeld) it.release() }
        TripRepo.update { it.copy(running = false) }
        super.onDestroy()
    }
}
