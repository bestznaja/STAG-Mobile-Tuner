package com.stag.mobiletuner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class MultiplierChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var baseMap: ByteArray = StagProtocol.defaultCurve()
    private var currentMap: ByteArray = StagProtocol.defaultCurve()
    private var petrolPoints: List<Pair<Float, Float>> = emptyList()
    private var gasPoints: List<Pair<Float, Float>> = emptyList()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A313D")
        strokeWidth = 2f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8C9BA5")
        textSize = 24f
    }
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#667788")
        strokeWidth = 3f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF9800")
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }
    private val petrolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42A5F5")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val gasPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66BB6A")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    fun setMaps(base: ByteArray, current: ByteArray) {
        baseMap = base.copyOf()
        currentMap = current.copyOf()
        invalidate()
    }

    fun updateCurrent(current: ByteArray) {
        currentMap = current.copyOf()
        invalidate()
    }

    fun setMapCurves(petrol: List<Pair<Float, Float>>, gas: List<Pair<Float, Float>>) {
        petrolPoints = petrol
        gasPoints = gas
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = 70f
        val padR = 30f
        val padT = 30f
        val padB = 50f
        val plotW = w - padL - padR
        val plotH = h - padT - padB

        val minY = 0.6f
        val maxY = 1.4f

        var v = 0.6f
        while (v <= 1.41f) {
            val y = padT + plotH - ((v - minY) / (maxY - minY)) * plotH
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            canvas.drawText(String.format("%.1f", v), 10f, y + 8f, textPaint)
            v += 0.2f
        }

        for (ms in 0..20 step 5) {
            val x = padL + (ms / 20f) * plotW
            canvas.drawLine(x, padT, x, padT + plotH, gridPaint)
            canvas.drawText("${ms}ms", x - 20f, h - 14f, textPaint)
        }

        if (petrolPoints.size > 1) {
            for (i in 0 until petrolPoints.size - 1) {
                val (x1ms, y1bar) = petrolPoints[i]
                val (x2ms, y2bar) = petrolPoints[i + 1]
                val x1 = padL + (x1ms.coerceIn(0f, 20f) / 20f) * plotW
                val x2 = padL + (x2ms.coerceIn(0f, 20f) / 20f) * plotW
                val y1 = padT + plotH - (y1bar.coerceIn(0f, 1f)) * plotH
                val y2 = padT + plotH - (y2bar.coerceIn(0f, 1f)) * plotH
                canvas.drawLine(x1, y1, x2, y2, petrolPaint)
            }
        }
        if (gasPoints.size > 1) {
            for (i in 0 until gasPoints.size - 1) {
                val (x1ms, y1bar) = gasPoints[i]
                val (x2ms, y2bar) = gasPoints[i + 1]
                val x1 = padL + (x1ms.coerceIn(0f, 20f) / 20f) * plotW
                val x2 = padL + (x2ms.coerceIn(0f, 20f) / 20f) * plotW
                val y1 = padT + plotH - (y1bar.coerceIn(0f, 1f)) * plotH
                val y2 = padT + plotH - (y2bar.coerceIn(0f, 1f)) * plotH
                canvas.drawLine(x1, y1, x2, y2, gasPaint)
            }
        }

        fun yForByte(b: Byte): Float {
            val valFloat = (b.toInt() and 0xFF) / 100f
            return padT + plotH - ((valFloat - minY) / (maxY - minY)) * plotH
        }

        for (i in 0 until 200) {
            val x1 = padL + (i / 200f) * plotW
            val x2 = padL + ((i + 1) / 200f) * plotW
            canvas.drawLine(x1, yForByte(baseMap[i]), x2, yForByte(baseMap[i + 1]), basePaint)
        }

        for (i in 0 until 200) {
            val x1 = padL + (i / 200f) * plotW
            val x2 = padL + ((i + 1) / 200f) * plotW
            canvas.drawLine(x1, yForByte(currentMap[i]), x2, yForByte(currentMap[i + 1]), curvePaint)
        }

        for (i in 0..200 step 20) {
            val x = padL + (i / 200f) * plotW
            canvas.drawCircle(x, yForByte(currentMap[i]), 7f, dotPaint)
        }
    }
}
