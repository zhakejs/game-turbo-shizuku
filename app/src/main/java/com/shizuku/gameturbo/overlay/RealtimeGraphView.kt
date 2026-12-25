package com.shizuku.gameturbo.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class RealtimeGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val maxPoints = 36
    private val fpsPoints = ArrayDeque<Float>(maxPoints)
    private var maxScaleFps = 60f
    private var perfTheme = false

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 200, 210, 225)
        strokeWidth = 1.2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }

    private val fpsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1C7EFF")
        strokeWidth = 3.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A929E")
        textSize = 20f
        textAlign = Paint.Align.RIGHT
    }

    private val path = Path()
    private val gridPath = Path()

    fun setPerfTheme(isPerf: Boolean) {
        perfTheme = isPerf
        fpsPaint.color = Color.parseColor(if (isPerf) "#FF7A18" else "#1C7EFF")
        invalidate()
    }

    fun addSample(fps: Int, cpuPercent: Int, cpuTempC: Float) {
        if (fps > 65) maxScaleFps = 120f
        push(fpsPoints, (fps / maxScaleFps).coerceIn(0f, 1f))
        invalidate()
    }

    private fun push(q: ArrayDeque<Float>, value: Float) {
        if (q.size >= maxPoints) q.removeFirst()
        q.addLast(value)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rightAxisMargin = 42f
        val plotW = (w - rightAxisMargin).coerceAtLeast(40f)
        val padTop = 14f
        val padBottom = 10f
        val usableH = (h - padTop - padBottom).coerceAtLeast(16f)

        val topVal = maxScaleFps.toInt()
        val midVal = topVal / 2
        val yTop = padTop
        val yMid = padTop + usableH * 0.5f
        val yBot = padTop + usableH

        for ((yy, lbl) in listOf(yTop to "$topVal", yMid to "$midVal", yBot to "0")) {
            gridPath.reset()
            gridPath.moveTo(0f, yy)
            gridPath.lineTo(plotW - 6f, yy)
            canvas.drawPath(gridPath, gridPaint)
            canvas.drawText(lbl, w - 2f, yy + 6f, axisPaint)
        }

        if (fpsPoints.size < 2) return
        path.reset()
        val stepX = (plotW - 10f) / (maxPoints - 1).toFloat()
        val startX = 2f
        fpsPoints.forEachIndexed { idx, v ->
            val x = startX + idx * stepX
            val y = yBot - usableH * v
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, fpsPaint)
    }
}
