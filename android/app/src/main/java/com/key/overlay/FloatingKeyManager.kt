package com.key.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.key.hardware.KeyActionDispatcher
import com.key.preferences.KeyPreferences
import org.json.JSONObject
import kotlin.math.roundToInt

class FloatingKeyManager(
    private val context: Context,
    private val actionDispatcher: KeyActionDispatcher,
    private val onConfigChangedCallback: ((String) -> Unit)? = null
) {

    companion object {
        private const val TAG = "FloatingKeyManager"
        private val ALL_KEY_IDS = arrayOf("power", "volume_up", "volume_down", "alert")
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val keyViews = mutableMapOf<String, IndependentKeyView>()
    private val keyLayoutParams = mutableMapOf<String, WindowManager.LayoutParams>()
    private val snapAnimators = mutableMapOf<String, ValueAnimator>()
    private val dragStartOrigins = mutableMapOf<String, Pair<Int, Int>>()

    private var currentConfig: JSONObject = JSONObject()
    private var attachedDialKeyId: String? = null

    @Volatile
    var isAttached = false
        private set

    @Volatile
    var isVisible = true
        private set

    // Rotary Volume Dial Overlay attached directly to the active volume button
    private var volumeDialView: VolumeDialView? = null
    private var dialLayoutParams: WindowManager.LayoutParams? = null

    // Accessibility-Free Virtual Power Menu Overlay
    private var powerMenuView: PowerMenuOverlayView? = null

    private var screenWidth = 0
    private var screenHeight = 0

    init {
        updateScreenDimensions()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun attachOverlay() {
        runOnMain {
            if (isAttached) {
                Log.d(TAG, "Overlay already attached; skipping duplicate attach")
                return@runOnMain
            }

            try {
                // Defensive cleanup in case any residual views exist
                removeAllViewsInternal()
                updateScreenDimensions()

                val configString = KeyPreferences.getConfigJson(context)
                val config = JSONObject(configString)
                currentConfig = config
                val keysObj = config.optJSONObject("keys") ?: JSONObject()

                for (keyId in ALL_KEY_IDS) {
                    val keyData = keysObj.optJSONObject(keyId) ?: JSONObject()
                    if (keyData.optBoolean("enabled", true)) {
                        createAndAddKeyView(keyId, keyData, config)
                    }
                }

                isAttached = true
                isVisible = true
                Log.d(TAG, "All independent virtual keys attached successfully (${keyViews.size} active)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach independent virtual keys overlay", e)
                removeAllViewsInternal()
                isAttached = false
            }
        }
    }

    private fun createAndAddKeyView(keyId: String, keyData: JSONObject, globalConfig: JSONObject) {
        // Ensure no duplicate window view can ever exist for the same keyId
        removeSingleKeyView(keyId)

        val listener = object : IndependentKeyView.DragListener {
            override fun onDragStart(keyId: String) {
                snapAnimators.remove(keyId)?.cancel()
                val lp = keyLayoutParams[keyId] ?: return
                dragStartOrigins[keyId] = lp.x to lp.y
            }

            override fun onMove(keyId: String, totalDeltaX: Float, totalDeltaY: Float, rawX: Float, rawY: Float) {
                val lp = keyLayoutParams[keyId] ?: return
                val view = keyViews[keyId] ?: return
                val origin = dragStartOrigins[keyId] ?: (lp.x to lp.y)

                lp.x = (origin.first + totalDeltaX).roundToInt()
                    .coerceIn(0, (screenWidth - view.keyWidthPx).coerceAtLeast(0))
                lp.y = (origin.second + totalDeltaY).roundToInt()
                    .coerceIn(0, (screenHeight - view.keyHeightPx).coerceAtLeast(0))

                try {
                    if (view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, lp)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error moving key $keyId", e)
                }
            }

            override fun onDragEnd(keyId: String, rawX: Float, rawY: Float) {
                dragStartOrigins.remove(keyId)
                snapKeyToNearestEdge(keyId, rawX)
            }
        }

        val keyView = IndependentKeyView(
            context = context,
            actionDispatcher = actionDispatcher,
            keyId = keyId,
            keyData = keyData,
            globalConfig = globalConfig,
            dragListener = listener,
            onOpenVolumeDial = { id, edge, toggleIfOpen ->
                showVolumeDialAttachedToKey(id, edge, toggleIfOpen)
            },
            onOpenPowerMenu = {
                showPowerMenu()
            },
            onVolumeAdjusted = {
                volumeDialView?.refreshFromSystem()
            }
        )

        val lpType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            keyView.keyWidthPx,
            keyView.keyHeightPx,
            lpType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val edge = keyData.optString("edge", "right")
        val defaultY = getDefaultYPercent(keyId)
        val posYPercent = keyData.optDouble("posYPercent", defaultY.toDouble()).toFloat()

        lp.x = if (edge == "left") 0 else (screenWidth - keyView.keyWidthPx).coerceAtLeast(0)
        val availableH = (screenHeight - keyView.keyHeightPx).coerceAtLeast(0)
        lp.y = (availableH * posYPercent).roundToInt().coerceIn(0, availableH)

        keyView.visibility = if (isVisible) View.VISIBLE else View.GONE
        windowManager.addView(keyView, lp)
        keyViews[keyId] = keyView
        keyLayoutParams[keyId] = lp
    }

    private fun snapKeyToNearestEdge(keyId: String, rawX: Float) {
        val lp = keyLayoutParams[keyId] ?: return
        val view = keyViews[keyId] ?: return

        snapAnimators.remove(keyId)?.cancel()

        val isLeft = rawX < (screenWidth / 2f)
        val targetX = if (isLeft) 0 else (screenWidth - view.keyWidthPx).coerceAtLeast(0)
        val targetY = lp.y.coerceIn(0, (screenHeight - view.keyHeightPx).coerceAtLeast(0))

        val startX = lp.x
        val anim = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val value = it.animatedValue as Int
                lp.x = value
                lp.y = targetY
                try {
                    if (view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, lp)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error animating snap for $keyId", e)
                }
            }
        }
        snapAnimators[keyId] = anim
        anim.start()

        val newEdge = if (isLeft) "left" else "right"
        view.setEdge(newEdge)

        val availableH = (screenHeight - view.keyHeightPx).coerceAtLeast(1)
        val newYPercent = (targetY.toFloat() / availableH.toFloat()).coerceIn(0.05f, 0.95f)

        // Update in-memory config & SharedPreferences
        val updatedJson = KeyPreferences.updateKeyPosition(context, keyId, newEdge, newYPercent)
        if (updatedJson != null) {
            try {
                currentConfig = JSONObject(updatedJson)
                onConfigChangedCallback?.invoke(updatedJson)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update in-memory config after snap", e)
            }
        }

        // Keep attached volume dial synchronized if open on this key
        if (volumeDialView != null && attachedDialKeyId == keyId) {
            repositionVolumeDial(keyId, newEdge)
        }

        Log.d(TAG, "Key $keyId snapped to $newEdge at yPercent=$newYPercent")
    }

    private fun getConfiguredStreamForKey(keyId: String): String {
        val keysObj = currentConfig.optJSONObject("keys")
        val keyObj = keysObj?.optJSONObject(keyId)
        return keyObj?.optString("stream", "media") ?: "media"
    }

    private fun showVolumeDialAttachedToKey(keyId: String, edge: String, toggleIfOpen: Boolean) {
        runOnMain {
            if (!isAttached) return@runOnMain

            val existingDial = volumeDialView
            if (existingDial != null) {
                if (toggleIfOpen && attachedDialKeyId == keyId) {
                    dismissVolumeDial()
                    return@runOnMain
                }
                // Update existing dial in place (no flicker or accidental close on consecutive taps)
                attachedDialKeyId = keyId
                existingDial.setEdge(edge)
                existingDial.setStream(getConfiguredStreamForKey(keyId))
                existingDial.setAppearance(
                    currentConfig.optBoolean("hapticFeedback", true),
                    currentConfig.optDouble("opacity", 0.9).toFloat()
                )
                repositionVolumeDial(keyId, edge)
                return@runOnMain
            }

            try {
                updateScreenDimensions()
                val dialWidthPx = dpToPx(105f).toInt()
                val dialHeightPx = dpToPx(212f).toInt()

                val lpType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }

                val dialLp = WindowManager.LayoutParams(
                    dialWidthPx,
                    dialHeightPx,
                    lpType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                }

                val volKeyView = keyViews[keyId]
                val keyLp = keyLayoutParams[keyId]
                val keyHeight = volKeyView?.keyHeightPx ?: dpToPx(50f).toInt()
                val keyY = keyLp?.y ?: (screenHeight / 3)

                dialLp.x = if (edge == "right") {
                    (screenWidth - dialWidthPx).coerceAtLeast(0)
                } else {
                    0
                }

                val centerTargetY = keyY + keyHeight / 2
                val marginPx = dpToPx(16f).toInt()
                dialLp.y = (centerTargetY - dialHeightPx / 2).coerceIn(
                    marginPx,
                    (screenHeight - dialHeightPx - marginPx).coerceAtLeast(marginPx)
                )

                val dial = VolumeDialView(
                    context = context,
                    actionDispatcher = actionDispatcher,
                    edge = edge,
                    hapticEnabled = currentConfig.optBoolean("hapticFeedback", true),
                    overlayOpacity = currentConfig.optDouble("opacity", 0.9).toFloat()
                ) {
                    dismissVolumeDial()
                }
                dial.setStream(getConfiguredStreamForKey(keyId))

                this.dialLayoutParams = dialLp
                this.volumeDialView = dial
                this.attachedDialKeyId = keyId

                windowManager.addView(dial, dialLp)
                Log.d(TAG, "Volume Dial attached directly to $keyId at x=${dialLp.x}, y=${dialLp.y}")
            } catch (e: Exception) {
                Log.e(TAG, "Error displaying Volume Dial", e)
            }
        }
    }

    private fun repositionVolumeDial(keyId: String, edge: String) {
        val dial = volumeDialView ?: return
        val dialLp = dialLayoutParams ?: return
        val volKeyView = keyViews[keyId]
        val keyLp = keyLayoutParams[keyId]
        val keyHeight = volKeyView?.keyHeightPx ?: dpToPx(50f).toInt()
        val keyY = keyLp?.y ?: (screenHeight / 3)

        dialLp.x = if (edge == "right") {
            (screenWidth - dialLp.width).coerceAtLeast(0)
        } else {
            0
        }
        val centerTargetY = keyY + keyHeight / 2
        val marginPx = dpToPx(16f).toInt()
        dialLp.y = (centerTargetY - dialLp.height / 2).coerceIn(
            marginPx,
            (screenHeight - dialLp.height - marginPx).coerceAtLeast(marginPx)
        )

        try {
            if (dial.isAttachedToWindow) {
                windowManager.updateViewLayout(dial, dialLp)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error repositioning volume dial", e)
        }
    }

    fun detachOverlay() {
        runOnMain {
            if (!isAttached && keyViews.isEmpty() && volumeDialView == null) return@runOnMain

            try {
                removeAllViewsInternal()
                isAttached = false
                Log.d(TAG, "All independent virtual keys detached")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to detach overlay", e)
            }
        }
    }

    private fun removeAllViewsInternal() {
        dismissVolumeDialInternal()
        dismissPowerMenuInternal()
        for ((_, anim) in snapAnimators) {
            anim.cancel()
        }
        snapAnimators.clear()
        dragStartOrigins.clear()

        for ((_, view) in keyViews) {
            try {
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error removing key view", e)
            }
        }
        keyViews.clear()
        keyLayoutParams.clear()
    }

    private fun removeSingleKeyView(keyId: String) {
        snapAnimators.remove(keyId)?.cancel()
        dragStartOrigins.remove(keyId)
        keyLayoutParams.remove(keyId)
        keyViews.remove(keyId)?.let { existing ->
            try {
                if (existing.isAttachedToWindow) {
                    windowManager.removeView(existing)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error removing existing key view $keyId", e)
            }
        }
    }

    fun show() {
        runOnMain {
            for ((_, view) in keyViews) {
                view.visibility = View.VISIBLE
            }
            isVisible = true
        }
    }

    fun hide() {
        runOnMain {
            dismissVolumeDialInternal()
            dismissPowerMenuInternal()
            for ((_, view) in keyViews) {
                view.visibility = View.GONE
            }
            isVisible = false
        }
    }

    fun toggleVisibility(): Boolean {
        if (isVisible) {
            hide()
        } else {
            show()
        }
        return isVisible
    }

    fun toggleVolumeDial() {
        runOnMain {
            if (!isAttached) return@runOnMain
            if (volumeDialView != null) {
                dismissVolumeDialInternal()
            } else {
                val targetKey = when {
                    keyViews.containsKey("volume_up") -> "volume_up"
                    keyViews.containsKey("volume_down") -> "volume_down"
                    else -> "volume_up"
                }
                val view = keyViews[targetKey]
                val edge = view?.edge ?: getKeyEdgeFromConfig(targetKey)
                showVolumeDialAttachedToKey(targetKey, edge, toggleIfOpen = false)
            }
        }
    }

    private fun getKeyEdgeFromConfig(keyId: String): String {
        val keysObj = currentConfig.optJSONObject("keys")
        val keyObj = keysObj?.optJSONObject(keyId)
        return keyObj?.optString("edge", "right") ?: "right"
    }

    fun showPowerMenu() {
        runOnMain {
            if (powerMenuView != null) {
                dismissPowerMenuInternal()
                return@runOnMain
            }
            try {
                updateScreenDimensions()
                dismissVolumeDialInternal()

                val menuWidth = dpToPx(248f).toInt().coerceAtMost((screenWidth * 0.82f).toInt())
                val lpType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }

                val menuLp = WindowManager.LayoutParams(
                    menuWidth,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    lpType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                }

                val alertObj = currentConfig.optJSONObject("keys")?.optJSONObject("alert")
                val emergencyNum = alertObj?.optString("emergencyNumber", "911") ?: "911"
                val haptic = currentConfig.optBoolean("hapticFeedback", true)

                val menu = PowerMenuOverlayView(
                    context = context,
                    actionDispatcher = actionDispatcher,
                    emergencyNumber = emergencyNum,
                    hapticEnabled = haptic,
                    onOpenVolumeDial = {
                        val targetKey = if (keyViews.containsKey("volume_up")) "volume_up" else "volume_down"
                        val view = keyViews[targetKey]
                        val edge = view?.edge ?: getKeyEdgeFromConfig(targetKey)
                        showVolumeDialAttachedToKey(targetKey, edge, toggleIfOpen = false)
                    },
                    onClose = {
                        dismissPowerMenu()
                    }
                )
                powerMenuView = menu
                windowManager.addView(menu, menuLp)
                Log.d(TAG, "Virtual Power Menu displayed")
            } catch (e: Exception) {
                Log.e(TAG, "Error displaying Virtual Power Menu", e)
            }
        }
    }

    private fun dismissPowerMenu() {
        runOnMain {
            dismissPowerMenuInternal()
        }
    }

    private fun dismissPowerMenuInternal() {
        try {
            powerMenuView?.let { view ->
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
                powerMenuView = null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing Virtual Power Menu", e)
            powerMenuView = null
        }
    }

    private fun dismissVolumeDial() {
        runOnMain {
            dismissVolumeDialInternal()
        }
    }

    private fun dismissVolumeDialInternal() {
        try {
            volumeDialView?.let { view ->
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
                volumeDialView = null
                dialLayoutParams = null
                attachedDialKeyId = null
                Log.d(TAG, "Volume Dial dismissed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error removing Volume Dial", e)
            volumeDialView = null
            dialLayoutParams = null
            attachedDialKeyId = null
        }
    }

    fun updateConfiguration(configJson: JSONObject) {
        runOnMain {
            currentConfig = configJson

            // CRITICAL: Do NOT add overlay views if the overlay service is not attached/active!
            // Preferences are already persisted by FloatingKeyModule; attachOverlay() will read them on start.
            if (!isAttached) {
                Log.d(TAG, "Overlay not attached; config cached without creating orphan views")
                return@runOnMain
            }

            try {
                updateScreenDimensions()
                val keysObj = configJson.optJSONObject("keys") ?: JSONObject()

                for (keyId in ALL_KEY_IDS) {
                    val keyData = keysObj.optJSONObject(keyId) ?: JSONObject()
                    val isEnabled = keyData.optBoolean("enabled", true)

                    if (isEnabled) {
                        val existingView = keyViews[keyId]
                        val existingLp = keyLayoutParams[keyId]

                        if (existingView != null && existingLp != null) {
                            snapAnimators.remove(keyId)?.cancel()
                            existingView.applyData(keyData, configJson)

                            val edge = keyData.optString("edge", existingView.edge)
                            val posYPercent = keyData.optDouble("posYPercent", getDefaultYPercent(keyId).toDouble()).toFloat()

                            existingView.setEdge(edge)
                            existingLp.width = existingView.keyWidthPx
                            existingLp.height = existingView.keyHeightPx
                            existingLp.x = if (edge == "left") 0 else (screenWidth - existingView.keyWidthPx).coerceAtLeast(0)
                            val availableH = (screenHeight - existingView.keyHeightPx).coerceAtLeast(0)
                            existingLp.y = (availableH * posYPercent).roundToInt().coerceIn(0, availableH)

                            if (existingView.isAttachedToWindow) {
                                windowManager.updateViewLayout(existingView, existingLp)
                            }
                        } else {
                            createAndAddKeyView(keyId, keyData, configJson)
                        }
                    } else {
                        removeSingleKeyView(keyId)
                        if (attachedDialKeyId == keyId) {
                            dismissVolumeDialInternal()
                        }
                    }
                }

                // Update dial appearance/stream if currently visible
                val dialKeyId = attachedDialKeyId
                if (volumeDialView != null && dialKeyId != null) {
                    val keyView = keyViews[dialKeyId]
                    if (keyView != null) {
                        volumeDialView?.setEdge(keyView.edge)
                        volumeDialView?.setStream(getConfiguredStreamForKey(dialKeyId))
                        volumeDialView?.setAppearance(
                            configJson.optBoolean("hapticFeedback", true),
                            configJson.optDouble("opacity", 0.9).toFloat()
                        )
                        repositionVolumeDial(dialKeyId, keyView.edge)
                    } else {
                        dismissVolumeDialInternal()
                    }
                }

                Log.d(TAG, "Independent keys updated in-place (${keyViews.size} active)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to apply configuration update", e)
            }
        }
    }

    fun onConfigurationChanged() {
        runOnMain {
            if (!isAttached) return@runOnMain
            updateScreenDimensions()
            dismissVolumeDialInternal()
            dismissPowerMenuInternal()

            val keysObj = currentConfig.optJSONObject("keys") ?: JSONObject()
            for ((keyId, lp) in keyLayoutParams) {
                val view = keyViews[keyId] ?: continue
                val keyData = keysObj.optJSONObject(keyId) ?: JSONObject()
                val edge = view.edge
                val posYPercent = keyData.optDouble("posYPercent", getDefaultYPercent(keyId).toDouble()).toFloat()

                lp.x = if (edge == "left") 0 else (screenWidth - view.keyWidthPx).coerceAtLeast(0)
                val availableH = (screenHeight - view.keyHeightPx).coerceAtLeast(0)
                lp.y = (availableH * posYPercent).roundToInt().coerceIn(0, availableH)

                try {
                    if (view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, lp)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error updating layout on configuration change", e)
                }
            }
        }
    }

    private fun getDefaultYPercent(keyId: String): Float = when (keyId) {
        "power" -> 0.18f
        "volume_up" -> 0.32f
        "volume_down" -> 0.46f
        "alert" -> 0.62f
        else -> 0.50f
    }

    private fun updateScreenDimensions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = windowManager.currentWindowMetrics
            val bounds = windowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            val point = Point()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(point)
            screenWidth = point.x
            screenHeight = point.y
        }
    }

    private fun dpToPx(dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }
}
