package com.runsim

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.amap.api.maps.model.LatLng

/**
 * 摇杆模式的 GPS 模拟器
 * - 从当前位置出发，根据摇杆方向和速度移动
 * - 支持5秒锁定方向后自动前进
 */
class JoystickSimulator {

    interface Listener {
        fun onUpdate(currentLatLng: LatLng, distanceKm: Double, totalSteps: Int)
        fun onError(msg: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null
    private var listener: Listener? = null

    // 当前位置（GCJ-02 坐标，高德坐标系）
    private var currentLat: Double = 0.0
    private var currentLng: Double = 0.0
    private var currentBearing: Float = 0f  // 当前朝向（度）

    // 摇杆状态
    private var joystickAngle: Double = 0.0   // 弧度，0=东，PI/2=北
    private var joystickStrength: Float = 0f   // 0~1
    private var isDirectionLocked: Boolean = false

    // 配置
    private var paceSecPerKm: Int = 300       // 配速（秒/公里）
    private var jitterMeters: Double = 0.5

    // 统计
    private var totalDistanceKm: Double = 0.0
    private var totalSteps: Int = 0
    private var stepsAccumulator: Double = 0.0
    private var cadence: Int = 180

    @Volatile
    private var running = false

    fun isRunning(): Boolean = running
    fun getTotalSteps(): Int = totalSteps
    fun getTotalDistanceKm(): Double = totalDistanceKm
    fun getCurrentPosition(): LatLng = LatLng(currentLat, currentLng)

    fun start(
        context: Context,
        startLat: Double,
        startLng: Double,
        paceSecPerKm: Int = 300,
        cadence: Int = 180,
        jitterMeters: Double = 0.5,
        listener: Listener? = null
    ): Boolean {
        if (running) return false

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        locationManager = lm

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            listener?.onError("缺少位置权限")
            return false
        }

        if (!GpsSimulator.canMockLocation(context)) {
            listener?.onError("请在开发者选项中设置模拟位置应用为 RunSim")
            return false
        }

        // 注册模拟 provider（与 GpsSimulator 相同逻辑）
        val providers = arrayOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")
        val errors = StringBuilder()
        var registeredCount = 0
        for (provider in providers) {
            if (GpsSimulator.tryRegisterProviderStatic(lm, provider, errors)) {
                registeredCount++
            }
        }
        if (registeredCount == 0) {
            listener?.onError("无法注册模拟 Provider: $errors")
            return false
        }

        this.currentLat = startLat
        this.currentLng = startLng
        this.paceSecPerKm = paceSecPerKm.coerceIn(60, 6000)
        this.cadence = cadence.coerceIn(30, 300)
        this.jitterMeters = jitterMeters.coerceIn(0.0, 10.0)
        this.listener = listener
        this.totalDistanceKm = 0.0
        this.totalSteps = 0
        this.stepsAccumulator = 0.0
        this.isDirectionLocked = false

        running = true
        // 推送初始位置
        pushLocation()
        // 启动定时器
        handler.post(tickRunnable)
        return true
    }

    /** 更新摇杆方向和力度 */
    fun updateJoystick(angle: Double, strength: Float) {
        joystickAngle = angle
        joystickStrength = strength
    }

    /** 设置方向锁定状态 */
    fun setDirectionLocked(locked: Boolean) {
        isDirectionLocked = locked
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tickRunnable)
        val lm = locationManager ?: return
        for (provider in arrayOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")) {
            try { lm.setTestProviderEnabled(provider, false) } catch (_: Throwable) {}
            try { lm.removeTestProvider(provider) } catch (_: Throwable) {}
        }
        locationManager = null
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return

            val effectiveStrength = if (isDirectionLocked) 1.0f else joystickStrength

            if (effectiveStrength > 0.01f) {
                // 计算移动距离（3秒间隔）
                val tickIntervalSec = 3.0
                val speedMps = 1000.0 / paceSecPerKm  // 米/秒
                val moveMeters = speedMps * effectiveStrength * tickIntervalSec  // 3秒移动距离

                // 将角度转换为地理方向（弧度：0=东, PI/2=北 → 方位角：0=北, 90=东）
                val bearingDeg = Math.toDegrees(joystickAngle).let {
                    (90.0 - it + 360.0) % 360.0  // 转为从北顺时针的方位角
                }
                currentBearing = bearingDeg.toFloat()

                // 用 Haversine 反算移动后的坐标
                val newPos = GpsSimulator.pointAtDistance(currentLat, currentLng, bearingDeg, moveMeters / 1000.0)
                currentLat = newPos.latitude
                currentLng = newPos.longitude

                totalDistanceKm += moveMeters / 1000.0

                // 步数累计
                stepsAccumulator += cadence / 60.0 * effectiveStrength
                val stepsThisTick = stepsAccumulator.toInt()
                if (stepsThisTick > 0) {
                    totalSteps += stepsThisTick
                    stepsAccumulator -= stepsThisTick
                }

                pushLocation()
                listener?.onUpdate(LatLng(currentLat, currentLng), totalDistanceKm, totalSteps)
            }

            handler.postDelayed(this, 3000L)
        }
    }

    private fun pushLocation() {
        val lm = locationManager ?: return
        val elapsedMs = SystemClock.elapsedRealtime()
        val timeMs = System.currentTimeMillis()

        // GCJ-02 → WGS-84
        val wgs84 = GpsSimulator.gcj02ToWgs84(currentLat, currentLng)
        val wgsLat = wgs84[0]
        val wgsLng = wgs84[1]

        val speedMps = (1000.0 / paceSecPerKm).toFloat()

        for (provider in arrayOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")) {
            try {
                val loc = Location(provider).apply {
                    latitude = wgsLat
                    longitude = wgsLng
                    accuracy = 3.0f
                    speed = speedMps
                    bearing = currentBearing
                    altitude = 30.0
                    time = timeMs
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                        elapsedRealtimeNanos = elapsedMs * 1_000_000L
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        try {
                            bearingAccuracyDegrees = 15.0f
                            speedAccuracyMetersPerSecond = 0.5f
                            verticalAccuracyMeters = 5.0f
                        } catch (_: Throwable) {}
                    }
                    extras = android.os.Bundle().apply { putInt("satellites", 12) }
                }
                lm.setTestProviderLocation(provider, loc)
            } catch (_: Throwable) {}
        }
    }
}
