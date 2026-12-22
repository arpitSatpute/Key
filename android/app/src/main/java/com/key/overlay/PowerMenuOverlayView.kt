package com.key.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.key.hardware.KeyActionDispatcher

/**
 * Monochrome Crystal Glass Virtual Power Menu Overlay.
 *
 * Replaces Android Accessibility-only global dialogs so users never have to
 * enable the Accessibility menu (keeping banking, UPI, and protected apps 100% compatible).
 */
@SuppressLint("ViewConstructor")
class PowerMenuOverlayView(
    context: Context,
    private val actionDispatcher: KeyActionDispatcher,
    private val emergencyNumber: String = "911",
    private val hapticEnabled: Boolean = true,
    private val onOpenVolumeDial: (() -> Unit)? = null,
    private val onClose: () -> Unit
) : FrameLayout(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isDismissing = false
    private var currentAnimator: ValueAnimator? = null
    private val autoDismissRunnable = Runnable { dismissWithAnimation() }

    private val cardContainer: LinearLayout
    private var flashlightTile: PowerTileView? = null
    private var soundTile: PowerTileView? = null

    init {
        clipChildren = false
        clipToPadding = false

        cardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(16f), dpToPx(14f), dpToPx(16f), dpToPx(16f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E609090B"))
                cornerRadius = dpToPxF(22f)
                setStroke(dpToPx(1.5f), Color.WHITE)
            }
        }

        // Header Row
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(4f), 0, dpToPx(2f), dpToPx(12f))
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleText = TextView(context).apply {
            text = "POWER & CONTROLS"
            setTextColor(Color.WHITE)
            textSize = 11f
            letterSpacing = 0.12f
            paint.isFakeBoldText = true
        }
        val subtitleText = TextView(context).apply {
            text = "Accessibility-Free Mode"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 10f
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitleText)

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#D4D4D8"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dpToPx(8f), dpToPx(4f), dpToPx(8f), dpToPx(4f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1AFFFFFF"))
                cornerRadius = dpToPxF(10f)
            }
            setOnClickListener {
                triggerHaptic()
                dismissWithAnimation()
            }
        }

        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)
        cardContainer.addView(headerRow)

        // Row 1: Lock Screen | Sound Mode
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToPx(8f) }
        }

        val lockTile = PowerTileView(
            context = context,
            iconType = "lock",
            title = "Lock Screen",
            statusText = "Tap to lock"
        ) {
            triggerHaptic()
            dismissWithAnimation()
            mainHandler.postDelayed({ actionDispatcher.lockScreen() }, 60L)
        }

        val sTile = PowerTileView(
            context = context,
            iconType = "sound",
            title = "Sound Mode",
            statusText = actionDispatcher.getRingerModeLabel()
        ) { tile ->
            triggerHaptic()
            val mode = actionDispatcher.toggleSilentMode()
            tile.updateStatus(mode.uppercase())
            resetAutoDismiss()
        }
        soundTile = sTile

        row1.addView(lockTile, createTileParams(marginEnd = dpToPx(8f)))
        row1.addView(sTile, createTileParams())
        cardContainer.addView(row1)

        // Row 2: Flashlight | Volume Dial
        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToPx(8f) }
        }

        val fTile = PowerTileView(
            context = context,
            iconType = "torch",
            title = "Flashlight",
            statusText = if (actionDispatcher.isTorchEnabled()) "ON" else "OFF"
        ) { tile ->
            triggerHaptic()
            val isOn = actionDispatcher.toggleFlashlight()
            tile.updateStatus(if (isOn) "ON" else "OFF")
            resetAutoDismiss()
        }
        flashlightTile = fTile

        val dialTile = PowerTileView(
            context = context,
            iconType = "dial",
            title = "Volume Dial",
            statusText = "Jog wheel"
        ) {
            triggerHaptic()
            dismissWithAnimation()
            onOpenVolumeDial?.invoke()
        }

        row2.addView(fTile, createTileParams(marginEnd = dpToPx(8f)))
        row2.addView(dialTile, createTileParams())
        cardContainer.addView(row2)

        // Bottom Row: Emergency Shortcut
        val emergencyBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(12f), dpToPx(10f), dpToPx(12f), dpToPx(10f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14FFFFFF"))
                cornerRadius = dpToPxF(12f)
                setStroke(dpToPx(1f), Color.parseColor("#4DFFFFFF"))
            }
            setOnClickListener {
                triggerHaptic()
                dismissWithAnimation()
                actionDispatcher.triggerEmergencyShortcut(emergencyNumber)
            }
        }
        val emergencyLabel = TextView(context).apply {
            text = "Emergency Dial ($emergencyNumber)"
            setTextColor(Color.WHITE)
            textSize = 12f
            paint.isFakeBoldText = true
        }
        emergencyBtn.addView(emergencyLabel)
        cardContainer.addView(emergencyBtn)

        addView(
            cardContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        animateOpen()
    }

    private fun createTileParams(marginEnd: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, dpToPx(78f), 1f).apply {
            this.marginEnd = marginEnd
        }
    }

    private fun triggerHaptic() {
        if (hapticEnabled) {
            actionDispatcher.triggerHapticFeedback("click")
        }
    }

    private fun animateOpen() {
        isDismissing = false
        alpha = 0f
        scaleX = 0.88f
        scaleY = 0.88f
        currentAnimator?.cancel()
        currentAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            interpolator = OvershootInterpolator(1.08f)
            addUpdateListener {
                val v = it.animatedValue as Float
                alpha = v.coerceIn(0f, 1f)
                val s = 0.88f + 0.12f * v
                scaleX = s
                scaleY = s
            }
            start()
        }
        resetAutoDismiss()
    }

    fun dismissWithAnimation() {
        if (isDismissing) return
        isDismissing = true
        mainHandler.removeCallbacks(autoDismissRunnable)
        currentAnimator?.cancel()
        val startAlpha = alpha
        currentAnimator = ValueAnimator.ofFloat(startAlpha, 0f).apply {
            duration = 150
            addUpdateListener {
                val v = it.animatedValue as Float
                alpha = v.coerceIn(0f, 1f)
                val s = 0.90f + 0.10f * v
                scaleX = s
                scaleY = s
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (isAttachedToWindow) {
                        onClose()
                    }
                }
            })
            start()
        }
    }

    private fun resetAutoDismiss() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        if (!isDismissing) {
            mainHandler.postDelayed(autoDismissRunnable, 8000L)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacksAndMessages(null)
        currentAnimator?.cancel()
        currentAnimator = null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            dismissWithAnimation()
            return true
        }
        return super.onTouchEvent(event)
    }

    private inner class PowerTileView(
        context: Context,
        private val iconType: String,
        title: String,
        statusText: String,
        private val onTileClick: (PowerTileView) -> Unit
    ) : LinearLayout(context) {

        private val statusView: TextView

        init {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(8f), dpToPx(8f), dpToPx(8f), dpToPx(8f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14FFFFFF"))
                cornerRadius = dpToPxF(14f)
                setStroke(dpToPx(1f), Color.parseColor("#33FFFFFF"))
            }

            val iconView = object : View(context) {
                private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = dpToPxF(1.8f)
                    color = Color.WHITE
                }

                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    val cx = width / 2f
                    val cy = height / 2f
                    val r = dpToPxF(8f)

                    when (iconType) {
                        "lock" -> {
                            val body = RectF(cx - r * 0.7f, cy - r * 0.1f, cx + r * 0.7f, cy + r * 0.85f)
                            canvas.drawRoundRect(body, dpToPxF(2f), dpToPxF(2f), strokePaint)
                            val shackle = RectF(cx - r * 0.42f, cy - r * 0.85f, cx + r * 0.42f, cy + r * 0.1f)
                            canvas.drawArc(shackle, 180f, 180f, false, strokePaint)
                        }
                        "sound" -> {
                            val bellPath = Path().apply {
                                moveTo(cx, cy - r * 0.8f)
                                quadTo(cx + r * 0.55f, cy - r * 0.5f, cx + r * 0.65f, cy + r * 0.45f)
                                lineTo(cx - r * 0.65f, cy + r * 0.45f)
                                quadTo(cx - r * 0.55f, cy - r * 0.5f, cx, cy - r * 0.8f)
                                close()
                            }
                            canvas.drawPath(bellPath, strokePaint)
                            canvas.drawCircle(cx, cy + r * 0.68f, r * 0.16f, strokePaint)
                        }
                        "torch" -> {
                            val rect = RectF(cx - r * 0.35f, cy - r * 0.3f, cx + r * 0.35f, cy + r * 0.85f)
                            canvas.drawRoundRect(rect, dpToPxF(2f), dpToPxF(2f), strokePaint)
                            canvas.drawLine(cx - r * 0.55f, cy - r * 0.3f, cx + r * 0.55f, cy - r * 0.3f, strokePaint)
                            canvas.drawLine(cx, cy - r * 0.85f, cx, cy - r * 0.55f, strokePaint)
                            canvas.drawLine(cx - r * 0.55f, cy - r * 0.72f, cx - r * 0.35f, cy - r * 0.52f, strokePaint)
                            canvas.drawLine(cx + r * 0.55f, cy - r * 0.72f, cx + r * 0.35f, cy - r * 0.52f, strokePaint)
                        }
                        "dial" -> {
                            val arc = RectF(cx - r * 0.8f, cy - r * 0.8f, cx + r * 0.8f, cy + r * 0.8f)
                            canvas.drawArc(arc, 130f, 280f, false, strokePaint)
                            canvas.drawLine(cx, cy, cx + r * 0.45f, cy - r * 0.45f, strokePaint)
                        }
                    }
                }
            }

            val titleView = TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 11.5f
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
            }

            statusView = TextView(context).apply {
                text = statusText
                setTextColor(Color.parseColor("#A1A1AA"))
                textSize = 9.5f
                gravity = Gravity.CENTER
            }

            addView(iconView, LayoutParams(dpToPx(24f), dpToPx(24f)).apply {
                bottomMargin = dpToPx(4f)
            })
            addView(titleView)
            addView(statusView)

            setOnClickListener { onTileClick(this) }
        }

        fun updateStatus(newStatus: String) {
            statusView.text = newStatus
        }
    }

    private fun dpToPx(dp: Float): Int = dpToPxF(dp).toInt()

    private fun dpToPxF(dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }
}
