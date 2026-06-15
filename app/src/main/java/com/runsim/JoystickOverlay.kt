package com.runsim

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Button
import android.util.Log

/**
 * 摇杆悬浮窗
 * - 圆形底座 + 可拖动摇杆 + 底部解锁按钮
 * - 整个悬浮窗可拖动调整位置
 * - 5秒最大方向后自动锁定方向，解锁按钮可解除锁定
 */
class JoystickOverlay(private val context: Context) {

    companion object {
        private const val TAG = "JoystickOverlay"
    }

    interface JoystickListener {
        /** 摇杆方向和力度变化 angle=弧度(0=东,PI/2=北), strength=0~1 */
        fun onJoystickMove(angle: Double, strength: Float)
        /** 摇杆松开 */
        fun onJoystickRelease()
        /** 方向已锁定（5秒最大方向后） */
        fun onDirectionLocked(angle: Double)
        /** 方向已解锁 */
        fun onDirectionUnlocked()
    }

    var listener: JoystickListener? = null
    var paceSecPerKm: Int = 300

    private val handler = Handler(Looper.getMainLooper())
    private var maxDirectionStartTime: Long = 0
    private var isDirectionLocked = false
    private var lockedAngle: Double = 0.0
    private var currentAngle: Double = 0.0
    private var currentStrength: Float = 0f
    private val LOCK_DELAY_MS = 5000L

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    // 悬浮窗参数 — 缩小尺寸（必须在 joystickView/container 之前声明，否则初始化时值为0）
    private val density = context.resources.displayMetrics.density
    private val joystickSizePx = (130 * density).toInt()  // 从220缩小到130dp
    private val buttonHeightPx = (28 * density).toInt()

    // 摇杆视图
    private val joystickView = JoystickView(context)

