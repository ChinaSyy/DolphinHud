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
    var navHeading: Int? = null
    var navCameraDistM: Int? = null
    var navCameraSpeed: Int? = null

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
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = GREEN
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

        if (speedKmh != null && navNavigating && navArrow != null) {
            // 导航时画大图形箭头（和车机高德转向图标一个逻辑），距离/路名在箭头右侧。
            smallPaint.textSize = min(h * 0.075f, w * 0.05f)
            val text = buildNavText(includeDirectionWord = false)
            smallPaint.textAlign = Paint.Align.LEFT
            val textWidth = if (text.isNotBlank()) smallPaint.measureText(text) else 0f
            smallPaint.textAlign = Paint.Align.CENTER
            val arrowSize = h * 0.20f
            val gap = if (textWidth > 0f) arrowSize * 0.35f else 0f
            val totalWidth = arrowSize + gap + textWidth
            val startX = w / 2f - totalWidth / 2f
            val centerY = h * 0.74f
            drawArrow(canvas, startX + arrowSize / 2f, centerY, arrowSize, turnAngle(navArrow!!))
            if (textWidth > 0f) {
                smallPaint.textAlign = Paint.Align.LEFT
                canvas.drawText(
                    text,
                    startX + arrowSize + gap,
                    centerY + smallPaint.textSize * 0.35f,
                    smallPaint
                )
                smallPaint.textAlign = Paint.Align.CENTER
            }
        } else if (speedKmh != null) {
            val navText = buildNavText()
            val arrowAngle = navArrowAngle()
            if (navText.isNotBlank() || arrowAngle != null) {
                smallPaint.textSize = min(h * 0.065f, w * 0.045f)
                val textWidth = if (navText.isNotBlank()) {
                    smallPaint.textAlign = Paint.Align.LEFT
                    smallPaint.measureText(navText)
                } else {
                    0f
                }
                val arrowSize = smallPaint.textSize * 1.5f
                val gap = if (arrowAngle != null && textWidth > 0f) arrowSize * 0.35f else 0f
                val totalWidth = (if (arrowAngle != null) arrowSize else 0f) + gap + textWidth
                var x = w / 2f - totalWidth / 2f
                val baseline = h * 0.72f
                if (arrowAngle != null) {
                    drawArrow(
                        canvas,
                        x + arrowSize / 2f,
                        baseline - smallPaint.textSize * 0.35f,
                        arrowSize,
                        arrowAngle
                    )
                    x += arrowSize + gap
                }
                if (textWidth > 0f) {
                    canvas.drawText(navText, x, baseline, smallPaint)
                    smallPaint.textAlign = Paint.Align.CENTER
                }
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

    /**
     * 导航行的文字部分（不带箭头）：箭头本身由 [drawArrow] 按类别画成图形，
     * 和车机高德的转向图标是一个逻辑（广播只给图标编号，没有图片文件）。
     */
    private fun buildNavText(includeDirectionWord: Boolean = true): String {
        val cameraText = cameraAlertText()
        if (navNavigating && navArrow != null) {
            val arrowText = if (includeDirectionWord) {
                when (navArrow) {
                    1 -> "左转"
                    2 -> "右转"
                    3 -> "掉头"
                    4 -> "靠左"
                    5 -> "靠右"
                    6 -> "左前方"
                    7 -> "右前方"
                    else -> "直行"
                }
            } else {
                ""
            }
            val distText = navSegDistM?.let { "${formatDistance(it)}后 " } ?: ""
            val roadText = navNextRoad?.let { "进入$it" } ?: ""
            return "$distText$arrowText$roadText$cameraText".trim()
        }
        val road = navCurRoad
        if (!road.isNullOrBlank()) {
            val limitText = navSpeedLimit?.let { " · 限速$it" } ?: ""
            return "巡航 · $road$limitText$cameraText".trim()
        }
        return cameraText.trim()
    }

    private fun cameraAlertText(): String {
        val dist = navCameraDistM
        val speed = navCameraSpeed
        return if (dist != null && speed != null) {
            " · 测速${speed}还有${formatDistance(dist)}"
        } else {
            ""
        }
    }

    /** 图形箭头的角度：导航时按转向类别，巡航时按车头航向；都没有返回 null。 */
    private fun navArrowAngle(): Float? {
        if (navNavigating && navArrow != null) {
            return turnAngle(navArrow!!)
        }
        return navHeading?.toFloat()
    }

    private fun turnAngle(arrow: Int): Float = when (arrow) {
        1 -> -90f   // 左转
        2 -> 90f    // 右转
        3 -> 180f   // 掉头
        4 -> -30f   // 靠左
        5 -> 30f    // 靠右
        6 -> -45f   // 左前方
        7 -> 45f    // 右前方
        else -> 0f  // 直行
    }

    /** 画一个向上为基准的填充箭头，按 [angleDeg] 旋转（顺时针为正）。 */
    private fun drawArrow(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        size: Float,
        angleDeg: Float
    ) {
        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.rotate(angleDeg)
        val path = android.graphics.Path().apply {
            moveTo(0f, -size * 0.5f)
            lineTo(size * 0.42f, size * 0.05f)
            lineTo(size * 0.17f, size * 0.05f)
            lineTo(size * 0.17f, size * 0.5f)
            lineTo(-size * 0.17f, size * 0.5f)
            lineTo(-size * 0.17f, size * 0.05f)
            lineTo(-size * 0.42f, size * 0.05f)
            close()
        }
        canvas.drawPath(path, arrowPaint)
        canvas.restore()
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
