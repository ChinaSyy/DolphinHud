package com.dolphin.hud

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import kotlin.math.abs

/**
 * 地图模式（借鉴 esp32-bike-nav-display 的软件方案，搬到手机上实现）：
 * WebView 里跑高德 JS API 地图，手机原生 GPS 提供位置/航向/速度，
 * 路线由手机端的高德驾车规划给出，车头朝上旋转地图 + 下一转向卡。
 *
 * 需要用户自己申请的高德 Web端(JS API) Key 与安全码（设置里填写）；
 * 没有 Key 时只显示错误提示，不崩溃。
 */
class MapNavActivity : Activity() {

    private lateinit var webView: WebView
    private var locationManager: LocationManager? = null
    private var btClient: BtClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastCarPosAtMs = 0L
    private var lastHeading = 0f
    private var lastSentAtMs = 0L
    private var lastSentHeading = -999f

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            // 车机端（DolphinRange 1.5.7+）正在推经纬度时优先用车机的，手机 GPS 只做兜底。
            if (System.currentTimeMillis() - lastCarPosAtMs < CAR_FRESH_MS) return
            // 4 km/h 以上用 GPS 航向，静止/低速保持上一航向，箭头不乱跳。
            val speedMs = if (location.hasSpeed()) location.speed else 0f
            if (location.hasBearing() && speedMs >= MIN_HEADING_SPEED_MS) {
                lastHeading = location.bearing
            }
            val now = System.currentTimeMillis()
            val headingChanged = abs(lastHeading - lastSentHeading) >= 2f
            if (now - lastSentAtMs < SEND_INTERVAL_MS && !headingChanged) return
            lastSentAtMs = now
            lastSentHeading = lastHeading
            val speedKmh = speedMs * 3.6f
            val js = "window.__nativeUpdate && window.__nativeUpdate(" +
                "${location.longitude},${location.latitude},$lastHeading,$speedKmh)"
            webView.evaluateJavascript(js, null)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val key = prefs.getString(MainActivity.KEY_AMAP_KEY, "").orEmpty().trim()
        val secret = prefs.getString(MainActivity.KEY_AMAP_SECRET, "").orEmpty().trim()
        if (key.isBlank()) {
            // 先让用户填 Key（借鉴自行车方案的设置入口：钥匙存在本地，不上传）。
            MainActivity.showAmapSettingsDialog(this) {
                recreate()
            }
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webViewClient = WebViewClient()
            val html = try {
                assets.open("amap.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
                    .replace("__AMAP_KEY__", key)
                    .replace("__SEC_CODE__", secret)
            } catch (_: Exception) {
                ""
            }
            loadDataWithBaseURL("https://localhost/", html, "text/html", "utf-8", null)
        }
        setContentView(webView)
        enterImmersive()
        // 右上角同样是设置入口：地图加载失败时错误页会盖满屏幕，靠这里改 Key。
        webView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP &&
                event.x > v.width * 0.90f && event.y < v.height * 0.14f
            ) {
                MainActivity.showAmapSettingsDialog(this) { recreate() }
                true
            } else {
                false
            }
        }

        startLocationIfPermitted()
        startCarBridge()
    }

    override fun onResume() {
        super.onResume()
        enterImmersive()
    }

    override fun onDestroy() {
        runCatching { locationManager?.removeUpdates(locationListener) }
        btClient?.stop()
        btClient = null
        webView.destroy()
        super.onDestroy()
    }

    /**
     * 连上车机端 HUD 蓝牙：DolphinRange 1.5.7+ 会在同一行 JSON 里带上
     * 高德广播给的经纬度/航向/车速，地图优先用这份车机定位（天线在车外，
     * 隧道和高架下比手机 GPS 稳）；没连上或老版本车机时退回手机 GPS。
     * 没存车机 MAC 或没蓝牙权限时静默跳过，不影响纯手机地图模式。
     */
    private fun startCarBridge() {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val mac = prefs.getString(MainActivity.KEY_MAC, null)
        if (mac.isNullOrBlank()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        btClient = BtClient(
            macAddress = mac,
            onLine = { line -> mainHandler.post { handleCarLine(line) } },
            onDisconnected = { }
        ).also { it.start() }
    }

    private fun handleCarLine(line: String) {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return
        if (!json.has("lat") || !json.has("lng")) return
        val lat = json.optDouble("lat", 0.0)
        val lng = json.optDouble("lng", 0.0)
        if (lat == 0.0 || lng == 0.0) return
        val heading = json.optInt("heading", -1).takeIf { it in 0..359 }
            ?.toFloat() ?: lastHeading
        val speedKmh = json.optDouble("speed", Double.NaN)
            .takeIf { it.isFinite() }?.toFloat() ?: 0f
        lastHeading = heading
        lastCarPosAtMs = System.currentTimeMillis()
        val js = "window.__nativeUpdate && window.__nativeUpdate($lng,$lat,$heading,$speedKmh)"
        webView.evaluateJavascript(js, null)
    }

    private fun startLocationIfPermitted() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                requestPermissions(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ),
                    REQUEST_LOCATION
                )
            }
            return
        }
        startLocation()
    }

    private fun startLocation() {
        val manager = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = manager
        val looper = Looper.getMainLooper()
        runCatching {
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, SEND_INTERVAL_MS, 0f, locationListener, looper
                )
            }
        }
        runCatching {
            manager.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER, SEND_INTERVAL_MS, 0f, locationListener, looper
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION &&
            grantResults.any { it == PackageManager.PERMISSION_GRANTED }
        ) {
            startLocation()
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

    private companion object {
        const val REQUEST_LOCATION = 2001
        const val SEND_INTERVAL_MS = 250L
        const val CAR_FRESH_MS = 5_000L
        const val MIN_HEADING_SPEED_MS = 1.1f // ≈4 km/h
    }
}
