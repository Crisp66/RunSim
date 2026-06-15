package com.runsim

import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class PresetActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PRESET_MODE = "presetMode"
        const val EXTRA_PRESET_INDEX = "presetIndex"
        const val MAX_PRESETS = 5
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var containerPresets: LinearLayout
    private lateinit var btnTabWaypoint: Button
    private lateinit var btnTabJoystick: Button

    private var currentTab: String = "waypoint"

    // 当前设置（从 MainActivity 传入）
    private var cadence: Int = 180
    private var defaultPace: Int = 300
    private var lapCount: Int = 1
    private var jitterMeters: Double = 0.5
    private var joystickPace: Int = 300
    private var lastKnownLat: Double = 39.9042
    private var lastKnownLng: Double = 116.4074
    private var simMode: String = "noroot"
    private var wakeLockEnabled: Boolean = false
    private var uniformPaceEnabled: Boolean = false
    private var waypoints: ArrayList<Waypoint> = ArrayList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preset)

        prefs = getSharedPreferences("runsim_prefs", MODE_PRIVATE)

        // 读取当前设置
        cadence = intent.getIntExtra("cadence", 180)
        defaultPace = intent.getIntExtra("defaultPace", 300)
        lapCount = intent.getIntExtra("lapCount", 1)
        jitterMeters = intent.getDoubleExtra("jitterMeters", 0.5)
        joystickPace = intent.getIntExtra("joystickPace", 300)
        lastKnownLat = intent.getDoubleExtra("lastKnownLat", 39.9042)
        lastKnownLng = intent.getDoubleExtra("lastKnownLng", 116.4074)
        simMode = intent.getStringExtra("simMode") ?: "noroot"
        wakeLockEnabled = intent.getBooleanExtra("wakeLockEnabled", false)
        uniformPaceEnabled = intent.getBooleanExtra("uniformPaceEnabled", false)
        @Suppress("UNCHECKED_CAST")
        waypoints = intent.getSerializableExtra("waypoints") as? ArrayList<Waypoint> ?: ArrayList()

        containerPresets = findViewById(R.id.container_presets)
        btnTabWaypoint = findViewById(R.id.btn_tab_waypoint)
        btnTabJoystick = findViewById(R.id.btn_tab_joystick)

        // 根据当前模式设置初始标签
        currentTab = intent.getStringExtra("mode") ?: "waypoint"

        btnTabWaypoint.setOnClickListener {
            currentTab = "waypoint"
            updateTabUI()
            refreshPresetList()
        }
        btnTabJoystick.setOnClickListener {
            currentTab = "joystick"
            updateTabUI()
            refreshPresetList()
        }

        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_save_current).setOnClickListener { saveCurrentAsPreset() }

        updateTabUI()
        refreshPresetList()
    }

    private fun updateTabUI() {
        if (currentTab == "waypoint") {
            btnTabWaypoint.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor("#FF1976D2")
            )
            btnTabWaypoint.setTextColor(Color.WHITE)
            btnTabJoystick.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor("#FFE0E0E0")
            )
            btnTabJoystick.setTextColor(Color.parseColor("#FF666666"))
        } else {
            btnTabJoystick.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor("#FF1976D2")
            )
            btnTabJoystick.setTextColor(Color.WHITE)
            btnTabWaypoint.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor("#FFE0E0E0")
            )
            btnTabWaypoint.setTextColor(Color.parseColor("#FF666666"))
        }
    }

    private fun refreshPresetList() {
        containerPresets.removeAllViews()
        val inflater = LayoutInflater.from(this)

        for (i in 0 until MAX_PRESETS) {
            val key = if (currentTab == "waypoint") "wp_preset_$i" else "js_preset_$i"
            val json = prefs.getString(key, null)

            val row = inflater.inflate(R.layout.item_preset, containerPresets, false)
            val tvName = row.findViewById<TextView>(R.id.tv_preset_name)
            val tvInfo = row.findViewById<TextView>(R.id.tv_preset_info)
            val btnLoad = row.findViewById<Button>(R.id.btn_load_preset)
            val btnDelete = row.findViewById<Button>(R.id.btn_delete_preset)

            if (json != null) {
                try {
                    val obj = org.json.JSONObject(json)
                    val name = obj.getString("name")
                    tvName.text = name

                    if (currentTab == "waypoint") {
                        val wpCount = obj.getJSONArray("waypoints").length()
                        val laps = obj.getInt("lapCount")
                        tvInfo.text = "$wpCount 个航点 | ${laps} 圈 | 配速${obj.getInt("defaultPace")}s/km"
                    } else {
                        val lat = obj.getDouble("startLat")
                        val lng = obj.getDouble("startLng")
                        tvInfo.text = String.format("起点: %.4f, %.4f | 配速%ds/km", lat, lng, obj.getInt("joystickPace"))
                    }

                    btnLoad.visibility = View.VISIBLE
                    btnDelete.visibility = View.VISIBLE

                    val index = i
                    btnLoad.setOnClickListener { loadPreset(index) }
                    btnDelete.setOnClickListener { confirmDeletePreset(index, name) }
                    row.setOnClickListener { loadPreset(index) }
                } catch (_: Throwable) {
                    tvName.text = "预设 ${i + 1}（损坏）"
                    tvInfo.text = "数据异常"
                    btnDelete.visibility = View.VISIBLE
                    val index = i
                    btnDelete.setOnClickListener { deletePreset(index) }
                }
            } else {
                tvName.text = "预设 ${i + 1}（空）"
                tvInfo.text = "点击「保存当前」添加"
                val index = i
                row.setOnClickListener { saveCurrentAsPreset(index) }
            }

            containerPresets.addView(row)
        }
    }

    private fun saveCurrentAsPreset() {
        val prefix = if (currentTab == "waypoint") "wp_preset_" else "js_preset_"
        var emptyIndex = -1
        for (i in 0 until MAX_PRESETS) {
            if (prefs.getString("${prefix}${i}", null) == null) {
                emptyIndex = i
                break
            }
        }
        if (emptyIndex < 0) {
            showSlotPicker()
            return
        }
        saveCurrentAsPreset(emptyIndex)
    }

    private fun showSlotPicker() {
        val names = arrayOfNulls<String>(MAX_PRESETS)
        val prefix = if (currentTab == "waypoint") "wp_preset_" else "js_preset_"
        for (i in 0 until MAX_PRESETS) {
            val json = prefs.getString("${prefix}${i}", null)
            names[i] = if (json != null) {
                try { org.json.JSONObject(json).getString("name") } catch (_: Throwable) { "预设 ${i + 1}" }
            } else {
                "预设 ${i + 1}（空）"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("所有预设已满，选择覆盖哪个")
            .setItems(names) { _, which ->
                saveCurrentAsPreset(which)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun saveCurrentAsPreset(index: Int) {
        val et = EditText(this)
        et.hint = "输入预设名称"
        val defaultName = if (currentTab == "waypoint") "航点预设${index + 1}" else "摇杆预设${index + 1}"
        et.text = android.text.Editable.Factory.getInstance().newEditable(defaultName)
        AlertDialog.Builder(this)
            .setTitle("保存预设")
            .setView(et)
            .setPositiveButton("保存") { _, _ ->
                val name = et.text.toString().trim().ifEmpty { defaultName }
                savePresetData(index, name)
                refreshPresetList()
                Toast.makeText(this, "已保存: $name", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun savePresetData(index: Int, name: String) {
        val prefix = if (currentTab == "waypoint") "wp_preset_" else "js_preset_"

        if (currentTab == "waypoint") {
            val obj = org.json.JSONObject().apply {
                put("name", name)
                put("cadence", cadence)
                put("defaultPace", defaultPace)
                put("lapCount", lapCount)
                put("jitterMeters", jitterMeters)
                put("mode", simMode)
                put("wakeLockEnabled", wakeLockEnabled)
                put("uniformPaceEnabled", uniformPaceEnabled)
                val wpArray = org.json.JSONArray()
                for (wp in waypoints) {
                    wpArray.put(org.json.JSONObject().apply {
                        put("latitude", wp.latitude)
                        put("longitude", wp.longitude)
                        put("paceSecPerKm", wp.paceSecPerKm)
                        put("name", wp.name ?: "")
                    })
                }
                put("waypoints", wpArray)
            }
            prefs.edit().putString("${prefix}${index}", obj.toString()).apply()
        } else {
            val obj = org.json.JSONObject().apply {
                put("name", name)
                put("startLat", lastKnownLat)
                put("startLng", lastKnownLng)
                put("joystickPace", joystickPace)
                put("cadence", cadence)
                put("jitterMeters", jitterMeters)
                put("mode", simMode)
                put("wakeLockEnabled", wakeLockEnabled)
            }
            prefs.edit().putString("${prefix}${index}", obj.toString()).apply()
        }
    }

    private fun loadPreset(index: Int) {
        val result = Intent()
        result.putExtra(EXTRA_PRESET_MODE, currentTab)
        result.putExtra(EXTRA_PRESET_INDEX, index)
        setResult(RESULT_OK, result)
        finish()
    }

    private fun confirmDeletePreset(index: Int, name: String) {
        AlertDialog.Builder(this)
            .setTitle("删除预设")
            .setMessage("确定删除预设「$name」？")
            .setPositiveButton("删除") { _, _ ->
                deletePreset(index)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deletePreset(index: Int) {
        val prefix = if (currentTab == "waypoint") "wp_preset_" else "js_preset_"
        prefs.edit().remove("${prefix}${index}").apply()
        refreshPresetList()
        Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
    }
}
