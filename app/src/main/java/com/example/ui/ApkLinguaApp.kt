package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.ExportBuildScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.InstalledAppsSheet
import com.example.ui.screens.StringEditorScreen
import com.example.ui.screens.StudioHomeScreen
import java.io.File

private data class NavDestination(
    val tab: StudioTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val NAV_ITEMS = listOf(
    NavDestination(
        tab = StudioTab.STUDIO,
        label = "Studio",
        selectedIcon = Icons.Filled.Translate,
        unselectedIcon = Icons.Outlined.Translate,
        testTag = "nav_studio"
    ),
    NavDestination(
        tab = StudioTab.STRINGS,
        label = "Șiruri",
        selectedIcon = Icons.Filled.ListAlt,
        unselectedIcon = Icons.Outlined.ListAlt,
        testTag = "nav_strings"
    ),
    NavDestination(
        tab = StudioTab.EXPORT,
        label = "Export",
        selectedIcon = Icons.Filled.Build,
        unselectedIcon = Icons.Outlined.Build,
        testTag = "nav_export"
    ),
    NavDestination(
        tab = StudioTab.HISTORY,
        label = "Istoric",
        selectedIcon = Icons.Filled.History,
        unselectedIcon = Icons.Outlined.History,
        testTag = "nav_history"
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApkLinguaApp(
    viewModel: ApkTranslatorViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val openApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importApkUri(uri)
        }
    }

    val saveApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { uri ->
        if (uri != null) {
            viewModel.saveBuiltApkToUri(uri)
        }
    }

    val saveExtractedApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { uri ->
        if (uri != null) {
            viewModel.saveExtractedApkToUri(uri)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.startBatchTranslation()
    }

    val startTranslationWithNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startBatchTranslation()
        }
    }

    LaunchedEffect(state.errorMessage) {
        val msg = state.errorMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatus()
        }
    }

    BackHandler(enabled = state.showInstalledAppsSheet) {
        viewModel.dismissInstalledAppsPicker()
    }

    BackHandler(enabled = !state.showInstalledAppsSheet && state.activeTab != StudioTab.STUDIO) {
        viewModel.setActiveTab(StudioTab.STUDIO)
    }

    val shareApk: (String) -> Unit = { filePath ->
        val file = File(filePath)
        if (file.exists()) {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(sendIntent, "Distribuie APK tradus")
            )
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = "APK Lingua",
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        NAV_ITEMS.forEach { item ->
                            val selected = state.activeTab == item.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.setActiveTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }
            },
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(snackbarData = data)
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        NAV_ITEMS.forEach { item ->
                            val selected = state.activeTab == item.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.setActiveTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (state.activeTab) {
                        StudioTab.STUDIO -> StudioHomeScreen(
                            state = state,
                            onPickApkClick = {
                                openApkLauncher.launch(
                                    arrayOf(
                                        "application/vnd.android.package-archive",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            onOpenInstalledAppsClick = { viewModel.openInstalledAppsPicker() },
                            onLoadSampleClick = { viewModel.loadSampleApk() },
                            onTargetLanguageChange = { viewModel.setTargetLanguage(it) },
                            onTranslateAllClick = startTranslationWithNotificationPermission,
                            onCancelTranslationClick = { viewModel.cancelTranslation() },
                            onOpenStringsClick = { viewModel.setActiveTab(StudioTab.STRINGS) },
                            onOpenExportClick = { viewModel.setActiveTab(StudioTab.EXPORT) }
                        )

                        StudioTab.STRINGS -> StringEditorScreen(
                            state = state,
                            onSearchChange = { viewModel.setSearchQuery(it) },
                            onFilterChange = { viewModel.setFilterMode(it) },
                            onToggleSelect = { viewModel.toggleEntrySelection(it) },
                            onSelectAllChange = { viewModel.selectAllEntries(it) },
                            onEditEntry = { viewModel.openEditor(it) },
                            onDismissEditor = { viewModel.openEditor(null) },
                            onSaveManualEdit = { idx, ru -> viewModel.updateManualTranslation(idx, ru) },
                            onRetranslateSingle = { idx -> viewModel.translateSingleEntry(idx) },
                            onGoToStudio = { viewModel.setActiveTab(StudioTab.STUDIO) }
                        )

                        StudioTab.EXPORT -> ExportBuildScreen(
                            state = state,
                            onBuildSignedApkClick = { viewModel.buildAndSignApk() },
                            onSaveApkClick = { suggestedName -> saveApkLauncher.launch(suggestedName) },
                            onShareApkClick = shareApk,
                            onGoToStudio = { viewModel.setActiveTab(StudioTab.STUDIO) }
                        )

                        StudioTab.HISTORY -> HistoryScreen(
                            history = state.history,
                            onClearHistory = { viewModel.clearHistory() }
                        )
                    }
                }
            }
        }

        if (state.showInstalledAppsSheet) {
            InstalledAppsSheet(
                apps = state.installedApps,
                isLoading = state.isLoadingInstalledApps,
                searchQuery = state.installedAppSearchQuery,
                includeSystemApps = state.includeSystemApps,
                onSearchChange = { viewModel.setInstalledAppSearchQuery(it) },
                onToggleSystemApps = { viewModel.toggleIncludeSystemApps(it) },
                onSelectAppForTranslation = { app -> viewModel.importInstalledApp(app) },
                onSaveOriginalApk = { app ->
                    viewModel.setPendingExtractedApp(app)
                    val safePkg = app.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val safeVer = app.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    saveExtractedApkLauncher.launch("${safePkg}_v${safeVer}.apk")
                },
                onDismiss = { viewModel.dismissInstalledAppsPicker() }
            )
        }
    }
}
