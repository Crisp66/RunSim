package com.runsim

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.amap.api.maps.model.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

class GpsSimulator {

    fun interface OnUpdate {
        fun onUpdate(segmentIndex: Int, currentLatLng: LatLng, distanceKm: Double, totalSteps: Int, etaSec: Int)
    }

    interface Listener : OnUpdate {
        fun onFinish(totalKm: Double, totalSec: Int) = Unit
        fun onError(msg: String) = Unit
        fun onLapFinished(lap: Int, remainingLaps: Int) = Unit  // 一圈完成
    }

    private val handler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null

    private var waypoints: List<Waypoint> = emptyList()
    private var listener: Listener? = null

    private var segmentIndex = 0
    private var segmentStartDistanceKm = 0.0
    private var segmentDistanceKm = 0.0
    private var segmentProgressKm = 0.0
    private var totalDistanceKm = 0.0
    private var totalElapsedSec = 0
    private var totalSteps = 0       // 累计步数（基于时间和步频计算）
    private var stepsAccumulator = 0.0  // 步频浮点累加器，避免低步频取整偏差
    private var cadence: Int = 180     // 当前步频（步/分钟）
    private var jitterMeters: Double = 0.5  // 默认 0.5 米抖动，提高定位精度
    private var lastPos: LatLng? = null
    private var centerLat: Double = 0.0
    private var lapCount: Int = 1           // 重复圈数
    private var currentLap: Int = 1          // 当前第几圈

