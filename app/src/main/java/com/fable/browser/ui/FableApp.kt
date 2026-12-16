package com.fable.browser.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.fable.browser.ui.bookmarks.BookmarksScreen
import com.fable.browser.ui.browser.BrowserScreen
import com.fable.browser.ui.browser.BrowserViewModel
import com.fable.browser.ui.downloads.DownloadsScreen
import com.fable.browser.ui.history.HistoryScreen
import com.fable.browser.ui.settings.AboutScreen
import com.fable.browser.ui.settings.BackupScreen
import com.fable.browser.ui.settings.PasswordsScreen
import com.fable.browser.ui.settings.AppearanceSettingsScreen
import com.fable.browser.ui.settings.DownloadSettingsScreen
import com.fable.browser.ui.settings.GeneralSettingsScreen
import com.fable.browser.ui.settings.IncognitoSettingsScreen
import com.fable.browser.ui.settings.SuperIncognitoSettingsScreen
import com.fable.browser.ui.settings.WifiBoosterSettingsScreen
import com.fable.browser.ui.settings.HybridBetaSettingsScreen
import com.fable.browser.ui.settings.ScreenRecorderSettingsScreen
import com.fable.browser.ui.settings.BatterySaverSettingsScreen
import com.fable.browser.ui.settings.PerformanceSettingsScreen
import com.fable.browser.ui.settings.PrivacySettingsScreen
import com.fable.browser.ui.settings.SettingsScreen
import com.fable.browser.ui.settings.McpSettingsScreen
import com.fable.browser.ui.settings.SiteSettingsScreen
import com.fable.browser.ui.tabs.TabsScreen
import com.fable.browser.ui.theme.FableTheme

object Routes {
    const val BROWSER = "browser"
    const val TABS = "tabs"
    const val BOOKMARKS = "bookmarks"
    const val HISTORY = "history"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val SETTINGS_GENERAL = "settings/general"
    const val SETTINGS_PRIVACY = "settings/privacy"
    const val SETTINGS_INCOGNITO = "settings/incognito"
    const val SETTINGS_APPEARANCE = "settings/appearance"
    const val SETTINGS_SITES = "settings/sites"
    const val SETTINGS_DOWNLOADS = "settings/downloads"
    const val SETTINGS_ABOUT = "settings/about"
    const val SETTINGS_PERFORMANCE = "settings/performance"
    const val SETTINGS_BATTERY = "settings/battery"
    const val SETTINGS_HYBRID_BETA = "settings/hybrid_beta"
    const val SETTINGS_RECORDER = "settings/recorder"
    const val SETTINGS_SUPER = "settings/super"
    const val SETTINGS_BOOSTER = "settings/booster"
    const val SETTINGS_PASSWORDS = "settings/passwords"
    const val SETTINGS_BACKUP = "settings/backup"
    const val SETTINGS_MCP = "settings/mcp"
}

@Composable
fun FableApp() {
    val viewModel: BrowserViewModel = hiltViewModel()
    val themeModeFlow = remember(viewModel) {
        viewModel.settings.map { it.themeMode }.distinctUntilChanged()
    }
    val themeMode by themeModeFlow.collectAsStateWithLifecycle(initialValue = com.fable.browser.data.model.ThemeMode.SYSTEM)
    val incognito by viewModel.isIncognito.collectAsStateWithLifecycle()
    val navController = rememberNavController()

    FableTheme(themeMode = themeMode, incognito = incognito) {
        val activeViewerDoc by com.fable.browser.ui.viewer.NativeDocumentViewerState.activeDoc.collectAsStateWithLifecycle()
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            FableNavHost(navController = navController, viewModel = viewModel)
            activeViewerDoc?.let { doc ->
                com.fable.browser.ui.viewer.NativeDocumentViewerOverlay(
                    request = doc,
                    onClose = { com.fable.browser.ui.viewer.NativeDocumentViewerState.close() }
                )
            }
        }
    }
}

