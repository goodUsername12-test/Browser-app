package com.fable.browser

import android.app.Application
import android.app.Activity
import android.os.Bundle
import com.fable.browser.engine.CacheCleaner
import android.content.ComponentCallbacks2
import android.os.Build
import com.fable.browser.data.backup.BackupManager
import com.fable.browser.engine.FableUnifiedEngine
import com.fable.browser.engine.PerformanceTelemetry
import com.fable.browser.engine.TabManager
import com.fable.browser.util.CrashReporter
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import javax.inject.Inject

@HiltAndroidApp
class FableApplication : Application() {
    @Inject lateinit var cacheCleaner: Lazy<CacheCleaner>
    @Inject lateinit var tabManager: Lazy<TabManager>
    @Inject lateinit var contentBlocker: Lazy<com.fable.browser.engine.ContentBlocker>
    @Inject lateinit var faviconStore: Lazy<com.fable.browser.data.repo.FaviconStore>

    val isMainProcess: Boolean by lazy { currentProcessName().let { it == null || it == packageName } }

    override fun onCreate() {
        PerformanceTelemetry.markAppCreated()
        super.onCreate()
        if (!isMainProcess) return

        CrashReporter.install(this)
        if (File(filesDir, "fable_restore").exists() || File(cacheDir, "fable_restore").exists()) {
            BackupManager.applyStagedRestore(this)
        }
        // Only schedule cleanup after the last Fable activity leaves the screen.
        // MainActivity.onStop alone also fires when a game covers the browser.
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var visible = 0
            private var cleanScheduled = false
            override fun onActivityStarted(activity: Activity) {
                visible++
                if (cleanScheduled) {
                    cacheCleaner.get().onAppForegrounded()
                    cleanScheduled = false
                }
            }
            override fun onActivityStopped(activity: Activity) {
                visible = (visible - 1).coerceAtLeast(0)
                if (visible != 0 || activity.isChangingConfigurations) return
                if (activity is MainActivity && activity.isExternalPickerOpenForCleanup()) return
                cleanScheduled = true
                cacheCleaner.get().onAppBackgrounded()
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isMainProcess) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                FableUnifiedEngine.scheduleCookieFlush(immediate = true)
            }
            // Losing visibility alone does not signal memory pressure.
            if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                contentBlocker.get().clearRulesJsonCache()
                faviconStore.get().trimMemory(level)
                com.fable.browser.engine.HybridEngineBridge.clearBootstrapCache()
            }
            tabManager.get().onTrimMemory(level)
        }
    }

    private fun currentProcessName(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching {
                File("/proc/self/cmdline").readBytes()
                    .takeWhile { it != 0.toByte() }
                    .toByteArray()
                    .toString(Charsets.UTF_8)
                    .trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
}
