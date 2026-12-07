package com.dolphin.hud

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 黑底大数字绘制。整个 View 被 MainActivity 设了 scaleX=-1 镜像，
 * 所以文字画出来在挡风玻璃反射里才是正的。
 */
class HudView(context: android.content.Context) : View(context) {

    var speedKmh: Float? = null
    var socPct: Float? = null
    var overspeed: Boolean = false
    var overspeedThresholdKmh: Int = 120
    var statusHint: String? = null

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
        var size = h * 0.60f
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

        val soc = socPct
        if (soc != null) {
            smallPaint.textSize = min(h * 0.09f, w * 0.06f)
            canvas.drawText(
                "SOC ${soc.roundToInt()}%",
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
            "超速阈值 $overspeedThresholdKmh · 长按调整",
            w / 2f,
            h * 0.97f,
            hintPaint
        )
    }

    private companion object {
        const val GREEN = 0xFF39FF14.toInt()
        const val GREEN_DIM = 0xFF2FA84F.toInt()
        const val RED = 0xFFFF3232.toInt() // 与 Color.RED 色值相同但更醒目
    }
}
