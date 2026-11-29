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
    var targetRefreshRate: Float = 120f
        private set

    fun resolveMaxRefreshRate(activity: Activity): Float {
        val display = resolveDisplay(activity) ?: return 120f
        val maxSupported = display.supportedModes.maxOfOrNull { it.refreshRate } ?: display.refreshRate
        val target = if (maxSupported >= 89f) maxSupported else 120f
        targetRefreshRate = target
        return target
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
        val clamped = desiredHz.coerceIn(30f, 144f)
        if (clamped <= 62f) {
            applyToWindow(activity, false)
            return
        }
        runCatching {
            val window = activity.window ?: return
            val display = resolveDisplay(activity) ?: return
            val current = display.mode
            val modes = display.supportedModes.toList()
            val bestMatch = modes
                .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .minByOrNull { kotlin.math.abs(it.refreshRate - clamped) }
                ?: modes.minByOrNull { kotlin.math.abs(it.refreshRate - clamped) }
            targetRefreshRate = clamped
            val attrs = window.attributes
            val modeId = bestMatch?.modeId ?: 0
            if (attrs.preferredDisplayModeId != modeId || attrs.preferredRefreshRate != clamped) {
                attrs.preferredDisplayModeId = modeId
                attrs.preferredRefreshRate = clamped
                window.attributes = attrs
            }
            setPowerSavingsBalanced(window, clamped < 100f)
            applyToViewTree(window.decorView, clamped)
        }
    }

    fun applyToWindow(activity: Activity, highRefresh: Boolean) {
        runCatching {
            val window = activity.window ?: return
            val display = resolveDisplay(activity) ?: return
            val current = display.mode
            val modes = display.supportedModes.toList()
            val sameResBest = modes
                .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .maxByOrNull { it.refreshRate }
            val overallBest = modes.maxByOrNull { it.refreshRate }
            val chosen = if (highRefresh) {
                if (sameResBest != null && overallBest != null && overallBest.refreshRate > sameResBest.refreshRate + 1f) {
                    overallBest
                } else {
                    sameResBest ?: overallBest
                }
            } else {
                null
            }
            val desiredRate = if (highRefresh) {
                (chosen?.refreshRate ?: 120f).coerceIn(60f, 144f)
            } else {
                60f
            }
            targetRefreshRate = if (highRefresh) desiredRate else 60f

            val attrs = window.attributes
            val desiredModeId = chosen?.modeId ?: 0
            if (attrs.preferredDisplayModeId != desiredModeId || attrs.preferredRefreshRate != desiredRate) {
                attrs.preferredDisplayModeId = desiredModeId
                attrs.preferredRefreshRate = desiredRate
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    attrs.preferMinimalPostProcessing = highRefresh
                }
                window.attributes = attrs
            }

            setPowerSavingsBalanced(window, !highRefresh)
            applyToViewTree(window.decorView, if (highRefresh) desiredRate else 60f)
        }
    }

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
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                surface.setFrameRate(
                    rate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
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
