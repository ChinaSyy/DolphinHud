package com.dolphin.hud

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 黑底大数字绘制，正向显示，放在仪表台上直接看屏幕即可。
 */
class HudView(context: android.content.Context) : View(context) {

    var speedKmh: Float? = null
    var socPct: Float? = null
    var overspeed: Boolean = false
    var overspeedThresholdKmh: Int = 120
    var statusHint: String? = null
    var navArrow: Int? = null
    var navSegDistM: Int? = null
    var navNextRoad: String? = null
    var navCurRoad: String? = null
    var navSpeedLimit: Int? = null
    var navNavigating: Boolean = false

    private val bigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GREEN
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("monospace", Typeface.BOLD)
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GREEN_DIM
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("monospace", Typeface.BOLD)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#666666")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.defaultFromStyle(Typeface.NORMAL)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawColor(Color.BLACK)

        val text = speedKmh?.roundToInt()?.toString() ?: "--"
        bigPaint.color = when {
            speedKmh == null -> Color.parseColor("#444444")
            overspeed -> RED
            else -> GREEN
        }
        var size = h * 0.68f
        bigPaint.textSize = size
        val measured = bigPaint.measureText(text)
        val maxWidth = w * 0.92f
        if (measured > maxWidth && measured > 0f) {
            size *= maxWidth / measured
            bigPaint.textSize = size
        }
        val fm = bigPaint.fontMetrics
        val baseline = h * 0.52f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, w / 2f, baseline, bigPaint)

        if (speedKmh != null) {
            val navLine = buildNavLine()
            if (navLine.isNotBlank()) {
                smallPaint.textSize = min(h * 0.065f, w * 0.045f)
                canvas.drawText(navLine, w / 2f, h * 0.72f, smallPaint)
            }
        }

        if (speedKmh != null) {
            smallPaint.textSize = min(h * 0.09f, w * 0.06f)
            val socText = socPct?.let { "SOC ${it.roundToInt()}%" } ?: "SOC --"
            canvas.drawText(
                "km/h · $socText",
                w / 2f,
                h * 0.86f,
                smallPaint
            )
        }

        val hint = statusHint
        if (hint != null) {
            hintPaint.textSize = min(h * 0.07f, w * 0.045f)
            canvas.drawText(hint, w / 2f, h * 0.12f, hintPaint)
        }

        hintPaint.color = Color.parseColor("#333333")
        hintPaint.textSize = min(h * 0.045f, w * 0.03f)
        canvas.drawText(
            "超速阈值 ${if (overspeedThresholdKmh == 0) "关闭" else overspeedThresholdKmh.toString()} · 长按调整",
            w / 2f,
            h * 0.97f,
            hintPaint
        )
    }

    private fun buildNavLine(): String {
        if (navNavigating && navArrow != null) {
            val arrowText = when (navArrow) {
                1 -> "← 左转"
                2 -> "→ 右转"
                3 -> "↩ 掉头"
                4 -> "靠左"
                5 -> "靠右"
                6 -> "左前方"
                7 -> "右前方"
                else -> "↑ 直行"
            }
            val distText = navSegDistM?.let { "${formatDistance(it)} 后 " } ?: ""
            val roadText = navNextRoad?.let { "进入$it" } ?: ""
            return "$distText$arrowText$roadText".trim()
        }
        val road = navCurRoad
        if (!road.isNullOrBlank()) {
            val limitText = navSpeedLimit?.let { " · 限速$it" } ?: ""
            return "巡航 · $road$limitText"
        }
        return ""
    }

    private fun formatDistance(meters: Int): String =
        if (meters < 1000) "${meters}米"
        else String.format(java.util.Locale.US, "%.1f公里", meters / 1000f)

    private companion object {
        const val GREEN = 0xFF39FF14.toInt()
        const val GREEN_DIM = 0xFF2FA84F.toInt()
        const val RED = 0xFFFF3232.toInt() // 与 Color.RED 色值相同但更醒目
    }
}
