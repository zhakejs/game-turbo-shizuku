package com.shizuku.gameturbo.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class RealtimeGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val maxPoints = 36
    private val fpsPoints = ArrayDeque<Float>(maxPoints)
    private val cpuPoints = ArrayDeque<Float>(maxPoints)
    private val tempPoints = ArrayDeque<Float>(maxPoints)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 255, 255, 255)
        strokeWidth = 1f
    }

    private val fpsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FF9D")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val cpuPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00D4FF")
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }

    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6B00")
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 220, 230, 240)
        textSize = 20f
    }

    private val path = Path()
    private val fillPath = Path()

    fun addSample(fps: Int, cpuPercent: Int, cpuTempC: Float) {
        push(fpsPoints, (fps / 120f).coerceIn(0f, 1f))
        push(cpuPoints, (cpuPercent / 100f).coerceIn(0f, 1f))
        push(tempPoints, ((cpuTempC - 25f) / 65f).coerceIn(0f, 1f))
        invalidate()
    }

    private fun push(q: ArrayDeque<Float>, value: Float) {
        if (q.size >= maxPoints) q.removeFirst()
        q.addLast(value)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) {
            fillPaint.shader = LinearGradient(
                0f, 28f, 0f, h.toFloat(),
                Color.argb(70, 0, 255, 157),
                Color.argb(0, 0, 255, 157),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rows = 3
        for (i in 1..rows) {
            val y = h * i / (rows + 1)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        drawSeries(canvas, fpsPoints, fpsPaint, fill = true, w = w, h = h)
        drawSeries(canvas, cpuPoints, cpuPaint, fill = false, w = w, h = h)
        drawSeries(canvas, tempPoints, tempPaint, fill = false, w = w, h = h)

        labelPaint.color = Color.parseColor("#00FF9D")
        canvas.drawText("FPS", 8f, 22f, labelPaint)
        labelPaint.color = Color.parseColor("#00D4FF")
        canvas.drawText("CPU%", 58f, 22f, labelPaint)
        labelPaint.color = Color.parseColor("#FF6B00")
        canvas.drawText("TEMP", 122f, 22f, labelPaint)
    }

    private fun drawSeries(
        canvas: Canvas,
        data: ArrayDeque<Float>,
        paint: Paint,
        fill: Boolean,
        w: Float,
        h: Float
    ) {
        if (data.size < 2) return
        path.reset()
        fillPath.reset()
        val padTop = 28f
        val padBottom = 6f
        val usableH = (h - padTop - padBottom).coerceAtLeast(10f)
        val stepX = w / (maxPoints - 1).toFloat()
        val startX = w - (data.size - 1) * stepX

        data.forEachIndexed { idx, v ->
            val x = startX + idx * stepX
            val y = padTop + usableH * (1f - v)
            if (idx == 0) {
                path.moveTo(x, y)
                if (fill) {
                    fillPath.moveTo(x, h)
                    fillPath.lineTo(x, y)
                }
            } else {
                path.lineTo(x, y)
                if (fill) fillPath.lineTo(x, y)
            }
        }
        if (fill) {
            fillPath.lineTo(w, h)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
        }
        canvas.drawPath(path, paint)
    }
}
