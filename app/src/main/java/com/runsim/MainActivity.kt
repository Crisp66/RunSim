package com.runsim

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.app.AlertDialog
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.amap.api.location.AMapLocation
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationListener
import com.amap.api.maps.AMap
import com.amap.api.maps.AMapOptions
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions

class MainActivity : AppCompatActivity(), AMapLocationListener {

    private lateinit var mapView: MapView
    private lateinit var aMap: AMap
    private lateinit var containerWaypoints: LinearLayout
    private lateinit var tvStats: TextView
    private lateinit var btnStart: Button
    private lateinit var btnSettings: View
    private lateinit var btnPreset: View
    private lateinit var btnMode: Button
    private lateinit var btnLocate: View

    private var locationClient: AMapLocationClient? = null
    private val waypoints: MutableList<Waypoint> = mutableListOf()
    private val markers: MutableList<Marker> = mutableListOf()
    private var polyline: Polyline? = null
    private var firstLocation = true
    private lateinit var prefs: SharedPreferences
    private var joystickStartMarker: Marker? = null

    private var cadence: Int = 180
    private var defaultPace: Int = 300
    private var jitterMeters: Double = 0.5
    private var mode: String = "noroot"
    private var wakeLockEnabled: Boolean = false
    private var uniformPaceEnabled: Boolean = false
    private var lapCount: Int = 1
    private var joystickPace: Int = 300

    // 模拟状态
    private var isSimulating = false

    // 模式：waypoint=航点模式, joystick=摇杆模式
    private var simMode: String = "waypoint"

    // 摇杆模式相关
    private var joystickOverlay: JoystickOverlay? = null
    private var joystickSimulator: JoystickSimulator? = null
    private var lastKnownLat: Double = 39.9042
    private var lastKnownLng: Double = 116.4074

    companion object {
        private const val REQ_PERMS = 100
        private const val REQ_OVERLAY = 101
        private const val REQ_PRESET = 102
        private const val MAX_POINTS = 20
        private const val PREFS_NAME = "runsim_prefs"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            MapsInitializer.updatePrivacyShow(this, true, true)
            MapsInitializer.updatePrivacyAgree(this, true)
        } catch (t: Throwable) {
            Toast.makeText(this, "隐私合规调用失败: ${t.message}", Toast.LENGTH_LONG).show()
        }

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        loadSettings()

        setContentView(R.layout.activity_main)

        mapView = findViewById(R.id.map_view)
        containerWaypoints = findViewById(R.id.container_waypoints)
        tvStats = findViewById(R.id.tv_stats)
        btnStart = findViewById(R.id.btn_start)
        btnSettings = findViewById(R.id.btn_settings)
        btnPreset = findViewById(R.id.btn_preset)
        btnMode = findViewById(R.id.btn_mode)
        btnLocate = findViewById(R.id.btn_locate)

        mapView.onCreate(savedInstanceState)
        try {
            aMap = mapView.map
            val uiSettings = aMap.uiSettings
            uiSettings.isZoomControlsEnabled = true
            uiSettings.isCompassEnabled = true
            uiSettings.setLogoPosition(AMapOptions.LOGO_POSITION_BOTTOM_RIGHT)
            uiSettings.isMyLocationButtonEnabled = false  // 禁用内置定位按钮，用自定义按钮代替
            aMap.mapType = AMap.MAP_TYPE_NORMAL
        } catch (t: Throwable) {
            Toast.makeText(this, "地图初始化失败: ${t.message}", Toast.LENGTH_LONG).show()
        }

        aMap.setOnMapLongClickListener { latLng ->
            if (simMode == "waypoint") {
                if (waypoints.size < MAX_POINTS) {
                    addWaypoint(latLng.latitude, latLng.longitude, defaultPace)
                } else {
                    Toast.makeText(this, "最多 $MAX_POINTS 个点", Toast.LENGTH_SHORT).show()
                }
            }
        }

