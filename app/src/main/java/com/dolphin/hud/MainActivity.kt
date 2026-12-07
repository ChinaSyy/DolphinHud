package com.dolphin.hud

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/**
 * 旧手机当 HUD：横屏全屏黑底大数字，正向显示，放在仪表台上直接看。
 * 数据走蓝牙 SPP 由 BtClient 逐行推送，一行到达就刷一帧；超过 5 秒
 * 没收到带车速的行（或收到车机明确不含车速的行）立刻变灰显示 --。
 */
class MainActivity : Activity() {

    private lateinit var hudView: HudView
    private lateinit var prefs: SharedPreferences
    private var btClient: BtClient? = null

    @Volatile
    private var hasSpeed = false

    @Volatile
    private var lastSpeedAtElapsedMs = 0L

    @Volatile
    private var hasNav = false

    @Volatile
    private var lastNavAtElapsedMs = 0L

    private var thresholdKmh = DEFAULT_THRESHOLD_KMH
    private var staleTickerPosted = false

    @Volatile
    private var updateInfo: UpdateChecker.Info? = null

    @Volatile
    private var updateDownloading = false
    private var pendingInstallFile: File? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val staleTicker = object : Runnable {
        override fun run() {
            if (hasSpeed && SystemClock.elapsedRealtime() - lastSpeedAtElapsedMs > STALE_MS) {
                hasSpeed = false
                hudView.speedKmh = null
                hudView.socPct = null
                hudView.statusHint = "等待车机数据…"
                hudView.invalidate()
            }
            if (hasNav && SystemClock.elapsedRealtime() - lastNavAtElapsedMs > STALE_MS) {
                hasNav = false
                clearNavFields()
                hudView.invalidate()
            }
            mainHandler.postDelayed(this, STALE_TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        thresholdKmh = prefs.getInt(KEY_THRESHOLD, DEFAULT_THRESHOLD_KMH)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hudView = HudView(this).apply {
            overspeedThresholdKmh = thresholdKmh
            statusHint = "正在准备…"
            setOnLongClickListener {
                cycleThreshold()
                true
            }
            setOnClickListener {
                when {
                    !hasConnectPermission() -> openAppSettings()
                    updateInfo != null -> startUpdateDownload()
                    prefs.getString(KEY_MAC, null).isNullOrBlank() -> pickDevice()
                }
            }
        }
        // 右上角是设置入口（与长按调阈值、点屏幕更新互不冲突）。
        hudView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP &&
                event.x > v.width * 0.90f && event.y < v.height * 0.14f
            ) {
                showAmapSettingsDialog(this) {
                    startActivity(Intent(this, MapNavActivity::class.java))
                }
                true
            } else {
                false
            }
        }
        setContentView(hudView)
        enterImmersive()

        if (needsConnectPermission() && !hasConnectPermission()) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH)
        } else {
            startOrPick()
        }
        checkForUpdateOnce()
        if (prefs.getBoolean(KEY_MAP_MODE, false) &&
            !prefs.getString(KEY_AMAP_KEY, "").isNullOrBlank()
        ) {
            startActivity(Intent(this, MapNavActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        enterImmersive()
        // 用户刚从「允许安装未知应用」里回来就继续安装，不用再点一次。
        pendingInstallFile?.let { file ->
            pendingInstallFile = null
            if (file.exists()) installApk(file)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(staleTicker)
        staleTickerPosted = false
        btClient?.stop()
        btClient = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_BLUETOOTH) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startOrPick()
        } else {
            hudView.statusHint = "需要蓝牙连接权限：点一下屏幕去设置里允许"
            hudView.invalidate()
        }
    }

    private fun needsConnectPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun hasConnectPermission(): Boolean {
        if (!needsConnectPermission()) return true
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun startOrPick() {
        val mac = prefs.getString(KEY_MAC, null)
        if (mac.isNullOrBlank()) {
            pickDevice()
        } else {
            startClient(mac)
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickDevice() {
        val devices = runCatching {
            @Suppress("DEPRECATION")
            val adapter = BluetoothAdapter.getDefaultAdapter()
            adapter?.bondedDevices?.map { (it.name ?: "未知设备") to it.address }
                ?.sortedBy { it.first }
                ?.distinctBy { it.second }
                ?.toList()
        }.getOrNull().orEmpty()

        if (devices.isEmpty()) {
            hudView.statusHint = "未配对到车机：先在系统蓝牙里配对，点屏幕打开蓝牙设置"
            hudView.invalidate()
            return
        }
        hudView.statusHint = "请选择车机蓝牙"
        hudView.invalidate()
        val labels = devices.map { "${it.first}\n${it.second}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择车机蓝牙")
            .setItems(labels) { _, which ->
                val mac = devices[which].second
                prefs.edit().putString(KEY_MAC, mac).apply()
                startClient(mac)
            }
            .setNegativeButton("取消", null)
            .setPositiveButton("打开蓝牙设置") { _, _ -> openBluetoothSettings() }
            .show()
    }

    private fun startClient(mac: String) {
        btClient?.stop()
        hudView.statusHint = "正在连接车机…"
        hudView.invalidate()
        btClient = BtClient(
            macAddress = mac,
            onLine = { line -> handleLine(line) },
            onDisconnected = {
                mainHandler.post {
                    if (hasSpeed) {
                        hasSpeed = false
                        hasNav = false
                        clearNavFields()
                        hudView.speedKmh = null
                        hudView.socPct = null
                        hudView.statusHint = "蓝牙已断开，正在重连…"
                        hudView.invalidate()
                    }
                }
            }
        ).also { it.start() }
        if (!staleTickerPosted) {
            staleTickerPosted = true
            mainHandler.post(staleTicker)
        }
    }

    private fun handleLine(line: String) {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return
        mainHandler.post { applyLine(json) }
    }

    private fun applyLine(json: JSONObject) {
        if (json.has("speed") && !json.isNull("speed")) {
            val value = json.optDouble("speed", Double.NaN)
            if (value.isFinite()) {
                val speed = value.toFloat()
                hudView.speedKmh = speed
                hudView.overspeed = thresholdKmh > 0 && speed > thresholdKmh.toFloat()
                hasSpeed = true
                lastSpeedAtElapsedMs = SystemClock.elapsedRealtime()
                if (!updateDownloading) {
                    hudView.statusHint = updateInfo?.let {
                        "发现新版本 ${it.versionName}，点屏幕更新"
                    }
                }
            } else {
                showNoData()
            }
        } else {
            // 车机明确说当前没有车速（数据源已断），立刻变灰，不等超时。
            showNoData()
        }
        if (json.has("navArrow") && !json.isNull("navArrow")) {
            hudView.navArrow = json.optInt("navArrow")
            hudView.navSegDistM = json.optInt("segDist", 0).takeIf { it > 0 }
            hudView.navNextRoad = json.optString("nextRoad").ifBlank { null }
            hudView.navCurRoad = json.optString("curRoad").ifBlank { null }
            hudView.navSpeedLimit = json.optInt("speedLimit", 0).takeIf { it > 0 }
            hudView.navHeading = json.optInt("heading", -1).takeIf { it in 0..359 }
            hudView.navCameraDistM = json.optInt("cameraDist", 0).takeIf { it > 0 }
            hudView.navCameraSpeed = json.optInt("cameraSpeed", 0).takeIf { it > 0 }
            hudView.navNavigating = json.optInt("navType", 0) == 1
            hasNav = true
            lastNavAtElapsedMs = SystemClock.elapsedRealtime()
        }
        if (json.has("soc") && !json.isNull("soc")) {
            val soc = json.optDouble("soc", Double.NaN)
            hudView.socPct = if (soc.isFinite()) soc.toFloat() else null
        } else {
            hudView.socPct = null
        }
        hudView.invalidate()
    }

    /** 启动时在后台线程查一次清单；查不到或无新版都静默。 */
    private fun checkForUpdateOnce() {
        Thread {
            val info = UpdateChecker.fetchLatest() ?: return@Thread
            if (!UpdateChecker.isNewer(info, UpdateChecker.currentVersionCode(this))) return@Thread
            updateInfo = info
            mainHandler.post {
                if (!updateDownloading) {
                    hudView.statusHint = "发现新版本 ${info.versionName}，点屏幕更新"
                    hudView.invalidate()
                }
            }
        }.apply {
            isDaemon = true
            name = "hud-update-check"
            start()
        }
    }

    private fun startUpdateDownload() {
        val info = updateInfo ?: return
        if (updateDownloading) return
        updateDownloading = true
        hudView.statusHint = "正在下载更新…"
        hudView.invalidate()
        Thread {
            val dest = File(cacheDir, "DolphinHud-update.apk")
            val ok = UpdateChecker.download(info, dest) { percent ->
                mainHandler.post {
                    hudView.statusHint = "正在下载更新 $percent%"
                    hudView.invalidate()
                }
            }
            updateDownloading = false
            mainHandler.post {
                if (ok) {
                    hudView.statusHint = "下载完成，正在打开安装…"
                    hudView.invalidate()
                    pendingInstallFile = dest
                    installApk(dest)
                } else {
                    hudView.statusHint = "更新下载失败，点屏幕重试"
                    hudView.invalidate()
                }
            }
        }.apply {
            isDaemon = true
            name = "hud-update-download"
            start()
        }
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            pendingInstallFile = file
            hudView.statusHint = "请允许安装未知应用，返回后继续安装"
            hudView.invalidate()
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            return
        }
        val installed = runCatching {
            val uri = FileProvider.getUriForFile(
                this,
                "com.dolphin.hud.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        }.getOrDefault(false)
        if (!installed) {
            hudView.statusHint = "无法打开安装器，请在应用设置里允许安装未知应用"
            hudView.invalidate()
        }
    }

    private fun clearNavFields() {
        hudView.navArrow = null
        hudView.navSegDistM = null
        hudView.navNextRoad = null
        hudView.navCurRoad = null
        hudView.navSpeedLimit = null
        hudView.navNavigating = false
        hudView.navHeading = null
        hudView.navCameraDistM = null
        hudView.navCameraSpeed = null
    }

    private fun showNoData() {
        hasSpeed = false
        hasNav = false
        clearNavFields()
        hudView.speedKmh = null
        hudView.statusHint = "等待车机数据…"
    }

    private fun cycleThreshold() {
        val options = intArrayOf(60, 80, 100, 120, 150, 180, 0)
        val next = options.firstOrNull { it > thresholdKmh } ?: options.first()
        thresholdKmh = next
        prefs.edit().putInt(KEY_THRESHOLD, next).apply()
        hudView.overspeedThresholdKmh = next
        hudView.speedKmh?.let { hudView.overspeed = next > 0 && it > next.toFloat() }
        hudView.invalidate()
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun openBluetoothSettings() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }

    @Suppress("DEPRECATION")
    private fun enterImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    companion object {
        const val PREFS_NAME = "dolphin_hud"
        const val KEY_MAC = "mac"
        const val KEY_THRESHOLD = "threshold"
        const val KEY_AMAP_KEY = "amap_key"
        const val KEY_AMAP_SECRET = "amap_sec"
        const val KEY_MAP_MODE = "map_mode"
        const val DEFAULT_THRESHOLD_KMH = 120
        const val REQUEST_BLUETOOTH = 1001
        const val STALE_MS = 5_000L
        const val STALE_TICK_MS = 250L

        /** 高德地图模式设置：填 Web端(JS API) Key 与安全码，只存本机偏好，不上传。 */
        fun showAmapSettingsDialog(activity: Activity, onEnterMap: () -> Unit) {
            val prefs = activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            val keyInput = EditText(activity).apply {
                hint = "高德 Web端(JS API) Key"
                setText(prefs.getString(KEY_AMAP_KEY, "").orEmpty())
            }
            val secInput = EditText(activity).apply {
                hint = "安全码 securityJsCode"
                setText(prefs.getString(KEY_AMAP_SECRET, "").orEmpty())
            }
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            val layout = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, 0)
                addView(keyInput)
                addView(secInput)
            }
            fun save(mapMode: Boolean) {
                prefs.edit()
                    .putString(KEY_AMAP_KEY, keyInput.text.toString().trim())
                    .putString(KEY_AMAP_SECRET, secInput.text.toString().trim())
                    .putBoolean(KEY_MAP_MODE, mapMode)
                    .apply()
            }
            AlertDialog.Builder(activity)
                .setTitle("高德地图模式设置")
                .setView(layout)
                .setPositiveButton("保存并进入地图") { _, _ ->
                    save(true)
                    onEnterMap()
                }
                .setNeutralButton("保存并返回HUD") { _, _ -> save(false) }
                .setNegativeButton("取消", null)
                .show()
        }
    }
}
