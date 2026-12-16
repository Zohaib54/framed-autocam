package com.framed.autocam

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

class FramingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var targetBox: RectF? = null
    private var isLocked: Boolean = false
    private var lockProgress: Float = 0f // 0..1 countdown before auto-shutter
    private var statusText: String = "Point at a scene & tap SCAN"

    // Manual drag-to-frame support ("Your Frame" mode)
    private var drawStartX = 0f
    private var drawStartY = 0f
    private var isUserDrawing = false
    var onCustomFrameDrawn: ((RectF) -> Unit)? = null

    private val dimPaint = Paint().apply {
        color = Color.parseColor("#66000000")
        style = Paint.Style.FILL
    }

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5C542") // Warm gold reticle like Framed app
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val lockedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4ADE80") // Emerald green when aligned
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val guideArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }

    fun updateTarget(normalizedRect: RectF?, locked: Boolean, progress: Float, hint: String) {
        targetBox = normalizedRect
        isLocked = locked
        lockProgress = progress
        statusText = hint
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        // Always draw subtle Rule-of-Thirds grid
        canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
        canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
        canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
        canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)

        val norm = targetBox
        if (norm != null) {
            val rect = RectF(
                norm.left * w,
                norm.top * h,
                norm.right * w,
                norm.bottom * h
            )

            // Dim outside the target composition frame
            canvas.save()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                canvas.clipOutRect(rect)
            }
            canvas.drawRect(0f, 0f, w, h, dimPaint)
            canvas.restore()

            val activePaint = if (isLocked) lockedPaint else framePaint
            canvas.drawRoundRect(rect, 24f, 24f, activePaint)

            // Inner rule-of-thirds inside target frame
            val rw = rect.width()
            val rh = rect.height()
            canvas.drawLine(rect.left + rw / 3f, rect.top, rect.left + rw / 3f, rect.bottom, gridPaint)
            canvas.drawLine(rect.left + 2f * rw / 3f, rect.top, rect.left + 2f * rw / 3f, rect.bottom, gridPaint)
            canvas.drawLine(rect.left, rect.top + rh / 3f, rect.right, rect.top + rh / 3f, gridPaint)
            canvas.drawLine(rect.left, rect.top + 2f * rh / 3f, rect.right, rect.top + 2f * rh / 3f, gridPaint)

            // Guide vector from screen center to target frame center
            val screenCx = w / 2f
            val screenCy = h / 2f
            val targetCx = rect.centerX()
            val targetCy = rect.centerY()
            val dist = hypot(targetCx - screenCx, targetCy - screenCy)

            if (dist > 35f && !isLocked) {
                canvas.drawLine(screenCx, screenCy, targetCx, targetCy, guideArrowPaint)
                canvas.drawCircle(targetCx, targetCy, 14f, activePaint)
            }

            // Draw auto-shutter lock progress arc
            if (lockProgress > 0f) {
                val arcRect = RectF(screenCx - 70f, screenCy - 70f, screenCx + 70f, screenCy + 70f)
                canvas.drawArc(arcRect, -90f, 360f * lockProgress, false, lockedPaint)
            }
        }

        // Guidance pill text at top
        canvas.drawText(statusText, w / 2f, 130f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                drawStartX = event.x
                drawStartY = event.y
                isUserDrawing = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isUserDrawing) {
                    val left = minOf(drawStartX, event.x) / width
                    val top = minOf(drawStartY, event.y) / height
                    val right = maxOf(drawStartX, event.x) / width
                    val bottom = maxOf(drawStartY, event.y) / height
                    targetBox = RectF(left, top, right, bottom)
                    statusText = "Custom frame set — align to capture"
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (isUserDrawing) {
                    isUserDrawing = false
                    val box = targetBox
                    if (box != null && box.width() > 0.12f && box.height() > 0.12f) {
                        onCustomFrameDrawn?.invoke(box)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
