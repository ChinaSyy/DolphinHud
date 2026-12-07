package com.dolphin.hud

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 在线更新（与 DolphinRange 同款模式）：
 * 从 GitHub 仓库的 release/site/update.json 读取最新版本清单，
 * 依次尝试直连与两个代理镜像；下载后按清单里的大小和 SHA-256 校验，
 * 校验不通过的包绝不安装。
 *
 * 本类全部是阻塞式普通线程 API，由调用方放到后台线程里跑。
 */
object UpdateChecker {

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val sizeBytes: Long,
        val notes: String
    )

    private const val RAW_MANIFEST =
        "https://raw.githubusercontent.com/ChinaSyy/DolphinHud/main/release/site/update.json"

    private val MANIFEST_URLS = listOf(
        RAW_MANIFEST,
        "https://ghfast.top/$RAW_MANIFEST",
        "https://gh-proxy.com/$RAW_MANIFEST"
    )

    fun currentVersionCode(context: Context): Int {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode
            }
        } catch (_: PackageManager.NameNotFoundException) {
            1
        }
    }

    /** 任一镜像能读到清单就返回；全部失败返回 null（调用方当作无更新）。 */
    fun fetchLatest(): Info? {
        for (url in MANIFEST_URLS) {
            val info = runCatching { fetchFrom(url) }.getOrNull() ?: continue
            return info
        }
        return null
    }

    private fun fetchFrom(url: String): Info {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
        }
        check(connection.responseCode == HttpURLConnection.HTTP_OK) {
            "HTTP ${connection.responseCode}"
        }
        val text = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val json = JSONObject(text)
        val apkUrl = json.optString("apkUrl")
        require(apkUrl.isNotBlank()) { "清单缺少 apkUrl" }
        return Info(
            versionCode = json.optInt("versionCode", 0),
            versionName = json.optString("versionName"),
            apkUrl = apkUrl,
            sha256 = json.optString("sha256"),
            sizeBytes = json.optLong("sizeBytes", 0L),
            notes = json.optString("notes")
        )
    }

    fun isNewer(info: Info, currentVersionCode: Int): Boolean =
        info.versionCode > currentVersionCode

    /**
     * 下载 APK 到 [dest]，完成后校验清单里的大小与 SHA-256；
     * [onProgress] 回报 0–100 的百分比（总长度未知时不回报）。
     * 依次尝试清单里的直连地址和两个代理前缀（与 DolphinRange 同款，
     * 国内网络下 GitHub 直连下载经常很慢甚至连不上）；
     * 全部候选都失败或校验不通过才返回 false，并删掉残缺文件。
     */
    fun download(info: Info, dest: File, onProgress: (Int) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        val candidates = listOf(
            info.apkUrl,
            "https://ghfast.top/${info.apkUrl}",
            "https://gh-proxy.com/${info.apkUrl}"
        )
        for (url in candidates) {
            if (!downloadFrom(url, dest, onProgress)) continue
            if (info.sizeBytes > 0L && dest.length() != info.sizeBytes) {
                dest.delete()
                continue
            }
            if (info.sha256.isNotBlank() &&
                !sha256Hex(dest).equals(info.sha256, ignoreCase = true)
            ) {
                dest.delete()
                continue
            }
            return true
        }
        dest.delete()
        return false
    }

    private fun downloadFrom(url: String, dest: File, onProgress: (Int) -> Unit): Boolean {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = DOWNLOAD_READ_TIMEOUT_MS
            instanceFollowRedirects = true
        }
        if (runCatching { connection.responseCode }.getOrNull() != HttpURLConnection.HTTP_OK) {
            return false
        }
        val total = connection.contentLengthLong
        var written = 0L
        var lastPercent = -1
        return runCatching {
            connection.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0L) {
                            val percent = (written * 100L / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            true
        }.getOrDefault(false)
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 60_000
}