    // 解锁按钮
    private val unlockButton = Button(context).apply {
        text = "解锁"
        textSize = 10f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.argb(160, 244, 67, 54))
        visibility = View.GONE  // 仅锁定时显示
        setOnClickListener {
            if (isDirectionLocked) {
                unlockDirection()
            }
        }
    }

    // 容器布局（按钮叠加在摇杆区域底部，不额外占空间）
    private val container = FrameLayout(context).apply {
        addView(joystickView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        addView(unlockButton, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        ))
    }

    // 悬浮窗参数
    private var params = WindowManager.LayoutParams().apply {
        width = joystickSizePx
        height = joystickSizePx
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        format = PixelFormat.TRANSLUCENT
        gravity = Gravity.TOP or Gravity.START
        x = 50
        y = 300
    }

    private var isAdded = false

    fun show() {
        if (isAdded) return
        try {
            windowManager.addView(container, params)
            isAdded = true
            Log.d(TAG, "show() success, size=${params.width}x${params.height}")
        } catch (t: Throwable) {
            Log.e(TAG, "show() failed", t)
        }
    }

    fun hide() {
        if (!isAdded) return
        try {
            windowManager.removeView(container)
        } catch (t: Throwable) {
            Log.e(TAG, "hide() failed", t)
        }
        isAdded = false
        resetLock()
    }

    fun isShowing(): Boolean = isAdded

    fun unlockDirection() {
        isDirectionLocked = false
        maxDirectionStartTime = 0
        currentStrength = 0f
        handler.removeCallbacks(lockCheckRunnable)
        unlockButton.visibility = View.GONE
        joystickView.invalidate()
        listener?.onDirectionUnlocked()
        listener?.onJoystickRelease()  // 通知模拟器停止运动
    }

    private fun resetLock() {
        isDirectionLocked = false
        maxDirectionStartTime = 0
        handler.removeCallbacks(lockCheckRunnable)
        try { unlockButton.visibility = View.GONE } catch (_: Throwable) {}
    }

    private val lockCheckRunnable = object : Runnable {
        override fun run() {
            if (isDirectionLocked) return  // 已锁定，停止轮询
            if (currentStrength >= 0.95f && maxDirectionStartTime > 0) {
                val elapsed = System.currentTimeMillis() - maxDirectionStartTime
                if (elapsed >= LOCK_DELAY_MS) {
                    isDirectionLocked = true
                    lockedAngle = currentAngle
                    listener?.onDirectionLocked(lockedAngle)
                    try { unlockButton.visibility = View.VISIBLE } catch (_: Throwable) {}
                    joystickView.invalidate()
                    return
                }
            }
            handler.postDelayed(this, 200)
        }
    }

    /**
     * 摇杆内部 View
     */
    private inner class JoystickView(context: Context) : View(context) {

        private val baseRadius: Float
        private val stickRadius: Float
        private var stickX: Float = 0f
        private var stickY: Float = 0f
        private var centerX: Float = 0f
        private var centerY: Float = 0f

        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 50, 50, 50)
            style = Paint.Style.FILL
        }
        private val stickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 33, 150, 243)
            style = Paint.Style.FILL
        }
        private val lockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 244, 67, 54)
            style = Paint.Style.FILL
        }
        private val lockRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 244, 67, 54)
            style = Paint.Style.STROKE
            strokeWidth = 3f * resources.displayMetrics.density
        }

        private var isDraggingStick = false
        private var isDraggingWindow = false
        private var windowDragStartX = 0
        private var windowDragStartY = 0
        private var paramStartX = 0
        private var paramStartY = 0

        init {
            baseRadius = 55f * density   // 从90缩小到55dp
            stickRadius = 22f * density  // 从35缩小到22dp
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = joystickSizePx
            setMeasuredDimension(size, size)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            centerX = w / 2f
            centerY = h / 2f
            stickX = centerX
            stickY = centerY
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

            // 底座
            basePaint.color = if (isDirectionLocked) {
                Color.argb(140, 80, 20, 20)
            } else {
                Color.argb(120, 50, 50, 50)
            }
            canvas.drawCircle(centerX, centerY, baseRadius, basePaint)

            // 锁定指示环
            if (isDirectionLocked) {
                canvas.drawCircle(centerX, centerY, baseRadius + 4f * density, lockRingPaint)
            }

            // 摇杆
            val paint = if (isDirectionLocked) lockPaint else stickPaint
            canvas.drawCircle(stickX, stickY, stickRadius, paint)

            // 锁定方向箭头
            if (isDirectionLocked) {
                val arrowLen = baseRadius * 0.7f
                val endX = centerX + (arrowLen * kotlin.math.cos(lockedAngle)).toFloat()
                val endY = centerY - (arrowLen * kotlin.math.sin(lockedAngle)).toFloat()
                val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(180, 244, 67, 54)
                    style = Paint.Style.STROKE
                    strokeWidth = 2f * density
                }
                canvas.drawLine(centerX, centerY, endX, endY, arrowPaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val rawX = event.rawX.toInt()
            val rawY = event.rawY.toInt()

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val dx = event.x - stickX
                    val dy = event.y - stickY
                    val distToStick = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()

                    if (distToStick < stickRadius * 1.5f) {
                        isDraggingStick = true
                        isDraggingWindow = false
                    } else {
                        isDraggingStick = false
                        isDraggingWindow = true
                        windowDragStartX = rawX
                        windowDragStartY = rawY
                        paramStartX = params.x
                        paramStartY = params.y
                    }
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isDraggingStick) {
                        var dx = event.x - centerX
                        var dy = event.y - centerY
                        val dist = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                        val maxDist = baseRadius - stickRadius

                        if (dist > maxDist) {
                            dx = dx / dist * maxDist
                            dy = dy / dist * maxDist
                        }

                        stickX = centerX + dx
                        stickY = centerY + dy

                        val strength = (dist / maxDist).coerceIn(0f, 1f)
                        val angle = kotlin.math.atan2(-dy.toDouble(), dx.toDouble())

                        currentAngle = angle
                        currentStrength = strength

                        if (strength >= 0.95f) {
                            if (maxDirectionStartTime == 0L) {
                                maxDirectionStartTime = System.currentTimeMillis()
                                handler.removeCallbacks(lockCheckRunnable)
                                handler.postDelayed(lockCheckRunnable, 200)
                            }
                        } else if (strength < 0.5f) {
                            // 只有力度显著下降才重置计时器（避免手指微动导致永远无法锁定）
                            if (!isDirectionLocked) {
                                maxDirectionStartTime = 0
                                handler.removeCallbacks(lockCheckRunnable)
                            }
                        }

                        listener?.onJoystickMove(angle, strength)
                        invalidate()

                    } else if (isDraggingWindow) {
                        params.x = paramStartX + (rawX - windowDragStartX)
                        params.y = paramStartY + (rawY - windowDragStartY)
                        try {
                            windowManager.updateViewLayout(container, params)
                        } catch (t: Throwable) {
                            Log.w(TAG, "updateViewLayout failed", t)
                        }
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingStick) {
                        if (!isDirectionLocked) {
                            stickX = centerX
                            stickY = centerY
                            currentStrength = 0f
                            resetLock()
                            listener?.onJoystickRelease()
                        }
                        isDraggingStick = false
                        stickX = centerX
                        stickY = centerY
                        invalidate()
                    }
                    isDraggingWindow = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
