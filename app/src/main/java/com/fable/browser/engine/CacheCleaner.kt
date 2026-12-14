package com.fable.browser.engine

import android.content.Context
import com.fable.browser.data.prefs.SettingsStore
import com.fable.browser.data.repo.FaviconStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CacheCleaner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engineManager: dagger.Lazy<EngineManager>,
    private val settingsStore: SettingsStore,
    private val faviconStore: dagger.Lazy<FaviconStore>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    // Both lifecycle entry points run on Main. A short pause is not an idle window.
    private var cleanup: Job? = null

    fun onAppForegrounded() {
        cleanup?.cancel()
        cleanup = null
    }

    fun onAppBackgrounded() {
        if (cleanup?.isActive == true) return
        cleanup = scope.launch {
            delay(5_000L)
            try {
                val settings = settingsStore.settings.first()
                if (!settings.autoClearCache) return@launch
                val now = System.currentTimeMillis()
                val iconAge = now - prefs.getLong(KEY_ICONS, 0L)
                if (iconAge !in 0L until DAY_MS && faviconStore.get().prune { !isActive } && isActive) {
                    prefs.edit().putLong(KEY_ICONS, now).apply()
                }
                if (!settings.autoClearPageAssets || !isActive) return@launch
                val age = now - prefs.getLong(KEY_LAST, 0L)
                if (age in 0L until DAY_MS && !atLimit(context.cacheDir) { !isActive }) return@launch
                withContext(Dispatchers.Main) { engineManager.get().clearCache() }
                prefs.edit().putLong(KEY_LAST, now).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave the associated timestamp unchanged for a future attempt.
            }
        }
    }

    private fun atLimit(dir: File, canceled: () -> Boolean): Boolean {
        var total = 0L
        for (file in dir.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }) {
            if (canceled()) return false
            if (file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
                total += file.length()
                if (total >= LIMIT_BYTES) return true
            }
        }
        return false
    }

    private companion object {
        const val PREFS = "fable_cache_cleaner"
        const val KEY_LAST = "last_clean"
        const val KEY_ICONS = "last_icon_prune"
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val LIMIT_BYTES = 300L * 1024 * 1024
    }
}