        aMap.setOnMapClickListener { latLng ->
            if (simMode == "joystick") {
                setJoystickStartPoint(latLng.latitude, latLng.longitude)
            }
        }

        aMap.setOnMarkerClickListener { marker ->
            aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(marker.position, 16f))
            true
        }

        btnStart.setOnClickListener { toggleSimulation() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnPreset.setOnClickListener { openPresetPage() }
        btnMode.setOnClickListener { toggleSimMode() }
        btnLocate.setOnClickListener { moveToCurrentPosition() }

        updateModeUI()
        updateSimButton()
        checkPermissionsAndInit()
    }

    // —— 模拟开始/停止切换 ——
    private fun toggleSimulation() {
        if (isSimulating) {
            stopSimulation()
        } else {
            startSimulation()
        }
    }

    private fun updateSimButton() {
        if (isSimulating) {
            btnStart.text = "停止"
            btnStart.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.button_stop)
            )
        } else {
            btnStart.text = "开始"
            btnStart.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.button_start)
            )
        }
    }

    // —— 定位按钮 ——
    private fun moveToCurrentPosition() {
        val pos = if (isSimulating && simMode == "joystick") {
            joystickSimulator?.getCurrentPosition()
        } else {
            null
        }
        if (pos != null) {
            aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(pos, 16f))
        } else if (lastKnownLat != 0.0 || lastKnownLng != 0.0) {
            aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(
                LatLng(lastKnownLat, lastKnownLng), 16f))
        }
    }

    // —— 模式切换 ——
    private fun toggleSimMode() {
        if (isSimulating) {
            Toast.makeText(this, "请先停止模拟", Toast.LENGTH_SHORT).show()
            return
        }
        simMode = if (simMode == "waypoint") "joystick" else "waypoint"
        updateModeUI()
    }

    private fun updateModeUI() {
        if (simMode == "joystick") {
            btnMode.text = "航点"
            btnMode.setBackgroundColor(ContextCompat.getColor(this, android.R.color.holo_orange_dark))
            tvStats.text = "摇杆模式：点击地图选起点，拖动摇杆控制方向\n配速: ${joystickPace / 60}'${joystickPace % 60}\"/km"
            containerWaypoints.removeAllViews()
        } else {
            btnMode.text = "摇杆"
            btnMode.setBackgroundColor(ContextCompat.getColor(this, R.color.primary))
            joystickStartMarker?.remove()
            joystickStartMarker = null
            updateStats()
            rebuildWaypointList()
        }
    }

    // —— 摇杆起点设置 ——
    private fun setJoystickStartPoint(lat: Double, lng: Double) {
        lastKnownLat = lat
        lastKnownLng = lng
        joystickStartMarker?.remove()
        joystickStartMarker = aMap.addMarker(
            MarkerOptions()
                .position(LatLng(lat, lng))
                .title("摇杆起点")
                .snippet(String.format("%.6f, %.6f", lat, lng))
        )
        tvStats.text = "起点已设置: ${String.format("%.5f, %.5f", lat, lng)}\n配速: ${joystickPace / 60}'${joystickPace % 60}\"/km\n点击「开始」启动摇杆模拟"
        Toast.makeText(this, "起点已设置，点击开始启动摇杆", Toast.LENGTH_SHORT).show()
    }

    // —— 预设页面 ——
    private fun openPresetPage() {
        if (isSimulating) {
            Toast.makeText(this, "请先停止模拟", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, PresetActivity::class.java)
        intent.putExtra("mode", simMode)
        intent.putExtra("cadence", cadence)
        intent.putExtra("defaultPace", defaultPace)
        intent.putExtra("lapCount", lapCount)
        intent.putExtra("jitterMeters", jitterMeters)
        intent.putExtra("joystickPace", joystickPace)
        intent.putExtra("lastKnownLat", lastKnownLat)
        intent.putExtra("lastKnownLng", lastKnownLng)
        intent.putExtra("simMode", mode)
        intent.putExtra("wakeLockEnabled", wakeLockEnabled)
        intent.putExtra("uniformPaceEnabled", uniformPaceEnabled)
        intent.putExtra("waypoints", ArrayList(waypoints))
        startActivityForResult(intent, REQ_PRESET)
    }

    private fun loadPreset(presetMode: String, index: Int) {
        val key = if (presetMode == "waypoint") "wp_preset_$index" else "js_preset_$index"
        val json = prefs.getString(key, null) ?: return
        try {
            val obj = org.json.JSONObject(json)
            if (presetMode == "waypoint") {
                val wpArray = obj.getJSONArray("waypoints")
                waypoints.clear()
                for (i in 0 until wpArray.length()) {
                    val wpObj = wpArray.getJSONObject(i)
                    waypoints.add(Waypoint(
                        wpObj.getDouble("latitude"),
                        wpObj.getDouble("longitude"),
                        wpObj.getInt("paceSecPerKm"),
                        wpObj.optString("name", "").takeIf { it.isNotEmpty() }
                    ))
                }
                cadence = obj.getInt("cadence")
                defaultPace = obj.getInt("defaultPace")
                lapCount = obj.getInt("lapCount")
                jitterMeters = obj.getDouble("jitterMeters")
                mode = obj.getString("mode")
                wakeLockEnabled = obj.getBoolean("wakeLockEnabled")
                uniformPaceEnabled = obj.getBoolean("uniformPaceEnabled")
                saveSettings()
                simMode = "waypoint"
                updateModeUI()
                rebuildMapAndList()
            } else {
                lastKnownLat = obj.getDouble("startLat")
                lastKnownLng = obj.getDouble("startLng")
                joystickPace = obj.getInt("joystickPace")
                cadence = obj.getInt("cadence")
                jitterMeters = obj.getDouble("jitterMeters")
                mode = obj.getString("mode")
                wakeLockEnabled = obj.getBoolean("wakeLockEnabled")
                saveSettings()
                simMode = "joystick"
                updateModeUI()
                setJoystickStartPoint(lastKnownLat, lastKnownLng)
            }
            Toast.makeText(this, "已加载预设", Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(this, "预设数据损坏: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // —— 设置相关 ——
    private fun loadSettings() {
        cadence = prefs.getInt("cadence", 180).coerceIn(30, 300)
        defaultPace = prefs.getInt("defaultPace", 300).coerceIn(60, 6000)
        jitterMeters = prefs.getFloat("jitterMeters", 0.5f).toDouble().coerceIn(0.0, 10.0)
        mode = prefs.getString("mode", "noroot") ?: "noroot"
        wakeLockEnabled = prefs.getBoolean("wakeLock", false)
        uniformPaceEnabled = prefs.getBoolean("uniformPace", false)
        lapCount = prefs.getInt("lapCount", 1).coerceAtLeast(1)
        joystickPace = prefs.getInt("joystickPace", 300).coerceIn(60, 6000)
    }

    private fun saveSettings() {
        prefs.edit().apply {
            putInt("cadence", cadence)
            putInt("defaultPace", defaultPace)
            putInt("lapCount", lapCount)
            putFloat("jitterMeters", jitterMeters.toFloat())
            putString("mode", mode)
            putBoolean("wakeLock", wakeLockEnabled)
            putBoolean("uniformPace", uniformPaceEnabled)
            putInt("joystickPace", joystickPace)
            apply()
        }
    }

    private fun showSettingsDialog() {
        val dlgView = layoutInflater.inflate(R.layout.dialog_settings, null)
        val etCadence = dlgView.findViewById<EditText>(R.id.et_cadence)
        val etDefaultPace = dlgView.findViewById<EditText>(R.id.et_default_pace)
        val etLaps = dlgView.findViewById<EditText>(R.id.et_laps)
        val etJitter = dlgView.findViewById<EditText>(R.id.et_jitter)
        val etJoystickPace = dlgView.findViewById<EditText>(R.id.et_joystick_pace)
        val rgMode = dlgView.findViewById<RadioGroup>(R.id.rg_mode)
        @Suppress("UNUSED_VARIABLE")
        val rbNoroot = dlgView.findViewById<RadioButton>(R.id.rb_noroot)
        @Suppress("UNUSED_VARIABLE")
        val rbRoot = dlgView.findViewById<RadioButton>(R.id.rb_root)
        val switchWake = dlgView.findViewById<Switch>(R.id.switch_wakelock)
        val switchUniform = dlgView.findViewById<Switch>(R.id.switch_uniform_pace)
        val btnClearWp = dlgView.findViewById<Button>(R.id.btn_clear_waypoints)
        val btnOpenDev = dlgView.findViewById<Button>(R.id.btn_open_dev_options)

        etCadence.setText(cadence.toString())
        etDefaultPace.setText(defaultPace.toString())
        etLaps.setText(lapCount.toString())
        etJitter.setText(jitterMeters.toString())
        etJoystickPace.setText(joystickPace.toString())
        switchWake.isChecked = wakeLockEnabled
        switchUniform.isChecked = uniformPaceEnabled
        if (mode == "root") {
            rgMode.check(R.id.rb_root)
        } else {
            rgMode.check(R.id.rb_noroot)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dlgView)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.setOnClickListener {
                val c = etCadence.text.toString().toIntOrNull() ?: 180
                val p = etDefaultPace.text.toString().toIntOrNull() ?: 300
                val l = etLaps.text.toString().toIntOrNull() ?: 1
                val j = etJitter.text.toString().toDoubleOrNull() ?: 0.5
                val jp = etJoystickPace.text.toString().toIntOrNull() ?: 300
                val m = when (rgMode.checkedRadioButtonId) {
                    R.id.rb_root -> "root"
                    else -> "noroot"
                }

                cadence = c.coerceIn(30, 300)
                defaultPace = p.coerceIn(60, 6000)
                lapCount = l.coerceAtLeast(1)
                jitterMeters = j.coerceIn(0.0, 10.0)
                mode = m
                wakeLockEnabled = switchWake.isChecked
                uniformPaceEnabled = switchUniform.isChecked
                joystickPace = jp.coerceIn(60, 6000)

                saveSettings()

                if (uniformPaceEnabled) {
                    for (i in waypoints.indices) {
                        waypoints[i] = waypoints[i].copy(paceSecPerKm = defaultPace)
                    }
                    rebuildMapAndList()
                }
                if (simMode == "joystick") {
                    updateModeUI()
                }
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        btnClearWp.setOnClickListener {
            waypoints.clear()
            rebuildMapAndList()
            Toast.makeText(this, "已清空所有航点", Toast.LENGTH_SHORT).show()
        }
        btnOpenDev.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(this, "无法打开开发者选项，请手动打开", Toast.LENGTH_LONG).show()
            }
        }

        dialog.show()
    }

    private fun checkPermissionsAndInit() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            initLocation()
        } else {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                initLocation()
            } else {
                Toast.makeText(this, "需要定位权限", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun initLocation() {
        try {
            aMap.setMyLocationEnabled(true)
            val myLocationStyle = com.amap.api.maps.model.MyLocationStyle()
            myLocationStyle.myLocationType(com.amap.api.maps.model.MyLocationStyle.LOCATION_TYPE_FOLLOW)
            myLocationStyle.showMyLocation(true)
            myLocationStyle.interval(3000)
            aMap.myLocationStyle = myLocationStyle

            locationClient = AMapLocationClient(applicationContext)
            locationClient?.setLocationListener(this)
            val option = com.amap.api.location.AMapLocationClientOption()
            option.isOnceLocation = false
            option.locationMode = com.amap.api.location.AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
            option.isGpsFirst = true
            option.httpTimeOut = 15000
            option.interval = 3000
            locationClient?.setLocationOption(option)
            locationClient?.startLocation()
        } catch (e: Throwable) {
            Toast.makeText(this, "定位初始化失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onLocationChanged(loc: AMapLocation?) {
        if (loc != null && loc.errorCode == 0) {
            lastKnownLat = loc.latitude
            lastKnownLng = loc.longitude
            if (firstLocation) {
                firstLocation = false
                val latLng = LatLng(loc.latitude, loc.longitude)
                aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(latLng, 15f))
            }
        }
    }

    // —— 悬浮窗权限检查 ——
    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, REQ_OVERLAY)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OVERLAY) {
            if (checkOverlayPermission()) {
                startJoystickSimulation()
            } else {
                Toast.makeText(this, "需要悬浮窗权限才能使用摇杆模式", Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == REQ_PRESET && resultCode == RESULT_OK) {
            val presetMode = data?.getStringExtra("presetMode") ?: return
            val presetIndex = data.getIntExtra("presetIndex", -1)
            if (presetIndex >= 0) {
                loadPreset(presetMode, presetIndex)
            }
        }
    }

    // —— 航点管理 ——
    private fun addWaypoint(lat: Double, lng: Double, pace: Int) {
        waypoints.add(Waypoint(lat, lng, pace, null))
        rebuildMapAndList()
    }

    private fun removeWaypoint(index: Int) {
        if (index >= waypoints.size) return
        waypoints.removeAt(index)
        rebuildMapAndList()
    }

    private fun updateWaypointPace(index: Int, newPace: Int) {
        if (index >= waypoints.size) return
        val wp = waypoints[index]
        waypoints[index] = wp.copy(paceSecPerKm = newPace)
        updateStats()
    }

    private fun rebuildMapAndList() {
        markers.forEach { it.remove() }
        markers.clear()
        polyline?.remove()
        polyline = null

        for ((i, wp) in waypoints.withIndex()) {
            val pos = LatLng(wp.latitude, wp.longitude)
            val label = when (i) {
                0 -> "起点"
                waypoints.size - 1 -> "终点"
                else -> "途经点${i}"
            }
            val marker = aMap.addMarker(
                MarkerOptions()
                    .position(pos)
                    .title(label)
                    .snippet("${String.format("%.6f", wp.latitude)}, ${String.format("%.6f", wp.longitude)}")
            )
            markers.add(marker)
        }

        if (waypoints.size >= 2) {
            val points = waypoints.map { LatLng(it.latitude, it.longitude) }
            polyline = aMap.addPolyline(
                PolylineOptions()
                    .addAll(points)
                    .width(8f)
                    .color(android.graphics.Color.parseColor("#FF1976D2"))
                    .geodesic(true)
            )
        }

        rebuildWaypointList()
        updateStats()
    }

    private fun rebuildWaypointList() {
        containerWaypoints.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for ((i, wp) in waypoints.withIndex()) {
            val row = inflater.inflate(R.layout.item_waypoint, containerWaypoints, false)

            val label = when (i) {
                0 -> "起点"
                waypoints.size - 1 -> "终点"
                else -> "途经点${i}"
            }
            row.findViewById<TextView>(R.id.tv_waypoint_label).text = label
            row.findViewById<TextView>(R.id.tv_waypoint_coords).text =
                String.format("%.4f, %.4f", wp.latitude, wp.longitude)

            val etPace = row.findViewById<EditText>(R.id.et_pace)
            etPace.setText(wp.paceSecPerKm.toString())
            etPace.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.toIntOrNull() ?: return
                    if (v in 60..6000) {
                        updateWaypointPace(i, v)
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })

            row.findViewById<View>(R.id.btn_delete_waypoint).setOnClickListener {
                removeWaypoint(i)
            }

            containerWaypoints.addView(row)
        }
    }

    private fun updateStats() {
        if (simMode == "joystick") {
            tvStats.text = "摇杆模式：点击地图选起点，拖动摇杆控制方向\n配速: ${joystickPace / 60}'${joystickPace % 60}\"/km"
            return
        }
        if (waypoints.size < 2) {
            tvStats.text = "长按地图添加起点和终点\n支持最多 $MAX_POINTS 个点"
            return
        }
        var totalKm = 0.0
        var totalSec = 0
        for (i in 0 until waypoints.size - 1) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val km = GpsSimulator.haversineKm(a.latitude, a.longitude, b.latitude, b.longitude)
            totalKm += km
            totalSec += (km * a.paceSecPerKm).toInt()
        }
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        val timeStr = if (h > 0) String.format("%d时%02d分%02d秒", h, m, s)
        else if (m > 0) String.format("%d分%02d秒", m, s)
        else String.format("%d秒", s)
        tvStats.text = String.format("总距离: %.3f 公里\n预计用时: %s", totalKm, timeStr)
    }

    // —— 模拟控制 ——
    private fun startSimulation() {
        if (simMode == "joystick") {
            startJoystickSimulation()
        } else {
            startWaypointSimulation()
        }
    }

    private fun startWaypointSimulation() {
        if (waypoints.size < 2) {
            Toast.makeText(this, "至少需要 2 个航点，长按地图添加", Toast.LENGTH_LONG).show()
            return
        }
        if (!GpsSimulator.canMockLocation(this)) {
            AlertDialog.Builder(this)
                .setTitle("未开启模拟位置")
                .setMessage("请在 开发者选项 → 选择模拟位置信息应用 中，选择 RunSim。\n\n点击【打开开发者选项】进入设置")
                .setPositiveButton("打开开发者选项") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    } catch (_: Throwable) {
                        Toast.makeText(this, "无法自动打开，请手动打开系统设置 → 开发者选项", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("知道了", null)
                .show()
            return
        }
        if (uniformPaceEnabled) {
            for (i in waypoints.indices) {
                waypoints[i] = waypoints[i].copy(paceSecPerKm = defaultPace)
            }
        }
        val intent = Intent(this, RunSimService::class.java)
        intent.action = RunSimService.ACTION_START
        intent.putExtra(RunSimService.EXTRA_WAYPOINTS, ArrayList(waypoints))
        intent.putExtra(RunSimService.EXTRA_CADENCE, cadence)
        intent.putExtra(RunSimService.EXTRA_JITTER, jitterMeters.toFloat())
        intent.putExtra(RunSimService.EXTRA_LAPS, lapCount)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        try { aMap.setMyLocationEnabled(false) } catch (_: Throwable) {}
        isSimulating = true
        updateSimButton()
        Toast.makeText(
            this,
            "已启动航点模拟，下拉通知栏可查看实时坐标",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun startJoystickSimulation() {
        if (!checkOverlayPermission()) {
            AlertDialog.Builder(this)
                .setTitle("需要悬浮窗权限")
                .setMessage("摇杆模式需要悬浮窗权限才能显示摇杆控件。")
                .setPositiveButton("去设置") { _, _ -> requestOverlayPermission() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (!GpsSimulator.canMockLocation(this)) {
            AlertDialog.Builder(this)
                .setTitle("未开启模拟位置")
                .setMessage("请在 开发者选项 → 选择模拟位置信息应用 中，选择 RunSim。")
                .setPositiveButton("打开开发者选项") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    } catch (_: Throwable) {
                        Toast.makeText(this, "无法自动打开，请手动打开系统设置 → 开发者选项", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("知道了", null)
                .show()
            return
        }

        // 先创建摇杆悬浮窗（确保用户能看到摇杆）
        joystickOverlay = JoystickOverlay(this)
        joystickOverlay?.paceSecPerKm = joystickPace
        joystickOverlay?.listener = object : JoystickOverlay.JoystickListener {
            override fun onJoystickMove(angle: Double, strength: Float) {
                joystickSimulator?.updateJoystick(angle, strength)
            }
            override fun onJoystickRelease() {
                joystickSimulator?.updateJoystick(0.0, 0f)
            }
            override fun onDirectionLocked(angle: Double) {
                joystickSimulator?.setDirectionLocked(true)
            }
            override fun onDirectionUnlocked() {
                joystickSimulator?.setDirectionLocked(false)
            }
        }
        joystickOverlay?.show()

        // 启动前台服务
        val svcIntent = Intent(this, RunSimService::class.java)
        svcIntent.action = RunSimService.ACTION_JOYSTICK_START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }

        // 创建摇杆模拟器
        joystickSimulator = JoystickSimulator()
        val started = joystickSimulator?.start(
            context = this,
            startLat = lastKnownLat,
            startLng = lastKnownLng,
            paceSecPerKm = joystickPace,
            cadence = cadence,
            jitterMeters = jitterMeters,
            listener = object : JoystickSimulator.Listener {
                override fun onUpdate(currentLatLng: LatLng, distanceKm: Double, totalSteps: Int) {
                    runOnUiThread {
                        lastKnownLat = currentLatLng.latitude
                        lastKnownLng = currentLatLng.longitude
                        tvStats.text = String.format(
                            "摇杆模拟中\n%.5f, %.5f | %.2fkm | %d步",
                            currentLatLng.latitude, currentLatLng.longitude, distanceKm, totalSteps
                        )
                        // 移动相机跟随模拟位置
                        try {
                            aMap.animateCamera(CameraUpdateFactory.newLatLng(currentLatLng))
                        } catch (_: Throwable) {}
                    }
                }
                override fun onError(msg: String) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "摇杆模拟错误: $msg", Toast.LENGTH_LONG).show()
                        stopSimulation()
                    }
                }
            }
        ) ?: false

        if (!started) {
            Toast.makeText(this, "摇杆模拟启动失败，请检查模拟位置权限", Toast.LENGTH_LONG).show()
            joystickOverlay?.hide()
            joystickOverlay = null
            return
        }

        // 摇杆模式保持定位图层开启，让蓝点跟随模拟位置
        isSimulating = true
        updateSimButton()
        Toast.makeText(this, "摇杆模式已启动，拖动摇杆控制方向", Toast.LENGTH_LONG).show()
    }

    private fun stopSimulation() {
        if (simMode == "joystick") {
            stopJoystickSimulation()
        } else {
            stopWaypointSimulation()
        }
    }

    private fun stopWaypointSimulation() {
        val intent = Intent(this, RunSimService::class.java)
        intent.action = RunSimService.ACTION_STOP
        startService(intent)
        try { aMap.setMyLocationEnabled(true) } catch (_: Throwable) {}
        isSimulating = false
        updateSimButton()
        Toast.makeText(this, "已停止模拟", Toast.LENGTH_SHORT).show()
    }

    private fun stopJoystickSimulation() {
        joystickOverlay?.hide()
        joystickOverlay = null
        joystickSimulator?.stop()
        joystickSimulator = null

        val svcIntent = Intent(this, RunSimService::class.java)
        svcIntent.action = RunSimService.ACTION_STOP
        startService(svcIntent)

        try { aMap.setMyLocationEnabled(true) } catch (_: Throwable) {}
        isSimulating = false
        updateSimButton()
        updateModeUI()
        Toast.makeText(this, "已停止摇杆模拟", Toast.LENGTH_SHORT).show()
    }

    // —— 地图生命周期 ——
    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onDestroy() {
        joystickOverlay?.hide()
        joystickSimulator?.stop()
        mapView.onDestroy()
        locationClient?.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