    // 1 度纬度 ≈ 111320 米；1 度经度 ≈ 111320 * cos(纬度) 米
    private fun metersToLatDeg(meters: Double): Double = meters / 111320.0
    private fun metersToLngDeg(meters: Double): Double {
        val cosLat = kotlin.math.cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)
        return meters / (111320.0 * cosLat)
    }

    @Volatile
    private var running = false

    fun isRunning(): Boolean = running
    fun getCurrentLap(): Int = currentLap
    fun getLapCount(): Int = lapCount
    fun getTotalSteps(): Int = totalSteps
    fun getTotalDistanceKm(): Double = totalDistanceKm
    fun getCadence(): Int = cadence

    fun start(
        context: Context,
        waypoints: List<Waypoint>,
        cadence: Int = 180,
        jitterMeters: Double = 0.5,
        lapCount: Int = 1,
        listener: Listener? = null
    ): Boolean {
        if (running) return false
        if (waypoints.size < 2) {
            listener?.onError("至少需要 2 个航点")
            return false
        }

        this.waypoints = waypoints
        this.listener = listener

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        locationManager = lm

        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            listener?.onError("缺少位置权限")
            return false
        }

        if (!canMockLocation(context)) {
            listener?.onError("请在开发者选项中设置“选择模拟位置信息应用”为 RunSim")
            return false
        }

        // 注册模拟 provider
        // 注意：PASSIVE_PROVIDER 不能被 mock（Android 源码会直接抛异常）
        // "fused" 在部分 ROM 上不存在，尝试即可
        // 注册策略参考 Android 源码 LocationManagerService：
        //   addTestProvider 时若同名 mock provider 已存在会抛 "already exists"
        //   正确做法：先 addTestProvider → 若失败则 removeTestProvider → 再 addTestProvider
        val providers = arrayOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            "fused"
        )

        val errors = StringBuilder()
        var registeredCount = 0

        for (provider in providers) {
            if (tryRegisterProviderStatic(lm, provider, errors)) {
                registeredCount++
            }
        }

        if (registeredCount == 0) {
            val detail = errors.toString().trim().ifEmpty { "未知原因（ROM 可能限制模拟定位）" }
            listener?.onError("无法注册模拟 Provider: $detail")
            return false
        }

        segmentIndex = 0
        segmentStartDistanceKm = 0.0
        segmentProgressKm = 0.0
        totalDistanceKm = 0.0
        totalElapsedSec = 0
        totalSteps = 0
        stepsAccumulator = 0.0
        this.cadence = cadence.coerceIn(30, 300)
        this.jitterMeters = jitterMeters.coerceIn(0.0, 10.0)
        this.lapCount = lapCount.coerceAtLeast(1)
        this.currentLap = 1
        lastPos = null
        if (waypoints.isNotEmpty()) {
            centerLat = waypoints.map { it.latitude }.average()
        }
        prepareCurrentSegment()

        running = true
        handler.post(tickRunnable)
        return true
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tickRunnable)
        val lm = locationManager ?: return
        for (provider in ALL_PROVIDERS) {
            try {
                lm.setTestProviderEnabled(provider, false)
            } catch (_: Throwable) {
            }
            try {
                lm.removeTestProvider(provider)
            } catch (_: Throwable) {
            }
        }
        locationManager = null
    }

    private fun prepareCurrentSegment() {
        if (segmentIndex >= waypoints.size - 1) return
        val a = waypoints[segmentIndex]
        val b = waypoints[segmentIndex + 1]
        segmentStartDistanceKm = totalDistanceKm
        segmentDistanceKm = haversineKm(
            a.latitude, a.longitude,
            b.latitude, b.longitude
        )
        // 如果两个航点距离为 0（坐标相同），直接跳过该段
        if (segmentDistanceKm < 0.0001) {
            segmentIndex++
            if (segmentIndex < waypoints.size - 1) {
                prepareCurrentSegment()
            }
            return
        }
        segmentProgressKm = 0.0
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return

            val currentPace = waypoints[segmentIndex].paceSecPerKm.coerceAtLeast(1)
            val speedMetersPerSec = 1000.0 / currentPace

            val stepKm = speedMetersPerSec / 1000.0
            totalElapsedSec += 1
            totalDistanceKm += stepKm
            segmentProgressKm += stepKm

            if (segmentProgressKm >= segmentDistanceKm && segmentIndex < waypoints.size - 1) {
                segmentIndex++
                if (segmentIndex >= waypoints.size - 1) {
                    // 整圈完成
                    val remaining = lapCount - currentLap
                    if (remaining > 0) {
                        // 还有剩余圈数 → 回到起点继续
                        currentLap++
                        segmentIndex = 0
                        segmentProgressKm = 0.0
                        prepareCurrentSegment()
                        listener?.onLapFinished(currentLap - 1, remaining)
                        // 通知栏仍显示当前圈进度
                    } else {
                        // 所有圈完成 → 真正结束
                        val last = waypoints.last()
                        val pos = LatLng(last.latitude, last.longitude)
                        pushMockLocation(pos, speedMetersPerSec, 0f)
                        listener?.onUpdate(
                            segmentIndex - 1, pos, totalDistanceKm, totalSteps, 0
                        )
                        listener?.onFinish(totalDistanceKm, totalElapsedSec)
                        stop()
                        return
                    }
                } else {
                    prepareCurrentSegment()
                }
            }

            val a = waypoints[segmentIndex]
            val b = waypoints[segmentIndex + 1]
            val ratio = if (segmentDistanceKm > 0) segmentProgressKm / segmentDistanceKm else 1.0
            val base = pointAlongSegment(a, b, ratio.coerceIn(0.0, 1.0))

            // 使用用户配置的 jitterMeters（米），换算成度数后随机抖动 ±50% ~ 100%
            val jitterLatDeg = metersToLatDeg(jitterMeters)
            val jitterLngDeg = metersToLngDeg(jitterMeters)
            val jitterLat = jitterLatDeg * Random.nextDouble(0.5, 1.0) * if (Random.nextBoolean()) 1 else -1
            val jitterLng = jitterLngDeg * Random.nextDouble(0.5, 1.0) * if (Random.nextBoolean()) 1 else -1
            val current = LatLng(base.latitude + jitterLat, base.longitude + jitterLng)

            val bearingDeg = bearing(
                a.latitude, a.longitude,
                b.latitude, b.longitude
            ).toFloat()

            pushMockLocation(current, speedMetersPerSec, bearingDeg)

            val singleLapKm = totalRouteKm()
            val totalRouteKmAllLaps = singleLapKm * lapCount
            val remainingKm = (totalRouteKmAllLaps - totalDistanceKm).coerceAtLeast(0.0)
            val eta = (remainingKm * currentPace).toInt()
            // 步频累计：用浮点累加避免低步频时取整偏差
            // cadence=180 → 3步/秒; cadence=60 → 1步/秒; cadence=90 → 1.5步/秒(交替1和2)
            stepsAccumulator += cadence / 60.0
            val stepsThisTick = stepsAccumulator.toInt()
            if (stepsThisTick > 0) {
                totalSteps += stepsThisTick
                stepsAccumulator -= stepsThisTick
            }
            listener?.onUpdate(segmentIndex, current, totalDistanceKm, totalSteps, eta)

            handler.postDelayed(this, 1000L)
        }
    }

    private fun totalRouteKm(): Double {
        var total = 0.0
        for (i in 0 until waypoints.size - 1) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            total += haversineKm(a.latitude, a.longitude, b.latitude, b.longitude)
        }
        return total
    }

    private fun pointAlongSegment(a: Waypoint, b: Waypoint, ratio: Double): LatLng {
        val lat = a.latitude + (b.latitude - a.latitude) * ratio
        val lng = a.longitude + (b.longitude - a.longitude) * ratio
        return LatLng(lat, lng)
    }

    private fun pushMockLocation(latLng: LatLng, speedMps: Double, bearing: Float) {
        val lm = locationManager ?: return
        val elapsedMs = SystemClock.elapsedRealtime()
        val timeMs = System.currentTimeMillis()

        // 将 GCJ-02（高德坐标）转为 WGS-84（GPS 坐标）
        // 这样运动 App 读取 GPS 后再转回 GCJ-02 显示时，位置就和地图上选的一致
        val wgs84 = gcj02ToWgs84(latLng.latitude, latLng.longitude)
        val wgsLat = wgs84[0]
        val wgsLng = wgs84[1]

        for (provider in ALL_PROVIDERS) {
            try {
                val loc = Location(provider).apply {
                    latitude = wgsLat
                    longitude = wgsLng
                    accuracy = 3.0f       // 3 米精度，运动 App 可接受范围
                    speed = speedMps.toFloat()
                    this.bearing = bearing
                    altitude = 30.0      // 合理默认海拔，避免运动 App 拒绝 0 值
                    time = timeMs
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                        this.elapsedRealtimeNanos = elapsedMs * 1_000_000L
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        try {
                            this.bearingAccuracyDegrees = 15.0f
                            this.speedAccuracyMetersPerSecond = 0.5f
                            this.verticalAccuracyMeters = 5.0f
                        } catch (_: Throwable) {
                        }
                    }
                    // 设置 extras 中的卫星数量，增加可信度
                    extras = android.os.Bundle().apply {
                        putInt("satellites", 12)
                    }
                }
                lm.setTestProviderLocation(provider, loc)
            } catch (_: Throwable) {
                // 某些 provider 可能没注册成功，静默忽略
            }
        }
        lastPos = latLng
    }

    companion object {

        // ====== GCJ-02 → WGS-84 坐标转换 ======
        // 中国地图偏移修正：高德地图使用 GCJ-02 坐标系，Android GPS 使用 WGS-84
        // 推送模拟位置前必须将 GCJ-02 转回 WGS-84，否则运动 App 显示位置会偏移

        private const val PI = 3.1415926535897932384626
        private const val A = 6378245.0  // 长半轴
        private const val EE = 0.00669342162296594323  // 扁率

        val ALL_PROVIDERS = arrayOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            "fused"
        )

        /**
         * 注册模拟 provider（静态方法，供 GpsSimulator 和 JoystickSimulator 共用）
         * 策略：先 addTestProvider → 若 "already exists" → removeTestProvider → 再 addTestProvider
         */
        fun tryRegisterProviderStatic(
            lm: LocationManager?,
            provider: String,
            errors: StringBuilder
        ): Boolean {
            if (lm == null) {
                errors.append("[$provider: LocationManager 为 null] ")
                return false
            }

            val paramSets = listOf(
                booleanArrayOf(false, false, false, false, true, true, true),
                booleanArrayOf(false, false, false, false, false, true, true),
                booleanArrayOf(false, false, false, false, false, false, false)
            )
            val powerAccuracyPairs = listOf(
                Pair(android.location.Criteria.POWER_MEDIUM, android.location.Criteria.ACCURACY_FINE),
                Pair(0, android.location.Criteria.ACCURACY_FINE),
                Pair(0, 0)
            )

            for (i in paramSets.indices) {
                val p = paramSets[i]
                val (power, accuracy) = powerAccuracyPairs[i]
                try {
                    lm.addTestProvider(provider, p[0], p[1], p[2], p[3], p[4], p[5], p[6], power, accuracy)
                    try { lm.setTestProviderEnabled(provider, true) } catch (_: Throwable) {}
                    return true
                } catch (_: IllegalArgumentException) {
                    try { lm.removeTestProvider(provider) } catch (_: Throwable) {}
                    try {
                        lm.addTestProvider(provider, p[0], p[1], p[2], p[3], p[4], p[5], p[6], power, accuracy)
                        try { lm.setTestProviderEnabled(provider, true) } catch (_: Throwable) {}
                        return true
                    } catch (_: Throwable) { continue }
                } catch (_: Throwable) { continue }
            }
            errors.append("[$provider: 所有参数组合均失败] ")
            return false
        }

        private fun outOfChina(lat: Double, lng: Double): Boolean {
            return lng !in 72.004..137.8347 || lat !in 0.8293..55.8271
        }

        private fun transformLat(x: Double, y: Double): Double {
            var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
            ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
            ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
            ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
            return ret
        }

        private fun transformLng(x: Double, y: Double): Double {
            var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
            ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
            ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
            ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
            return ret
        }

        /** GCJ-02 转 WGS-84 */
        fun gcj02ToWgs84(gcjLat: Double, gcjLng: Double): DoubleArray {
            if (outOfChina(gcjLat, gcjLng)) return doubleArrayOf(gcjLat, gcjLng)
            var dLat = transformLat(gcjLng - 105.0, gcjLat - 35.0)
            var dLng = transformLng(gcjLng - 105.0, gcjLat - 35.0)
            val radLat = gcjLat / 180.0 * PI
            var magic = sin(radLat)
            magic = 1 - EE * magic * magic
            val sqrtMagic = sqrt(magic)
            dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
            dLng = (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
            return doubleArrayOf(gcjLat - dLat, gcjLng - dLng)
        }

        fun canMockLocation(context: Context): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        appOps.unsafeCheckOpNoThrow(
                            android.app.AppOpsManager.OPSTR_MOCK_LOCATION,
                            android.os.Process.myUid(),
                            context.packageName
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        appOps.checkOpNoThrow(
                            android.app.AppOpsManager.OPSTR_MOCK_LOCATION,
                            android.os.Process.myUid(),
                            context.packageName
                        )
                    }
                    mode == android.app.AppOpsManager.MODE_ALLOWED
                } else {
                    @Suppress("DEPRECATION")
                    Settings.Secure.getInt(
                        context.contentResolver,
                        Settings.Secure.ALLOW_MOCK_LOCATION, 0
                    ) == 1
                }
            } catch (_: Throwable) {
                false
            }
        }

        fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0
            val lat1R = Math.toRadians(lat1)
            val lat2R = Math.toRadians(lat2)
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                    cos(lat1R) * cos(lat2R) * sin(dLon / 2).pow(2)
            val c = 2 * asin(sqrt(a))
            return r * c
        }

        fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val lat1R = Math.toRadians(lat1)
            val lat2R = Math.toRadians(lat2)
            val dLon = Math.toRadians(lon2 - lon1)
            val y = sin(dLon) * cos(lat2R)
            val x = cos(lat1R) * sin(lat2R) -
                    sin(lat1R) * cos(lat2R) * cos(dLon)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        fun pointAtDistance(lat: Double, lon: Double, bearingDeg: Double, distanceKm: Double): LatLng {
            val r = 6371.0
            val latR = Math.toRadians(lat)
            val lonR = Math.toRadians(lon)
            val brngR = Math.toRadians(bearingDeg)
            val dOverR = distanceKm / r
            val newLatR = asin(
                sin(latR) * cos(dOverR) +
                        cos(latR) * sin(dOverR) * cos(brngR)
            )
            val newLonR = lonR + atan2(
                sin(brngR) * sin(dOverR) * cos(latR),
                cos(dOverR) - sin(latR) * sin(newLatR)
            )
            return LatLng(Math.toDegrees(newLatR), Math.toDegrees(newLonR))
        }
    }
}
