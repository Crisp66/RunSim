package com.runsim

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat

class RunSimService : Service() {

    companion object {
        const val ACTION_START = "com.runsim.ACTION_START"
        const val ACTION_JOYSTICK_START = "com.runsim.ACTION_JOYSTICK_START"
        const val ACTION_STOP = "com.runsim.ACTION_STOP"
        const val EXTRA_WAYPOINTS = "waypoints"
        const val EXTRA_CADENCE = "cadence"
        const val EXTRA_JITTER = "jitter"
        const val EXTRA_LAPS = "laps"
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "runsim_service"
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var gpsSimulator: GpsSimulator? = null
    private var stepSimulator: StepSimulator? = null
    private var nm: NotificationManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startSimulation(intent)
            ACTION_JOYSTICK_START -> startJoystickMode()
            ACTION_STOP -> stopSimulation()
        }
        return START_STICKY
    }

    @Suppress("UNCHECKED_CAST")
    private fun startSimulation(intent: Intent) {
        val list = intent.getSerializableExtra(EXTRA_WAYPOINTS) as? ArrayList<*>
        val waypoints: List<Waypoint> = (list?.filterIsInstance<Waypoint>() ?: emptyList())
        val cadence = intent.getIntExtra(EXTRA_CADENCE, 180)
        val jitter = intent.getFloatExtra(EXTRA_JITTER, 0.5f).toDouble()
        val laps = intent.getIntExtra(EXTRA_LAPS, 1).coerceAtLeast(1)

        if (waypoints.size < 2) return

        createNotificationChannel()

        // Android 14+ 需要明确 foregroundServiceType 为 location
        val startNotification = createNotification("准备中...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, startNotification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, startNotification)
            }
        } catch (_: Throwable) {
            // 兜底，忽略
        }

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RunSim::WakeLock").apply {
                setReferenceCounted(false)
                acquire(3600_000L)
            }
        } catch (_: Throwable) { }

        val listener = object : GpsSimulator.Listener {
            override fun onUpdate(segmentIndex: Int, currentLatLng: com.amap.api.maps.model.LatLng,
                                  distanceKm: Double, totalSteps: Int, etaSec: Int) {
                val lapInfo = if (laps > 1) " " + gpsSimulator?.getCurrentLap() + "/" + laps + "L" else ""
                val stepsInfo = " | " + totalSteps + "步"
                val text = ("模拟中" + lapInfo + " | %.5f, %.5f | %.2fkm" + stepsInfo).format(
                    currentLatLng.latitude, currentLatLng.longitude, distanceKm
                )
                updateNotification(text)
            }
            override fun onFinish(totalKm: Double, totalSec: Int) {
                val steps = gpsSimulator?.getTotalSteps() ?: 0
                updateNotification("已完成 %.2f km | 总步数 %d".format(totalKm, steps))
            }
            override fun onError(msg: String) {
                updateNotification("错误: $msg")
            }
            override fun onLapFinished(lap: Int, remainingLaps: Int) {
                val steps = gpsSimulator?.getTotalSteps() ?: 0
                updateNotification("L" + lap + " done! " + remainingLaps + " left | " + steps + " steps")
            }
        }

        gpsSimulator = GpsSimulator()
        val started = gpsSimulator?.start(
            context = this@RunSimService,
            waypoints = waypoints,
            cadence = cadence,
            jitterMeters = jitter,
            lapCount = laps,
            listener = listener
        ) ?: false

        if (started) {
            stepSimulator = StepSimulator(cadence) { /* silent — GPS 模拟器已统计步数 */ }
            stepSimulator?.start()
        }
    }

    private fun startJoystickMode() {
        createNotificationChannel()
        val startNotification = createNotification("摇杆模式运行中...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, startNotification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, startNotification)
            }
        } catch (_: Throwable) {}

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RunSim::WakeLock").apply {
                setReferenceCounted(false)
                acquire(3600_000L)
            }
        } catch (_: Throwable) { }
    }

    private fun stopSimulation() {
        gpsSimulator?.stop()
        gpsSimulator = null
        stepSimulator?.stop()
        stepSimulator = null
        try { wakeLock?.release() } catch (_: Throwable) { }
        wakeLock = null
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID, "RunSim 跑步模拟器",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "跑步模拟后台服务"
            }
            nm?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RunSim 跑步模拟")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(null)
            .build()
    }

    private fun updateNotification(text: String) {
        nm?.notify(NOTIFICATION_ID, createNotification(text))
    }

    override fun onDestroy() {
        stopSimulation()
        super.onDestroy()
    }
}
