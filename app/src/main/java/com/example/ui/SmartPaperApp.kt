package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.ai.GeminiPaperSolver
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import com.example.data.LocalSmartPaperRepository
import com.example.data.PaperSessionRepository
import com.example.data.PreferencesRepository
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.MonitorScreen
import com.example.ui.screens.ResultsScreen
import com.example.ui.screens.SessionSettingsScreen
import com.example.viewmodel.AppTab
import com.example.viewmodel.SmartPaperViewModel
import com.google.firebase.firestore.FirebaseFirestore

private data class NavDestination(
    val tab: AppTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

private val Destinations = listOf(
    NavDestination(
        tab = AppTab.MONITOR,
        labelRes = R.string.nav_monitor,
        selectedIcon = Icons.Rounded.DocumentScanner,
        unselectedIcon = Icons.Outlined.DocumentScanner,
        testTag = "nav_monitor"
    ),
    NavDestination(
        tab = AppTab.RESULTS,
        labelRes = R.string.nav_results,
        selectedIcon = Icons.Rounded.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome,
        testTag = "nav_results"
    ),
    NavDestination(
        tab = AppTab.HISTORY,
        labelRes = R.string.nav_history,
        selectedIcon = Icons.Rounded.History,
        unselectedIcon = Icons.Outlined.History,
        testTag = "nav_history"
    ),
    NavDestination(
        tab = AppTab.SESSION,
        labelRes = R.string.nav_session,
        selectedIcon = Icons.Rounded.Sync,
        unselectedIcon = Icons.Outlined.Sync,
        testTag = "nav_session"
    ),
)

@Composable
fun SmartPaperApp(
    currentUserId: String,
    isLocalMode: Boolean = false,
    onRequestSignIn: () -> Unit = {},
) {
    val vmKey = if (isLocalMode) "local_$currentUserId" else "cloud_$currentUserId"
    val viewModel: SmartPaperViewModel = viewModel(
        key = vmKey,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val repository = if (isLocalMode) {
                    LocalSmartPaperRepository(localUserId = currentUserId)
                } else {
                    val databaseId = app.getString(R.string.firestore_database_id)
                    val db = FirebaseFirestore.getInstance(databaseId)
                    PaperSessionRepository(db)
                }
                SmartPaperViewModel(
                    repository = repository,
                    preferences = PreferencesRepository(app),
                    solver = GeminiPaperSolver(),
                    appContext = app.applicationContext,
                    currentUserId = currentUserId,
                    isLocalMode = isLocalMode,
                )
            }
        }
    )

    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val solvingCount by viewModel.activeSolvingCount.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showDiagnostics by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.snackbarEvents.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    // Back from secondary tabs returns cleanly to Monitor before exiting the app.
    BackHandler(enabled = selectedTab != AppTab.MONITOR && !showDiagnostics) {
        viewModel.selectTab(AppTab.MONITOR)
    }
    BackHandler(enabled = showDiagnostics) {
        showDiagnostics = false
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!useNavRail && !showDiagnostics) {
                    NavigationBar {
                        Destinations.forEach { dest ->
                            val selected = selectedTab == dest.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(dest.tab) },
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        solvingCount = solvingCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            if (showDiagnostics) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    DiagnosticsScreen(
                        viewModel = viewModel,
                        onBack = { showDiagnostics = false },
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 720.dp)
                    )
                }
            } else if (useNavRail) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .windowInsetsPadding(WindowInsets(0, 0, 0, 0))
                    ) {
                        Spacer(Modifier.weight(1f))
                        Destinations.forEach { dest ->
                            val selected = selectedTab == dest.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(dest.tab) },
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        solvingCount = solvingCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (isLocalMode) {
                                LocalModeStatusStrip(onRequestSignIn = onRequestSignIn)
                            }
                            TabContent(
                                selectedTab = selectedTab,
                                viewModel = viewModel,
                                onOpenDiagnostics = { showDiagnostics = true },
                                onRequestSignIn = onRequestSignIn,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 600.dp)
                    ) {
                        if (isLocalMode) {
                            LocalModeStatusStrip(onRequestSignIn = onRequestSignIn)
                        }
                        TabContent(
                            selectedTab = selectedTab,
                            viewModel = viewModel,
                            onOpenDiagnostics = { showDiagnostics = true },
                            onRequestSignIn = onRequestSignIn,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalModeStatusStrip(
    onRequestSignIn: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("local_mode_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.local_mode_banner),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            TextButton(
                onClick = onRequestSignIn,
                modifier = Modifier.testTag("local_mode_sign_in_button")
            ) {
                Text(stringResource(R.string.local_mode_sign_in))
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: NavDestination,
    selected: Boolean,
    solvingCount: Int,
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    if (dest.tab == AppTab.RESULTS && solvingCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(solvingCount.toString()) }
            }
        ) {
            Icon(imageVector = icon, contentDescription = stringResource(dest.labelRes))
        }
    } else {
        Icon(imageVector = icon, contentDescription = stringResource(dest.labelRes))
    }
}

@Composable
private fun TabContent(
    selectedTab: AppTab,
    viewModel: SmartPaperViewModel,
    onOpenDiagnostics: () -> Unit,
    onRequestSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Crossfade(
        targetState = selectedTab,
        animationSpec = tween(180),
        modifier = modifier,
        label = "tab_crossfade"
    ) { tab ->
        when (tab) {
            AppTab.MONITOR -> MonitorScreen(
                viewModel = viewModel,
                onOpenDiagnostics = onOpenDiagnostics
            )
            AppTab.RESULTS -> ResultsScreen(viewModel = viewModel)
            AppTab.HISTORY -> HistoryScreen(viewModel = viewModel)
            AppTab.SESSION -> SessionSettingsScreen(
                viewModel = viewModel,
                onOpenDiagnostics = onOpenDiagnostics,
                onRequestSignIn = onRequestSignIn,
            )
        }
    }
}
