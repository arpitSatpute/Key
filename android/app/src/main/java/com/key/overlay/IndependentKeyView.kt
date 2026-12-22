package com.key.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.key.hardware.KeyActionDispatcher
import org.json.JSONObject
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class IndependentKeyView(
    context: Context,
    private val actionDispatcher: KeyActionDispatcher,
    val keyId: String,
    private var keyData: JSONObject,
    private var globalConfig: JSONObject,
    private val dragListener: DragListener,
    private val onOpenVolumeDial: (keyId: String, edge: String, toggleIfOpen: Boolean) -> Unit,
    private val onOpenPowerMenu: () -> Unit,
    private val onVolumeAdjusted: () -> Unit
) : View(context) {

    interface DragListener {
        fun onDragStart(keyId: String)
        fun onMove(keyId: String, totalDeltaX: Float, totalDeltaY: Float, rawX: Float, rawY: Float)
        fun onDragEnd(keyId: String, rawX: Float, rawY: Float)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    var edge: String = keyData.optString("edge", "right")
        private set

    private var hapticEnabled: Boolean = true
    private var colorHex: String = "#FFFFFF"
    private var buttonSize: String = "medium"
    private var buttonShape: String = "pill"
    private var overlayOpacity: Float = 0.9f

    var keyWidthPx: Int = dpToPx(24f)
        private set
    var keyHeightPx: Int = dpToPx(50f)
        private set

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1A000000") // Transparent crystal glass (~90% transparent)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPxF(1.5f)
        color = Color.WHITE
    }

    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#80FFFFFF") // Monochrome translucent white grip
    }

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dpToPxF(1.8f)
        color = Color.WHITE
    }

    // Touch & Gesture state
    private var startRawX = 0f
    private var startRawY = 0f
    private var isDragging = false
    private var isLongPressTriggered = false
    private var isHoldRepeatActive = false
    private var lastTapUpTime = 0L
    private val touchSlop = dpToPxF(8f)

    private var scaleVal = 1.0f
    private var scaleAnimator: ValueAnimator? = null
    private val btnBounds = RectF()
    private val pillPath = Path()

    private val longPressRunnable = Runnable {
        if (!isDragging) {
            isLongPressTriggered = true
            lastTapUpTime = 0L
            if (hapticEnabled) {
                actionDispatcher.triggerHapticFeedback("heavy")
            }
            animatePulse()

            val longAct = keyData.optString("longPress", getDefaultLongPressAction(keyId))
            executeAction(longAct)

            val isContinuous = longAct == "volume_up_continuous" || longAct == "volume_down_continuous" ||
                longAct == "volume_up" || longAct == "volume_down"
            if (isContinuous) {
                isHoldRepeatActive = true
                mainHandler.postDelayed(repeatRunnable, 120L)
            }
        }
    }

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (isHoldRepeatActive) {
                val stream = keyData.optString("stream", "media")
                val showUi = keyData.optBoolean("showUi", true)
                val step = keyData.optInt("step", 1)
                if (keyId == "volume_up") {
                    actionDispatcher.increaseVolume(stream, showUi, step)
                    onVolumeAdjusted()
                } else if (keyId == "volume_down") {
                    actionDispatcher.decreaseVolume(stream, showUi, step)
                    onVolumeAdjusted()
                }
                if (hapticEnabled) {
                    actionDispatcher.triggerHapticFeedback("tick")
                }
                mainHandler.postDelayed(this, 120L)
            }
        }
    }

    private val singleTapRunnable = Runnable {
        triggerSingleTap()
    }

    init {
        applyData(keyData, globalConfig)
        setupGestures()
    }

    fun applyData(data: JSONObject, global: JSONObject = this.globalConfig) {
        this.keyData = data
        this.globalConfig = global
        this.edge = data.optString("edge", this.edge)
        this.colorHex = data.optString("color", getDefaultColor())
        this.hapticEnabled = global.optBoolean("hapticFeedback", true)
        this.buttonSize = global.optString("buttonSize", "medium")
        this.buttonShape = global.optString("buttonShape", "pill")
        this.overlayOpacity = global.optDouble("opacity", 0.9).toFloat().coerceIn(0.25f, 1.0f)

        val (wDp, hDp) = when (buttonSize) {
            "small" -> 20f to 42f
            "large" -> 28f to 58f
            else -> 24f to 50f
        }
        keyWidthPx = dpToPx(wDp)
        keyHeightPx = dpToPx(hDp)

        borderPaint.color = try {
            Color.parseColor(colorHex)
        } catch (_: IllegalArgumentException) {
            Color.WHITE
        }

        alpha = overlayOpacity
        invalidate()
    }

    fun setEdge(newEdge: String) {
        if (this.edge != newEdge) {
            this.edge = newEdge
            invalidate()
        }
    }

    private fun triggerSingleTap() {
        val singleAct = keyData.optString("singleTap", getDefaultSingleTapAction(keyId))
        if (singleAct == "volume_dial") {
            if (hapticEnabled) {
                actionDispatcher.triggerHapticFeedback("click")
            }
            onOpenVolumeDial(keyId, edge, true)
            return
        }

        executeAction(singleAct)

        // Append and keep the rotary volume dial visible next to volume buttons
        if ((keyId == "volume_up" || keyId == "volume_down") && singleAct != "none") {
            onOpenVolumeDial(keyId, edge, false)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    isDragging = false
                    isLongPressTriggered = false
                    isHoldRepeatActive = false

                    val now = System.currentTimeMillis()
                    val doubleAct = keyData.optString("doubleTap", "none")
                    if (doubleAct != "none" && (now - lastTapUpTime) < 300L) {
                        mainHandler.removeCallbacks(singleTapRunnable)
                    }

                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, 400L)

                    animateScale(0.88f)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDx = event.rawX - startRawX
                    val totalDy = event.rawY - startRawY

                    if (!isDragging && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                        isDragging = true
                        lastTapUpTime = 0L
                        mainHandler.removeCallbacks(longPressRunnable)
                        mainHandler.removeCallbacks(singleTapRunnable)
                        stopHoldRepeat()
                        animateScale(1.0f)
                        dragListener.onDragStart(keyId)
                    }

                    if (isDragging) {
                        dragListener.onMove(keyId, totalDx, totalDy, event.rawX, event.rawY)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    stopHoldRepeat()
                    animateScale(1.0f)

                    if (isDragging) {
                        dragListener.onDragEnd(keyId, event.rawX, event.rawY)
                        isDragging = false
                        return@setOnTouchListener true
                    }

                    if (isLongPressTriggered) {
                        isLongPressTriggered = false
                        return@setOnTouchListener true
                    }

                    val now = System.currentTimeMillis()
                    val doubleAct = keyData.optString("doubleTap", "none")
                    if (doubleAct != "none" && (now - lastTapUpTime) < 300L) {
                        mainHandler.removeCallbacks(singleTapRunnable)
                        lastTapUpTime = 0L
                        if (hapticEnabled) actionDispatcher.triggerHapticFeedback("double")
                        executeAction(doubleAct)
                    } else {
                        lastTapUpTime = now
                        if (doubleAct != "none") {
                            mainHandler.postDelayed(singleTapRunnable, 200L)
                        } else {
                            triggerSingleTap()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.removeCallbacks(singleTapRunnable)
                    stopHoldRepeat()
                    animateScale(1.0f)
                    isDragging = false
                    isLongPressTriggered = false
                    isHoldRepeatActive = false
                    true
                }

                else -> false
            }
        }
    }

    private fun stopHoldRepeat() {
        isHoldRepeatActive = false
        mainHandler.removeCallbacks(repeatRunnable)
    }

    private fun executeAction(action: String) {
        if (action == "none" || action.isEmpty()) return

        if (hapticEnabled && !isLongPressTriggered) {
            actionDispatcher.triggerHapticFeedback("click")
        }

        when (action) {
            "lock_screen" -> actionDispatcher.lockScreen()
            "power_menu" -> onOpenPowerMenu()
            "volume_up", "volume_up_continuous" -> {
                val stream = keyData.optString("stream", "media")
                val showUi = keyData.optBoolean("showUi", true)
                val step = keyData.optInt("step", 1)
                actionDispatcher.increaseVolume(stream, showUi, step)
                onVolumeAdjusted()
            }
            "volume_down", "volume_down_continuous" -> {
                val stream = keyData.optString("stream", "media")
                val showUi = keyData.optBoolean("showUi", true)
                val step = keyData.optInt("step", 1)
                actionDispatcher.decreaseVolume(stream, showUi, step)
                onVolumeAdjusted()
            }
            "volume_max" -> {
                val stream = keyData.optString("stream", "media")
                val showUi = keyData.optBoolean("showUi", true)
                actionDispatcher.setMaxVolume(stream, showUi)
                onVolumeAdjusted()
            }
            "volume_mute" -> {
                val stream = keyData.optString("stream", "media")
                val showUi = keyData.optBoolean("showUi", true)
                actionDispatcher.muteVolume(stream, showUi)
                onVolumeAdjusted()
            }
            "volume_dial" -> onOpenVolumeDial(keyId, edge, true)
            "toggle_silent" -> actionDispatcher.toggleSilentMode()
            "toggle_dnd" -> actionDispatcher.toggleDND()
            "toggle_vibrate" -> actionDispatcher.toggleVibrate()
            "play_sound" -> {
                val sound = keyData.optString("alertSound", "beep")
                actionDispatcher.playAlertSound(sound)
            }
            "custom_notification" -> {
                actionDispatcher.sendCustomNotification("Virtual Alert Key", "Alert action triggered")
            }
            "launch_app" -> {
                val pkg = keyData.optString("customAppPackage", "")
                actionDispatcher.launchApp(pkg)
            }
            "emergency_dial" -> {
                val num = keyData.optString("emergencyNumber", "911")
                actionDispatcher.triggerEmergencyShortcut(num)
            }
        }
    }

    private fun animatePulse() {
        scaleAnimator?.cancel()
        scaleAnimator = ValueAnimator.ofFloat(0.88f, 1.14f, 1.0f).apply {
            duration = 200
            addUpdateListener {
                scaleVal = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateScale(target: Float) {
        scaleAnimator?.cancel()
        scaleAnimator = ValueAnimator.ofFloat(scaleVal, target).apply {
            duration = 80
            addUpdateListener {
                scaleVal = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacksAndMessages(null)
        stopHoldRepeat()
        scaleAnimator?.cancel()
        scaleAnimator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        canvas.save()
        canvas.scale(scaleVal, scaleVal, cx, cy)

        val strokeOffset = borderPaint.strokeWidth / 2f
        btnBounds.set(strokeOffset, strokeOffset, width - strokeOffset, height - strokeOffset)

        val rOuter = when (buttonShape) {
            "rounded" -> dpToPxF(7f)
            "circle" -> (height - strokeOffset * 2) * 0.50f
            else -> (height - strokeOffset * 2) * 0.45f
        }
        val rFlush = when (buttonShape) {
            "rounded" -> dpToPxF(3f)
            else -> dpToPxF(5f)
        }

        pillPath.reset()
        val radii = if (edge == "right") {
            floatArrayOf(rOuter, rOuter, rFlush, rFlush, rFlush, rFlush, rOuter, rOuter)
        } else {
            floatArrayOf(rFlush, rFlush, rOuter, rOuter, rOuter, rOuter, rFlush, rFlush)
        }
        pillPath.addRoundRect(btnBounds, radii, Path.Direction.CW)

        canvas.drawPath(pillPath, bgPaint)
        canvas.drawPath(pillPath, borderPaint)

        // Docked bezel grip accent line
        val gripX = if (edge == "right") width - dpToPxF(2.5f) else dpToPxF(2.5f)
        val gripH = (height * 0.32f)
        canvas.drawLine(gripX, cy - gripH / 2f, gripX, cy + gripH / 2f, gripPaint)

        // Hardware icon scaled cleanly to tab size
        val iconScale = when (buttonSize) {
            "small" -> 11f
            "large" -> 15f
            else -> 13f
        }
        val iconCenterOffset = if (edge == "right") -dpToPxF(1.5f) else dpToPxF(1.5f)
        drawIcon(canvas, cx + iconCenterOffset, cy, dpToPxF(iconScale))

        canvas.restore()
    }

    private fun drawIcon(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val r = size / 2f

        when (keyId) {
            "power" -> {
                val arcRect = RectF(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(arcRect, 135f, 270f, false, iconPaint)
                canvas.drawLine(cx, cy - r, cx, cy, iconPaint)
            }

            "volume_up" -> {
                val path = Path().apply {
                    moveTo(cx - r * 0.55f, cy - r * 0.22f)
                    lineTo(cx - r * 0.22f, cy - r * 0.22f)
                    lineTo(cx + r * 0.12f, cy - r * 0.52f)
                    lineTo(cx + r * 0.12f, cy + r * 0.52f)
                    lineTo(cx - r * 0.22f, cy + r * 0.22f)
                    lineTo(cx - r * 0.55f, cy + r * 0.22f)
                    close()
                }
                canvas.drawPath(path, iconPaint)
                canvas.drawLine(cx + r * 0.35f, cy, cx + r * 0.75f, cy, iconPaint)
                canvas.drawLine(cx + r * 0.55f, cy - r * 0.2f, cx + r * 0.55f, cy + r * 0.2f, iconPaint)
            }

            "volume_down" -> {
                val path = Path().apply {
                    moveTo(cx - r * 0.55f, cy - r * 0.22f)
                    lineTo(cx - r * 0.22f, cy - r * 0.22f)
                    lineTo(cx + r * 0.12f, cy - r * 0.52f)
                    lineTo(cx + r * 0.12f, cy + r * 0.52f)
                    lineTo(cx - r * 0.22f, cy + r * 0.22f)
                    lineTo(cx - r * 0.55f, cy + r * 0.22f)
                    close()
                }
                canvas.drawPath(path, iconPaint)
                canvas.drawLine(cx + r * 0.35f, cy, cx + r * 0.75f, cy, iconPaint)
            }

            "alert" -> {
                val bellPath = Path().apply {
                    moveTo(cx, cy - r * 0.75f)
                    quadTo(cx + r * 0.55f, cy - r * 0.5f, cx + r * 0.6f, cy + r * 0.45f)
                    lineTo(cx - r * 0.6f, cy + r * 0.45f)
                    quadTo(cx - r * 0.55f, cy - r * 0.5f, cx, cy - r * 0.75f)
                    close()
                }
                canvas.drawPath(bellPath, iconPaint)
                canvas.drawCircle(cx, cy + r * 0.62f, r * 0.16f, iconPaint)
            }
        }
    }

    private fun getDefaultSingleTapAction(id: String): String = when (id) {
        "power" -> "lock_screen"
        "volume_up" -> "volume_up"
        "volume_down" -> "volume_down"
        "alert" -> "toggle_silent"
        else -> "none"
    }

    private fun getDefaultLongPressAction(id: String): String = when (id) {
        "power" -> "power_menu"
        "volume_up" -> "volume_up_continuous"
        "volume_down" -> "volume_down_continuous"
        "alert" -> "play_sound"
        else -> "none"
    }

    private fun getDefaultColor(): String = "#FFFFFF"

    private fun dpToPx(dp: Float): Int = dpToPxF(dp).toInt()

    private fun dpToPxF(dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }
}
