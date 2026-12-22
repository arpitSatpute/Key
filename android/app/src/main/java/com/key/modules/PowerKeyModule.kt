package com.key.modules

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.key.hardware.KeyActionDispatcher
import com.key.overlay.PowerMenuOverlayView
import com.key.preferences.KeyPreferences
import com.key.receivers.AdminReceiver
import com.key.services.FloatingKeyService
import org.json.JSONObject

class PowerKeyModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {

    private val actionDispatcher = KeyActionDispatcher(reactContext)
    private val devicePolicyManager = reactContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var standalonePowerMenu: PowerMenuOverlayView? = null

    override fun getName(): String = "PowerKeyModule"

    @ReactMethod
    fun lockScreen(promise: Promise) {
        try {
            val success = actionDispatcher.lockScreen()
            promise.resolve(success)
        } catch (e: Exception) {
            promise.reject("LOCK_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun openPowerMenu(promise: Promise) {
        try {
            val context = reactApplicationContext
            if (!Settings.canDrawOverlays(context)) {
                promise.resolve(false)
                return
            }

            val service = FloatingKeyService.instance
            if (service != null && FloatingKeyService.isRunning) {
                service.showPowerMenu()
                promise.resolve(true)
                return
            }

            // Show standalone Virtual Power Menu overlay even when persistent keys are turned off
            mainHandler.post {
                try {
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    standalonePowerMenu?.let { existing ->
                        if (existing.isAttachedToWindow) {
                            wm.removeView(existing)
                        }
                        standalonePowerMenu = null
                        return@post
                    }

                    val metrics = context.resources.displayMetrics
                    val menuWidth = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 248f, metrics
                    ).toInt().coerceAtMost((metrics.widthPixels * 0.82f).toInt())

                    val lpType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    }

                    val lp = WindowManager.LayoutParams(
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

                    val configJson = JSONObject(KeyPreferences.getConfigJson(context))
                    val alertObj = configJson.optJSONObject("keys")?.optJSONObject("alert")
                    val emergencyNum = alertObj?.optString("emergencyNumber", "911") ?: "911"
                    val haptic = configJson.optBoolean("hapticFeedback", true)

                    val menu = PowerMenuOverlayView(
                        context = context,
                        actionDispatcher = actionDispatcher,
                        emergencyNumber = emergencyNum,
                        hapticEnabled = haptic,
                        onOpenVolumeDial = null,
                        onClose = {
                            standalonePowerMenu?.let { view ->
                                try {
                                    if (view.isAttachedToWindow) wm.removeView(view)
                                } catch (_: Exception) {
                                }
                                standalonePowerMenu = null
                            }
                        }
                    )
                    standalonePowerMenu = menu
                    wm.addView(menu, lp)
                } catch (_: Exception) {
                }
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("POWER_MENU_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getPowerCapabilities(promise: Promise) {
        try {
            val adminComponent = AdminReceiver.getComponentName(reactApplicationContext)
            val hasAdmin = devicePolicyManager.isAdminActive(adminComponent)
            val hasOverlay = Settings.canDrawOverlays(reactApplicationContext)

            val map = Arguments.createMap().apply {
                putBoolean("hasDeviceAdmin", hasAdmin)
                putBoolean("hasAccessibility", false)
                putBoolean("canLockScreen", hasAdmin)
                putBoolean("canOpenPowerMenu", hasOverlay)
                putInt("androidVersion", Build.VERSION.SDK_INT)
            }
            promise.resolve(map)
        } catch (e: Exception) {
            promise.reject("CAPABILITIES_ERROR", e.message, e)
        }
    }
}
