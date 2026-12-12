package com.fable.browser.util

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.Window

object HighRefreshRateEnforcer {
    @Volatile
    var targetRefreshRate: Float = 60f
        private set

    fun activeHz(activity: Activity): Float =
        resolveDisplay(activity)?.refreshRate?.takeIf { it.isFinite() && it > 0f } ?: 60f

    fun requestedHz(
        settings: com.fable.browser.data.prefs.Settings,
        power: com.fable.browser.engine.BatteryThermalSnapshot,
        gaming: Boolean
    ): Int {
        val lowBattery = !power.isCharging && settings.batteryAutoLowPct > 0 &&
            power.batteryPercent in 0..settings.batteryAutoLowPct
        return DisplayPacing.requestedHz(
            settings.highRefreshRate, settings.batterySaverMaster || lowBattery,
            settings.batteryEcoCpu, if (gaming) settings.batteryGameMaxFps else 120,
            settings.batteryThermalGuard, settings.batteryAdaptiveRefresh, power.thermalStatus
        )
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplay(activity: Activity): Display? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display ?: activity.windowManager.defaultDisplay
        } else {
            activity.windowManager.defaultDisplay
        }
    }.getOrNull()

    fun applyCustomRateToWindow(activity: Activity, desiredHz: Float) {
        runCatching {
            val display = resolveDisplay(activity) ?: return
            val window = activity.window ?: return
            val current = display.mode
            var rate = 0f
            var modeId = 0
            for (mode in display.supportedModes) {
                val next = DisplayPacing.consider(rate, current.physicalWidth, current.physicalHeight,
                    desiredHz, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
                if (next > rate) {
                    rate = next
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) modeId = mode.modeId
                }
            }
            val attrs = window.attributes
            val changed = attrs.preferredDisplayModeId != modeId || attrs.preferredRefreshRate != rate
            if (changed) {
                attrs.preferredDisplayModeId = modeId
                attrs.preferredRefreshRate = rate
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) attrs.preferMinimalPostProcessing = rate > 62f
                window.attributes = attrs
                setPowerSavingsBalanced(window, rate < 100f)
            }
            targetRefreshRate = rate
            if (changed || window.decorView.getTag(VIEW_RATE_TAG) != rate) applyToViewTree(window.decorView, rate)
        }
    }

    fun applyToWindow(activity: Activity, highRefresh: Boolean) =
        applyCustomRateToWindow(activity, if (highRefresh) 120f else 60f)

    private const val VIEW_RATE_TAG = 0x7F0B4610

    private val powerSavingsBalancedMethod: java.lang.reflect.Method? by lazy {
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                Window::class.java.getMethod("setFrameRatePowerSavingsBalanced", Boolean::class.javaPrimitiveType)
            }.getOrNull()
        } else null
    }

    private val requestedFrameRateMethod: java.lang.reflect.Method? by lazy {
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType)
            }.getOrNull()
        } else null
    }

    private fun setPowerSavingsBalanced(window: Window, balanced: Boolean) {
        val m = powerSavingsBalancedMethod ?: return
        runCatching { m.invoke(window, balanced) }
    }

    fun applyToViewTree(root: View?, rate: Float = targetRefreshRate) {
        if (root == null) return
        runCatching {
            val prevRate = root.getTag(VIEW_RATE_TAG) as? Float
            if (prevRate != rate) {
                requestedFrameRateMethod?.let { m ->
                    runCatching { m.invoke(root, rate) }
                }
                if (root is SurfaceView) {
                    applyToSurface(root.holder?.surface, rate)
                }
                root.setTag(VIEW_RATE_TAG, rate)
            }
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    applyToViewTree(root.getChildAt(i), rate)
                }
            }
        }
    }

    fun applyToSurface(surface: Surface?, rate: Float = targetRefreshRate) {
        if (surface == null || !surface.isValid) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(
                    rate,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                surface.setFrameRate(
                    rate,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                )
            }
        }
    }

    fun createFrameRateVoterSurfaceView(context: android.content.Context): SurfaceView {
        return SurfaceView(context).apply {
            setZOrderOnTop(false)
            alpha = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    applyToSurface(holder.surface, targetRefreshRate)
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    applyToSurface(holder.surface, targetRefreshRate)
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
            })
        }
    }
}