@Composable
private fun FableNavHost(navController: NavHostController, viewModel: BrowserViewModel) {
    val context=androidx.compose.ui.platform.LocalContext.current
    val dust by com.fable.browser.mcp.McpSessionManager.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(dust.connected, dust.sessionId) {
        com.fable.browser.mcp.Studio.synced(dust)
    }
    androidx.compose.runtime.DisposableEffect(context) {
        com.fable.browser.mcp.McpSessionManager.setAuthUrlLauncher { url ->
            com.fable.browser.ui.settings.externalDust(context,url)
        }
        onDispose { com.fable.browser.mcp.McpSessionManager.setAuthUrlLauncher(null) }
    }
    NavHost(
        navController = navController,
        startDestination = Routes.BROWSER,
        enterTransition = {
            slideIntoContainer(
                AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(220)
            )
        },
        exitTransition = { fadeOut(tween(140)) },
        popEnterTransition = { fadeIn(tween(140)) },
        popExitTransition = {
            slideOutOfContainer(
                AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(220)
            )
        }
    ) {
        composable(Routes.BROWSER) {
            BrowserScreen(
                viewModel = viewModel,
                onOpenTabs = { navController.navigate(Routes.TABS) { launchSingleTop = true } },
                onOpenBookmarks = { navController.navigate(Routes.BOOKMARKS) { launchSingleTop = true } },
                onOpenHistory = { navController.navigate(Routes.HISTORY) { launchSingleTop = true } },
                onOpenDownloads = { navController.navigate(Routes.DOWNLOADS) { launchSingleTop = true } },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                onOpenRecorderSettings = { navController.navigate(Routes.SETTINGS_RECORDER) { launchSingleTop = true } },
            )
        }
        composable(Routes.TABS) {
            TabsScreen(
                viewModel = viewModel,
                onClose = { navController.popIfNotRoot() }
            )
        }
        composable(Routes.BOOKMARKS) {
            BookmarksScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenUrl = { url ->
                    viewModel.load(url)
                    navController.popBackStack(Routes.BROWSER, inclusive = false)
                },
                onOpenInNewTab = { url ->
                    viewModel.openTab(url)
                    navController.popBackStack(Routes.BROWSER, inclusive = false)
                }
            )
        }
        composable(Routes.HISTORY) {
            HistoryScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenUrl = { url ->
                    viewModel.load(url)
                    navController.popBackStack(Routes.BROWSER, inclusive = false)
                }
            )
        }
        composable(Routes.DOWNLOADS) {
            DownloadsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_MCP) {
            McpSettingsScreen(onBack = { navController.popIfNotRoot() }, onBrowser = { navController.popBackStack(Routes.BROWSER, false) }, onWeb = { eu ->
                viewModel.openTab(if (eu) "https://eu.dust.tt/" else "https://dust.tt/")
                navController.popBackStack(Routes.BROWSER,false)
            })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onNavigate = { route -> navController.navigate(route) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_GENERAL) {
            GeneralSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_PERFORMANCE) {
            PerformanceSettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenHybridBeta = { navController.navigate(Routes.SETTINGS_HYBRID_BETA) { launchSingleTop = true } },
                onOpenBattery = { navController.navigate(Routes.SETTINGS_BATTERY) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_BATTERY) {
            BatterySaverSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_HYBRID_BETA) {
            HybridBetaSettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenRecorder = { navController.navigate(Routes.SETTINGS_RECORDER) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_RECORDER) {
            ScreenRecorderSettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenPrivacy = { navController.navigate(Routes.SETTINGS_PRIVACY) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_PRIVACY) {
            PrivacySettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_INCOGNITO) {
            IncognitoSettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenSuper = { navController.navigate(Routes.SETTINGS_SUPER) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_SUPER) {
            SuperIncognitoSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_BOOSTER) {
            WifiBoosterSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_APPEARANCE) {
            AppearanceSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_SITES) {
            SiteSettingsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_DOWNLOADS) {
            DownloadSettingsScreen(
                onBack = { navController.popIfNotRoot() },
                onOpenDownloads = { navController.navigate(Routes.DOWNLOADS) { launchSingleTop = true } }
            )
        }
        composable(Routes.SETTINGS_PASSWORDS) {
            PasswordsScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_BACKUP) {
            BackupScreen(onBack = { navController.popIfNotRoot() })
        }
        composable(Routes.SETTINGS_ABOUT) {
            AboutScreen(onBack = { navController.popIfNotRoot() })
        }
    }
}

private fun androidx.navigation.NavController.popIfNotRoot() {
    if (previousBackStackEntry != null) popBackStack()
}
